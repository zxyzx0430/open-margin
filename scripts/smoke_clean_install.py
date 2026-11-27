#!/usr/bin/env python3
"""Clean-room smoke simulation. Only talks to 127.0.0.1 staging ports and
uses throwaway credentials. Do NOT point this at production.
"""
from pathlib import Path
import requests, secrets, uuid, re, hashlib, base64
from urllib.parse import parse_qs, urlparse
from datetime import datetime
from zoneinfo import ZoneInfo

HOME=Path(__file__).resolve().parent.parent
# Do not allow this synthetic-transaction integration test to touch production.
local_env={}
for line in (HOME/".env").read_text().splitlines():
    if "=" in line and not line.lstrip().startswith("#"):
        key,val=line.split("=",1)
        local_env[key.strip()]=val.strip()
api_port=int(local_env.get("FINANCE_API_PORT","8767"))
wallos_port=int(local_env.get("WALLOS_PORT","18082"))
# Never run a destructive synthetic-data smoke test against standard production ports.
assert 1024<=api_port<=65535 and 1024<=wallos_port<=65535, "Invalid staging ports"
assert api_port not in (8767,18082) and wallos_port not in (8767,18082), "Staging-only ports required"
assert api_port!=wallos_port
assert "FINANCE_PUBLIC_URL=https://finance.example.com/finance" in (HOME/"secrets/backend.env").read_text(), "Example-domain staging required"
cfg={}
for line in (HOME/"secrets/backend.env").read_text().splitlines():
    if "=" in line:
        a,b=line.split("=",1)
        cfg[a]=b
finance=f"http://127.0.0.1:{api_port}"
wallos=f"http://127.0.0.1:{wallos_port}"
assert "127.0.0.1" in finance and "127.0.0.1" in wallos
owner="test-owner-"+secrets.token_hex(3)
passphrase=secrets.token_urlsafe(25)
session=requests.Session()
def log(msg): print("CHECK",msg,flush=True)
def check(c,msg):
    if not c: raise AssertionError(msg)
    log(msg)
r=session.get(wallos+"/registration.php",timeout=20,allow_redirects=False)
check(r.status_code==200, "First Wallos registration page loads")
data={"username":owner,"firstname":"Test","lastname":"Owner",
      "email":"test+"+secrets.token_hex(4)+"@example.com",
      "password":passphrase,"confirm_password":passphrase,
      "main_currency":"CNY","language":"en_US"}
r=session.post(wallos+"/registration.php",data=data,allow_redirects=False,timeout=20)
print("REGISTRATION_RESULT",r.status_code,r.headers.get("Location","")[:90],flush=True)
check(r.status_code in (301,302,303) and "login.php" in r.headers.get("Location",""),
      "New Wallos owner registered using original HTTP form")
r=session.get(wallos+"/login.php",timeout=20)
check(r.status_code==200,"Wallos login screen loads")
r=session.post(wallos+"/login.php",data={"username":owner,"password":passphrase},
               allow_redirects=False,timeout=20)
print("LOGIN_RESULT",r.status_code,r.headers.get("Location","")[:90],flush=True)
check(r.status_code in (301,302,303),"Wallos login redirect succeeds")
anon=requests.get(wallos+"/expenses.php",allow_redirects=False,timeout=20)
check(anon.status_code in (301,302,303,401,403),"Anonymous daily ledger not accessible")
r=session.get(wallos+"/expenses.php?month=2026-10",timeout=25)
print("EXPENSES_PAGE",r.status_code,r.url,len(r.content),flush=True)
check(r.status_code==200 and "日常消费" in r.text,"Authenticated native daily spending page renders")

# Use the same device batching API an Android WorkManager task calls.
event={
    "event_id":"android:demo-"+secrets.token_hex(5)+":1",
    "timestamp_ms":int(datetime(2026,10,9,18,0,tzinfo=ZoneInfo("Asia/Shanghai")).timestamp()*1000),
    "amount_cents":1881,"currency":"CNY","direction":"EXPENSE","source":"WECHAT",
    "category":"FOOD","merchant":"Demo Merchant"
}
headers={"X-Device-Token":cfg["FINANCE_DEVICE_TOKEN"]}
invalid=requests.post(finance+"/api/v1/transactions/batch",json={"events":[event]},
                        headers={"X-Device-Token":"wrong"},timeout=12)
check(invalid.status_code==401,"Wrong device upload token denied")
res=requests.post(finance+"/api/v1/transactions/batch",json={"events":[event]},
                  headers=headers,timeout=12)
print("UPLOAD_STATUS",res.status_code,res.json(),flush=True)
check(res.status_code==200 and res.json()["inserted"]==1,"Android-style upload persisted")
res=requests.post(finance+"/api/v1/transactions/batch",json={"events":[event]},
                  headers=headers,timeout=12)
check(res.status_code==200 and res.json()["already_present"]==1,"Duplicate notification upload idempotent")
r=session.get(wallos+"/expenses.php?month=2026-10",timeout=25)
check(r.status_code==200 and "18.81" in r.text,"Wallos renders exact 18.81 yuan from Android")

# Native PHP transaction creation with its per-session CSRF.
m=re.search(r'name=["\']csrf["\'][^>]*value=["\']([^"\']+)',r.text,re.I)
if not m:
    m=re.search(r'value=["\']([^"\']+)["\'][^>]*name=["\']csrf',r.text,re.I)
check(m is not None,"Native Wallos ledger CSRF present")
csrf=m.group(1)
idmatch=re.search(r'name=["\']request_id["\'][^>]*value=["\']([^"\']+)',r.text,re.I)
if not idmatch:
    idmatch=re.search(r'value=["\']([^"\']+)["\'][^>]*name=["\']request_id',r.text,re.I)
request_id=idmatch.group(1) if idmatch else str(uuid.uuid4())
form={"csrf":csrf,"month":"2026-10","action":"add","amount":"12.34",
      "spent_at":"2026-10-09T18:01","request_id":request_id,"merchant":"Form demo",
      "currency":"CNY","direction":"EXPENSE","category":"FOOD"}
r=session.post(wallos+"/expenses-action.php",data=form,allow_redirects=False,timeout=22)
print("PHP_MANUAL_STATUS",r.status_code,r.headers.get("Location",""),flush=True)
check(r.status_code==303 and "notice=added" in r.headers.get("Location",""),
      "Native PHP manual expense saved")
r=session.get(wallos+"/expenses.php?month=2026-10",timeout=25)
check("12.34" in r.text,"Manually added transaction visible")
# The old subscription-to-payment reconciliation page is deliberately retired.
# Verify the integrated native Wallos statistics/calendar and v2 two-way changes.
for native in ("stats.php","calendar.php"):
    view=session.get(wallos+"/"+native+"?finance_month=2026-10",timeout=25)
    check(view.status_code==200 and "finance" in view.text.lower(),
          "Native "+native+" remains available")
for private_path in ("/db/wallos.db", "/db/wallos.db-wal", "/db/wallos.db-shm",
                     "/api/subscriptions/get_ical_feed.php"):
    check(requests.get(wallos+private_path, timeout=12).status_code==404,
          "Private Wallos URL denied: "+private_path)
calendar_csrf=re.search(r'data-feed-csrf="([^"]+)"',view.text)
check(calendar_csrf is not None,"Calendar feed settings have owner CSRF")
calendar_action=wallos+"/calendar-feed-token.php"
denied=session.post(calendar_action,json={"action":"create"},timeout=12)
check(denied.status_code==403,"Calendar token creation requires CSRF")
created_feed=session.post(calendar_action,
    json={"action":"create","csrf":calendar_csrf.group(1)},timeout=12)
check(created_feed.status_code==200,"Owner creates a dedicated calendar credential")
feed_token=created_feed.json()["token"]
calendar_feed=wallos+"/calendar-feed.php"
ical=requests.get(calendar_feed,params={"token":feed_token},timeout=12)
check(ical.status_code==200 and "text/calendar" in ical.headers["Content-Type"]
      and ical.text.startswith("BEGIN:VCALENDAR"),"Calendar client can read the ICS feed")
revoked=session.post(calendar_action,
    json={"action":"revoke","csrf":calendar_csrf.group(1)},timeout=12)
check(revoked.status_code==200 and requests.get(calendar_feed,params={"token":feed_token},timeout=12).status_code==404,
      "Revoked calendar credential can no longer fetch events")
syncurl=finance+"/api/v2/sync"
denied=requests.get(syncurl+"/changes",timeout=12)
check(denied.status_code==401,"Device sync pull denies anonymous access")
feed=requests.get(syncurl+"/changes",params={"since":0,"limit":100},
                  headers=headers,timeout=12)
check(feed.status_code==200 and len(feed.json()["items"])>=1,
      "Server-to-phone feed includes existing expenses")
# Use an independent synthetic item; do not mutate demo payment used for CSV assertions.
seed_event="android:smoke-sync:example"
sync_record={
    "timestamp_ms":event["timestamp_ms"],"amount_cents":2650,"currency":"CNY",
    "direction":"EXPENSE","source":"WECHAT","category":"FOOD","merchant":"Sync demo"
}
def mutate(op_id,revision,action,record=sync_record):
    op={"mutation_id":op_id,"event_id":seed_event,"base_revision":revision,
        "action":action}
    if action=="upsert":op["record"]=record
    ans=requests.post(syncurl+"/push",headers=headers,json={"operations":[op]},timeout=12)
    check(ans.status_code==200,"Bidirectional "+action+" request accepted")
    return ans.json()["results"][0]
created=mutate("smoke-sync-create-001",0,"upsert")
check(created["status"]=="applied","Phone-created transaction stored with revision")
replay=mutate("smoke-sync-create-001",0,"upsert")
check(replay["revision"]==created["revision"],"Mutation retries are idempotent")
manual_ledger=requests.post(finance+"/api/v1/wallos-ledger/manual",
    json={"idempotency_key":str(uuid.uuid4()),"timestamp_ms":event["timestamp_ms"],
          "amount_cents":100,"currency":"CNY","direction":"EXPENSE",
          "category":"OTHER","merchant":"Remote simulated edit"},
    headers={"X-Wallos-Ledger-Token":cfg["FINANCE_WALLOS_LEDGER_TOKEN"]},timeout=12)
check(manual_ledger.status_code==200,"Server-side Wallos entry creation")
changes=requests.get(syncurl+"/changes",params={"since":created["revision"]},
                     headers=headers,timeout=12)
check(changes.status_code==200 and len(changes.json()["items"])>=1,
      "Server-native changes appear in Android download stream")
removed=mutate("smoke-sync-delete-002",created["revision"],"delete")
check(removed["status"]=="applied","Phone deletion recorded with tombstone")
retry_old=requests.post(finance+"/api/v1/transactions/batch",
   headers=headers,json={"events":[{**sync_record,"event_id":seed_event}]},timeout=12)
check(retry_old.status_code==200 and retry_old.json()["inserted"]==0,
      "Old offline phone replay cannot resurrect tombstoned transaction")

subscription={"sync_uuid":"smoke-subscription-"+uuid.uuid4().hex,
    "name":"Offline sync fixture","amount_cents":958,"currency":"CNY","cadence":"monthly",
    "next_due_ms":event["timestamp_ms"],"updated_at_ms":event["timestamp_ms"],
    "active":False,"note":"Synthetic note"}
def send_subscription(item):
    return requests.post(syncurl+"/subscriptions/push",headers=headers,
        json={"protocol_version":2,"items":[item]},timeout=25)

created_subscription=send_subscription(subscription)
check(created_subscription.status_code==200,
      "Wallos accepts a phone-created subscription (HTTP "+str(created_subscription.status_code)+")")
first=created_subscription.json()["results"][0]
check(first["status"]=="created" and first["revision"]>0,"Wallos returns a subscription revision")
replayed=send_subscription(subscription)
check(replayed.status_code==200 and replayed.json()["results"][0]["wallos_id"]==first["wallos_id"]
      and len(replayed.json()["items"])==1,"Retry keeps one Wallos subscription")
latest={**subscription,"wallos_id":first["wallos_id"],"base_revision":first["revision"],
        "updated_at_ms":event["timestamp_ms"]+1000,"note":"Updated synthetic note"}
updated=send_subscription(latest)
check(updated.status_code==200 and updated.json()["results"][0]["status"]=="updated"
      and updated.json()["items"][0]["note"]=="Updated synthetic note"
      and not updated.json()["items"][0]["active"],"Wallos preserves note and disabled state")
stale=send_subscription({**latest,"note":"Stale offline edit"})
check(stale.status_code==200 and stale.json()["results"][0]["status"]=="conflict",
      "Stale subscription edit is surfaced for confirmation")

# Export and PHP budget save test, both same Wallos login.
export=session.get(wallos+"/expenses-export.php?month=2026-10",timeout=25)
print("EXPORT_RESULT",export.status_code,export.headers.get("Content-Type","")[:55],len(export.content),flush=True)
check(export.status_code==200 and "text/csv" in export.headers.get("Content-Type",""),
      "Authenticated CSV export works")
check("Demo Merchant" in export.text and "Form demo" in export.text,
      "CSV contains both Android and manually entered transactions")
form={"csrf":csrf,"month":"2026-10","action":"budget","budget_amount":"500.00"}
r=session.post(wallos+"/expenses-action.php",data=form,allow_redirects=False,timeout=22)
check(r.status_code==303 and "notice=budget" in r.headers.get("Location",""),
      "Native PHP monthly budget saved")

# OAuth: dynamic client registration, PKCE, owner consent.
uri="https://chatgpt.com/oauth/example/callback"
r=requests.post(finance+"/oauth/register",
    json={"client_name":"Smoke test","redirect_uris":[uri],"token_endpoint_auth_method":"none"},
    timeout=12)
check(r.status_code==201,"OAuth DCR registers sample ChatGPT client")
client=r.json()["client_id"]
verifier="a"*43
challenge=base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
parameters={"client_id":client,"redirect_uri":uri,"response_type":"code",
            "code_challenge_method":"S256","code_challenge":challenge,
            "scope":"finance:read","state":"test-state",
            "resource":"https://finance.example.com/finance/mcp/"}
r=requests.get(finance+"/oauth/authorize",params=parameters,timeout=15)
check(r.status_code==200,"OAuth consent screen loads")
match=re.search(r'name="request_id" value="([^"]+)"',r.text)
check(match is not None,"OAuth one-time request stored")
r=requests.post(finance+"/oauth/authorize",
    data={"request_id":match.group(1),"username":owner,"password":passphrase},
    allow_redirects=False,timeout=15)
check(r.status_code==303 and urlparse(r.headers.get("Location","")).hostname=="chatgpt.com",
      "Owner authenticates and authorizes using Wallos credentials")
qs=parse_qs(urlparse(r.headers["Location"]).query)
code=qs["code"][0]
r=requests.post(finance+"/oauth/token",
  data={"grant_type":"authorization_code","client_id":client,
        "redirect_uri":uri,"code_verifier":verifier,"code":code},timeout=15)
check(r.status_code==200 and bool(r.json().get("access_token")),
      "OAuth PKCE returns valid short-lived access token")
token=r.json()["access_token"]
r=requests.get(finance+"/.well-known/oauth-protected-resource",timeout=12)
check(r.status_code==200 and "authorization_servers" in r.json(),
      "OAuth discovery metadata available")
r=requests.post(finance+"/mcp/",json={"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}},
   headers={"Authorization":"Bearer "+token,"Accept":"application/json, text/event-stream",
            "Content-Type":"application/json","MCP-Protocol-Version":"2025-06-18"},timeout=20)
print("MCP_RESULT",r.status_code,r.text[:220],flush=True)
check(r.status_code==200,"OAuth token grants access to MCP tools")
r=requests.post(finance+"/mcp/",json={"jsonrpc":"2.0","id":2,"method":"tools/call",
      "params":{"name":"add_subscription","arguments":{"name":"Read only check","amount_cents":10,
      "currency":"CNY","cadence":"monthly","next_due_ms":1791511200000}}},
   headers={"Authorization":"Bearer "+token,"Accept":"application/json, text/event-stream",
            "Content-Type":"application/json","MCP-Protocol-Version":"2025-06-18"},timeout=20)
check(r.status_code==403,"Read-only OAuth scope denies write MCP tool")
log("ALL_STAGING_INTEGRATION_CHECKS_PASSED")
