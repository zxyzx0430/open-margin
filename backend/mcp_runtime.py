"""Finance MCP transport, registration and tool annotations."""
import json
from inspect import getdoc

from mcp.server.fastmcp import FastMCP
from mcp.server.fastmcp.exceptions import ToolError as MCPToolError
from mcp.server.transport_security import TransportSecuritySettings
from mcp.types import TextContent, Tool, ToolAnnotations
from pydantic import ValidationError

from config import PUBLIC_HOST, PUBLIC_ORIGIN
from mcp_access import current_access
from mcp_contract import ToolResult, contract

# Shared by the FastMCP transport and the /mcp/ authentication middleware so
# restoration payloads are not rejected by a smaller inner limit.
MAX_MCP_REQUEST_BYTES = 96 * 1024 * 1024

class FinanceMCP(FastMCP):
    async def list_tools(self) -> list[Tool]:
        tools = await super().list_tools()
        access = current_access.get()
        if access is None:
            return tools
        allowed = access.tool_names()
        return [tool for tool in tools if tool.name in allowed]

    async def call_tool(self, name: str, arguments: dict):
        try:
            return await super().call_tool(name, arguments)
        except MCPToolError as exc:
            error = exc.__cause__
            # FastMCP 1.30 wraps input validation before invoking the tool.
            # Its generated argument model has a different title from ToolResult.
            if (name not in {"create_transactions", "update_transactions", "tag_transactions"}
                    or not isinstance(error, ValidationError)
                    or error.title != f"{name}Arguments"):
                raise
            from mcp_batch import batch_argument_failure
            body = ToolResult.model_validate(batch_argument_failure(name, arguments, error)).model_dump()
            return [TextContent(type="text", text=json.dumps(body, ensure_ascii=False))], body


mcp = FinanceMCP("Personal Finance", stateless_http=True, json_response=True, streamable_http_path="/",
    # mcp 1.30 caps HTTP request bodies at 4 MiB on the transport itself. A
    # 64 MiB backup archive is about 85 MiB as base64 inside a tools/call
    # request, so raise the transport limit together with the API middleware.
    max_request_body_size=MAX_MCP_REQUEST_BYTES,
    transport_security=TransportSecuritySettings(
        allowed_hosts=[PUBLIC_HOST, f"{PUBLIC_HOST}:*", "127.0.0.1:*", "localhost:*", "finance-api:*"],
        allowed_origins=[PUBLIC_ORIGIN, "http://127.0.0.1:*", "http://localhost:*"]))

# These annotations describe observable behavior to ChatGPT. Authentication
# and authorization are enforced separately by the API middleware.
# All tools operate on this owner's bounded, private Finance / Wallos data.
READ_ONLY = ToolAnnotations(
    readOnlyHint=True,
    destructiveHint=False,
    idempotentHint=True,
    openWorldHint=False,
)
MUTATES_LEDGER = ToolAnnotations(
    readOnlyHint=False,
    destructiveHint=True,  # conservative: durable user financial changes
    idempotentHint=False,
    openWorldHint=False,
)
MUTATES_IDEMPOTENT = ToolAnnotations(
    readOnlyHint=False,
    destructiveHint=True,
    idempotentHint=True,  # safe to retry with the same request ID / same value
    openWorldHint=False,
)

_BATCH_RETRY = (
    "Repeat with the same request_id and identical items to recover the saved result. "
    "A different payload cannot reuse that key."
)


def _tool(annotations: ToolAnnotations, *, retry: str = ""):
    """Register a tool behind the response contract.

    Every tool goes through this helper instead of ``@mcp.tool`` directly so the
    envelope cannot be skipped by accident: a new tool that returns a bare dict
    still reaches the client as ``{"ok": true, "data": ...}``.
    """
    if not retry:
        if not annotations.readOnlyHint:
            raise ValueError("MCP write tools require explicit retry guidance")
        retry = "Repeat the same query after a transient failure. Results reflect current data."

    def decorate(fn):
        description = f"{getdoc(fn)}\n\nRetry guidance: {retry}"
        return mcp.tool(annotations=annotations, description=description)(contract(fn))
    return decorate


def _error_detail(exc) -> str:
    detail=getattr(exc,"detail",None)
    return str(detail if detail is not None else exc)[:200]
