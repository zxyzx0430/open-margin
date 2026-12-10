"""Uniform response contract for every Finance MCP tool.

Why this module exists
----------------------
The tools grew one at a time, so each one invented its own answer shape: some
returned the bare payload, some returned ``{"error": "..."}``, and some let a
framework exception escape as a 422 with a stack-trace string. An agent had to
learn 47 separate conventions to talk to one ledger.

This module makes the shape a property of the interface instead of the
implementation. Every tool returns exactly one of:

    {"ok": true,  "data": {...}}
    {"ok": false, "error": {"code": ..., "message": ..., "field": ..., "retryable": ...}}

The envelope is enforced at the tool boundary, so a new tool cannot drift.

Why an envelope and not a flat payload
--------------------------------------
``ok`` must be readable without knowing which error key a tool happened to use.
Agents decide retry/abort on it, and a nested ``error`` object keeps the code
machine-readable while ``message`` stays human-readable.
"""
from __future__ import annotations

import functools
from typing import Any, Literal, get_args

from fastapi import HTTPException
from pydantic import BaseModel, Field

# The closed set of business error codes. Anything not in here is a bug: it
# means the boundary could not classify the failure and fell back to
# INTERNAL_ERROR, which the agent should treat as "do not retry blindly".
ErrorCode = Literal[
    "INVALID_ARGUMENT",       # caller supplied something the ledger rejects
    "NOT_FOUND",              # addressed record/category/tag does not exist
    "CONFLICT",               # would violate a uniqueness or hierarchy rule
    "CONFIRMATION_REQUIRED",  # destructive call missing confirm=true
    "PERMISSION_DENIED",      # token lacks the scope for this tool
    "NOT_CONFIGURED",         # feature exists but is not set up (e.g. WebDAV)
    "UPSTREAM_UNAVAILABLE",   # Wallos / network / remote backup store failed
    "INTERNAL_ERROR",         # unexpected; not safe to retry blindly
]

# Runtime view of the same list, so callers can validate a code without
# re-listing it (tests, docs generators, client stubs).
ERROR_CODES = get_args(ErrorCode)

# HTTP status -> business code. The HTTP layer is a transport detail; the agent
# should reason about the business meaning.
_STATUS_CODES: dict[int, ErrorCode] = {
    400: "INVALID_ARGUMENT",
    401: "PERMISSION_DENIED",
    403: "PERMISSION_DENIED",
    404: "NOT_FOUND",
    409: "CONFLICT",
    422: "INVALID_ARGUMENT",
    429: "CONFLICT",
    502: "UPSTREAM_UNAVAILABLE",
    503: "UPSTREAM_UNAVAILABLE",
    504: "UPSTREAM_UNAVAILABLE",
}


class ErrorBody(BaseModel):
    code: str = Field(description="Stable machine code from the closed error set.")
    message: str = Field(description="Human-readable explanation, safe to show the user.")
    field: str | None = Field(default=None, description="Argument name at fault, when known.")
    retryable: bool = Field(
        default=False,
        description="True only when an identical retry may succeed later.")
    details: dict[str, Any] | None = Field(
        default=None, description="Operation details, such as which batch items failed.")


class ToolResult(BaseModel):
    """The only shape a Finance MCP tool may return.

    Serialised with ``exclude_none`` so a success response carries no ``error``
    key at all. Clients commonly test ``"error" in body``; emitting
    ``"error": null`` on success makes every one of them read as a failure.
    """
    ok: bool
    data: dict | None = None
    error: ErrorBody | None = None

    def model_dump(self, **kwargs):
        """Drop null members.

        FastMCP serialises the validated result with a plain ``model_dump``, so
        a success response would otherwise carry ``"error": null`` and every
        client that tests ``"error" in body`` would read it as a failure.
        """
        kwargs.setdefault("exclude_none", True)
        return super().model_dump(**kwargs)


class ToolError(Exception):
    """A classified business failure raised inside a tool.

    Tools raise this instead of returning an ad-hoc dict so the boundary owns
    the envelope. ``field`` names the offending argument for form-level UIs.
    """
    def __init__(self, code: ErrorCode, message: str, *, field: str | None = None,
                 retryable: bool = False):
        super().__init__(message)
        self.code = code
        self.message = str(message)[:400]
        self.field = field
        self.retryable = retryable


def ok(data: dict | None = None) -> dict:
    """Success envelope. ``data`` is always an object so agents can address keys."""
    return {"ok": True, "data": data or {}}


def fail(code: ErrorCode, message: str, *, field: str | None = None,
         retryable: bool = False, details: dict[str, Any] | None = None) -> dict:
    """Failure envelope."""
    error = {"code": code, "message": str(message)[:400], "field": field,
             "retryable": retryable}
    if details is not None:
        error["details"] = details
    return {"ok": False, "error": error}


def http_error_code(status_code: int) -> ErrorCode:
    return _STATUS_CODES.get(status_code, "INTERNAL_ERROR")


def _classify(message: str) -> ErrorCode:
    """Best-effort classification for legacy error *strings*.

    Only used while older call sites still return ``{"error": "text"}``. New
    code should raise :class:`ToolError` with an explicit code. The heuristics
    are ordered from most to least specific because several messages contain
    more than one of these words.
    """
    text = message.lower()
    if "confirm=true is required" in text:
        return "CONFIRMATION_REQUIRED"
    if "not configured" in text or "webdav is not" in text:
        return "NOT_CONFIGURED"
    if "not found" in text or "does not exist" in text or "unknown" in text:
        return "NOT_FOUND"
    if ("already exists" in text or "duplicate" in text or "reserved" in text
            or "two levels" in text or "third level" in text
            or "has children" in text or "cannot be its own" in text
            or "built-in" in text or "in use" in text):
        return "CONFLICT"
    if ("must be" in text or "invalid" in text or "required" in text
            or "larger than the allowed size" in text or "unsupported" in text
            or "out of range" in text or "too long" in text):
        return "INVALID_ARGUMENT"
    return "INTERNAL_ERROR"


def _legacy_to_envelope(result: Any) -> dict:
    """Normalise whatever a tool body returned into the envelope.

    A tool may still return a bare payload; we wrap it so callers never have to
    distinguish "payload" from "envelope". A legacy ``{"error": ...}`` becomes a
    classified failure. Batch tools already return ``{"ok": ...}`` and are passed
    through after guaranteeing the nested ``error`` is an object.
    """
    if isinstance(result, ToolResult):
        return result.model_dump(exclude_none=False)
    if not isinstance(result, dict):
        return ok({"value": result})

    if "ok" in result:
        # Batch tools already carry an ok flag plus per-item detail. Nest that
        # detail under data / error so a batch call is indistinguishable in
        # shape from a single-record call.
        body = {k: v for k, v in result.items() if k not in ("ok", "error")}
        if result.get("ok") is True:
            return ok(body)
        message = result.get("error")
        if isinstance(message, dict):
            error = message
        else:
            code = _classify(str(message))
            error = {"code": code, "message": str(message)[:400], "field": None,
                     "retryable": code == "UPSTREAM_UNAVAILABLE"}
        if body:
            error = {**error, "details": body}
        return {"ok": False, "error": error}

    if "error" in result and result["error"]:
        message = result["error"]
        if isinstance(message, dict):
            return {"ok": False, "error": message}
        code = _classify(str(message))
        payload = {k: v for k, v in result.items() if k != "error"}
        body = {"code": code, "message": str(message)[:400],
                "field": None, "retryable": code == "UPSTREAM_UNAVAILABLE"}
        if payload:
            body["details"] = payload
        return {"ok": False, "error": body}

    return ok(result)


def contract(fn):
    """Wrap a tool so it always returns the envelope and never raises.

    Exceptions must not escape: FastMCP would turn them into a transport-level
    error whose text (``RuntimeException``) carries no business meaning. Catching
    here keeps the failure inside the contract the agent already understands.
    """
    @functools.wraps(fn)
    def wrapper(*args, **kwargs):
        try:
            result = fn(*args, **kwargs)
        except ToolError as exc:
            return fail(exc.code, exc.message, field=exc.field, retryable=exc.retryable)
        except HTTPException as exc:
            detail = exc.detail
            return fail(http_error_code(exc.status_code), str(detail if detail is not None else exc))
        except Exception as exc:  # noqa: BLE001 - boundary must not leak
            return fail("INTERNAL_ERROR", f"{type(exc).__name__}: {exc}"[:400])
        return _legacy_to_envelope(result)
    return wrapper
