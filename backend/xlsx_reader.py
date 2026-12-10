"""Minimal dependency-free XLSX reader for the import preview/execute path.

The backend deliberately does not depend on openpyxl. This reader supports the
subset produced by spreadsheet exports: the first worksheet, shared strings,
inline strings and cached formula values. It mirrors the Android
``billimport/XlsxReader.kt`` limits so both surfaces accept the same files.

Security limits are part of the contract: zip entries are bounded, traversal
names are rejected, and the XML parser never fetches external resources.
"""
from __future__ import annotations

import io
import zipfile
import xml.etree.ElementTree as ET

MAX_ENTRY_BYTES = 32 * 1024 * 1024
MAX_TOTAL_BYTES = 64 * 1024 * 1024
MAX_ROWS = 10_000
MAX_COLUMNS = 16_384  # Excel's XFD limit


class XlsxError(ValueError):
    """The file is not a readable XLSX workbook for this importer."""


def read_rows(data: bytes, max_rows: int = MAX_ROWS) -> list[list[str]]:
    """Return the first worksheet as a list of rows. Missing cells are ""."""
    sheet, shared_xml = _read_workbook_parts(data)
    shared = _parse_shared_strings(shared_xml) if shared_xml is not None else []
    if sheet is None:
        raise XlsxError("XLSX workbook has no worksheet")
    return _parse_sheet(sheet, shared, max_rows)


def _read_workbook_parts(data: bytes) -> tuple[bytes | None, bytes | None]:
    sheet = shared = None
    sheet_rank = None
    has_files = False
    total = 0
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            for info in archive.infolist():
                name = info.filename
                if info.is_dir():
                    continue
                has_files = True
                if name.startswith("/") or ".." in name.replace("\\", "/").split("/"):
                    raise XlsxError("XLSX archive contains an unsafe path")
                if info.file_size > MAX_ENTRY_BYTES:
                    raise XlsxError(f"XLSX entry is too large: {name}")
                with archive.open(info) as handle:
                    payload = handle.read(MAX_ENTRY_BYTES + 1)
                if len(payload) > MAX_ENTRY_BYTES:
                    raise XlsxError(f"XLSX entry is too large: {name}")
                total += len(payload)
                if total > MAX_TOTAL_BYTES:
                    raise XlsxError("XLSX archive expands beyond the allowed size")
                # Keep checking each entry, but only retain bytes used by import.
                if name == "xl/sharedStrings.xml":
                    shared = payload
                elif name.startswith("xl/worksheets/") and name.endswith(".xml"):
                    rank = (not name.endswith("/sheet1.xml"), name)
                    if sheet_rank is None or rank <= sheet_rank:
                        sheet, sheet_rank = payload, rank
    except zipfile.BadZipFile as exc:
        raise XlsxError("XLSX file is not a valid zip archive") from exc
    except (RuntimeError, NotImplementedError) as exc:
        raise XlsxError("XLSX archive uses an unsupported compression or encryption") from exc
    if not has_files:
        raise XlsxError("XLSX file is empty or not a valid zip archive")
    return sheet, shared


def _parse_shared_strings(data: bytes) -> list[str]:
    root = _parse_xml(data)
    values: list[str] = []
    for node in root.iter():
        if _local(node.tag) != "si":
            continue
        values.append("".join(child.text or "" for child in node.iter()
                              if _local(child.tag) == "t"))
    return values


def _parse_sheet(data: bytes, shared: list[str], max_rows: int) -> list[list[str]]:
    root = _parse_xml(data)
    rows: list[list[str]] = []
    for node in root.iter():
        if _local(node.tag) != "row":
            continue
        if len(rows) >= max_rows:
            break
        excel_row = _int_or_none(node.get("r"))
        if excel_row is not None:
            while len(rows) < excel_row - 1 and len(rows) < max_rows:
                rows.append([])
            if len(rows) >= max_rows:
                break
        values: list[str] = []
        sequential = 0
        for cell in node:
            if _local(cell.tag) != "c":
                continue
            ref = cell.get("r") or ""
            if len(ref) > 16:
                raise XlsxError(
                    f"XLSX cell reference is outside the supported range: {ref[:32]}")
            column = _column_index(ref) if ref else sequential
            if column >= MAX_COLUMNS:
                raise XlsxError(
                    f"XLSX cell reference is outside the supported range: {ref}")
            sequential = column + 1
            value = _cell_value(cell, shared)
            if len(values) <= column:
                values.extend([""] * (column + 1 - len(values)))
            values[column] = value
        rows.append(values)
    return rows


def _cell_value(cell: ET.Element, shared: list[str]) -> str:
    kind = cell.get("t") or ""
    if kind == "inlineStr":
        return "".join(child.text or "" for child in cell.iter()
                       if _local(child.tag) == "t")
    value = _first_text(cell, "v")
    if kind == "s":
        index = _int_or_none(value)
        return shared[index] if index is not None and 0 <= index < len(shared) else ""
    if kind == "b":
        return "TRUE" if value == "1" else "FALSE"
    if kind == "e":
        return ""
    return value


def _first_text(element: ET.Element, tag: str) -> str:
    for child in element.iter():
        if _local(child.tag) == tag:
            return child.text or ""
    return ""


def _column_index(ref: str) -> int:
    value = 0
    saw_letter = False
    for char in ref:
        if char.isalpha():
            saw_letter = True
            value = value * 26 + (ord(char.upper()) - ord("A") + 1)
        elif saw_letter:
            break
    return max(0, value - 1)


def _int_or_none(value: str | None) -> int | None:
    try:
        return int(value) if value is not None and value.strip() else None
    except ValueError:
        return None


def _local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def _parse_xml(data: bytes) -> ET.Element:
    # ElementTree does not resolve external entities, but internal entity
    # expansion is still a memory bomb. XLSX parts never need a DTD, so reject
    # one outright in addition to the entry-size and expansion limits.
    lowered = data.lower()
    if b"<!doctype" in lowered or b"<!entity" in lowered:
        raise XlsxError("XLSX XML must not contain a DTD")
    try:
        return ET.fromstring(data)
    except ET.ParseError as exc:
        raise XlsxError("XLSX contains malformed XML") from exc
