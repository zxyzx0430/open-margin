"""MCP call audit trail: operational metadata only.

One row per HTTP ``tools/call``: when, which tool, which scope, success or
failure, duration and an opaque token identifier (a SHA-256 prefix; the token
itself is never stored). Request and response bodies and all financial values
are deliberately absent from both the table and this module.

Audit writes are best-effort: the caller swallows and logs failures so an
audit problem can never fail the tool call.
"""
from __future__ import annotations

import sqlite3
import time


def schema(db: sqlite3.Connection) -> None:
    db.execute("""CREATE TABLE IF NOT EXISTS mcp_audit (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        at_ms INTEGER NOT NULL,
        tool TEXT NOT NULL,
        scope TEXT NOT NULL,
        success INTEGER NOT NULL,
        duration_ms INTEGER NOT NULL,
        token_id TEXT NOT NULL)""")
    db.execute("CREATE INDEX IF NOT EXISTS mcp_audit_at_ms ON mcp_audit(at_ms)")


def record(db: sqlite3.Connection, *, tool: str, scope: str, success: bool,
           duration_ms: int, token_id: str) -> None:
    db.execute("""INSERT INTO mcp_audit
        (at_ms,tool,scope,success,duration_ms,token_id) VALUES(?,?,?,?,?,?)""",
        (int(time.time() * 1000), str(tool)[:200], str(scope)[:200],
         1 if success else 0, max(0, int(duration_ms)), str(token_id)[:80]))
