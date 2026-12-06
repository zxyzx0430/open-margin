"""Durable operation records for reversible MCP imports and restores.

AC-20261206-13 will undo an operation by reading these rows. Only counts,
record identifiers and non-financial metadata are stored here; merchant names,
amounts, notes and raw file contents never enter this table.
"""
from __future__ import annotations

import json
import sqlite3
import uuid


def schema(db: sqlite3.Connection) -> None:
    db.execute("""CREATE TABLE IF NOT EXISTS import_operations(
      operation_id TEXT PRIMARY KEY,
      kind TEXT NOT NULL,
      created_at_ms INTEGER NOT NULL,
      source_name TEXT NOT NULL DEFAULT '',
      total_rows INTEGER NOT NULL DEFAULT 0,
      written_rows INTEGER NOT NULL DEFAULT 0,
      duplicate_rows INTEGER NOT NULL DEFAULT 0,
      error_rows INTEGER NOT NULL DEFAULT 0,
      details_json TEXT NOT NULL DEFAULT '{}')""")
    db.execute("""CREATE TABLE IF NOT EXISTS import_operation_records(
      operation_id TEXT NOT NULL,
      record_kind TEXT NOT NULL,
      record_id INTEGER NOT NULL,
      PRIMARY KEY(operation_id, record_kind, record_id))""")
    db.execute("""CREATE INDEX IF NOT EXISTS import_operations_created
      ON import_operations(created_at_ms)""")


def new_operation_id(prefix: str = "op") -> str:
    return f"{prefix}_{uuid.uuid4().hex}"


def create(db: sqlite3.Connection, *, operation_id: str, kind: str, created_at_ms: int,
           source_name: str = "", total_rows: int = 0, written_rows: int = 0,
           duplicate_rows: int = 0, error_rows: int = 0,
           details: dict | None = None) -> None:
    db.execute("""INSERT INTO import_operations
        (operation_id,kind,created_at_ms,source_name,total_rows,written_rows,
         duplicate_rows,error_rows,details_json)
        VALUES(?,?,?,?,?,?,?,?,?)""",
        (operation_id, kind, created_at_ms, source_name[:200], total_rows,
         written_rows, duplicate_rows, error_rows,
         json.dumps(details or {}, ensure_ascii=False, separators=(",", ":"))))


def link(db: sqlite3.Connection, operation_id: str, record_kind: str,
         record_ids: list[int]) -> None:
    if not record_ids:
        return
    db.executemany("""INSERT OR IGNORE INTO import_operation_records
        (operation_id,record_kind,record_id) VALUES(?,?,?)""",
        [(operation_id, record_kind, int(record_id)) for record_id in record_ids])


def get(db: sqlite3.Connection, operation_id: str) -> dict | None:
    row = db.execute("SELECT * FROM import_operations WHERE operation_id=?",
                     (operation_id,)).fetchone()
    if row is None:
        return None
    result = dict(row)
    result["details"] = json.loads(result.pop("details_json") or "{}")
    result["records"] = [
        dict(item) for item in db.execute("""SELECT record_kind,record_id
            FROM import_operation_records WHERE operation_id=?
            ORDER BY record_kind,record_id""", (operation_id,))
    ]
    return result
