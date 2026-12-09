"""Personal single-owner OAuth 2.1 server for ChatGPT custom MCP connectors.

DCR + authorization code with S256 PKCE + rotating refresh tokens. Owner signs in
with an existing Wallos account at the consent page (no ChatGPT credentials needed).
No plaintext access/refresh tokens or account passwords are stored.
"""
from __future__ import annotations
import base64
import hashlib
import hmac
import html
import json
import os
import re
import secrets
import sqlite3
import time
from collections import OrderedDict
from contextlib import closing, contextmanager
from pathlib import Path
from threading import Lock
from urllib.parse import parse_qsl, urlencode

import bcrypt
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse, RedirectResponse
from starlette.concurrency import run_in_threadpool

from config import PUBLIC_BASE, OAUTH_DB, WALLOS_DB, ALLOWED_CALLBACK_HOSTS, WALLOS_OWNER_ID
ISSUER = PUBLIC_BASE + "/oauth"
RESOURCE = PUBLIC_BASE + "/mcp/"
# offline_access only asks for a refresh token; it grants no data access.
# The five finance:* scopes are ordered by blast radius: read one page, write,
# delete, bulk export, then restore/import.
SCOPES = {"finance:read", "finance:write", "finance:delete", "finance:export",
          "finance:admin", "offline_access"}
_attempts_lock = Lock()
_attempts: OrderedDict[tuple[str, str], tuple[float, int]] = OrderedDict()

router=APIRouter()

@contextmanager
def store():
    OAUTH_DB.parent.mkdir(parents=True,exist_ok=True,mode=0o700)
    db=sqlite3.connect(str(OAUTH_DB),timeout=10)
    db.row_factory=sqlite3.Row
    try:
        db.execute("PRAGMA busy_timeout=10000")
        if db.execute("PRAGMA user_version").fetchone()[0] == 0:
            db.execute("BEGIN IMMEDIATE")
            if db.execute("PRAGMA user_version").fetchone()[0] == 0:
                _initialize_store(db)
            db.commit()
        yield db
        db.commit()
    finally: db.close()


def _initialize_store(db):
    db.execute("""CREATE TABLE IF NOT EXISTS clients (
           client_id TEXT PRIMARY KEY, redirect_uris TEXT NOT NULL,
           client_name TEXT NOT NULL, created_at INTEGER NOT NULL)""")
    db.execute("""CREATE TABLE IF NOT EXISTS pending (
           request_id TEXT PRIMARY KEY, client_id TEXT NOT NULL, redirect_uri TEXT NOT NULL,
           challenge TEXT NOT NULL, state TEXT, scope TEXT NOT NULL,
           resource TEXT NOT NULL, expires INTEGER NOT NULL)""")
    db.execute("""CREATE TABLE IF NOT EXISTS auth_codes (
           code_hash TEXT PRIMARY KEY, client_id TEXT NOT NULL,
           redirect_uri TEXT NOT NULL, challenge TEXT NOT NULL,
           scope TEXT NOT NULL, resource TEXT NOT NULL, expires INTEGER NOT NULL)""")
    db.execute("""CREATE TABLE IF NOT EXISTS tokens (
           token_hash TEXT PRIMARY KEY, token_type TEXT NOT NULL,
           client_id TEXT NOT NULL, scope TEXT NOT NULL,
           resource TEXT NOT NULL, expires INTEGER NOT NULL)""")
    db.execute("ALTER TABLE clients ADD COLUMN authorized_at INTEGER")
    db.execute("ALTER TABLE auth_codes ADD COLUMN owner_version TEXT")
    db.execute("ALTER TABLE tokens ADD COLUMN owner_version TEXT")
    db.execute("ALTER TABLE tokens ADD COLUMN family TEXT")
    db.execute("""CREATE TABLE used_refresh_tokens (
        token_hash TEXT PRIMARY KEY, client_id TEXT NOT NULL, family TEXT NOT NULL,
        owner_version TEXT NOT NULL, expires INTEGER NOT NULL)""")
    # Old clients can authorize again without dynamic re-registration.
    db.execute("UPDATE clients SET authorized_at=created_at WHERE client_id IN (SELECT client_id FROM tokens)")
    db.execute("PRAGMA user_version=1")


@contextmanager
def authorization_state():
    """Revocations live beside the token DB and outside portable snapshots."""
    OAUTH_DB.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    path = OAUTH_DB.with_suffix(".authorization-state.sqlite3")
    with closing(sqlite3.connect(path, timeout=10)) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS authorization_state(
            key TEXT PRIMARY KEY, value TEXT NOT NULL)""")
        generation = db.execute("SELECT value FROM authorization_state WHERE key='generation'").fetchone()
        if generation is None:
            db.execute("INSERT OR IGNORE INTO authorization_state VALUES('generation', ?)", (secrets.token_urlsafe(32),))
        yield db


def rotate_owner_generation() -> None:
    with authorization_state() as db:
        db.execute("UPDATE authorization_state SET value=? WHERE key='generation'",
                   (secrets.token_urlsafe(32),))


def owner_credential_version() -> str | None:
    try:
        with closing(sqlite3.connect(WALLOS_DB.resolve().as_uri() + "?mode=ro", uri=True)) as db:
            row = db.execute("SELECT username,password FROM user WHERE id=?", (WALLOS_OWNER_ID,)).fetchone()
    except sqlite3.Error:
        return None
    if not row or not row[1]:
        return None
    with authorization_state() as db:
        generation = db.execute("SELECT value FROM authorization_state WHERE key='generation'").fetchone()[0]
    return sha(json.dumps([generation, WALLOS_OWNER_ID, *row], ensure_ascii=False))


def is_revoked(client_id: str, family: str = "") -> bool:
    with authorization_state() as db:
        return db.execute(
            "SELECT 1 FROM authorization_state WHERE key IN (?,?)",
            ("client:" + client_id, "family:" + family),
        ).fetchone() is not None


def throttle(request: Request, bucket: str, maximum: int, window: int) -> tuple[str, str]:
    key = (bucket, request.client.host if request.client else "")
    now = time.monotonic()
    with _attempts_lock:
        started, used = _attempts.get(key, (now, 0))
        if now - started >= window:
            started, used = now, 0
        if used >= maximum:
            raise HTTPException(429, "Too many attempts", headers={"Retry-After": str(max(1, int(started + window - now)))})
        _attempts[key] = (started, used + 1)
        _attempts.move_to_end(key)
        if len(_attempts) > 4096:
            _attempts.popitem(last=False)
    return key


async def oauth_form(request: Request) -> dict[str, str]:
    if request.headers.get("content-type", "").split(";", 1)[0].strip().lower() != "application/x-www-form-urlencoded":
        raise HTTPException(415, "Expected a URL-encoded OAuth form")
    try:
        pairs = parse_qsl((await request.body()).decode("utf-8"), keep_blank_values=True, max_num_fields=12)
    except ValueError:
        raise HTTPException(400, "Invalid OAuth form") from None
    body = dict(pairs)
    if len(body) != len(pairs) or any(len(value) > 2048 for value in body.values()):
        raise HTTPException(400, "Invalid OAuth form")
    return body

def sha(x: str) -> str:
    return hashlib.sha256(x.encode()).hexdigest()

def callback_ok(uri: str) -> bool:
    from urllib.parse import urlsplit
    try:
        parsed=urlsplit(uri)
        return (parsed.scheme == "https" and parsed.hostname in ALLOWED_CALLBACK_HOSTS
            and not parsed.username and not parsed.password and parsed.port in (None,443)
            and parsed.path.startswith("/") and not parsed.fragment)
    except (ValueError,TypeError): return False

def details_url(base: str, **kwargs: str) -> str:
    return base + ("&" if "?" in base else "?") + urlencode(kwargs)

@router.get("/.well-known/oauth-protected-resource")
def protected_resource():
    return {"resource": RESOURCE, "authorization_servers":[ISSUER],
            "bearer_methods_supported":["header"],"scopes_supported":sorted(SCOPES)}

@router.get("/oauth/.well-known/oauth-authorization-server")
def oauth_metadata():
    return {
      "issuer":ISSUER,
      "authorization_endpoint":ISSUER+"/authorize",
      "token_endpoint":ISSUER+"/token",
      "registration_endpoint":ISSUER+"/register",
      "response_types_supported":["code"],
      "grant_types_supported":["authorization_code","refresh_token"],
      "token_endpoint_auth_methods_supported":["none"],
      "code_challenge_methods_supported":["S256"],
      "scopes_supported":sorted(SCOPES),
      "client_id_metadata_document_supported":False
    }

@router.get("/oauth/.well-known/openid-configuration")
def openid_configuration():
    """OpenID discovery document.

    ChatGPT's connector probes OIDC discovery before RFC 8414. Without this the
    four probes 404 and the connection is abandoned before OAuth even starts.
    The document is intentionally minimal: no id_token is issued, but the field
    is advertised because some clients require its presence to parse the file.
    """
    return {
      "issuer": ISSUER,
      "authorization_endpoint": ISSUER + "/authorize",
      "token_endpoint": ISSUER + "/token",
      "registration_endpoint": ISSUER + "/register",
      "response_types_supported": ["code"],
      "response_modes_supported": ["query"],
      "grant_types_supported": ["authorization_code", "refresh_token"],
      "token_endpoint_auth_methods_supported": ["none"],
      "code_challenge_methods_supported": ["S256"],
      "scopes_supported": sorted(SCOPES),
      "subject_types_supported": ["public"],
      "id_token_signing_alg_values_supported": ["RS256"],
      "client_id_metadata_document_supported": False,
    }


@router.post("/oauth/register")
async def register(request: Request):
    throttle(request, "oauth-register", 20, 60)
    try:
        body=await request.json()
    except ValueError:
        raise HTTPException(400, "Invalid client metadata") from None
    if not isinstance(body, dict):
        raise HTTPException(400, "Invalid client metadata")
    uri_list=body.get("redirect_uris")
    if (not isinstance(uri_list,list) or not 1<=len(uri_list)<=5 or
        not all(isinstance(x,str) and callback_ok(x) for x in uri_list)):
        raise HTTPException(400, "Redirect URIs must be HTTPS ChatGPT callbacks")
    if body.get("token_endpoint_auth_method","none")!="none":
        raise HTTPException(400,"Only public PKCE clients accepted")
    client_name=str(body.get("client_name") or "ChatGPT Personal Finance")[:100]
    client_id="chatgpt_"+secrets.token_urlsafe(24)
    await run_in_threadpool(save_registration, client_id, uri_list, client_name)
    return JSONResponse(status_code=201,content={"client_id":client_id,
        "client_id_issued_at":int(time.time()),
        "client_name":client_name,
        "redirect_uris":uri_list,
        "grant_types":["authorization_code","refresh_token"],
        "response_types":["code"],"token_endpoint_auth_method":"none"})


def save_registration(client_id: str, uri_list: list[str], client_name: str):
    with store() as db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("DELETE FROM clients WHERE authorized_at IS NULL AND created_at<?", (int(time.time()) - 3600,))
        if db.execute("SELECT count(*) FROM clients WHERE authorized_at IS NULL").fetchone()[0]>=60:
            raise HTTPException(429,"Too many clients")
        db.execute("INSERT INTO clients(client_id,redirect_uris,client_name,created_at) VALUES (?,?,?,?)",
              (client_id,json.dumps(uri_list),client_name,int(time.time())))

def consent_page(request_id: str,client_name: str,msg: str="",scopes: str="finance:read") -> HTMLResponse:
    notice='<p class="warn">'+html.escape(msg)+'</p>' if msg else ''
    granted=set(scopes.split())
    if {"finance:read", "finance:write"} <= granted:
        access_note="允许查询并修改清衡账本中的交易、分类规则和订阅信息（不会发起真实支付）。"
    elif "finance:write" in granted:
        access_note="只允许执行账本写入工具，不包含财务数据的查询权限（不会发起真实支付）。"
    else:
        access_note="只允许查询财务信息，不允许修改交易、分类规则或订阅。"
    body=f"""<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <meta http-equiv="Cache-Control" content="no-store"><title>授权 Personal Finance</title>
    <style>body{{font-family:system-ui,'Noto Sans SC',sans-serif;background:#f4f6fa;color:#15243b;
    max-width:450px;margin:9vh auto;padding:20px}}main{{background:white;padding:26px;
    border-radius:15px;border:1px solid #dce4ee}}input{{box-sizing:border-box;width:100%;
    padding:12px;margin:8px 0 16px;border:1px solid #bbc7d8;border-radius:8px}}
    button{{background:#165ac6;color:white;padding:12px;border:0;border-radius:8px;width:100%}}
    .muted{{color:#65728a;font-size:.9em}}.warn{{color:#a02d31}}</style></head><body>
    <main><h2>授权 ChatGPT 查询个人财务</h2><p>应用：{html.escape(client_name)}</p>
    <p class="muted">{html.escape(access_note)}</p>
    <p class="muted">本次授权权限：{html.escape(scopes)}</p>{notice}
    <form method="post" action="{ISSUER}/authorize" autocomplete="off">
      <input type="hidden" name="request_id" value="{html.escape(request_id)}">
      <label>Wallos 用户名</label><input name="username" autocomplete="username" required>
      <label>Wallos 密码</label><input type="password" name="password" autocomplete="current-password" required>
      <button type="submit">验证并授权 ChatGPT</button>
    </form><p class="muted">尚未设置 Wallos 账户？请先到 Wallos 页面完成一次注册。</p></main></body></html>"""
    return HTMLResponse(body,headers={"Cache-Control":"no-store",
        "Content-Security-Policy":"default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'"})

def owner_ok(username:str,password:str)->bool:
    if not WALLOS_DB.exists() or not username or not password:
        return False
    try:
        with closing(sqlite3.connect(WALLOS_DB.resolve().as_uri() + "?mode=ro", uri=True)) as db:
            row=db.execute("SELECT password FROM user WHERE username=? AND id=? LIMIT 1",(username,WALLOS_OWNER_ID)).fetchone()
    except sqlite3.Error:
        return False
    if not row: return False
    stored=row[0].encode().replace(b"$2y$",b"$2b$",1)
    try: return bcrypt.checkpw(password.encode(),stored)
    except ValueError: return False


def verify_owner_login(request: Request, username: str, password: str) -> str | None:
    key = throttle(request, "owner-login", 10, 60)
    before = owner_credential_version()
    if before is None or not owner_ok(username, password) or owner_credential_version() != before:
        return None
    with _attempts_lock:
        _attempts.pop(key, None)
    return before

@router.get("/oauth/authorize")
def authorize(request:Request):
    throttle(request, "oauth-authorize", 30, 60)
    q=request.query_params
    client_id=q.get("client_id","")
    redirect_uri=q.get("redirect_uri","")
    challenge=q.get("code_challenge","")
    state=q.get("state", "")
    if len(client_id)>128 or len(redirect_uri)>2048 or len(state)>1024 or len(q.get("scope",""))>128:
        raise HTTPException(400,"Authorization parameters too long")
    if (q.get("response_type")!="code" or q.get("code_challenge_method")!="S256" or
        not re.fullmatch(r"[A-Za-z0-9_-]{43}",challenge)):
        raise HTTPException(400,"Authorization code with PKCE S256 required")
    scopes=set((q.get("scope") or "finance:read").split())
    if not scopes or not scopes.issubset(SCOPES):
        raise HTTPException(400,"Unsupported scope")
    resource=q.get("resource",RESOURCE)
    if resource.rstrip("/")!=RESOURCE.rstrip("/"):
        raise HTTPException(400,"Invalid MCP resource")
    with store() as db:
        db.execute("BEGIN IMMEDIATE")
        row=db.execute("SELECT * FROM clients WHERE client_id=?",(client_id,)).fetchone()
        if (not row or not callback_ok(redirect_uri) or is_revoked(client_id)
                or redirect_uri not in json.loads(row["redirect_uris"])):
            raise HTTPException(400,"Unknown client or redirect URI")
        request_id=secrets.token_urlsafe(30)
        now=int(time.time())
        db.execute("DELETE FROM pending WHERE expires<=?",(now,))
        db.execute("DELETE FROM auth_codes WHERE expires<=?",(now,))
        if db.execute("SELECT count(*) FROM pending WHERE client_id=?", (client_id,)).fetchone()[0]>=10:
            raise HTTPException(429,"Too many pending authorization requests")
        db.execute("INSERT INTO pending VALUES (?,?,?,?,?,?,?,?)",
                   (request_id,client_id,redirect_uri,challenge,state,
                    " ".join(sorted(scopes)),RESOURCE,now+600))
    return consent_page(request_id,row["client_name"],scopes=" ".join(sorted(scopes)))

@router.post("/oauth/authorize")
async def accept(request: Request):
    body = await oauth_form(request)
    if not (0 < len(body.get("request_id", "")) <= 128 and 0 < len(body.get("username", "")) <= 100
            and 0 < len(body.get("password", "")) <= 200):
        raise HTTPException(400, "Invalid authorization form")
    return await run_in_threadpool(complete_consent, request, body)


def complete_consent(request: Request, body: dict[str, str]):
    request_id = body["request_id"]
    with store() as db:
        row=db.execute("""SELECT p.*,c.client_name FROM pending p JOIN clients c
                            ON p.client_id=c.client_id
                            WHERE p.request_id=? AND p.expires>?""",
                            (request_id,int(time.time()))).fetchone()
        if not row:
            # OAuth is one-time use. Browser back/retry must not display cryptic JSON
            # or issue a code without the original pending authorization context.
            return HTMLResponse("""<!doctype html><html lang="zh-CN">
              <meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
              <title>需要重新连接</title><body style="font-family:system-ui;margin:10vh auto;max-width:480px;padding:20px">
              <h2>此次授权请求已完成或失效</h2>
              <p>请返回 ChatGPT 的插件连接页面，重新点击“连接/授权”，不要重复提交旧网页。</p>
              <p>这不代表账号密码错误。新的连接会生成新的一次性授权请求。</p>
              </body></html>""",status_code=410,headers={"Cache-Control":"no-store"})
        if not callback_ok(row["redirect_uri"]) or is_revoked(row["client_id"]):
            raise HTTPException(400, "This callback is no longer authorized")
        owner_version = verify_owner_login(request, body["username"], body["password"])
        if not owner_version:
            return consent_page(request_id,row["client_name"],"Wallos 用户名或密码不正确。",scopes=row["scope"])
        db.execute("BEGIN IMMEDIATE")
        consumed = db.execute("DELETE FROM pending WHERE request_id=? AND expires>?",(request_id,int(time.time())))
        if consumed.rowcount != 1:
            raise HTTPException(410, "Authorization request expired")
        code=secrets.token_urlsafe(48)
        db.execute("INSERT INTO auth_codes VALUES (?,?,?,?,?,?,?,?)",
            (sha(code),row["client_id"],row["redirect_uri"],row["challenge"],
             row["scope"],row["resource"],int(time.time())+180,owner_version))
        db.execute("UPDATE clients SET authorized_at=? WHERE client_id=?",(int(time.time()),row["client_id"]))
        redirect=details_url(row["redirect_uri"],code=code,
                             **({"state":row["state"]} if row["state"] is not None else {}))
    return RedirectResponse(redirect,status_code=303,headers={"Cache-Control":"no-store","Referrer-Policy":"no-referrer"})

def new_tokens(db, client_id:str,scopes:str,resource:str,owner_version: str, family: str | None = None):
    access=secrets.token_urlsafe(48)
    refresh=secrets.token_urlsafe(48)
    now=int(time.time())
    family = family or secrets.token_urlsafe(24)
    db.execute("INSERT INTO tokens VALUES (?,?,?,?,?,?,?,?)",
               (sha(access),"access",client_id,scopes,resource,now+3600,owner_version,family))
    db.execute("INSERT INTO tokens VALUES (?,?,?,?,?,?,?,?)",
               (sha(refresh),"refresh",client_id,scopes,resource,now+30*86400,owner_version,family))
    return {"access_token":access,"token_type":"Bearer","expires_in":3600,
            "scope":scopes,"refresh_token":refresh}

@router.post("/oauth/token")
async def exchange(request:Request):
    return await run_in_threadpool(exchange_grant, await oauth_form(request))


def exchange_grant(body: dict[str, str]):
    grant=body.get("grant_type")
    client_id=str(body.get("client_id") or "")
    now=int(time.time())
    owner_version = owner_credential_version()
    if not owner_version or is_revoked(client_id):
        raise HTTPException(400,"invalid_client")
    with store() as db:
        db.execute("BEGIN IMMEDIATE")
        client=db.execute("SELECT * FROM clients WHERE client_id=?",(client_id,)).fetchone()
        if not client: raise HTTPException(400,"invalid_client")
        if grant=="authorization_code":
            code=str(body.get("code") or "")
            verifier=str(body.get("code_verifier") or "")
            redirect=str(body.get("redirect_uri") or "")
            if not re.fullmatch(r"[A-Za-z0-9._~-]{43,128}",verifier):
                raise HTTPException(400,"invalid_grant")
            row=db.execute("SELECT * FROM auth_codes WHERE code_hash=? AND client_id=? AND expires>?",
                        (sha(code),client_id,now)).fetchone()
            if (not row or row["redirect_uri"]!=redirect or not callback_ok(redirect)
                    or row["owner_version"] != owner_version):
                raise HTTPException(400,"invalid_grant")
            computed=base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
            if not hmac.compare_digest(computed,row["challenge"]):
                raise HTTPException(400,"invalid_grant")
            db.execute("DELETE FROM auth_codes WHERE code_hash=?",(sha(code),))
            issued=new_tokens(db,client_id,row["scope"],row["resource"],owner_version)
        elif grant=="refresh_token":
            refresh=str(body.get("refresh_token") or "")
            row=db.execute("""SELECT * FROM tokens WHERE token_hash=? AND token_type='refresh'
                          AND client_id=? AND expires>?""",(sha(refresh),client_id,now)).fetchone()
            if not row:
                replay = db.execute("""SELECT family FROM used_refresh_tokens
                    WHERE token_hash=? AND client_id=? AND owner_version=? AND expires>?""",
                    (sha(refresh),client_id,owner_version,now)).fetchone()
                if replay:
                    with authorization_state() as state:
                        state.execute(
                            "INSERT OR IGNORE INTO authorization_state VALUES(?,?)",
                            ("family:" + replay["family"], str(now)),
                        )
                raise HTTPException(400,"invalid_grant")
            if row["owner_version"] != owner_version or not row["family"] or is_revoked(client_id, row["family"]):
                raise HTTPException(400,"invalid_grant")
            db.execute("DELETE FROM tokens WHERE token_hash=?",(sha(refresh),))
            db.execute("INSERT INTO used_refresh_tokens VALUES(?,?,?,?,?)",
                       (sha(refresh),client_id,row["family"],owner_version,row["expires"]))
            issued=new_tokens(db,client_id,row["scope"],row["resource"],owner_version,row["family"])
        else: raise HTTPException(400,"unsupported_grant_type")
        db.execute("DELETE FROM tokens WHERE expires<?",(now,))
        db.execute("DELETE FROM used_refresh_tokens WHERE expires<?",(now,))
    return JSONResponse(issued,headers={"Cache-Control":"no-store","Pragma":"no-cache"})

def _valid_access_row(token: str):
    if not token:
        return None
    with store() as db:
        row=db.execute("""SELECT * FROM tokens WHERE token_hash=? AND token_type='access'
                   AND resource=? AND expires>?""",(sha(token),RESOURCE,int(time.time()))).fetchone()
    if (not row or not row["owner_version"] or row["owner_version"] != owner_credential_version()
            or is_revoked(row["client_id"], row["family"] or "")):
        return None
    return row


def access_scopes(token: str) -> frozenset[str] | None:
    row = _valid_access_row(token)
    return None if row is None else frozenset(row["scope"].split())


def access_identity(token: str) -> tuple[frozenset[str], str] | None:
    """Return the granted scopes and the stable principal behind this token.

    The principal is the OAuth client id, not the individual access token, so
    a token refresh keeps the ability to undo the client's own operations.
    """
    row = _valid_access_row(token)
    if row is None:
        return None
    return frozenset(row["scope"].split()), "client:" + row["client_id"]


def verify_access_token(token:str,scope:str|None=None)->bool:
    scopes = access_scopes(token)
    return scopes is not None and (scope is None or scope in scopes)


def authorized_clients():
    with store() as db:
        rows = db.execute("""SELECT client_id,client_name,authorized_at FROM clients
                          WHERE authorized_at IS NOT NULL ORDER BY authorized_at DESC""").fetchall()
    return [dict(row) for row in rows if not is_revoked(row["client_id"])]


def revoke_client(client_id: str) -> None:
    with store() as db:
        if not db.execute("SELECT 1 FROM clients WHERE client_id=? AND authorized_at IS NOT NULL",(client_id,)).fetchone():
            raise HTTPException(404, "Connector not found")
        with authorization_state() as state:
            state.execute("INSERT OR IGNORE INTO authorization_state VALUES(?,?)", ("client:" + client_id, str(int(time.time()))))
        for table in ("pending", "auth_codes", "tokens", "clients"):
            db.execute(f"DELETE FROM {table} WHERE client_id=?",(client_id,))
