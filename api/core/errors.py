"""The error envelope from `docs/SPEC.md` §3.1.

    { "error": { "code": "token_rotated", "message": "device superseded", "retry_after": 600 } }

Every non-2xx response in the API has this shape, including the ones FastAPI would
otherwise render itself. `code` is the contract: the app maps it to a string resource.
**`message` is never shown to a merchant** — it is for logs, and it is the only place
internal detail is allowed to appear.
"""

import logging
from enum import StrEnum
from typing import Any

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

logger = logging.getLogger(__name__)


class ErrorCode(StrEnum):
    """Complete for v1 — the left-hand column of §3.1. No code exists outside this set."""

    VALIDATION_FAILED = "validation_failed"
    TOKEN_INVALID = "token_invalid"
    TOKEN_ROTATED = "token_rotated"
    TOKEN_REVOKED = "token_revoked"
    ACCOUNT_DELETED = "account_deleted"
    NOT_FOUND = "not_found"
    # Narrower than NOT_FOUND, and deliberately its own code: the app shows
    # `error_phone_not_found` rather than `error_generic`, which is the difference between
    # telling a merchant what went wrong and telling him nothing.
    # Every other 404 keeps NOT_FOUND.
    PHONE_NOT_FOUND = "phone_not_found"
    PHONE_IN_USE = "phone_in_use"
    SYNC_CONFLICT = "sync_conflict"
    PHOTO_TOO_LARGE = "photo_too_large"
    RATE_LIMITED = "rate_limited"
    ROTATION_FLAP = "rotation_flap"
    SERVER_ERROR = "server_error"


# §3.1's HTTP column. Pairing status to code here rather than at each call site is what
# stops a `token_rotated` going out as a 403 one day and a 401 the next — the app branches
# on both, so a drifting pair is a silent client bug.
STATUS_BY_CODE: dict[ErrorCode, int] = {
    ErrorCode.VALIDATION_FAILED: 400,
    ErrorCode.TOKEN_INVALID: 401,
    ErrorCode.TOKEN_ROTATED: 401,
    ErrorCode.TOKEN_REVOKED: 401,
    ErrorCode.ACCOUNT_DELETED: 401,
    ErrorCode.NOT_FOUND: 404,
    ErrorCode.PHONE_NOT_FOUND: 404,
    ErrorCode.PHONE_IN_USE: 409,
    ErrorCode.SYNC_CONFLICT: 409,
    ErrorCode.PHOTO_TOO_LARGE: 413,
    ErrorCode.RATE_LIMITED: 429,
    ErrorCode.ROTATION_FLAP: 429,
    ErrorCode.SERVER_ERROR: 500,
}

# Anything raised as a bare HTTPException, or produced by Starlette itself (404 on an
# unrouted path, 405 on a wrong method), still leaves as an envelope.
_CODE_BY_STATUS: dict[int, ErrorCode] = {
    400: ErrorCode.VALIDATION_FAILED,
    401: ErrorCode.TOKEN_INVALID,
    404: ErrorCode.NOT_FOUND,
    409: ErrorCode.SYNC_CONFLICT,
    413: ErrorCode.PHOTO_TOO_LARGE,
    429: ErrorCode.RATE_LIMITED,
}


class ApiError(Exception):
    """Raise this, never HTTPException, so the envelope and the status stay paired."""

    def __init__(
        self,
        code: ErrorCode,
        message: str,
        retry_after: int | None = None,
        status_code: int | None = None,
    ) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.retry_after = retry_after
        # Overridable only where §3.1 gives a family rather than a number — 5xx.
        self.status_code = status_code if status_code is not None else STATUS_BY_CODE[code]


def envelope_response(
    code: ErrorCode, message: str, status_code: int, retry_after: int | None = None
) -> JSONResponse:
    error: dict[str, Any] = {"code": code.value, "message": message}
    headers = None
    if retry_after is not None:
        error["retry_after"] = retry_after
        # Body and header both, so a proxy or an HTTP client that honours Retry-After
        # behaves the same as the app, which reads the body (§3.1).
        headers = {"Retry-After": str(retry_after)}
    return JSONResponse(status_code=status_code, content={"error": error}, headers=headers)


async def _handle_api_error(request: Request, exc: ApiError) -> JSONResponse:
    return envelope_response(exc.code, exc.message, exc.status_code, exc.retry_after)


async def _handle_validation_error(request: Request, exc: RequestValidationError) -> JSONResponse:
    # FastAPI's default here is a 422 with its own body shape. §3.1 has neither, so the
    # response is rebuilt as a 400 `validation_failed`.
    #
    # The failing field lands in `message`, which the app must not display. §3.1's envelope
    # has no field slot, and adding one is a spec change — so the field-level errors the app
    # shows from strings.xml are driven by client-side validation, not by this response.
    first = exc.errors()[0] if exc.errors() else None
    detail = ".".join(str(part) for part in first["loc"]) if first else "request body"
    message = f"{detail}: {first['msg']}" if first else "malformed request"
    return envelope_response(ErrorCode.VALIDATION_FAILED, message, 400)


async def _handle_http_exception(request: Request, exc: StarletteHTTPException) -> JSONResponse:
    code = _CODE_BY_STATUS.get(exc.status_code, ErrorCode.SERVER_ERROR)
    return envelope_response(code, str(exc.detail), exc.status_code)


async def _handle_unexpected(request: Request, exc: Exception) -> JSONResponse:
    # The traceback goes to the log and nowhere near the response — §3.1 and docs/CONVENTIONS.md.
    logger.exception("unhandled error on %s %s", request.method, request.url.path)
    return envelope_response(ErrorCode.SERVER_ERROR, "unhandled server error", 500)


def register_error_handlers(app: FastAPI) -> None:
    app.add_exception_handler(ApiError, _handle_api_error)
    app.add_exception_handler(RequestValidationError, _handle_validation_error)
    app.add_exception_handler(StarletteHTTPException, _handle_http_exception)
    app.add_exception_handler(Exception, _handle_unexpected)
