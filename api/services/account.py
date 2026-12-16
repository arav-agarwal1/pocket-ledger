"""Closure requests and their 7-day cancellation window — `docs/SPEC.md` §15.

**Nothing here destroys anything, and nothing downstream of it does either.** Invariant 3 is
unconditional as of 2026-07-30: closing a khata is a *request*. This module marks the account
`pending_delete`, stamps the time and deactivates every device; the rows stay on disk
indefinitely, and an operator sets `status='deactivated'` by hand after reviewing the
request. There is no job, no timer and no expiry behind it.

The seven-day window is what a merchant can use to **cancel his own request** by signing in
with a verified number. Nothing happens at the end of it — the account simply stays
`pending_delete` until a person looks at it.
"""

import logging
import uuid
from datetime import datetime, timedelta

from sqlalchemy import select
from sqlalchemy.orm import Session

from core.clock import utc_now
from models.account import Account
from models.account_closure_request import AccountClosureRequest
from models.device import Device
from models.enums import AccountStatus, DeactivatedReason
from schemas.account import ClosureRequest

logger = logging.getLogger(__name__)

# §15.4: *"A 7-day window in which the merchant can cancel his request."* Named GRACE_WINDOW
# since phase 8 and left named that — it is referenced across the suite, and a rename would
# read as a behaviour change where there is none.
GRACE_WINDOW = timedelta(days=7)


def request_deletion(session: Session, account: Account) -> None:
    """§15.3, in one transaction. The one entry point, shared by both routes.

    `POST /v1/account/closure-request` calls this after writing its reason row, and the
    retained `DELETE /v1/account` calls it directly for old builds. Duplicating it would be
    two places for the device sweep to be forgotten.

    Every device goes, not only the one that asked. Invariant 2 already means there should be
    exactly one, and a merchant closing his khata from one handset would not expect a second
    to keep syncing it.
    """
    now = utc_now()
    account.status = AccountStatus.PENDING_DELETE
    account.delete_requested_at = now

    devices = session.scalars(
        select(Device).where(Device.account_id == account.id, Device.is_active.is_(True))
    ).all()
    for device in devices:
        device.is_active = False
        device.deactivated_at = now
        device.deactivated_reason = DeactivatedReason.ACCOUNT_DELETED

    session.commit()
    logger.info(
        "account %s marked pending_delete, %d device(s) deactivated", account.id, len(devices)
    )


def record_closure_request(
    session: Session, account: Account, payload: ClosureRequest
) -> AccountClosureRequest:
    """§15.2 then §15.3: write the reason down, then mark and sign the devices out.

    The row lands first and both halves share one transaction, so a failure part-way cannot
    leave a khata signed out with nobody able to say why it was closed — the reason is the only
    part of this a person cannot reconstruct afterwards.

    Nothing is checked against the account's current status. A merchant who asks twice gets two
    rows, which is the point of the table: the second ask is a fact about him, not a duplicate
    to be swallowed.
    """
    request = AccountClosureRequest(
        id=str(uuid.uuid4()),
        account_id=account.id,
        reason_code=payload.reason_code,
        reason_note=payload.reason_note,
    )
    session.add(request)
    request_deletion(session, account)
    # `reason_code` only. The note is a merchant's own words about his own business and has no
    # business in a log line — §15.2 keeps it out of responses for the same reason.
    logger.info(
        "account %s requested closure, reason_code=%s", account.id, request.reason_code.value
    )
    return request


def within_grace_window(account: Account, now: datetime) -> bool:
    """§15.4. A `pending_delete` account with no stamp is treated as in-window.

    That fallback is deliberate and it is the safe direction: the stamp is written in the same
    transaction as the status, so a row missing it is a data anomaly, and the recoverable
    reading of an anomaly is the one that lets a merchant back into his own khata.
    """
    if account.status is not AccountStatus.PENDING_DELETE:
        return False
    if account.delete_requested_at is None:
        return True
    return now < account.delete_requested_at + GRACE_WINDOW


def restore(session: Session, account: Account) -> None:
    """§15.4: the merchant cancels his request. Does not commit — the caller's transaction owns it.

    Nothing needs undoing beyond these two columns, and that is the point: §15.3 deactivated
    the devices and touched nothing else, so his ledger is still exactly where he left it. The
    sign-in that reaches here is rotating a token anyway, so he leaves with exactly one active
    device — invariant 2 arriving at the right answer by the ordinary path rather than by a
    special case.

    The `account_closure_request` rows are deliberately left alone. They are the history of
    what was asked and when, and this policy keeps history.
    """
    account.status = AccountStatus.ACTIVE
    account.delete_requested_at = None
    logger.info("account %s cancelled its closure request inside the window", account.id)
