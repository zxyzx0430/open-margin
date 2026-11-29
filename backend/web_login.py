"""Session authentication for the private finance dashboard.

Verify directly against the existing Wallos account. Browser receives a short-lived,
HttpOnly session cookie, never the administrator API secret.
"""
from __future__ import annotations
import hashlib
import secrets
import time
from pathlib import Path
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel, Field

from oauth_support import authorized_clients, owner_credential_version, revoke_client, verify_owner_login
from config import PUBLIC_BASE, PUBLIC_ORIGIN, URL_PREFIX

router = APIRouter()
COOKIE_NAME = "personal_finance_session"
SESSION_DURATION = 8 * 3600

class LoginRequest(BaseModel):
    username: str = Field(min_length=1,max_length=100)
    password: str = Field(min_length=1,max_length=200)

def origin_ok(request: Request) -> bool:
    origin = request.headers.get("origin","")
    referer = request.headers.get("referer","")
    if origin:
        return origin == PUBLIC_ORIGIN
    return referer.startswith(PUBLIC_BASE + "/")

def valid_session(value: str | None) -> bool:
    if not value or len(value)<35: return False
    from app import db_connection
    digest=hashlib.sha256(value.encode()).hexdigest()
    with db_connection() as db:
        row=db.execute("SELECT expires_at,owner_version FROM browser_sessions WHERE token_hash=?",(digest,)).fetchone()
    return bool(row and row["owner_version"] and row["expires_at"]>int(time.time())
                and row["owner_version"] == owner_credential_version())

@router.post("/auth/login")
def login(req: LoginRequest, request: Request):
    if not origin_ok(request):
        raise HTTPException(403,"Origin not allowed")
    owner_version = verify_owner_login(request, req.username, req.password)
    if not owner_version:
        raise HTTPException(401,"Wallos 用户名或密码错误")
    from app import db_connection
    session_id=secrets.token_urlsafe(40)
    with db_connection() as db:
        db.execute("DELETE FROM browser_sessions WHERE expires_at<?",(int(time.time()),))
        db.execute("INSERT INTO browser_sessions VALUES (?,?,?)",
          (hashlib.sha256(session_id.encode()).hexdigest(), int(time.time())+SESSION_DURATION, owner_version))
    response=JSONResponse({"ok":True})
    response.set_cookie(COOKIE_NAME,session_id,path=URL_PREFIX or "/",secure=True,
                        httponly=True,samesite="strict",max_age=SESSION_DURATION)
    response.headers["Cache-Control"]="no-store"
    return response

@router.post("/auth/logout")
def logout(request: Request):
    if not origin_ok(request):
        raise HTTPException(403,"Origin not allowed")
    old=request.cookies.get(COOKIE_NAME)
    if old:
        from app import db_connection
        with db_connection() as db:
            db.execute("DELETE FROM browser_sessions WHERE token_hash=?",
                       (hashlib.sha256(old.encode()).hexdigest(),))
    resp=JSONResponse({"ok":True})
    resp.delete_cookie(COOKIE_NAME,path=URL_PREFIX or "/")
    return resp

@router.get("/auth/status")
def status(request: Request):
    return JSONResponse({"authenticated":valid_session(request.cookies.get(COOKIE_NAME))},
                        headers={"Cache-Control":"no-store"})


@router.get("/auth/connections", include_in_schema=False)
def connections_page():
    return FileResponse(Path(__file__).with_name("connections.html"), headers={
        "Cache-Control": "no-store",
        "Content-Security-Policy": "default-src 'none'; connect-src 'self'; script-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'",
    })


@router.get("/auth/connections.js", include_in_schema=False)
def connections_script():
    return FileResponse(Path(__file__).with_name("connections.js"))


@router.get("/auth/oauth-clients")
def connections(request: Request):
    from app import admin_auth
    admin_auth(request, request.headers.get("x-admin-token"))
    return JSONResponse({"items": authorized_clients()}, headers={"Cache-Control": "no-store"})


@router.delete("/auth/oauth-clients/{client_id}")
def delete_connection(client_id: str, request: Request):
    from app import admin_auth
    admin_auth(request, request.headers.get("x-admin-token"))
    revoke_client(client_id)
    return JSONResponse({"ok": True}, headers={"Cache-Control": "no-store"})
