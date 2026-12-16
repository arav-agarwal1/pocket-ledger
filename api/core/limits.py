"""A ceiling on the request body, applied before anything is routed or parsed.

Every per-field bound in `schemas/` runs *after* pydantic has a decoded body in memory, and
every rate limit in `core/ratelimit.py` counts requests rather than bytes. Neither stops one
caller from opening a connection and sending gigabytes at an endpoint that would have
rejected the contents — the cost is paid on the way in, and the 400 arrives too late to
matter.

So this sits in front of both, as raw ASGI rather than `BaseHTTPMiddleware`: that class reads
the body into memory to hand it on, which is the thing being defended against.

The cap is a transport-level ceiling and not a second copy of any rule in `schemas/`. It is
set well above the largest body the protocol defines — §9's 200 KB photo, base64-encoded —
so nothing an honest client sends can reach it and no per-endpoint exception is needed.
"""

from collections.abc import Awaitable, Callable
from typing import Any

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse

from core.errors import ErrorCode, envelope_response

# §9's photo is the largest body in the protocol: 200 KB of JPEG is ~273 KB of base64, plus
# its JSON envelope. 512 KB leaves that comfortable room and still refuses anything that
# could only be an attempt to spend the server's memory.
MAX_BODY_BYTES = 512 * 1024

Scope = dict[str, Any]
Receive = Callable[[], Awaitable[dict[str, Any]]]
Send = Callable[[dict[str, Any]], Awaitable[None]]


class MaxBodySizeMiddleware:
    """Refuse a request body over [max_bytes] with §3.1's envelope.

    **A body aimed at `POST /photos` leaves as `photo_too_large`, everything else as
    `validation_failed`.** That distinction is not cosmetic and it is not a guess: an
    over-cap photo is the one oversized body in this API a *merchant* can cause, and the app
    maps `photo_too_large` to a string that tells him so. `validation_failed` maps to a field
    error, which is the wrong thing to put on his screen for a photograph — the same
    reasoning `services.photos._decode` records, and which `test_photos.py` pins.

    So the code is chosen by the route the body was aimed at rather than by what it contains,
    because at this point nothing has read it. The two size checks stack rather than overlap:
    this one refuses a body too large to receive at all, `_decode` refuses a photograph
    larger than §9 allows, and both say `photo_too_large` to the same caller.
    """

    def __init__(self, app: Any, max_bytes: int = MAX_BODY_BYTES) -> None:
        self.app = app
        self.max_bytes = max_bytes

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        declared = _content_length(scope)
        if declared is not None and declared > self.max_bytes:
            # The cheap case, and the common one: an honest client sets Content-Length, so
            # the refusal costs one header read and not one byte of body.
            await self._refuse(scope, receive, send)
            return

        await self.app(scope, _counting(receive, self.max_bytes, is_photo_upload(scope)), send)

    async def _refuse(self, scope: Scope, receive: Receive, send: Send) -> None:
        code, status = _refusal_for(scope)
        response = envelope_response(
            code, f"request body exceeds the {self.max_bytes} byte limit", status
        )
        await response(scope, receive, send)


def is_photo_upload(scope: Scope) -> bool:
    """Matched on the raw path, because routing has not happened yet.

    `endswith` rather than an equality test on a built URL: `settings.api_prefix` puts the
    route under `/v1`, and a deployment that ever mounts the app under another prefix should
    not silently start returning the wrong code.
    """
    return scope.get("method") == "POST" and scope.get("path", "").endswith("/photos")


def _refusal_for(scope: Scope) -> tuple[ErrorCode, int]:
    if is_photo_upload(scope):
        return ErrorCode.PHOTO_TOO_LARGE, 413
    return ErrorCode.VALIDATION_FAILED, 400


def _content_length(scope: Scope) -> int | None:
    for name, value in scope.get("headers", []):
        if name == b"content-length":
            try:
                return int(value)
            except ValueError:
                # An unparseable Content-Length is not a size this can act on. The counting
                # wrapper below is what covers it.
                return None
    return None


def _counting(receive: Receive, max_bytes: int, photo_upload: bool) -> Receive:
    """Wrap `receive` so the body stops being read once it passes the cap.

    This is the backstop for a chunked request, which carries no Content-Length at all. The
    read is abandoned rather than allowed to finish: receiving the rest of a body already
    known to be over the cap is precisely the cost this exists to avoid.
    """
    total = 0

    async def counted() -> dict[str, Any]:
        nonlocal total
        message = await receive()
        if message["type"] == "http.request":
            total += len(message.get("body", b""))
            if total > max_bytes:
                raise BodyTooLarge(total, max_bytes, photo_upload)
        return message

    return counted


class BodyTooLarge(Exception):
    """Raised out of `receive` once a request with no declared length passes the cap."""

    def __init__(self, seen: int, limit: int, photo_upload: bool = False) -> None:
        super().__init__(f"request body exceeds the {limit} byte limit after {seen} bytes")
        self.seen = seen
        self.limit = limit
        # Carried on the exception because the handler is given a `Request` whose body it
        # must not touch — the whole point being that the body was never read.
        self.photo_upload = photo_upload


async def _handle_body_too_large(request: Request, exc: BodyTooLarge) -> JSONResponse:
    if exc.photo_upload:
        return envelope_response(ErrorCode.PHOTO_TOO_LARGE, str(exc), 413)
    return envelope_response(ErrorCode.VALIDATION_FAILED, str(exc), 400)


def register_body_size_limit(app: FastAPI, max_bytes: int = MAX_BODY_BYTES) -> None:
    """Both halves, so a caller cannot wire the middleware and forget the handler.

    Without the handler a chunked over-cap body leaves as `_handle_unexpected`'s 500, which
    is both the wrong code and a line in the log that reads like a bug in the server.
    """
    app.add_middleware(MaxBodySizeMiddleware, max_bytes=max_bytes)
    app.add_exception_handler(BodyTooLarge, _handle_body_too_large)  # type: ignore[arg-type]
