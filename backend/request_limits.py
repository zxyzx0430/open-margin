"""Bound small authentication requests before application-level parsing."""

from fastapi import HTTPException, Request
from starlette.requests import ClientDisconnect
from starlette.responses import JSONResponse


async def read_bounded_body(request: Request, maximum: int) -> bytes:
    body = bytearray()
    try:
        async for chunk in request.stream():
            if len(body) + len(chunk) > maximum:
                raise HTTPException(413, "Request body too large")
            body.extend(chunk)
    except ClientDisconnect:
        raise HTTPException(400, "Request body was interrupted") from None
    return bytes(body)


def replay_body(body, receive):
    first = True

    async def replay():
        nonlocal first
        if first:
            first = False
            return {"type": "http.request", "body": body, "more_body": False}
        return await receive()

    return replay


class LimitOAuthRequests:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and scope["method"] == "POST":
            path = scope["path"].removeprefix(scope.get("root_path", "")).rstrip("/")
            if path in {"/oauth/authorize", "/oauth/token", "/oauth/register", "/auth/login"}:
                request = Request(scope, receive)
                try:
                    body = await read_bounded_body(request, 16 * 1024)
                except HTTPException as exc:
                    response = JSONResponse(
                        {"detail": exc.detail}, status_code=exc.status_code,
                        headers={"Cache-Control": "no-store"},
                    )
                    return await response(scope, receive, send)
                receive = replay_body(body, receive)
        return await self.app(scope, receive, send)
