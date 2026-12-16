"""`docs/SPEC.md` §3.4.

`session/signout` is phase 8. Validate and claim are here, and claim is the one endpoint in
§3.4 whose bearer is optional — see `core/deps.optional_bearer`.
"""

from typing import Annotated

from fastapi import APIRouter, Depends
from sqlalchemy.orm import Session

from core.db import get_session
from core.deps import AuthenticatedDevice, OptionalBearer
from schemas.session import ClaimRequest, ClaimResponse, ValidateRequest, ValidateResponse
from services import identity

router = APIRouter(tags=["session"])


@router.post("/session/validate", response_model=ValidateResponse)
def validate(
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
    payload: ValidateRequest | None = None,
) -> ValidateResponse:
    """The first authenticated call of every cold start (§4.4).

    Its four failure codes are the whole of the cold-start decision tree: `token_rotated`
    offers a reclaim, the other three clear local storage and start over. The body is
    optional and a client that omits it never rotates — §3.4, as amended 2026-07-27.
    """
    return identity.validate_session(session, auth, payload)


@router.post("/session/claim", response_model=ClaimResponse)
def claim(
    payload: ClaimRequest,
    bearer: OptionalBearer,
    session: Annotated[Session, Depends(get_session)],
) -> ClaimResponse:
    """Move this khata onto this handset — §4.4, §4.5.

    Reached from two states and two credentials: ACTIVE_ELSEWHERE with a rotated token,
    RESTORE_PROMPT with no token at all. §3.2's "3 per account per hour, then
    `rotation_flap`" is enforced inside, off the `device` table, and it counts every
    rotation rather than every call to this endpoint.
    """
    return identity.claim_session(session, payload, bearer)
