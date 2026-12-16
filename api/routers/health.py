from typing import Annotated

from fastapi import APIRouter, Depends
from fastapi.responses import JSONResponse
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session

from core.db import get_session
from core.errors import ErrorCode, envelope_response

router = APIRouter(tags=["health"])


@router.get("/health")
def health(session: Annotated[Session, Depends(get_session)]) -> JSONResponse:
    """Liveness plus a real round trip to MySQL — the scaffold's proof of wiring."""
    try:
        session.execute(text("select 1"))
    except SQLAlchemyError:
        # §3.1 admits no exceptions: every non-2xx in this API is an envelope, ops endpoints
        # included. The detail an operator wants lives in `message`, which is where detail
        # is allowed to be.
        return envelope_response(ErrorCode.SERVER_ERROR, "database unreachable", 503)
    return JSONResponse(status_code=200, content={"status": "ok", "database": "up"})
