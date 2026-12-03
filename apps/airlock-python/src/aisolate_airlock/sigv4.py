"""AWS Signature Version 4 for the Bedrock provider's requests, on the standard library alone: the Python airlock
carries no AWS SDK. A request is signed over exactly the bytes it posts; the signer returns the headers to add,
``X-Amz-Date``, ``Authorization`` and, with temporary credentials, ``X-Amz-Security-Token``."""

from __future__ import annotations

import hashlib
import hmac
from collections.abc import Mapping
from dataclasses import dataclass
from typing import Protocol
from urllib.parse import SplitResult, quote, unquote, urlsplit

_ALGORITHM = "AWS4-HMAC-SHA256"
_DEFAULT_PORTS = {"http": 80, "https": 443}
_UNRESERVED = "-_.~"


@dataclass(frozen=True, repr=False)
class Credentials:
    """The credentials one request is signed with. Shown, they name the key id alone: never the secret, never the
    session token."""

    access_key_id: str
    secret_access_key: str
    session_token: str | None = None

    def __repr__(self) -> str:
        return f"Credentials(access_key_id={self.access_key_id!r})"


class CredentialsSource(Protocol):
    """Where a model's credentials come from, asked for each request: the pod's static pair today; a workload
    identity or the backend's temporary credentials, with a session token and a refresh, later."""

    def credentials(self) -> Credentials: ...


class StaticCredentials:
    """The pod's pair: an access key id and its secret, no session token, never refreshed."""

    def __init__(self, access_key_id: str, secret_access_key: str):
        self._credentials = Credentials(access_key_id, secret_access_key)

    def credentials(self) -> Credentials:
        return self._credentials

    def __repr__(self) -> str:
        return f"StaticCredentials(access_key_id={self._credentials.access_key_id!r})"


def _sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _host(url: SplitResult) -> str:
    """The Host header the HTTP client sends: the port only when it is not the scheme's own."""
    host = url.hostname or ""
    if ":" in host:  # an IPv6 address keeps its brackets
        host = f"[{host}]"
    port = url.port
    return host if port is None or port == _DEFAULT_PORTS.get(url.scheme) else f"{host}:{port}"


def _canonical_query(query: str) -> str:
    # Decoded first, so a raw key and its percent-encoded form, which the HTTP client sends alike, sign alike.
    pairs = []
    for pair in query.split("&"):
        if pair:
            name, _, value = pair.partition("=")
            pairs.append((quote(unquote(name), safe=_UNRESERVED), quote(unquote(value), safe=_UNRESERVED)))
    return "&".join(f"{name}={value}" for name, value in sorted(pairs))


def sign(method: str, url: str, headers: Mapping[str, str], body: bytes, credentials: Credentials, region: str,
         service: str, amz_date: str) -> dict[str, str]:
    """The headers that sign the request ``method url`` with ``headers`` and ``body``, at ``amz_date``
    (``YYYYMMDD'T'HHMMSS'Z'``, UTC): every given header is signed, with ``host`` and ``x-amz-date``.

    ``url`` is exactly the URL the client sends, its path already percent-encoded (a model id's ``:`` as ``%3A``):
    the signer encodes that path once more, and signs the host with the port the client sends, none for the scheme's
    own. ``body`` is exactly the bytes posted."""
    parts = urlsplit(url)
    signed = {name.strip().lower(): " ".join(value.split()) for name, value in headers.items()}
    signed["host"] = _host(parts)
    signed["x-amz-date"] = amz_date
    if credentials.session_token:
        signed["x-amz-security-token"] = credentials.session_token
    names = sorted(signed)
    signed_headers = ";".join(names)
    # The path as sent is already percent-encoded (a model id's ':' is %3A) and is encoded once more: AWS signs every
    # service but S3 over the path encoded twice.
    canonical_request = "\n".join([
        method.upper(),
        quote(parts.path or "/", safe="/" + _UNRESERVED),
        _canonical_query(parts.query),
        "".join(f"{name}:{signed[name]}\n" for name in names),
        signed_headers,
        _sha256(body),
    ])
    day = amz_date[:8]
    scope = f"{day}/{region}/{service}/aws4_request"
    string_to_sign = "\n".join([_ALGORITHM, amz_date, scope, _sha256(canonical_request.encode())])
    key = ("AWS4" + credentials.secret_access_key).encode()
    for step in (day, region, service, "aws4_request"):
        key = hmac.new(key, step.encode(), hashlib.sha256).digest()
    signature = hmac.new(key, string_to_sign.encode(), hashlib.sha256).hexdigest()
    added = {"X-Amz-Date": amz_date}
    if credentials.session_token:
        added["X-Amz-Security-Token"] = credentials.session_token
    added["Authorization"] = (f"{_ALGORITHM} Credential={credentials.access_key_id}/{scope}, "
                              f"SignedHeaders={signed_headers}, Signature={signature}")
    return added
