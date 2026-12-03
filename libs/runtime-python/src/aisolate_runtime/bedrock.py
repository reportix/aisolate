"""The Region a ``bedrock`` model's URL names (Java: ``BedrockModels.region``), which signs every request."""

from __future__ import annotations

import re
from urllib.parse import urlsplit

REGION_RULE = (
    "names no AWS Region: a Bedrock URL's host holds bedrock-runtime.<region>, as in"
    " https://bedrock-runtime.eu-central-1.amazonaws.com"
)
"""Why a URL without a Region is refused; the caller puts where it is in front."""

_REGION = re.compile(r"[a-z]{2}(-[a-z]+)+-[0-9]+")


def region(url: str) -> str | None:
    """The label after the host's first ``bedrock-runtime`` or ``bedrock-runtime-fips`` label, which covers
    the public, FIPS and private (VPC) endpoints; None when the host names no Region."""
    try:
        parts = urlsplit(url)
    except ValueError:  # a host in brackets that is no IP address, or unclosed
        return None
    # As Java's Urls.host, only scheme://host, never //host; a host in brackets, which urlsplit reads when
    # it looks like an IP literal and Java reads leniently, names no Region either.
    if not parts.scheme or parts.netloc.rpartition("@")[2].startswith("["):
        return None
    host = parts.hostname
    if host is None:
        return None
    labels = host.lower().split(".")
    for i, label in enumerate(labels):
        if label in ("bedrock-runtime", "bedrock-runtime-fips"):
            return labels[i + 1] if i + 1 < len(labels) and _REGION.fullmatch(labels[i + 1]) else None
    return None
