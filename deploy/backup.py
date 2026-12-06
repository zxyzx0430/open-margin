"""Create verified, atomic, day-retained SQLite snapshots for both finance databases.

- Missing source is an ERROR, not a silently successful "backup".
- SQLite online backup API prevents torn copies while services are running.
- Temporary files are atomically replaced only after integrity_check succeeds.
- Keep latest 3 backup sets + latest set from every day over 30 days.
- Fail without deleting older valid backups.
"""
from datetime import datetime,timezone,timedelta
from pathlib import Path
from contextlib import ExitStack, closing
import json
import os
import shutil
import sqlite3
import sys
import tempfile
import uuid

# Snapshot mechanics are shared with the MCP backup tools so there is only one
# backup format and one integrity-check implementation. The compose maintenance
# container mounts this script and backup_snapshot.py side by side under
# /scripts; a source checkout keeps backup_snapshot.py under backend/.
_SCRIPT_DIR = Path(__file__).resolve().parent
_BACKEND_DIR = _SCRIPT_DIR.parent / "backend"
for _import_dir in (_SCRIPT_DIR, _BACKEND_DIR):
    if str(_import_dir) not in sys.path:
        sys.path.insert(0, str(_import_dir))
from backup_snapshot import (  # noqa: E402
    clear_calendar_authorizations,
    mark_for_restore,
    snapshot_one,
)

BACKUPS=Path(os.getenv("FINANCE_BACKUP_DIR", "/data/backups"))
SOURCES={
    "transactions":Path(os.getenv("FINANCE_DB", "/data/finance/finance.sqlite3")),
    "wallos":Path(os.getenv("FINANCE_WALLOS_DB", "/data/wallos/wallos.db")),
}
OAUTH_DB=Path(os.getenv("FINANCE_OAUTH_DB", "/data/finance/oauth.sqlite3"))

def sources_for_backup() -> dict[str,Path]:
    # A fresh install might not have initialized OAuth yet. Once it exists,
    # it must travel with the ledger to preserve client grants on recovery.
    sources=dict(SOURCES)
    if OAUTH_DB.exists():
        sources["oauth"]=OAUTH_DB
    return sources

def retention(name:str,now:datetime,folder:Path):
    files=sorted(folder.glob(f"{name}-*.sqlite3"),reverse=True)
    keep=set(files[:3]) # last few explicit/manual snapshots
    seen_days=set()
    oldest=(now-timedelta(days=30)).strftime("%Y%m%d")
    for f in files:
        day=f.name[len(name)+1:len(name)+9]
        if day>=oldest and day not in seen_days:
            keep.add(f)
            seen_days.add(day)
    for f in files:
        if f not in keep:
            f.unlink(missing_ok=True)

def retention_batches(now:datetime, folder:Path):
    batches = sorted((path for path in folder.glob("snapshot-*")
                      if path.is_dir() and not path.is_symlink() and (path/"manifest.json").is_file()),
                     reverse=True)
    keep = set(batches[:3])
    oldest = (now-timedelta(days=30)).strftime("%Y%m%d")
    day_seen = set()
    for batch in batches:
        day = batch.name.split("-")[1]
        if day >= oldest and day not in day_seen:
            keep.add(batch)
            day_seen.add(day)
    for batch in batches:
        if batch not in keep:
            shutil.rmtree(batch)


def run():
    BACKUPS.mkdir(mode=0o700,parents=True,exist_ok=True)
    os.chmod(BACKUPS,0o700)
    missing=[str(p) for p in SOURCES.values() if not p.is_file()]
    if missing:raise FileNotFoundError("Missing required SQLite source(s): "+", ".join(missing))
    sources=sources_for_backup()
    now=datetime.now(timezone.utc)
    stamp=now.strftime("%Y%m%d-%H%M%S")
    stage=Path(tempfile.mkdtemp(prefix=".snapshot-",dir=BACKUPS))
    destination=BACKUPS/f"snapshot-{stamp}-{uuid.uuid4().hex[:12]}"
    try:
        with ExitStack() as locks:
            # The application creates this gate before accepting requests.
            # Wait for Wallos writes and their Finance metadata to finish.
            gate = sources["transactions"].with_suffix(".subscription-operations.sqlite3")
            if gate.is_file():
                subscription_guard = locks.enter_context(closing(sqlite3.connect(
                    gate.resolve().as_uri()+"?mode=rw", uri=True, timeout=30)))
                subscription_guard.execute("BEGIN IMMEDIATE")
            # Reserve both ledgers before either snapshot. Readers remain allowed.
            for name in ("transactions", "wallos"):
                guard=locks.enter_context(closing(sqlite3.connect(
                    sources[name].resolve().as_uri()+"?mode=rw",uri=True,timeout=20)))
                guard.execute("BEGIN IMMEDIATE")
            for name,src in sources.items():
                snapshot_one(src,stage/f"{name}.sqlite3",mark_finance_restore=name=="transactions",
                             clear_calendar_feeds=name=="wallos")
        manifest=stage/"manifest.json"
        manifest.write_text(json.dumps({"created_at":now.isoformat(),"databases":list(sources)})+"\n",encoding="utf-8")
        manifest.chmod(0o600)
        stage.rename(destination)
    finally:
        if stage.is_dir():
            shutil.rmtree(stage)
    retention_batches(now,BACKUPS)
    print("Verified SQLite backups completed: " + ", ".join(sources) + "")

if __name__=="__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mark-restored", action="store_true",
                        help="Rotate the sync identity at next startup after an offline restore of a legacy Finance snapshot")
    args = parser.parse_args()
    if args.mark_restored:
        with closing(sqlite3.connect(SOURCES["transactions"].resolve().as_uri()+"?mode=rw",uri=True)) as db, db:
            mark_for_restore(db)
        with closing(sqlite3.connect(SOURCES["wallos"].resolve().as_uri()+"?mode=rw",uri=True)) as db, db:
            clear_calendar_authorizations(db)
    else:
        run()
