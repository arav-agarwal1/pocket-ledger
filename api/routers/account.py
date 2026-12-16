"""`docs/SPEC.md` §3.4's account endpoints.

Three of the five are built. `DELETE /v1/account` and `POST /v1/account/closure-request` are
two routes to one outcome and that is deliberate — see each one's docstring. The other two are
documented and deliberately not implemented in v1, and this is not an omission waiting to be
noticed:

- **`PATCH /v1/account`** — the profile is written through the `upsert_account_profile` sync
  op, so a settings edit made with no signal survives (invariant 1).
- **`GET /v1/account/export`** — §8.3's bundle is generated on the device, for §8.1's stated
  reasons: no server cost, works offline, and no ledger data leaves the phone to be
  formatted.

Both are listed in `docs/SPEC.md` §3.4, together with `POST /v1/session/signout`.
"""

from typing import Annotated

from fastapi import APIRouter, Depends, Response
from sqlalchemy.orm import Session

from core.db import get_session
from core.deps import AuthenticatedDevice
from core.ratelimit import enforce_account_limit
from schemas.account import ClosureRequest, PhoneChangeRequest, PhoneChangeResponse
from services import account as account_service
from services import otp

router = APIRouter(tags=["account"])

# §3.2: 5 per account per hour. A merchant closes his khata once, or twice in a lifetime — the
# limit is here for a client retrying in a loop, and it is set high enough that a genuine
# second thought half an hour later is never the request that gets refused.
CLOSURE_LIMIT_PER_ACCOUNT = 5
CLOSURE_WINDOW_SECONDS = 3600

# **Not in §3.2's table.**
#
# `otp/send` and `otp/verify` are both capped, so the *challenges* this endpoint consumes are
# already expensive to obtain. What was uncapped is the call itself, which walks the account
# table looking for a number in use on every attempt (`409 phone_in_use`) — a cheap probe for
# whether a given number has a khata, made from an authenticated session, and one §3.2 never
# considered because a phone change was assumed to need two SMSes first.
#
# A merchant changes his number once in a very long while, so the cap is generous even for a
# man who gets it wrong twice.
PHONE_CHANGE_LIMIT_PER_ACCOUNT = 10
PHONE_CHANGE_WINDOW_SECONDS = 3600


@router.post("/account/phone/change", response_model=PhoneChangeResponse)
def change_phone(
    payload: PhoneChangeRequest,
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> PhoneChangeResponse:
    """§5: both numbers must have verified before `phone_e164` moves.

    Authenticated, and that is what makes the two consumed challenges mean something. A
    challenge proves somebody holds a SIM; the bearer proves *this* merchant is asking, and
    the check that the old challenge matches **his** current number is what joins the two.
    """
    enforce_account_limit(
        auth.account.id,
        "phone_change",
        PHONE_CHANGE_LIMIT_PER_ACCOUNT,
        PHONE_CHANGE_WINDOW_SECONDS,
    )
    return otp.change_phone(session, auth.account, payload)


@router.post("/account/closure-request", status_code=204)
def request_closure(
    payload: ClosureRequest,
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> Response:
    """§15.2 and §15.3 — the current app's way of closing a khata.

    **This destroys nothing, and nothing behind it destroys anything either.** It writes one
    `account_closure_request` row and then marks the account `pending_delete`, stamps the time
    and deactivates every device. The account, its shops, customers, entries, photos and
    attribution all stay exactly where they are, indefinitely, until an operator reads
    the request and sets `status='deactivated'` by hand (§15.5).

    204 rather than the row: §15.2 says the note is never echoed back, and there is nothing
    else here the merchant does not already know. The 204 is what tells the app to clear its
    own mirror and sign out, and by the time it arrives this token is already deactivated.
    """
    enforce_account_limit(
        auth.account.id, "account_closure", CLOSURE_LIMIT_PER_ACCOUNT, CLOSURE_WINDOW_SECONDS
    )
    account_service.record_closure_request(session, auth.account, payload)
    return Response(status_code=204)


@router.delete("/account", status_code=204)
def delete_account(
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> Response:
    """§15.3: mark `pending_delete`, stamp the time, deactivate every device.

    **Retained unchanged, and it destroys nothing** — nor does anything downstream of it, as of
    2026-07-30. This is what the closure-request route below reduces to once its reason row is
    written, and it stays reachable on its own because `docs/CONVENTIONS.md` assumes a permanent
    long tail of old app versions and those builds call it. The current app does not.

    An old build therefore lands the merchant in exactly the same state as a new one: the
    account waits at `pending_delete` for a person to review it. What it cannot supply is the
    reason, which is the whole of what the new route adds.

    The device's next call gets `401 account_deleted` from `core/deps`, which is what sends
    the app back to bootstrap with its stores cleared (§3.1, §4.4). Returning 204 rather than
    a body is deliberate: there is nothing left for this token to be told.
    """
    account_service.request_deletion(session, auth.account)
    return Response(status_code=204)
