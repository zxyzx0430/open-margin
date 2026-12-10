"""Shared ledger catalog identity and validation primitives."""
from __future__ import annotations

import unicodedata


class CatalogError(ValueError):
    """A category or tag value the ledger refuses to store."""


class CatalogNotFound(CatalogError):
    """A category, tag, or transaction could not be resolved."""


class CatalogConflict(CatalogError):
    """The requested change conflicts with current catalog state."""


def _now_ms(now_ms: int | None = None) -> int:
    if now_ms is not None:
        return int(now_ms)
    import time

    return int(time.time() * 1000)


def catalog_name_fold(raw: str) -> str:
    """Canonical comparison form for catalog names.

    NFKC folds compatibility variants, casefold folds non-ASCII case (unlike
    SQLite NOCASE, which only folds A-Z), and whitespace is collapsed. This is
    used for new-write dedupe and the migration report only; historical rows
    with duplicate folds are reported, never merged automatically.
    """
    if not isinstance(raw, str):
        return ""
    return " ".join(unicodedata.normalize("NFKC", raw).casefold().split())
