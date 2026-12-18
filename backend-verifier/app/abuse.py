"""Abuse protection as small ASGI middlewares: request body size cap and per-client POST rate limit.

Rejections carry the same stable `reason` field as other API errors (see schemas.ErrorBody).
"""

from collections import deque
from collections.abc import Callable

from starlette.datastructures import Headers
from starlette.responses import JSONResponse
from starlette.types import ASGIApp, Message, Receive, Scope, Send


def _reject(status: int, reason: str, detail: str, headers: dict[str, str] | None = None) -> JSONResponse:
    return JSONResponse({"detail": detail, "reason": reason}, status_code=status, headers=headers)


class BodyLimitMiddleware:
    """413 REQUEST_TOO_LARGE when the declared or actually streamed body exceeds max_bytes."""

    def __init__(self, app: ASGIApp, max_bytes: int) -> None:
        self.app = app
        self.max_bytes = max_bytes

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        response = _reject(413, "REQUEST_TOO_LARGE", f"request body exceeds {self.max_bytes} bytes")
        declared = Headers(scope=scope).get("content-length", "")
        if declared.isdigit() and int(declared) > self.max_bytes:
            return await response(scope, receive, send)

        received = 0
        rejected = False

        async def counting_receive() -> Message:
            nonlocal received, rejected
            message = await receive()
            if message["type"] == "http.request":
                received += len(message.get("body", b""))
                if received > self.max_bytes and not rejected:
                    # Streamed (chunked) body: answer now and tell the app the client is gone, so the
                    # framework cannot turn an exception here into a different status.
                    rejected = True
                    await response(scope, receive, send)
                if rejected:
                    return {"type": "http.disconnect"}
            return message

        async def guarded_send(message: Message) -> None:
            if not rejected:
                await send(message)

        await self.app(scope, counting_receive, guarded_send)


class RateLimitMiddleware:
    """Sliding-window limit on POST requests per client IP: 429 RATE_LIMITED with Retry-After.

    In-memory and per process, which suits the single-process prototype. The client IP is the socket peer;
    X-Forwarded-For is deliberately ignored because it is client-controlled.
    """

    def __init__(self, app: ASGIApp, limit: int, window_seconds: int, clock: Callable[[], float]) -> None:
        self.app = app
        self.limit = limit
        self.window = window_seconds
        self.clock = clock
        self._hits: dict[str, deque[float]] = {}

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or scope["method"] != "POST" or self.limit <= 0:
            return await self.app(scope, receive, send)
        now = self.clock()
        client = scope.get("client")
        key = client[0] if client else "unknown"
        hits = self._hits.setdefault(key, deque())
        while hits and hits[0] <= now - self.window:
            hits.popleft()
        if len(hits) >= self.limit:
            retry_after = max(1, int(hits[0] + self.window - now) + 1)
            response = _reject(
                429, "RATE_LIMITED", "too many requests; retry later", {"Retry-After": str(retry_after)}
            )
            return await response(scope, receive, send)
        hits.append(now)
        if len(self._hits) > 1024:  # drop clients whose window has fully passed
            self._hits = {ip: q for ip, q in self._hits.items() if q and q[-1] > now - self.window}
        await self.app(scope, receive, send)
