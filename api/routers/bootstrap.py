"""`docs/SPEC.md` §3.3 — unauthenticated. These are the two calls a cold start makes."""

from typing import Annotated

from fastapi import APIRouter, Depends, Request
from sqlalchemy.orm import Session

from core.db import get_session
from core.ratelimit import enforce_ip_limit
from schemas.bootstrap import CreateRequest, CreateResponse, ProbeRequest, ProbeResponse
from services import identity

router = APIRouter(tags=["bootstrap"])

# §3.2. Account minting is the one unauthenticated write in the API, so it is the one that
# has to be capped.
CREATE_LIMIT_PER_IP = 5
CREATE_WINDOW_SECONDS = 3600

# **Not in §3.2's table.**
#
# Probe is unauthenticated and it answers a question about somebody else's data: given a
# device fingerprint it says whether a khata exists, how many customers it has, when it was
# last used, and the last four digits of the phone behind it (§4.3's masking is what keeps
# that from being worse). It writes nothing, so §3.2 gave it no limit — but a read that
# describes a stranger's business is worth a cap even when it costs the server nothing, and
# a caller sweeping SSAIDs is exactly the shape this endpoint is convenient for.
#
# Set well above a cold start's needs: §4.3 probes once per install, and the app retries it
# at most a handful of times on a flaky connection.
PROBE_LIMIT_PER_IP = 30
PROBE_WINDOW_SECONDS = 3600


@router.post("/bootstrap/probe", response_model=ProbeResponse)
def probe(
    payload: ProbeRequest,
    request: Request,
    session: Annotated[Session, Depends(get_session)],
) -> ProbeResponse:
    """Offer a restore, or don't. Never restores anything by itself (§4.3, I6)."""
    enforce_ip_limit(request, "bootstrap_probe", PROBE_LIMIT_PER_IP, PROBE_WINDOW_SECONDS)
    return identity.probe(session, payload)


@router.post("/bootstrap/create", response_model=CreateResponse, status_code=201)
def create(
    payload: CreateRequest,
    request: Request,
    session: Annotated[Session, Depends(get_session)],
) -> CreateResponse:
    """Mint or idempotently link an account, device token and empty shop — §4.2."""
    # An identical local-link retry creates no row. Counting it would turn a lost response
    # into a 429 before the handset can recover the token it already generated and persisted.
    if not identity.is_idempotent_create(session, payload):
        enforce_ip_limit(request, "bootstrap_create", CREATE_LIMIT_PER_IP, CREATE_WINDOW_SECONDS)
    ip = request.client.host if request.client else None
    return identity.create_account(session, payload, ip=ip)
