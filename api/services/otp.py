"""OTP send, verify, attach, restore and change-of-number.

`docs/SPEC.md` §5, §3.2 and §3.3. The rule underneath all of it is I8: once an account has a
verified phone, a device identifier alone must never unlock it — so this is the module that
decides when a khata with real money in it changes hands, and the only credential it accepts
for that is six digits sent to a SIM the merchant is holding.

Nothing here merges two khatas. §5 and I11 are absolute on it: where the merchant already has
data on this device and the number already has an account, he is asked, and both accounts
survive whichever way he answers.
"""

import logging
import re
import uuid
from datetime import datetime, timedelta

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from core.clock import utc_now
from core.config import get_settings
from core.deps import CODE_BY_REASON
from core.errors import ApiError, ErrorCode
from core.security import codes_match, hash_otp_code, hash_token
from models.account import Account
from models.customer import Customer
from models.device import Device
from models.entry import Entry
from models.enums import AccountStatus, EntryDirection, EntryStatus, OtpPurpose, RowStatus
from models.otp_challenge import OtpChallenge
from models.shop import Shop
from schemas.account import PhoneChangeRequest, PhoneChangeResponse
from schemas.otp import (
    ConflictSummary,
    SendRequest,
    SendResponse,
    VerifyConflict,
    VerifyRequest,
    VerifyResponse,
)
from services import account as account_service
from services import identity
from services.otp_sender import build_sender

logger = logging.getLogger(__name__)

# §5's parameter table, in one place.
CODE_EXPIRY = timedelta(minutes=5)
RESEND_COOLDOWN = timedelta(seconds=30)
MAX_VERIFY_ATTEMPTS = 5
SEND_WINDOW = timedelta(minutes=15)
MAX_SENDS_PER_WINDOW = 3

# §3.2's other half of the send limit. IP-keyed, so it needs the in-process counter rather
# than the challenge table.
SEND_LIMIT_PER_IP = 10
SEND_WINDOW_SECONDS_PER_IP = 3600

# §5: E.164, India only in v1 — `+91`, 10 digits, first digit 6-9.
E164_INDIA = re.compile(r"^\+91[6-9]\d{9}$")

# How long a consumed change-number challenge stands as proof of possession. Old-number OTP,
# then the new number's own 30-second cooldown and 5-minute expiry, then the change call: a
# live sequence fits inside this comfortably, and anything longer is not a merchant still
# standing at the screen.
CHANGE_PROOF_WINDOW = timedelta(minutes=15)

# §5's modes, plus the two this phase adds. These strings reach `app_event` as §10's
# `otp_verified` prop, so they are a contract and not internal labels.
MODE_RESTORED = "restored"
MODE_ATTACHED = "attached"
MODE_CONFLICT = "conflict"
MODE_KEPT_LOCAL = "kept_local"

# The merchant's answer to §5's collision. The values name the buttons he actually saw:
# `restore_conflict_keep_this` and `restore_conflict_keep_old`.
CHOICE_KEEP_THIS = "keep_this"
CHOICE_KEEP_OLD = "keep_old"


# --- phone -------------------------------------------------------------------------------


def normalise_phone(raw: str) -> str:
    """§5's format rule, applied once, at the boundary.

    Whitespace and separators are stripped and a bare 10-digit national number is accepted,
    because a merchant reading his own number off a bill types it in whatever shape it is
    printed. What comes out is E.164 or an error — never a half-normalised value.
    """
    digits = re.sub(r"[^\d+]", "", raw)
    if digits.startswith("+"):
        candidate = digits
    elif digits.startswith("91") and len(digits) == 12:
        candidate = f"+{digits}"
    else:
        candidate = f"+91{digits}"

    if not E164_INDIA.match(candidate):
        raise ApiError(ErrorCode.VALIDATION_FAILED, "phone_e164: not a valid Indian mobile number")
    return candidate


def account_holding_phone(session: Session, phone_e164: str) -> Account | None:
    """Any account that still holds this number, whatever its status.

    This is the `409 phone_in_use` question, and it is deliberately broader than the one
    below. `account.phone_e164` is `UNIQUE` in §2 and a `pending_delete` row keeps its number
    until §15.4's purge removes it — so a number that looks free to a sign-in can still be
    spoken for by the index. Letting a second account take it would fail at the database with
    an `IntegrityError` instead of at the contract with the code §3.1 defines for it.
    """
    return session.scalar(
        select(Account).where(
            Account.phone_e164 == phone_e164,
            Account.status != AccountStatus.DELETED,
        )
    )


def account_by_phone(
    session: Session, phone_e164: str, now: datetime | None = None
) -> Account | None:
    """§5's `account_by_phone`, with §15's grace window folded in.

    §15.3: *"A 7-day grace window — signing in with the verified phone during it restores the
    account fully."* Phase 6 read a `pending_delete` account as absent because the restoration
    was not built; it is built now, so an account inside its window is found, and
    `_verify_signin` restores it as part of the sign-in that found it.

    **Past the window it reads as absent again**, even before the purge job has run. The
    merchant had seven days, the answer is no, and a job that happens to run late must not
    quietly extend a deadline the product stated.
    """
    candidate = account_holding_phone(session, phone_e164)
    if candidate is None:
        return None
    if candidate.status is AccountStatus.ACTIVE:
        return candidate
    return candidate if account_service.within_grace_window(candidate, now or utc_now()) else None


# --- send --------------------------------------------------------------------------------


def send_otp(session: Session, request: SendRequest) -> SendResponse:
    """§5 and §3.2's *"3 per phone per 15 min; 10 per IP per hour"*.

    The per-phone limits come off `otp_challenge` rather than the in-process counter, for the
    same reason §4.5's flap cap comes off `device`: the evidence is already on disk, §2 gave
    the table `idx_phone (phone_e164, created_at)` for exactly this lookup, and a limit that
    forgets across a restart is not a limit. The IP half is keyed on something the database
    does not store, so it stays on the counter and is applied by the router — before this, so
    a flood from one address cannot walk the phone table looking for accounts.
    """
    phone = normalise_phone(request.phone_e164)
    now = utc_now()

    _enforce_resend_cooldown(session, phone, now)
    _enforce_send_window(session, phone, now)

    challenge_id = str(uuid.uuid4())
    # Issued before the row is built, and before the commit: a delivery that fails must not
    # leave behind a challenge the merchant can never satisfy which still counts against his
    # three sends per fifteen minutes.
    code = build_sender(get_settings()).issue(phone)

    challenge = OtpChallenge(
        id=challenge_id,
        phone_e164=phone,
        code_hash=hash_otp_code(code, challenge_id),
        purpose=request.purpose,
        attempts=0,
        expires_at=now + CODE_EXPIRY,
    )
    session.add(challenge)
    session.commit()

    logger.info("otp challenge %s issued for purpose %s", challenge_id, request.purpose.value)
    return SendResponse(
        challenge_id=challenge_id,
        expires_at=challenge.expires_at,
        resend_after=int(RESEND_COOLDOWN.total_seconds()),
    )


def _enforce_resend_cooldown(session: Session, phone: str, now: datetime) -> None:
    """§5's 30-second resend cooldown."""
    latest = session.scalar(
        select(func.max(OtpChallenge.created_at)).where(OtpChallenge.phone_e164 == phone)
    )
    if latest is None:
        return
    release = latest + RESEND_COOLDOWN
    if now < release:
        raise ApiError(
            ErrorCode.RATE_LIMITED,
            f"resend cooldown for {phone}",
            retry_after=max(1, int((release - now).total_seconds()) + 1),
        )


def _enforce_send_window(session: Session, phone: str, now: datetime) -> None:
    """§3.2: 3 sends per phone per 15 minutes."""
    stamps = sorted(
        session.scalars(
            select(OtpChallenge.created_at).where(
                OtpChallenge.phone_e164 == phone,
                OtpChallenge.created_at > now - SEND_WINDOW,
            )
        ).all()
    )
    if len(stamps) < MAX_SENDS_PER_WINDOW:
        return
    release = stamps[0] + SEND_WINDOW
    raise ApiError(
        ErrorCode.RATE_LIMITED,
        f"{len(stamps)} sends in the last 15 minutes for {phone}",
        retry_after=max(1, int((release - now).total_seconds()) + 1),
    )


# --- verify ------------------------------------------------------------------------------


def verify_otp(session: Session, request: VerifyRequest, bearer: str | None) -> VerifyResponse:
    """§5's sign-in algorithm, plus the two change-number purposes.

    The bearer is optional and names the account this handset is *currently* on.
    With one, all three of §5's branches are reachable; without
    one, only a restore is, because §4.2 makes `bootstrap/create` the only path that mints an
    account and there is therefore nothing here to attach a number to.
    """
    now = utc_now()
    challenge = _live_challenge(session, request.challenge_id, now)

    if not codes_match(request.code, challenge.code_hash, challenge.id):
        challenge.attempts += 1
        session.commit()
        if challenge.attempts >= MAX_VERIFY_ATTEMPTS:
            # §3.2: *"5 attempts per challenge, then the challenge is dead"*. Dead means dead
            # — there is no unlock, only a new challenge.
            raise ApiError(ErrorCode.RATE_LIMITED, "challenge is dead after 5 attempts")
        raise ApiError(ErrorCode.VALIDATION_FAILED, "code does not match")

    current = _current_account(session, bearer)

    if challenge.purpose is not OtpPurpose.SIGNIN:
        return _verify_change_number(session, challenge, current, now)

    return _verify_signin(session, request, challenge, current, now)


def _live_challenge(session: Session, challenge_id: str, now: datetime) -> OtpChallenge:
    """Everything that can be wrong with a challenge before the code is even looked at.

    The three failures map to three shipped strings, and the app picks between them without
    needing three error codes: it holds `expires_at` from the send response and counts its own
    attempts, so `otp_error_expired` and `otp_error_too_many` are decidable on the device.
    §3.1 has no code for either and inventing one is a contract change.
    """
    challenge = session.get(OtpChallenge, challenge_id)
    if challenge is None:
        raise ApiError(ErrorCode.NOT_FOUND, "no such challenge")
    if challenge.consumed_at is not None:
        raise ApiError(ErrorCode.VALIDATION_FAILED, "challenge already consumed")
    if challenge.attempts >= MAX_VERIFY_ATTEMPTS:
        raise ApiError(ErrorCode.RATE_LIMITED, "challenge is dead after 5 attempts")
    if now >= challenge.expires_at:
        raise ApiError(ErrorCode.VALIDATION_FAILED, "challenge expired")
    return challenge


def _current_account(session: Session, bearer: str | None) -> Account | None:
    """Which khata is on this handset right now, or None.

    **An unusable token reads as None rather than as an error**, and that is the honest
    answer: a device whose token was rotated or revoked is not on any account, so "no current
    account" is true rather than a downgrade. It also keeps a mid-sign-in `401 token_rotated`
    from throwing the merchant onto `restore_active_elsewhere_*` — a screen about a different
    problem — while he is holding the SMS that would have fixed this one.

    The bearer is never the credential here. The code is. This only names an account.
    """
    if bearer is None:
        return None

    device = session.scalar(select(Device).where(Device.token_hash == hash_token(bearer)))
    if device is None:
        logger.info("otp verify presented an unknown bearer; treating as no current account")
        return None
    if not device.is_active:
        reason = CODE_BY_REASON.get(device.deactivated_reason, ErrorCode.TOKEN_REVOKED)
        logger.info("otp verify presented a %s token; treating as no current account", reason.value)
        return None

    account = session.get(Account, device.account_id)
    if account is None or account.status is not AccountStatus.ACTIVE:
        return None
    return account


def _verify_change_number(
    session: Session, challenge: OtpChallenge, current: Account | None, now: datetime
) -> VerifyResponse:
    """§5's change-number halves. Consumes, issues no token, attaches nothing.

    All the binding happens at `/account/phone/change`, which is authenticated and checks that
    the consumed `change_number_old` challenge belongs to *that account's* current number. A
    challenge on its own proves possession of a SIM and nothing about who owns the khata.
    """
    challenge.consumed_at = now
    session.commit()
    logger.info("challenge %s verified for %s", challenge.id, challenge.purpose.value)
    return VerifyResponse(
        mode=challenge.purpose.value,
        account_id=current.id if current is not None else None,
    )


def _verify_signin(
    session: Session,
    request: VerifyRequest,
    challenge: OtpChallenge,
    current: Account | None,
    now: datetime,
) -> VerifyResponse:
    """§5, line for line, with the resolution of the collision it leaves open."""
    existing = account_by_phone(session, challenge.phone_e164, now)

    # Honoured wherever it appears, not only on the conflict branch. "Keep this phone's khata"
    # means the number is not attached to it under any circumstances — the number belongs to
    # the other account, and the spec is explicit that it is never re-pointed.
    if request.choice == CHOICE_KEEP_THIS:
        challenge.consumed_at = now
        session.commit()
        logger.info("collision resolved: keeping the local khata, number left where it was")
        return VerifyResponse(
            mode=MODE_KEPT_LOCAL,
            account_id=current.id if current is not None else None,
        )

    if request.choice is not None and request.choice != CHOICE_KEEP_OLD:
        raise ApiError(ErrorCode.VALIDATION_FAILED, f"choice: unknown value {request.choice!r}")

    if existing is not None:
        # Re-verifying the number already on this device is not a collision with anything.
        # It is a sign-in, and it is what a merchant does after a `token_revoked`.
        same_account = current is not None and current.id == existing.id

        collision = (
            not same_account
            and current is not None
            and request.choice is None
            and _has_data(session, current.id)
        )
        if collision and current is not None:
            # No consume, and no attempt spent — the code was right, nothing failed, and the
            # challenge has to survive to carry his answer back.
            logger.info("sign-in collision on account %s", current.id)
            return VerifyResponse(
                mode=MODE_CONFLICT,
                conflict=VerifyConflict(
                    existing_summary=_summarise(session, existing),
                    local_summary=_summarise(session, current),
                ),
            )

        challenge.consumed_at = now
        if existing.status is AccountStatus.PENDING_DELETE:
            # §15.3, and the only way back: signing in with the verified number inside the
            # 7-day window undoes the deletion. `account_by_phone` has already refused to
            # return an account whose window has closed, so reaching here means it is open.
            account_service.restore(session, existing)
        token = _rotate_for_otp(session, existing, request, now)
        session.commit()
        logger.info("otp restore: device attached to account %s", existing.id)
        return VerifyResponse(mode=MODE_RESTORED, device_token=token, account_id=existing.id)

    if current is None:
        # §5's `else` branch is unreachable here: nothing to attach the number to, and §4.2
        # forbids minting one on this path. Consumed anyway — the code was correct, and a
        # verified challenge left live is a credential lying in the table. Minting here would be
        # silent data loss.
        challenge.consumed_at = now
        session.commit()
        logger.info("otp verify with no bearer and no account on %s", challenge.phone_e164)
        # `phone_not_found` rather than the general `not_found`, added 2026-07-28: this is the
        # one screen where *what* went wrong is the useful information, and the app maps this
        # code to `error_phone_not_found` — "No khata on this number. Check it and try again."
        raise ApiError(ErrorCode.PHONE_NOT_FOUND, "no khata on this phone number")

    if current.phone_e164 is not None and current.phone_e164 != challenge.phone_e164:
        # §5's `else` branch is written for an account that has no number — it is the nudge
        # flow, where a merchant secures a khata for the first time. Letting it run against an
        # account that already has one would re-point a verified number on the strength of a
        # single OTP, which is exactly what §5 requires *two* for. A number is the recovery
        # channel for the khata it is on; moving it silently strands that khata.
        challenge.consumed_at = now
        session.commit()
        logger.info("attach refused: account %s already has a verified number", current.id)
        raise ApiError(
            ErrorCode.VALIDATION_FAILED,
            "account already has a verified number; change it through /account/phone/change",
        )

    challenge.consumed_at = now
    current.phone_e164 = challenge.phone_e164
    current.phone_verified_at = now
    token = _rotate_for_otp(session, current, request, now)
    session.commit()
    logger.info("phone attached to account %s", current.id)
    return VerifyResponse(mode=MODE_ATTACHED, device_token=token, account_id=current.id)


def _rotate_for_otp(
    session: Session, account: Account, request: VerifyRequest, now: datetime
) -> str:
    """§4.5's second rotation trigger, and the one that is **not** subject to the flap cap.

    §4.5 says recovery from `rotation_flap` *"requires OTP if a phone exists"*, and §3.2 caps
    `session/claim` — claim calls per account per hour. A verified OTP is neither a claim nor a
    validate, so it sits outside the counter phase 5 built, and the documented way back works.

    That is not an unprotected path. Getting here costs an SMS to a SIM the caller is holding,
    and §3.2 caps that at 3 per phone per 15 minutes with 5 attempts per challenge. The flap
    cap exists to stop a cloned app and the original ping-ponging a token between them; neither
    of them can read the merchant's messages.

    **The rotation is still recorded**, so it counts towards the cap that governs the *next*
    claim or validate. Being outside the cap means not being blocked by it, not being invisible
    to it — the loop still has to terminate for whichever handset lost.
    """
    return identity.rotate_token(session, account, request.device, now, enforce_cap=False)


def _has_data(session: Session, account_id: str) -> bool:
    """§5's `local_account_has_data`, computed here and never accepted from the client.

    A client-supplied flag would put the decision of whether the merchant is *offered* a choice
    in the caller's hands, and a wrong one would skip the conflict screen and take a device
    with real entries on it straight onto another account. That is an effective merge, which
    I11 forbids outright.

    Active rows only. A khata whose one customer was removed is empty from the merchant's side,
    even though invariant 3 keeps the row forever.
    """
    customers = session.scalar(
        select(func.count(Customer.id))
        .join(Shop, Shop.id == Customer.shop_id)
        .where(
            Shop.account_id == account_id,
            Customer.status == RowStatus.ACTIVE,
        )
    )
    if customers:
        return True

    entries = session.scalar(
        select(func.count(Entry.id))
        .join(Shop, Shop.id == Entry.shop_id)
        .where(Shop.account_id == account_id, Entry.status == EntryStatus.ACTIVE)
    )
    return bool(entries)


def _summarise(session: Session, account: Account) -> ConflictSummary:
    """§5's `{ shop_name, customer_count, total_outstanding_paise, last_used_date }`.

    Unmasked, unlike the probe's block, and deliberately: I7 masks because a probe is answered
    to whoever is holding the handset. By the time this is built the caller has proved
    possession of the number on one account and holds a live token on the other, so both khatas
    are his and hiding his own shop's name from him would help nobody choose.
    """
    shop_name = session.scalar(
        select(Shop.name)
        .where(Shop.account_id == account.id, Shop.status == RowStatus.ACTIVE)
        .order_by(Shop.created_at, Shop.id)
    )
    customer_count = (
        session.scalar(
            select(func.count(Customer.id))
            .join(Shop, Shop.id == Customer.shop_id)
            .where(
                Shop.account_id == account.id,
                Shop.status == RowStatus.ACTIVE,
                Customer.status == RowStatus.ACTIVE,
            )
        )
        or 0
    )
    last_seen = session.scalar(
        select(func.max(Device.last_seen_at)).where(Device.account_id == account.id)
    )

    return ConflictSummary(
        shop_name=shop_name or "",
        customer_count=customer_count,
        total_outstanding_paise=_receivable_paise(session, account.id),
        last_used_date=last_seen.date() if last_seen else None,
    )


def _receivable_paise(session: Session, account_id: str) -> int:
    """§7.2's receivable: the sum of the **positive** customer balances.

    Not a net figure. §7.2 forbids netting receivable against payable into one number, so a
    customer the merchant owes money to does not quietly reduce what the summary says he is
    owed. Computed per customer and then summed, which is the only way to keep that true.
    """
    balances = session.execute(
        select(
            Entry.customer_id,
            func.sum(
                func.if_(
                    Entry.direction == EntryDirection.GIVEN,
                    Entry.amount_paise,
                    -Entry.amount_paise,
                )
            ),
        )
        .join(Shop, Shop.id == Entry.shop_id)
        .where(
            Shop.account_id == account_id,
            Shop.status == RowStatus.ACTIVE,
            Entry.status == EntryStatus.ACTIVE,
        )
        .group_by(Entry.customer_id)
    ).all()

    return sum(int(balance) for _, balance in balances if balance and balance > 0)


# --- change of number ---------------------------------------------------------------------


def change_phone(
    session: Session, account: Account, request: PhoneChangeRequest
) -> PhoneChangeResponse:
    """§5's *"OTP on the old number, then the new. Both must verify"*, checked off the table.

    No pending-phone state exists anywhere: the new number lives in this request body and
    nowhere else until it is committed. That beats adding a column §2
    does not have.
    """
    new_phone = normalise_phone(request.new_phone)
    now = utc_now()

    if account.phone_e164 is None:
        # There is nothing to change. Attaching a first number is `otp/verify`'s `attached`
        # branch, and it needs one OTP rather than two.
        raise ApiError(ErrorCode.VALIDATION_FAILED, "account has no number to change")
    if new_phone == account.phone_e164:
        raise ApiError(ErrorCode.VALIDATION_FAILED, "new_phone is the current number")

    # The broad question, not the sign-in one: a `pending_delete` account keeps its number
    # until §15.4 purges it, and §2's UNIQUE index does not care whose grace window closed.
    other = account_holding_phone(session, new_phone)
    if other is not None and other.id != account.id:
        raise ApiError(ErrorCode.PHONE_IN_USE, "another account holds this number")

    _require_consumed(session, account.phone_e164, OtpPurpose.CHANGE_NUMBER_OLD, now)
    _require_consumed(session, new_phone, OtpPurpose.CHANGE_NUMBER_NEW, now)

    account.phone_e164 = new_phone
    account.phone_verified_at = now
    session.commit()
    logger.info("account %s changed its verified number", account.id)

    return PhoneChangeResponse(account=identity.account_payload(session, account))


def _require_consumed(session: Session, phone: str, purpose: OtpPurpose, now: datetime) -> None:
    """One half of the proof: a challenge for this number, this purpose, consumed recently.

    Replay is refused by the same rule that authorises the change. Once it commits,
    `account.phone_e164` is the new number, so the consumed `change_number_old` challenge —
    bound to the previous one — no longer satisfies this check on a second call.
    """
    consumed = session.scalar(
        select(OtpChallenge.id).where(
            OtpChallenge.phone_e164 == phone,
            OtpChallenge.purpose == purpose,
            OtpChallenge.consumed_at.is_not(None),
            OtpChallenge.consumed_at > now - CHANGE_PROOF_WINDOW,
        )
    )
    if consumed is None:
        raise ApiError(ErrorCode.VALIDATION_FAILED, f"{purpose.value}: no recent verification")
