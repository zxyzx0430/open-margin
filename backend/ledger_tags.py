"""Tag identity, catalog mutations and transaction links."""
from __future__ import annotations

import logging
import sqlite3
from typing import Iterable

from catalog_common import CatalogConflict, CatalogError, CatalogNotFound, _now_ms, catalog_name_fold


# Keep the catalog log channel used by existing sync diagnostics.
_log = logging.getLogger("ledger_catalog")

MAX_TAG_NAME_LENGTH = 24
MAX_TAG_ICON_LENGTH = 64
MAX_TAGS_PER_TRANSACTION = 20

class DeletedTagError(CatalogConflict):
    """An implicit tag write named a tombstoned tag.

    Deletion is terminal for implicit writes: only an explicit create_tag may
    revive the row, because the user must see that another device deleted it.
    """


def normalize_tag_name(raw: str) -> str:
    if not isinstance(raw, str):
        raise CatalogError("tag name must be text")
    name = " ".join(raw.strip().split())
    if not name:
        raise CatalogError("tag name cannot be empty")
    if len(name) > MAX_TAG_NAME_LENGTH:
        raise CatalogError(f"tag name is limited to {MAX_TAG_NAME_LENGTH} characters")
    if any(ord(ch) < 32 for ch in name):
        raise CatalogError("tag name contains control characters")
    return name


def normalize_tag_icon(raw: str | None) -> str:
    """Trim an optional icon key; empty means "use the default tag icon".

    The server does not own the client icon catalog, so the only checks are
    shape-level: bounded length and no control characters.
    """
    if raw is None:
        return ""
    if not isinstance(raw, str):
        raise CatalogError("tag icon must be text")
    icon = raw.strip()
    if len(icon) > MAX_TAG_ICON_LENGTH:
        raise CatalogError(f"tag icon is limited to {MAX_TAG_ICON_LENGTH} characters")
    if any(ord(ch) < 32 for ch in icon):
        raise CatalogError("tag icon contains control characters")
    return icon


def tag_identity(name: str) -> str:
    """Fold a tag name exactly like SQLite's NOCASE collation.

    NOCASE lowercases ASCII A-Z only, so ``Straße`` and ``STRASSE`` are two
    distinct tags in the tags table. Python's ``str.casefold()`` merges them;
    using it for dedupe or overlap checks would silently drop a requested tag,
    so every identity comparison uses this ASCII-only fold instead.
    """
    return "".join(
        chr(ord(ch) + 32) if "A" <= ch <= "Z" else ch for ch in name
    )


def ensure_tag(
    db: sqlite3.Connection,
    raw_name: str,
    *,
    color_argb: int | None = None,
    icon: str | None = None,
    update_existing_icon: bool = True,
    now_ms: int | None = None,
) -> int:
    """Resolve an implicit tag write by name, never reviving a tombstone.

    Old clients tag by name. The lookup follows a rename through tag_aliases so
    ``旅行`` still reaches a tag now displayed as ``出差``. If every candidate is
    tombstoned the caller must drop the tag and warn; only an explicit
    ``create_tag`` may revive it.

    ``icon`` is optional metadata from a newer client. None means "this peer
    has no icon to contribute" and leaves an existing row untouched; an empty
    string is the same because "no icon" is the column default.
    """
    name = normalize_tag_name(raw_name)
    icon_value = normalize_tag_icon(icon)
    fold = catalog_name_fold(name)
    row = db.execute(
        """SELECT * FROM tags
           WHERE name=? COLLATE NOCASE AND deleted_at_ms IS NULL LIMIT 1""",
        (name,),
    ).fetchone()
    if row is None:
        row = db.execute(
            """SELECT t.* FROM tag_aliases a JOIN tags t ON t.id=a.tag_id
               WHERE a.name_fold=? LIMIT 1""",
            (fold,),
        ).fetchone()
    if row is None:
        row = db.execute("SELECT * FROM tags WHERE key=?", (name,)).fetchone()
    if row is not None:
        if row["deleted_at_ms"] is not None:
            raise DeletedTagError("tag was deleted; create it explicitly")
        if update_existing_icon and icon_value and icon_value != row["icon"]:
            # The catalog revision trigger watches `icon`, so this row is
            # republished to other devices without touching any transaction.
            db.execute(
                "UPDATE tags SET icon=?,updated_at_ms=? WHERE id=?",
                (icon_value, _now_ms(now_ms), row["id"]),
            )
        return int(row["id"])
    stamp = _now_ms(now_ms)
    cursor = db.execute(
        """INSERT INTO tags(name,key,name_fold,color_argb,created_at_ms,
             updated_at_ms,created_by,icon)
           VALUES(?,?,?,?,?,?,'transaction',?)""",
        (name, name, fold, color_argb, stamp, stamp, icon_value),
    )
    return int(cursor.lastrowid)


def tag_names(db: sqlite3.Connection, tx_id: int) -> list[str]:
    return [
        row["name"]
        for row in db.execute(
            """SELECT t.name FROM transaction_tags tt
               JOIN tags t ON t.id=tt.tag_id
               WHERE tt.tx_id=? AND t.deleted_at_ms IS NULL
               ORDER BY t.name""",
            (tx_id,),
        )
    ]


def find_tag(db: sqlite3.Connection, raw_identifier: str):
    """Resolve one active tag by its display name (case-insensitive)."""
    name = normalize_tag_name(raw_identifier)
    return db.execute(
        "SELECT * FROM tags WHERE name=? COLLATE NOCASE AND deleted_at_ms IS NULL",
        (name,),
    ).fetchone()


def _tag_payload(row) -> dict:
    return {
        "id": int(row["id"]),
        "name": row["name"],
        "color_argb": row["color_argb"],
        "icon": row["icon"],
        "created_at_ms": int(row["created_at_ms"]),
        "updated_at_ms": int(row["updated_at_ms"]),
    }


def tag_transaction_count(db: sqlite3.Connection, tag_id: int) -> int:
    """Number of distinct ledger rows linked to one tag."""
    return int(db.execute(
        "SELECT COUNT(DISTINCT tx_id) FROM transaction_tags WHERE tag_id=?",
        (int(tag_id),),
    ).fetchone()[0])


def _bump_tag_revision(db: sqlite3.Connection, tag_id: int) -> int:
    """Make a tag-only change visible to already-synced devices.

    Tag names are joined into the journal at read time, so a rename changes no
    transaction column and the ordinary journal trigger would stay silent.
    Bumping tag_revision emits one upsert per linked row and the next pull
    carries the new name, exactly like a link change already does.
    """
    return db.execute(
        """UPDATE transactions SET tag_revision=tag_revision+1
           WHERE id IN (SELECT tx_id FROM transaction_tags WHERE tag_id=?)""",
        (int(tag_id),),
    ).rowcount


def _validate_tag_color(color_argb) -> int | None:
    if color_argb is None:
        return None
    if isinstance(color_argb, bool) or not isinstance(color_argb, int):
        raise CatalogError("color_argb must be a 32-bit ARGB integer")
    if not -(2**31) <= color_argb <= 2**32 - 1:
        raise CatalogError("color_argb must be a 32-bit ARGB integer")
    return color_argb


def create_tag(
    db: sqlite3.Connection,
    raw_name: str,
    *,
    color_argb: int | None = None,
    icon: str | None = None,
    now_ms: int | None = None,
) -> dict:
    """Create a tag, or explicitly revive the tombstone of the same key.

    The key is the sync identity, matching the Android catalog; the display
    name may change later through ``rename_tag``. A live duplicate is rejected.
    A tombstoned key is reused on an explicit create because deletion is
    terminal only for implicit tagging and old clients. ``icon`` is optional
    and, when empty, keeps whatever the revived row already had.
    """
    name = normalize_tag_name(raw_name)
    icon_value = normalize_tag_icon(icon)
    fold = catalog_name_fold(name)
    color = _validate_tag_color(color_argb)
    alias = db.execute(
        """SELECT tag_id FROM tag_aliases
           WHERE name_fold=? AND tag_id<>COALESCE(
             (SELECT id FROM tags WHERE key=?),-1) LIMIT 1""",
        (fold, name),
    ).fetchone()
    if alias is not None:
        raise CatalogConflict("this name is an alias of another tag")
    duplicate = db.execute(
        """SELECT id FROM tags
           WHERE deleted_at_ms IS NULL
             AND (key=? OR name=? COLLATE NOCASE OR name_fold=?) LIMIT 1""",
        (name, name, fold),
    ).fetchone()
    if duplicate is not None:
        raise CatalogConflict("a tag with this name already exists")
    row = db.execute("SELECT * FROM tags WHERE key=?", (name,)).fetchone()
    if row is None:
        row = db.execute(
            """SELECT * FROM tags WHERE name=? COLLATE NOCASE AND key<>?""",
            (name, name),
        ).fetchone()
    stamp = _now_ms(now_ms)
    if row is not None:
        db.execute(
            """UPDATE tags SET name=?,name_fold=?,color_argb=?,deleted_at_ms=NULL,
               created_by='catalog',updated_at_ms=?,
               icon=CASE WHEN ?='' THEN icon ELSE ? END,
               key=CASE WHEN key='' THEN ? ELSE key END
               WHERE id=?""",
            (name, fold, color if color is not None else row["color_argb"],
             stamp, icon_value, icon_value, name, row["id"]),
        )
        return {"created": True, "revived": True,
                "tag": _tag_payload(db.execute(
                    "SELECT * FROM tags WHERE id=?", (row["id"],)).fetchone())}
    cursor = db.execute(
        """INSERT INTO tags(name,key,name_fold,color_argb,created_at_ms,
             updated_at_ms,created_by,icon)
           VALUES(?,?,?,?,?,?,'catalog',?)""",
        (name, name, fold, color, stamp, stamp, icon_value),
    )
    return {"created": True, "revived": False,
            "tag": _tag_payload(db.execute(
                "SELECT * FROM tags WHERE id=?", (cursor.lastrowid,)).fetchone())}


def rename_tag(
    db: sqlite3.Connection,
    raw_identifier: str,
    raw_new_name: str,
    *,
    now_ms: int | None = None,
) -> dict:
    """Rename a tag's display name, keeping every existing link.

    Tag identity is the case-insensitive name; links use the numeric id, so a
    rename never re-tags a transaction. Linked rows get a tag_revision bump so
    a device that already synced pulls the new name from the journal.
    """
    row = find_tag(db, raw_identifier)
    if row is None:
        raise CatalogNotFound("tag not found")
    new_name = normalize_tag_name(raw_new_name)
    new_fold = catalog_name_fold(new_name)
    if new_name == row["name"]:
        return {"renamed": False, "unchanged": True,
                "tag": _tag_payload(row), "transactions_updated": 0}
    duplicate = db.execute(
        """SELECT id FROM tags
           WHERE deleted_at_ms IS NULL AND id<>?
             AND (key=? OR name=? COLLATE NOCASE OR name_fold=?)
           LIMIT 1""",
        (row["id"], new_name, new_name, new_fold),
    ).fetchone()
    if duplicate is not None:
        raise CatalogConflict("a tag with this name already exists")
    alias = db.execute(
        "SELECT tag_id FROM tag_aliases WHERE name_fold=? AND tag_id<>? LIMIT 1",
        (new_fold, row["id"]),
    ).fetchone()
    if alias is not None:
        raise CatalogConflict("this name is an alias of another tag")
    stamp = _now_ms(now_ms)
    db.execute(
        "UPDATE tags SET name=?,name_fold=?,updated_at_ms=? WHERE id=?",
        (new_name, new_fold, stamp, row["id"]),
    )
    # Old clients tag by name only. Remember the previous name so their next
    # write still reaches this tag instead of creating a second one.
    db.execute(
        """INSERT INTO tag_aliases(name_fold,tag_id,old_name,created_at_ms)
           VALUES(?,?,?,?)
           ON CONFLICT(name_fold) DO UPDATE SET
             tag_id=excluded.tag_id,old_name=excluded.old_name,
             created_at_ms=excluded.created_at_ms""",
        (catalog_name_fold(row["name"]), row["id"], row["name"], stamp),
    )
    bumped = _bump_tag_revision(db, row["id"])
    return {"renamed": True, "unchanged": False,
            "tag": _tag_payload(db.execute(
                "SELECT * FROM tags WHERE id=?", (row["id"],)).fetchone()),
            "transactions_updated": bumped}


def delete_tag(
    db: sqlite3.Connection,
    raw_identifier: str,
    *,
    now_ms: int | None = None,
) -> dict:
    """Tombstone a tag and detach it from every ledger row.

    This mirrors the Android ``TagRepository.deleteTag``: links are removed so
    no transaction keeps a dangling association, and the tag row keeps a
    ``deleted_at_ms`` tombstone so a new client can distinguish "deleted" from
    "never existed". Link deletion fires the existing tag_revision triggers,
    which publish the new tag set to devices. Money, category and timestamp
    columns are never touched.
    """
    row = find_tag(db, raw_identifier)
    if row is None:
        raise CatalogNotFound("tag not found")
    affected = tag_transaction_count(db, row["id"])
    links = db.execute(
        "DELETE FROM transaction_tags WHERE tag_id=?", (row["id"],)
    ).rowcount
    stamp = _now_ms(now_ms)
    db.execute(
        "UPDATE tags SET deleted_at_ms=?,updated_at_ms=? WHERE id=?",
        (stamp, stamp, row["id"]),
    )
    return {
        "deleted": True,
        "tag": row["name"],
        "tag_id": int(row["id"]),
        "detached_transactions": affected,
        "links_removed": links,
    }


def normalize_tag_names(raw_names, field: str) -> list[str]:
    if not isinstance(raw_names, (list, tuple)):
        raise CatalogError(f"{field} must be an array of tag names")
    names: list[str] = []
    seen: set[str] = set()
    for raw in raw_names:
        name = normalize_tag_name(raw)
        key = tag_identity(name)
        if key in seen:
            continue
        seen.add(key)
        names.append(name)
    if len(names) > MAX_TAGS_PER_TRANSACTION:
        raise CatalogError(
            f"a transaction is limited to {MAX_TAGS_PER_TRANSACTION} tags"
        )
    return names


def update_transaction_tags(
    db: sqlite3.Connection,
    tx_id: int,
    add_tags: Iterable[str] = (),
    remove_tags: Iterable[str] = (),
    *,
    now_ms: int | None = None,
) -> dict:
    """Attach and/or detach tags on one ledger row without touching money.

    Only real link changes are written, so repeating the same request emits no
    extra sync revision. Both lists are normalized like every other tag write;
    a name cannot appear in both lists. The resulting tag count is checked
    against ``MAX_TAGS_PER_TRANSACTION`` before anything is written, so a
    failure cannot leave the row half-tagged.
    """
    if isinstance(tx_id, bool) or not isinstance(tx_id, int) or tx_id < 1:
        raise CatalogError("bad transaction ID")
    if db.execute("SELECT 1 FROM transactions WHERE id=?", (tx_id,)).fetchone() is None:
        raise CatalogNotFound("transaction not found")
    additions = normalize_tag_names(add_tags, "add_tags")
    removals = normalize_tag_names(remove_tags, "remove_tags")
    overlap = ({tag_identity(name) for name in additions}
               & {tag_identity(name) for name in removals})
    if overlap:
        raise CatalogError("a tag cannot be added and removed in the same request")

    current = db.execute(
        """SELECT t.id AS id,t.name AS name FROM transaction_tags tt
           JOIN tags t ON t.id=tt.tag_id
           WHERE tt.tx_id=? AND t.deleted_at_ms IS NULL""",
        (tx_id,),
    ).fetchall()
    current_ids = {int(row["id"]) for row in current}
    current_keys = {tag_identity(row["name"]) for row in current}

    removed_ids: set[int] = set()
    for name in removals:
        found = db.execute(
            "SELECT id FROM tags WHERE name=? COLLATE NOCASE", (name,)
        ).fetchone()
        if found is not None:
            removed_ids.add(int(found["id"]))
    projected = current_ids - removed_ids
    for name in additions:
        found = db.execute(
            "SELECT id FROM tags WHERE name=? COLLATE NOCASE", (name,)
        ).fetchone()
        if found is not None:
            projected.add(int(found["id"]))
        else:
            # ensure_tag will insert a new row; a sentinel keeps the pre-write
            # bound check honest without creating anything yet.
            projected.add(-len(projected) - 1)
    if len(projected) > MAX_TAGS_PER_TRANSACTION:
        raise CatalogError(
            f"a transaction is limited to {MAX_TAGS_PER_TRANSACTION} tags"
        )

    for tag_id in removed_ids & current_ids:
        db.execute(
            "DELETE FROM transaction_tags WHERE tx_id=? AND tag_id=?",
            (tx_id, tag_id),
        )
    for name in additions:
        tag_id = ensure_tag(db, name, now_ms=now_ms)
        if tag_id not in current_ids:
            db.execute(
                "INSERT OR IGNORE INTO transaction_tags(tx_id,tag_id) VALUES(?,?)",
                (tx_id, tag_id),
            )

    final = tag_names(db, tx_id)
    final_keys = {tag_identity(name) for name in final}
    return {
        "tags": final,
        "added": [name for name in additions if tag_identity(name) not in current_keys],
        "removed": [name for name in removals if tag_identity(name) in current_keys],
        "changed": any(
            tag_identity(name) not in current_keys for name in additions
        ) or any(tag_identity(name) in current_keys for name in removals),
        "tag_count": len(final_keys),
    }


def set_transaction_tags(
    db: sqlite3.Connection,
    tx_id: int,
    raw_names: Iterable[str],
    *,
    icons: dict[str, str] | None = None,
    preserve_icons: set[str] | None = None,
    now_ms: int | None = None,
) -> None:
    """Replace one transaction's tag links without touching money columns.

    Only real additions/removals are written, so a retry with the same tags
    does not emit an extra sync revision.

    ``icons`` is optional metadata keyed by [tag_identity] (the same ASCII-only
    fold the tags table uses). It only decorates a tag definition; membership
    is still decided solely by name, which keeps old-client semantics intact.
    """
    names: list[str] = []
    seen: set[str] = set()
    for raw in raw_names:
        name = normalize_tag_name(raw)
        if name in seen:
            continue
        seen.add(name)
        names.append(name)
        if len(names) > MAX_TAGS_PER_TRANSACTION:
            raise CatalogError(
                f"a transaction is limited to {MAX_TAGS_PER_TRANSACTION} tags"
            )
    wanted: set[int] = set()
    for name in names:
        try:
            identity = tag_identity(name)
            wanted.add(ensure_tag(
                db, name,
                icon=(icons or {}).get(identity),
                update_existing_icon=not preserve_icons or identity not in preserve_icons,
                now_ms=now_ms,
            ))
        except DeletedTagError:
            # Deletion wins for implicit writes. The transaction itself still
            # saves with its other tags; an explicit create_tag is the only
            # path that may revive the tombstone.
            _log.warning(
                "dropped implicit tag %r: it was deleted on the server",
                name,
            )
    existing = {
        int(row["tag_id"])
        for row in db.execute(
            "SELECT tag_id FROM transaction_tags WHERE tx_id=?", (tx_id,)
        )
    }
    for tag_id in existing - wanted:
        db.execute(
            "DELETE FROM transaction_tags WHERE tx_id=? AND tag_id=?", (tx_id, tag_id)
        )
    for tag_id in wanted - existing:
        db.execute(
            "INSERT INTO transaction_tags(tx_id,tag_id) VALUES(?,?)", (tx_id, tag_id)
        )
