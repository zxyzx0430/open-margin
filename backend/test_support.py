"""Shared helper for tests written against the pre-envelope tool shape.

The tools now return ``{"ok": ..., "data": ...}`` / ``{"ok": ..., "error": {...}}``.
Behavioural tests care about the payload, not the transport, so they unwrap here
instead of repeating the same three lines in every assertion.

The envelope itself is asserted separately in ``test_mcp_contract.py``; this
helper deliberately does not hide a malformed envelope, it only exposes the
business payload for the older assertions.
"""


def unwrap(body):
    """Flatten one tool response for behaviour assertions.

    Success -> the ``data`` object plus ``ok: True``.
    Failure -> ``ok: False`` with ``error`` as the message string (the shape
    older tests compare against) and ``error_code`` for callers that want the
    machine code. Any extra batch detail is merged back in.
    """
    if not isinstance(body, dict):
        return body

    if body.get("ok") is True and isinstance(body.get("data"), dict):
        out = dict(body["data"])
        out["ok"] = True
        return out

    if body.get("ok") is False:
        error = body.get("error")
        if isinstance(error, dict):
            out = {"ok": False, "error": error.get("message", ""),
                   "error_code": error.get("code"), "retryable": error.get("retryable")}
            for key, value in (error.get("details") or {}).items():
                out.setdefault(key, value)
            return out

    return body
