"""`POST /v1/events` — `docs/SPEC.md` §3.2, §3.4 and §10."""

from typing import Annotated

from fastapi import APIRouter, Depends, Response, status
from sqlalchemy.orm import Session

from core.db import get_session
from core.deps import AuthenticatedDevice
from core.ratelimit import enforce_account_limit
from schemas.event import EventsRequest
from services import events

router = APIRouter(tags=["events"])

EVENT_LIMIT_PER_ACCOUNT = 30
EVENT_WINDOW_SECONDS = 60


@router.post("/events", status_code=status.HTTP_204_NO_CONTENT)
def ingest(
    payload: EventsRequest,
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> Response:
    enforce_account_limit(
        auth.account.id,
        "events",
        EVENT_LIMIT_PER_ACCOUNT,
        EVENT_WINDOW_SECONDS,
    )
    events.record_events(session, auth.account.id, payload)
    return Response(status_code=status.HTTP_204_NO_CONTENT)
