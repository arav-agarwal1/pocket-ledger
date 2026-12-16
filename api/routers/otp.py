"""`docs/SPEC.md` §3.3 and §5.

`otp/send` is unauthenticated. **`otp/verify` takes an optional bearer** — the second endpoint
in the API to do so, after `session/claim`, and for a related reason: §5 branches on which
khata is on this handset *now*, and only a token can say.
"""

from typing import Annotated

from fastapi import APIRouter, Depends, Request
from sqlalchemy.orm import Session

from core.db import get_session
from core.deps import OptionalBearer
from core.ratelimit import enforce_ip_limit
from schemas.otp import SendRequest, SendResponse, VerifyRequest, VerifyResponse
from services import otp

router = APIRouter(tags=["otp"])

# **Not in §3.2's table.**
#
# §3.2 gives verify one limit — five attempts per challenge, in `otp_challenge.attempts` —
# and that is the right rule for guessing *a* code. It says nothing about guessing across
# challenges: a caller who tries five codes against a challenge id he invented, then five
# against the next, is never counted by a column that belongs to a row he does not have.
#
# The IP cap is what bounds that sweep. Deliberately loose — a merchant mistyping a code
# three times, resending, and mistyping again is well inside it, and the challenge's own five
# attempts is still what stops an attack on a code that actually exists.
VERIFY_LIMIT_PER_IP = 30
VERIFY_WINDOW_SECONDS = 900


@router.post("/otp/send", response_model=SendResponse)
def send(
    payload: SendRequest,
    request: Request,
    session: Annotated[Session, Depends(get_session)],
) -> SendResponse:
    """Issue a challenge and put six digits on a handset — §5.

    The IP limit is applied here rather than inside the service because it is the one half of
    §3.2's send limit that has nothing to do with the phone being asked about, and it must run
    first: a caller sweeping numbers to find which ones have khatas is stopped by the address
    he is sweeping from, not by the numbers he is sweeping.
    """
    enforce_ip_limit(request, "otp_send", otp.SEND_LIMIT_PER_IP, otp.SEND_WINDOW_SECONDS_PER_IP)
    return otp.send_otp(session, payload)


@router.post("/otp/verify", response_model=VerifyResponse)
def verify(
    payload: VerifyRequest,
    request: Request,
    bearer: OptionalBearer,
    session: Annotated[Session, Depends(get_session)],
) -> VerifyResponse:
    """§5's sign-in algorithm, and the two change-number halves.

    Two limits, and they do different jobs. §3.2's — *"5 attempts per challenge, then the
    challenge is dead"* — lives in `otp_challenge.attempts`, a column §2 put there for it, and
    it stops an attack on one live code. The IP cap above it stops a sweep across challenge
    ids that no per-challenge counter can see; it is an addition to §3.2.
    """
    enforce_ip_limit(request, "otp_verify", VERIFY_LIMIT_PER_IP, VERIFY_WINDOW_SECONDS)
    return otp.verify_otp(session, payload, bearer)
