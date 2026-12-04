"""The asker's audit key, which a pod with an ingest seals every line with (``AuditKeys``): asked of the backend's
``POST /v1/audit/keys`` on the ingest port, with the version's ingest token, and kept in memory for an hour. One attempt
per request, as the sink sends: a failure is neither retried nor kept, so the next request asks again. A person is the
token's ``sub``; the pod serves one airlock version, so the cache is keyed by the subject alone."""

from __future__ import annotations

import base64
import json
import threading
import time
import urllib.parse
from collections import OrderedDict
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import httpx2

from aisolate_airlock import jsonw, seal
from aisolate_airlock.seal import SealingKey

# People whose key the pod keeps; the least recently used is forgotten beyond.
MAX_ENTRIES = 10_000
# How long a key is kept from when the backend answered it, in seconds.
KEPT = 3600.0
# Misses asked of the backend at once, on the key client's own threads. The backend makes a key in about a second and
# 60 new ones a minute per airlock by default (platform.audit.keys.newPerMinute), so these keep up with it; a backend
# that does not answer holds these alone, never the event loop's default executor.
ASKING_THREADS = 16


class AuditKeyUnavailable(Exception):
    """The pod could not have the asker's audit key from the backend: any answer but a usable 200, no answer, or a
    request it could not send, for a name UTF-8 cannot encode. Its text is the status or the failure's type, never the
    subject, which names the person; nothing is chained to it, so nothing the backend said reaches a log."""


def keys_url_of(ingest_url: str) -> str:
    """The key endpoint on the ingest's own port: the ingest's URL with its last path segment ``keys``, as RFC 3986
    resolves the reference ``keys`` against it.

    http://backend.ns.svc:8085/v1/audit/events gives http://backend.ns.svc:8085/v1/audit/keys"""
    return urllib.parse.urljoin(ingest_url, "keys")


class AuditKeys:
    """``url`` is the backend's key endpoint, :func:`keys_url_of` the ingest's, None without an ingest; ``token_file``
    the version's ingest token, read for every request so a new one is used at once; ``clock`` what the hour a key is
    kept is counted on."""

    def __init__(self, url: str | None, token_file: str | None, clock: Callable[[], float] = time.monotonic):
        self.url = url or None
        self.token_file = Path(token_file) if token_file else None
        self._clock = clock
        # Each subject's key and until when it is kept, the least recently used first. key_of runs in worker threads.
        self._kept: OrderedDict[str, tuple[SealingKey, float]] = OrderedDict()
        self._lock = threading.Lock()
        self._http = httpx2.Client(timeout=httpx2.Timeout(10.0, connect=5.0)) if self.url else None
        # Where an event loop asks key_of for a key it does not keep: bounded, and the key client's own
        self.threads = (ThreadPoolExecutor(max_workers=ASKING_THREADS, thread_name_prefix="audit-keys")
                        if self.url else None)

    @property
    def enabled(self) -> bool:
        return self.url is not None

    def close(self) -> None:
        """At the pod's end: its threads take no more misses, and the waiting ones are dropped."""
        if self.threads is not None:
            self.threads.shutdown(wait=False, cancel_futures=True)

    def key_of(self, space: str, airlock: str, version: str, subject: str) -> SealingKey:
        """From the cache, else from the backend. Blocking: the backend's answer can take seconds, so an event loop
        looks with :meth:`kept_key_of` first and asks this on :attr:`threads` only for a key it does not keep.

        ``AuditKeyUnavailable`` for any status but 200, a 200 that is no key of the scheme (not a JSON object, another
        algorithm than ``RSA-OAEP-256``, a key that is not standard base64 with its padding, a key id or a key
        :func:`seal.sealing_key` refuses, either missing), or no answer at all; and, without asking, a name UTF-8
        cannot encode. ``RuntimeError`` without an ingest: a pod without one has no backend to ask."""
        if not self.enabled:
            raise RuntimeError("no ingest, so no audit keys")
        kept = self.kept_key_of(subject)
        if kept is not None:
            return kept
        # The lock is not held while the backend is asked: two first requests for one person both ask
        asked = self._ask(space, airlock, version, subject)
        with self._lock:
            self._kept[subject] = (asked, self._clock() + KEPT)
            self._kept.move_to_end(subject)
            while len(self._kept) > MAX_ENTRIES:
                self._kept.popitem(last=False)
        return asked

    def kept_key_of(self, subject: str) -> SealingKey | None:
        """The key kept for this person, else None; never asks the backend, so an event loop may call it. A hit is
        the most recently used, an expired key is forgotten and answers None: as :meth:`key_of` finds them."""
        with self._lock:
            kept = self._kept.get(subject)
            if kept is None:
                return None
            key, until = kept
            if self._clock() < until:
                self._kept.move_to_end(subject)
                return key
            del self._kept[subject]
            return None

    def _ask(self, space: str, airlock: str, version: str, subject: str) -> SealingKey:
        # A name UTF-8 cannot encode, an unpaired surrogate, makes no request: the Java airlock's encoder would write it
        # as ?, and the subject could then name another person, whose key the backend would answer
        if not all(_encodable(name) for name in (space, airlock, version, subject)):
            raise AuditKeyUnavailable("the backend was not asked: a name is not UTF-8 text")
        body = jsonw.dumps({"space": space, "airlock": airlock, "version": version, "subject": subject})
        failed = None
        try:
            token = self.token_file.read_text(encoding="utf-8").strip()
            response = self._http.post(self.url, content=body.encode("utf-8"),
                                       headers={"Authorization": f"Bearer {token}",
                                                "Content-Type": "application/json"})
        except Exception as failure:  # noqa: BLE001 - the token file missing included: no key, whatever the cause
            # The type alone: a message could quote the token file's path or what the backend said
            failed = type(failure).__name__
        # Raised here, outside the handler, so nothing is chained to it
        if failed is not None:
            raise AuditKeyUnavailable(f"the backend could not be asked: {failed}")
        if response.status_code != 200:
            raise AuditKeyUnavailable(f"the backend answered {response.status_code}")
        key = _usable(response.content)
        if key is None:
            raise AuditKeyUnavailable("the backend answered 200 with no usable key")
        return key


def _encodable(name: str | None) -> bool:
    """A name the request can carry as it is: None too, which the backend refuses itself."""
    if name is None:
        return True
    try:
        name.encode("utf-8")
        return True
    except UnicodeEncodeError:
        return False


def _usable(answer: bytes) -> SealingKey | None:
    """The answer's key, or None when it is none: the answer's text is never quoted."""
    try:
        key = json.loads(answer)
        if not isinstance(key, dict) or key.get("algorithm") != seal.ALGORITHM:
            return None
        public_key = key.get("public_key")
        if not isinstance(public_key, str):
            return None
        # validate: standard base64 with its padding alone, as the backend writes it; no URL-safe alphabet, no line break
        return seal.sealing_key(key.get("key_id"), base64.b64decode(public_key, validate=True))
    except Exception:  # noqa: BLE001 - not JSON, not base64, no key of the scheme: no usable key, whatever it was
        return None
