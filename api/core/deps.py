"""Bearer authentication for every endpoint under §3.4.

The four 401 codes in §3.1 are not interchangeable — the app branches on them. `token_rotated`
sends the merchant to the "your khata is open on another phone" screen with a way back;
`token_invalid`, `token_revoked` and `account_deleted` clear local storage and start over.
Returning the wrong one either strands a merchant or wipes a device that did not need it.
"""

from dataclasses import dataclass
from typing import Annotated

from fastapi import Depends
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.orm import Session

from core.db import get_session
from core.errors import ApiError, ErrorCode
from core.security import hash_token
from models.account import Account
from models.device import Device
from models.enums import AccountStatus, DeactivatedReason

# auto_error=False so a missing header raises our envelope rather than FastAPI's 403.
_bearer = HTTPBearer(auto_error=False, description="Device token from bootstrap or OTP verify")

CODE_BY_REASON: dict[DeactivatedReason, ErrorCode] = {
    DeactivatedReason.ROTATED: ErrorCode.TOKEN_ROTATED,
    DeactivatedReason.REVOKED: ErrorCode.TOKEN_REVOKED,
    # The merchant signed out here deliberately. Same app behaviour as revoked: clear the
    # stores and go back to bootstrap.
    DeactivatedReason.USER_SIGNOUT: ErrorCode.TOKEN_REVOKED,
    DeactivatedReason.ACCOUNT_DELETED: ErrorCode.ACCOUNT_DELETED,
}


@dataclass(frozen=True)
class AuthContext:
    device: Device
    account: Account


def get_auth_context(
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(_bearer)],
    session: Annotated[Session, Depends(get_session)],
) -> AuthContext:
    if credentials is None or not credentials.credentials:
        raise ApiError(ErrorCode.TOKEN_INVALID, "missing bearer token")

    device = session.scalar(
        select(Device).where(Device.token_hash == hash_token(credentials.credentials))
    )
    if device is None:
        raise ApiError(ErrorCode.TOKEN_INVALID, "no device matches this token")

    if not device.is_active:
        # An inactive row with no reason is a data anomaly, not a live session. Treat it as
        # revoked: clearing the stores is the recoverable outcome.
        code = CODE_BY_REASON.get(device.deactivated_reason, ErrorCode.TOKEN_REVOKED)
        raise ApiError(code, f"device deactivated: {device.deactivated_reason}")

    account = session.get(Account, device.account_id)
    if account is None or account.status is not AccountStatus.ACTIVE:
        # Covers the 7-day grace window too (§15): the account still exists, but no device
        # holds a live session against it until a verified phone signs back in.
        raise ApiError(ErrorCode.ACCOUNT_DELETED, "account is not active")

    return AuthContext(device=device, account=account)


AuthenticatedDevice = Annotated[AuthContext, Depends(get_auth_context)]


def optional_bearer(
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(_bearer)],
) -> str | None:
    """The raw token, or None. **`POST /v1/session/claim` only.**

    Claim is the one endpoint under §3.4 that works without a credential, and the one place
    a token already deactivated as `rotated` is still worth something — that is §4.4's
    ACTIVE_ELSEWHERE reclaim, where the merchant's own token was taken by his other handset
    and he is asking for it back.

    Neither rule can be expressed through [get_auth_context], which raises on a missing
    token and again on an inactive device. So this hands the raw string to
    `services.identity.claim_session`, where both rules are stated once, together, with the
    reasoning attached.
    """
    if credentials is None or not credentials.credentials:
        return None
    return credentials.credentials


OptionalBearer = Annotated[str | None, Depends(optional_bearer)]
