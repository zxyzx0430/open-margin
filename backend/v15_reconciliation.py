
"""V1.5 reconciliation primitives: imports, aliases and duplicate review."""
import csv, io, hashlib
from datetime import datetime

def schema(db):
    db.execute("""CREATE TABLE IF NOT EXISTS imported_statements(
      id INTEGER PRIMARY KEY, source TEXT NOT NULL, filename TEXT NOT NULL,
      imported_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP)""")
    db.execute("""CREATE TABLE IF NOT EXISTS statement_rows(
      id INTEGER PRIMARY KEY, statement_id INTEGER NOT NULL, external_id TEXT,
      timestamp_ms INTEGER NOT NULL, amount_cents INTEGER NOT NULL,
      currency TEXT NOT NULL, direction TEXT NOT NULL, merchant TEXT NOT NULL,
      matched_tx_id INTEGER)""")
    db.execute("""CREATE TABLE IF NOT EXISTS merchant_aliases(
      id INTEGER PRIMARY KEY, canonical TEXT NOT NULL, alias TEXT NOT NULL UNIQUE)""")
    db.execute("""CREATE TABLE IF NOT EXISTS transaction_splits(
      id INTEGER PRIMARY KEY, transaction_id INTEGER NOT NULL,
      category TEXT NOT NULL, amount_cents INTEGER NOT NULL)""")
    db.execute("""CREATE INDEX IF NOT EXISTS statement_match_candidates ON
      statement_rows(amount_cents,currency,direction,timestamp_ms) WHERE matched_tx_id IS NULL""")
    db.execute("CREATE INDEX IF NOT EXISTS statement_matched_tx ON statement_rows(matched_tx_id)")
    db.execute("""CREATE TRIGGER IF NOT EXISTS statement_rematch_after_transaction_update
      AFTER UPDATE OF amount_cents, currency, direction, timestamp_ms, category, review_status ON transactions
      BEGIN
        UPDATE statement_rows SET matched_tx_id=NULL WHERE matched_tx_id=NEW.id AND (
          amount_cents<>NEW.amount_cents OR currency<>NEW.currency OR direction<>NEW.direction OR
          ABS(timestamp_ms-NEW.timestamp_ms)>86400000 OR NEW.category='TRANSFER' OR
          NEW.review_status IN ('excluded', 'transfer', 'refund'));
      END""")
    db.execute("""CREATE TRIGGER IF NOT EXISTS statement_rematch_after_transaction_delete
      AFTER DELETE ON transactions BEGIN
        UPDATE statement_rows SET matched_tx_id=NULL WHERE matched_tx_id=OLD.id;
      END""")

def normalize_merchant(db, name):
    row=db.execute('SELECT canonical FROM merchant_aliases WHERE lower(alias)=lower(?)',(name,)).fetchone()
    return row[0] if row else name

def parse_csv(content, source='CSV'):
    rows=[]
    for r in csv.DictReader(io.StringIO(content)):
        rows.append(r)
    return rows


def import_standard_csv(db, content, source, filename):
    reader = csv.DictReader(io.StringIO(content))
    required = {"timestamp_ms", "amount_cents", "currency", "direction", "merchant"}
    if not required.issubset(reader.fieldnames or []):
        raise ValueError("missing required csv columns")
    cur=db.execute("INSERT INTO imported_statements(source,filename) VALUES(?,?)",(source,filename))
    sid=cur.lastrowid
    count=0
    occurrences = {}
    for index, row in enumerate(reader):
        if index >= 10000:
            from fastapi import HTTPException
            raise HTTPException(413, "Too many rows")
        if any(row[key] is None for key in required):
            raise ValueError("missing required csv value")
        timestamp = int(row["timestamp_ms"])
        amount = int(row["amount_cents"])
        if not (946684800000 < timestamp < 4102444800000 and 0 <= amount <= 100_000_000_000
                and row["direction"] in {"EXPENSE", "INCOME"} and len(row["currency"]) == 3):
            raise ValueError("invalid statement data")
        ext = row.get("external_id")
        if not ext:
            entry = str(row)
            occurrence = occurrences.get(entry, 0)
            occurrences[entry] = occurrence + 1
            fingerprint = entry if occurrence == 0 else f"{entry}\n{occurrence}"
            ext = hashlib.sha256(fingerprint.encode()).hexdigest()[:40]
        if db.execute("SELECT 1 FROM statement_rows WHERE external_id=?",(ext,)).fetchone():
            continue
        db.execute("INSERT INTO statement_rows(statement_id,external_id,timestamp_ms,amount_cents,currency,direction,merchant) VALUES(?,?,?,?,?,?,?)",(sid,ext,timestamp,amount,row["currency"],row["direction"],row["merchant"]))
        count+=1
    return sid,count

def reconcile(db, after_id=0, limit=100):
    out=[]
    day = 86400000
    aliases = {row[0].casefold(): row[1].casefold()
               for row in db.execute("SELECT alias,canonical FROM merchant_aliases")}

    def merchant(name):
        name = name.strip().casefold()
        return aliases.get(name, name)

    rows = db.execute("""SELECT * FROM statement_rows WHERE matched_tx_id IS NULL
        AND id>? ORDER BY id LIMIT ?""", (after_id, limit))
    for row in rows:
        key = (row["amount_cents"], row["currency"], row["direction"])
        candidates = db.execute("""SELECT id,merchant,timestamp_ms FROM transactions
            WHERE amount_cents=? AND currency=? AND direction=? AND timestamp_ms BETWEEN ? AND ?
            AND review_status NOT IN ('excluded','transfer','refund') AND category<>'TRANSFER'
            ORDER BY timestamp_ms,id LIMIT 51""", (*key, row["timestamp_ms"]-day, row["timestamp_ms"]+day)).fetchall()
        name = merchant(row["merchant"])
        matches = [tx for tx in candidates if name and merchant(tx["merchant"]) == name]
        match_id = None
        if len(matches) == 1 and len(candidates) < 51:
            tx = matches[0]
            contenders = db.execute("""SELECT id,merchant FROM statement_rows
                WHERE matched_tx_id IS NULL AND amount_cents=? AND currency=? AND direction=?
                AND timestamp_ms BETWEEN ? AND ? AND id<>? LIMIT 51""",
                (*key, tx["timestamp_ms"]-day, tx["timestamp_ms"]+day, row["id"])).fetchall()
            claimed = db.execute("SELECT 1 FROM statement_rows WHERE matched_tx_id=? LIMIT 1", (tx["id"],)).fetchone()
            if not claimed and len(contenders) < 51 and not any(merchant(other["merchant"]) == name for other in contenders):
                match_id = tx["id"]
        out.append({"statement_row_id":row["id"], "transaction_id":match_id,
                    "score":90 if match_id is not None else 70 if candidates else 0,
                    "status":"MATCHED" if match_id is not None else "CONFLICT" if candidates else "MISSING_LOCAL",
                    "merchant":row["merchant"],"timestamp_ms":row["timestamp_ms"],
                    "amount_cents":row["amount_cents"],"currency":row["currency"],
                    "candidate_ids":[tx["id"] for tx in candidates[:10]],
                    "candidates":[dict(tx) for tx in candidates[:10]]})
    return out


def match_statement_rows(db):
    """Match imported rows without creating duplicate ledger entries."""
    rows=db.execute("SELECT * FROM statement_rows WHERE matched_tx_id IS NULL").fetchall()
    matched=0
    for row in rows:
        tx=db.execute("""SELECT id FROM transactions WHERE amount_cents=? AND currency=?
            AND direction=? AND ABS(timestamp_ms-?)<=86400000 LIMIT 1""",
            (row["amount_cents"],row["currency"],row["direction"],row["timestamp_ms"])).fetchone()
        if tx:
            db.execute("UPDATE statement_rows SET matched_tx_id=? WHERE id=?",(tx[0],row["id"]))
            matched+=1
    return matched
