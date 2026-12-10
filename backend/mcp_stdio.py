"""Local, read-only MCP stdio process for an explicitly configured AI client."""
from __future__ import annotations

import asyncio

from mcp_access import READ_TOOLS, STDIO_ACCESS, WRITE_TOOLS, current_access
from mcp_service import mcp


def prepare_read_only() -> None:
    names = {tool.name for tool in asyncio.run(mcp.list_tools())}
    expected = READ_TOOLS | WRITE_TOOLS
    if names != expected:
        raise RuntimeError("MCP policy mismatch: refusing unknown tool definitions")
    for name in WRITE_TOOLS:
        mcp.remove_tool(name)


def main() -> None:
    prepare_read_only()
    context = current_access.set(STDIO_ACCESS)
    try:
        mcp.run(transport="stdio")
    finally:
        current_access.reset(context)


if __name__ == "__main__":
    main()
