"""Stable MCP tool scope policy.

Changing or adding an MCP tool requires an explicit scope decision here.
Unregistered tools and malformed tool calls fail closed instead of obtaining
implicit read privileges. A write grant is not automatically a read grant.
"""
from __future__ import annotations
from contextvars import ContextVar
from dataclasses import dataclass

include_read_details = ContextVar("mcp_include_read_details", default=True)
token_identity = ContextVar("mcp_token_identity", default="local-stdio")

_READ_SCOPE_TOOLS = frozenset({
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
    "webdav_list_backups",
})
_WRITE_SCOPE_TOOLS = frozenset({
    "create_transactions",
    "update_transactions",
    "add_subscription",
    "edit_subscription",
    "edit_record",
    "register_merchant_rule",
    "update_merchant_rule",
    "link_refund",
    "add_record",
    "exclude_record",
    "set_monthly_budget",
    "create_category",
    "rename_category",
    "hide_category",
    "restore_category",
    "set_category_parent",
    "create_tag",
    "rename_tag",
    "tag_record",
    "tag_transactions",
    "execute_import",
    "undo_operation",
})
# Deleting records requires a separate grant from adding or correcting them.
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

# Whole-database restore and remote upload require the admin scope.
ADMIN_TOOLS = frozenset({
    "restore_backup",       # replaces every table from a file
    "webdav_upload_backup", # ships the whole database off-box
})

TOOL_SCOPES = {
    **dict.fromkeys(_READ_SCOPE_TOOLS, "finance:read"),
    **dict.fromkeys(_WRITE_SCOPE_TOOLS, "finance:write"),
    **dict.fromkeys(DELETE_TOOLS, "finance:delete"),
    **dict.fromkeys(EXPORT_TOOLS, "finance:export"),
    **dict.fromkeys(ADMIN_TOOLS, "finance:admin"),
}

# The local stdio catalog uses the legacy read-only / mutation grouping.
READ_TOOLS = _READ_SCOPE_TOOLS | EXPORT_TOOLS
WRITE_TOOLS = _WRITE_SCOPE_TOOLS | DELETE_TOOLS | ADMIN_TOOLS


@dataclass(frozen=True)
class MCPAccess:
    """The grants already authorized for the current transport."""

    scope: str
    grants: frozenset[str]

    def tool_names(self) -> set[str]:
        return {name for name, required in TOOL_SCOPES.items() if required in self.grants}


LOCAL_ADMIN_ACCESS = MCPAccess("admin", frozenset(TOOL_SCOPES.values()))
_STDIO_GRANTS = frozenset(TOOL_SCOPES[name] for name in READ_TOOLS)
STDIO_ACCESS = MCPAccess(" ".join(sorted(_STDIO_GRANTS)), _STDIO_GRANTS)
current_access: ContextVar[MCPAccess | None] = ContextVar("mcp_current_access", default=None)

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
