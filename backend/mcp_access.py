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
TOOL_SCOPES = {
    **{name: "finance:read" for name in READ_TOOLS},
    **{name: "finance:write" for name in WRITE_TOOLS},
}


def granted_scopes(scope: str) -> frozenset[str]:
    """Expand the scope string carried for one MCP request."""
    if scope == "admin":
        return frozenset({"finance:read", "finance:write"})
    return frozenset(part for part in (scope or "").split() if part)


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
