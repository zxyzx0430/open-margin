"""Stable MCP tool scope policy.

Changing or adding an MCP tool requires an explicit scope decision here.
Unregistered tools and malformed tool calls fail closed instead of obtaining
implicit read privileges. A write grant is not automatically a read grant.
"""
from __future__ import annotations
from contextvars import ContextVar

include_read_details = ContextVar("mcp_include_read_details", default=True)
# Set by the HTTP MCP middleware for the duration of one request. Local stdio
# has no OAuth token, so it keeps the read-only defaults.
current_scope = ContextVar("mcp_current_scope", default="finance:read")
token_identity = ContextVar("mcp_token_identity", default="local-stdio")

READ_TOOLS = frozenset({
    "get_bookkeeping_context",
    "list_transactions",
    "list_recent_transactions",
    "spending_summary",
    "tag_summary",
    "get_subscription_list",
    "get_recurring_expense_candidates",
    "personal_finance_long_term_trends",
    "finance_reconciliation_queue",
    "finance_duplicate_review",
    "get_monthly_budget",
    "list_merchant_rules",
    "list_tags",
    "preview_import",
    "export_transactions_csv",
    "export_backup",
    "webdav_list_backups",
    "webdav_download_backup",
})
WRITE_TOOLS = frozenset({
    "create_transactions",
    "update_transactions",
    "add_subscription",
    "edit_subscription",
    "edit_record",
    "register_merchant_rule",
    "update_merchant_rule",
    "delete_merchant_rule",
    "link_refund",
    "delete_subscription",
    "add_record",
    "exclude_record",
    "delete_record",
    "set_monthly_budget",
    "create_category",
    "rename_category",
    "delete_category",
    "hide_category",
    "restore_category",
    "set_category_parent",
    "create_tag",
    "rename_tag",
    "delete_tag",
    "tag_record",
    "tag_transactions",
    "execute_import",
    "undo_operation",
    "restore_backup",
    "webdav_upload_backup",
})
# Destructive tools get their own grant so an agent that may add and correct
# records cannot also erase them. Kept out of WRITE_TOOLS on purpose: a write
# grant must not silently imply deletion.
DELETE_TOOLS = frozenset({
    "delete_record",
    "delete_category",
    "delete_tag",
    "delete_merchant_rule",
    "delete_subscription",
})

# A full backup is the whole database in one file — every table, every history
# row — so it sits above plain reading. The CSV export is deliberately NOT here:
# it only re-serves rows the token can already page through with
# list_transactions, so gating it would add friction without adding safety.
EXPORT_TOOLS = frozenset({
    "export_backup",
    "webdav_download_backup",
})

# Restore and import overwrite or bulk-load existing data; a wrong call is not
# recoverable by editing one row, so they sit above ordinary writes.
ADMIN_TOOLS = frozenset({
    "restore_backup",       # replaces every table from a file
    "webdav_upload_backup", # ships the whole database off-box
})

TOOL_SCOPES = {
    **{name: "finance:read" for name in READ_TOOLS - EXPORT_TOOLS},
    **{name: "finance:write" for name in WRITE_TOOLS - DELETE_TOOLS - ADMIN_TOOLS},
    **{name: "finance:delete" for name in DELETE_TOOLS},
    **{name: "finance:export" for name in EXPORT_TOOLS},
    **{name: "finance:admin" for name in ADMIN_TOOLS},
}

# A grant implies the narrower ones it cannot be useful without: deleting needs
# to read the row first, and an export grant is only meaningful with read.
_IMPLIED = {
    "finance:admin": {"finance:read", "finance:write", "finance:delete",
                      "finance:export", "finance:admin"},
    "finance:delete": {"finance:read", "finance:write", "finance:delete"},
    "finance:export": {"finance:read", "finance:export"},
    "finance:write": {"finance:read", "finance:write"},
    "finance:read": {"finance:read"},
}


def granted_scopes(scope: str) -> frozenset[str]:
    """Expand the scope string carried for one MCP request.

    Each token may grant several scopes; the union of what each one implies is
    what the request can do.
    """
    if scope == "admin":  # legacy single-word grant, still honoured
        return frozenset(_IMPLIED["finance:admin"])
    granted: set[str] = set()
    for part in (scope or "").split():
        granted |= _IMPLIED.get(part, {part})
    return frozenset(granted)


def available_tool_names(scope: str) -> list[str]:
    """Tools the caller's scope may invoke, sorted for a stable response."""
    granted = granted_scopes(scope)
    return sorted(name for name, required in TOOL_SCOPES.items() if required in granted)


class InvalidMCPCall(ValueError):
    """Malformed or unsupported MCP request."""


def required_scope(payload: object) -> str | None:
    """Return scope needed for this JSON-RPC payload.

    Non-tool-call MCP protocol messages require a valid OAuth token, but no
    data scope. A tool call requires its explicit scope. Array/batched
    JSON-RPC is disallowed to prevent smuggling writes past the auth gate.
    """
    if not isinstance(payload, dict):
        raise InvalidMCPCall("MCP expects one JSON-RPC object per request")
    method = payload.get("method")
    if not isinstance(method, str):
        raise InvalidMCPCall("MCP method is required")
    if method != "tools/call":
        return None
    params = payload.get("params")
    if not isinstance(params, dict):
        raise InvalidMCPCall("tools/call requires object params")
    name = params.get("name")
    if not isinstance(name, str) or name not in TOOL_SCOPES:
        raise InvalidMCPCall("MCP tool is not registered in access policy")
    return TOOL_SCOPES[name]
