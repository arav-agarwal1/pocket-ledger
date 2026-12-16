"""Account creation, probe match evaluation and session validation.

`docs/SPEC.md` §4.2, §4.3 and §3.4. The rule that shapes all of it (I1, §4.1): a device
identifier is evidence, never identity. Nothing here restores an account on its own — probe
offers, the merchant decides, and a verified phone overrides both.
"""

import logging
import re
import uuid
from datetime import datetime, timedelta

from sqlalchemy import func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from core.clock import to_naive_utc, utc_now
from core.deps import CODE_BY_REASON, AuthContext
from core.errors import ApiError, ErrorCode
from core.security import hash_token, new_device_token, new_referral_code, normalise_referral_code
from models.account import Account
from models.app_event import AppEvent
from models.attribution import Attribution
from models.customer import Customer
from models.device import Device
from models.enums import AccountStatus, DeactivatedReason, RowStatus
from models.shop import Shop
from schemas.bootstrap import (
    CreateRequest,
    CreateResponse,
    CreateShop,
    ProbeMasked,
    ProbeRequest,
    ProbeResponse,
)
from schemas.common import DeviceFields
from schemas.session import (
    AccountOut,
    ClaimRequest,
    ClaimResponse,
    ShopOut,
    ValidateRequest,
    ValidateResponse,
)
from services.integrity import decode_integrity_token

logger = logging.getLogger(__name__)

# §4.3: a fresh install more than 30 days after the matched device was last seen reads as a
# phone that changed hands, and is downgraded to `weak` however well the fingerprint matches.
CHANGED_HANDS_GAP = timedelta(days=30)

MAX_REFERRAL_CODE_ATTEMPTS = 5

# §4.5's flap control. Three rotations an hour is the cap, and it is **one counter over all
# three rotation triggers** — claim, otp/verify and validate-on-SSAID-change — not one per
# endpoint. Two counters would leave the ping-pong loop the cap exists to close wide open.
ROTATION_WINDOW = timedelta(hours=1)
ROTATION_LIMIT = 3
ROTATION_COOLDOWN = timedelta(minutes=10)

# §4.3 masking: every word after the first is replaced by dots. Dots carry no language, so
# unlike a composed phone mask this survives translation untouched.
_MASK_TOKEN = "•••"

# All-zeros is what the Play Services API returns when the user has opted out of ad
# personalisation. §11: nulls and all-zeros are stored as null.
_ZERO_GAID = "00000000-0000-0000-0000-000000000000"

_REFERRAL_CANDIDATE = re.compile(r"[A-Za-z0-9]{6}")
_MAX_REFERRER_CANDIDATES = 20


# --- masking -----------------------------------------------------------------------------


def mask_phone(phone_e164: str | None) -> str | None:
    """The last four digits, and nothing else.

    Not a composed display string: that would be server-authored user-visible text, outside
    `strings.xml` and beyond the translator's reach. `restore_signin_body` consumes these
    four digits directly.
    """
    if not phone_e164:
        return None
    return phone_e164[-4:]


def mask_shop_name(name: str) -> str:
    """First word kept, the rest dotted out — §4.3.

    Enough for an owner to recognise his own khata, not enough for a stranger to learn whose
    it is.
    """
    words = name.split()
    if not words:
        return ""
    return " ".join([words[0]] + [_MASK_TOKEN] * (len(words) - 1))


# --- probe -------------------------------------------------------------------------------


def matched_device(session: Session, ssaid: str) -> Device | None:
    """§4.3's candidate query, used by `probe` and by an SSAID-only `claim`.

    Shared deliberately. Claim's I8 guard is only sound if claim resolves to *the same
    account probe offered* — two copies of this query could drift apart, and the failure
    would be silent and would hand out a token for the wrong khata.
    """
    return session.scalar(
        select(Device)
        .join(Account, Account.id == Device.account_id)
        .where(
            Device.ssaid == ssaid,
            Device.is_active.is_(True),
            Account.status == AccountStatus.ACTIVE,
        )
        .order_by(Device.last_seen_at.desc())
    )


def probe(session: Session, request: ProbeRequest) -> ProbeResponse:
    """Decide whether to offer a restore. Never auto-restores — I6.

    Read-only against `device`: not a fingerprint column, not `last_seen_at`. The matched row
    belongs to whoever used the handset before, and overwriting it would erase the very
    divergence that produces a `weak` verdict.
    """
    # Null or empty SSAID means no match is possible. Never a match key — §4.1.
    if not request.ssaid:
        return ProbeResponse(match_found=False)

    matched = matched_device(session, request.ssaid)
    if matched is None:
        return ProbeResponse(match_found=False)

    account = session.get(Account, matched.account_id)
    if account is None:  # pragma: no cover — the join above already required it
        return ProbeResponse(match_found=False)

    confidence = _evaluate_confidence(matched, request)
    last_used = matched.last_seen_at or matched.created_at

    response = ProbeResponse(
        match_found=True,
        confidence=confidence,
        requires_otp=account.phone_verified_at is not None,
        phone_masked=mask_phone(account.phone_e164),
        masked=ProbeMasked(
            customer_count=_active_customer_count(session, account.id),
            last_used_date=last_used.date() if last_used else None,
            shop_name_masked=_masked_shop_name(session, account.id),
        ),
    )

    _record_probe_event(
        session, account=account, matched=matched, request=request, response=response
    )
    session.commit()
    return response


def _evaluate_confidence(matched: Device, request: ProbeRequest) -> str:
    """§4.3, and only §4.3. Confidence reorders two buttons; it never bypasses OTP and never
    causes a silent restore."""
    confidence = "weak"

    # Both sides must actually hold a value. Two unknown fingerprints comparing equal as
    # None is not corroboration, and §4.1 is explicit that no field here is an identity.
    if (
        matched.build_fp
        and matched.model
        and matched.build_fp == request.build_fp
        and matched.model == request.model
    ):
        confidence = "strong"

    # A phone that changed hands typically presents as a fresh install long after the
    # previous owner was last seen — the safer default belongs in front of the new owner.
    presented_install = to_naive_utc(request.first_install_at)
    if (
        presented_install is not None
        and matched.last_seen_at is not None
        and presented_install > matched.last_seen_at + CHANGED_HANDS_GAP
    ):
        confidence = "weak"

    return confidence


def _active_customer_count(session: Session, account_id: str) -> int:
    return (
        session.scalar(
            select(func.count(Customer.id))
            .join(Shop, Shop.id == Customer.shop_id)
            .where(
                Shop.account_id == account_id,
                Shop.status == RowStatus.ACTIVE,
                Customer.status == RowStatus.ACTIVE,
            )
        )
        or 0
    )


def _masked_shop_name(session: Session, account_id: str) -> str:
    """The account's oldest active shop — the one bootstrap created, and the one a merchant
    would recognise."""
    name = session.scalar(
        select(Shop.name)
        .where(Shop.account_id == account_id, Shop.status == RowStatus.ACTIVE)
        .order_by(Shop.created_at, Shop.id)
    )
    return mask_shop_name(name) if name else ""


def _record_probe_event(
    session: Session,
    *,
    account: Account,
    matched: Device,
    request: ProbeRequest,
    response: ProbeResponse,
) -> None:
    """`restore_prompt_shown` — §10, as amended on 2026-07-27.

    `account_id` is the **matched** account, which is the grouping key clone-farm analysis
    needs. This is the one event in v1 written on behalf of a caller who has not
    authenticated as that account, and it is deliberate.

    The presented fingerprint is recorded here rather than written over `device`, so the
    history accumulates instead of being overwritten.
    """
    presented_install = to_naive_utc(request.first_install_at)
    session.add(
        AppEvent(
            account_id=account.id,
            name="restore_prompt_shown",
            props={
                "requires_otp": response.requires_otp,
                "confidence": response.confidence,
                "probe_build_fp": request.build_fp,
                "probe_model": request.model,
                "probe_first_install_at": (
                    presented_install.isoformat() + "Z" if presented_install else None
                ),
                "matched_device_id": matched.id,
            },
            app_version=request.app_version,
            # The probe body carries no client timestamp (§3.3), so server time stands in.
            client_ts=utc_now(),
        )
    )


# --- create ------------------------------------------------------------------------------


def create_account(session: Session, request: CreateRequest, ip: str | None) -> CreateResponse:
    """§4.2 — the only path that mints an account.

    Current clients have already created the account and shop ids locally before the merchant
    entered anything. This transaction links those same ids. Legacy clients omit the three
    local-identity fields and keep the original server-generated flow.
    """
    existing = _existing_local_link(session, request)
    if existing is not None:
        return existing

    now = utc_now()
    account_id = str(request.account_id) if request.account_id is not None else str(uuid.uuid4())
    shop_id = str(request.shop_id) if request.shop_id is not None else str(uuid.uuid4())
    token = request.device_token or new_device_token()
    account = _insert_account_with_referral_code(session, request, account_id=account_id)

    session.add(
        Device(
            id=str(uuid.uuid4()),
            account_id=account.id,
            token_hash=hash_token(token),
            is_active=True,
            ssaid=request.ssaid,
            build_fp=request.build_fp,
            model=request.model,
            manufacturer=request.manufacturer,
            os_version=request.os_version,
            app_version=request.app_version,
            integrity_verdict=decode_integrity_token(request.integrity_token),
            first_install_at=to_naive_utc(request.first_install_at),
            last_seen_at=now,
        )
    )

    # The same row already exists locally. It starts empty here; the outbox rename is the
    # first merchant mutation and lands before its customers and entries (§4.2, §6).
    shop = Shop(id=shop_id, account_id=account.id, name="", status=RowStatus.ACTIVE)
    session.add(shop)

    # Separate table, never joined to ledger data — invariant 5, D11.
    session.add(
        Attribution(
            account_id=account.id,
            gaid=_normalise_gaid(request.gaid),
            install_referrer=request.install_referrer,
            ip_coarse=coarsen_ip(ip),
        )
    )

    session.commit()

    return CreateResponse(
        account_id=account.id,
        device_token=token,
        referral_code=account.referral_code,
        shop=CreateShop.model_validate(shop),
    )


def is_idempotent_create(session: Session, request: CreateRequest) -> bool:
    """Whether rate limiting this request would punish a harmless lost-response retry.

    A matching retry mints nothing, so it does not spend the unauthenticated account-creation
    budget. A mismatched collision raises `sync_conflict` here before the limiter and changes
    nothing.
    """
    return _existing_local_link(session, request) is not None


def _existing_local_link(
    session: Session,
    request: CreateRequest,
) -> CreateResponse | None:
    """Return an identical prior link, or reject a mixed ownership collision.

    The pending token is the secret half of the idempotency key. Account and shop UUIDs alone
    are identifiers, not credentials; an unauthenticated caller that merely knows one cannot
    retrieve or rotate the device token.
    """
    if not request.links_local_identity:
        return None

    account_id = str(request.account_id)
    shop_id = str(request.shop_id)
    token = request.device_token
    if token is None:  # the schema's all-or-none validator makes this unreachable
        raise ApiError(ErrorCode.VALIDATION_FAILED, "missing local device token")

    account = session.get(Account, account_id)
    shop = session.get(Shop, shop_id)
    device = session.scalar(select(Device).where(Device.token_hash == hash_token(token)))

    if account is None and shop is None and device is None:
        return None

    if (
        account is not None
        and shop is not None
        and shop.account_id == account.id
        and device is not None
        and device.account_id == account.id
    ):
        return CreateResponse(
            account_id=account.id,
            device_token=token,
            referral_code=account.referral_code,
            shop=CreateShop.model_validate(shop),
        )

    raise ApiError(
        ErrorCode.SYNC_CONFLICT,
        "local bootstrap identity conflicts with existing server ownership",
    )


def _insert_account_with_referral_code(
    session: Session,
    request: CreateRequest,
    *,
    account_id: str,
) -> Account:
    """Retry on collision, up to five times — §4.2.

    The savepoint is what makes a retry possible: a failed INSERT poisons the transaction
    otherwise, and a merchant would lose an account over a one-in-a-billion code clash.
    """
    referred_by = _resolve_referred_by(session, request)

    for _ in range(MAX_REFERRAL_CODE_ATTEMPTS):
        account = Account(
            id=account_id,
            referral_code=new_referral_code(),
            referred_by=referred_by,
            locale=request.locale,
            status=AccountStatus.ACTIVE,
        )
        try:
            with session.begin_nested():
                session.add(account)
        except IntegrityError:
            logger.warning("referral code collision, retrying")
            continue
        return account

    raise ApiError(ErrorCode.SERVER_ERROR, "could not allocate a unique referral code")


def _resolve_referred_by(session: Session, request: CreateRequest) -> str | None:
    """§4.2 and §11: set only if it resolves to a real, existing code. Never editable after.

    An explicit `referred_by` wins; otherwise the install referrer is scanned for anything
    code-shaped and checked against real codes. The existence check is what keeps a scan of
    free text from inventing attributions.
    """
    explicit = normalise_referral_code(request.referred_by)
    if explicit is not None:
        return explicit if _referral_code_exists(session, [explicit]) else None

    if not request.install_referrer:
        return None

    candidates: list[str] = []
    for match in _REFERRAL_CANDIDATE.finditer(request.install_referrer):
        code = normalise_referral_code(match.group())
        if code is not None and code not in candidates:
            candidates.append(code)
        if len(candidates) >= _MAX_REFERRER_CANDIDATES:
            break

    if not candidates:
        return None
    return session.scalar(
        select(Account.referral_code).where(Account.referral_code.in_(candidates))
    )


def _referral_code_exists(session: Session, codes: list[str]) -> bool:
    return session.scalar(select(Account.id).where(Account.referral_code.in_(codes))) is not None


def _normalise_gaid(gaid: str | None) -> str | None:
    """§11: nulls and all-zeros are handled and stored as null."""
    if not gaid or gaid == _ZERO_GAID:
        return None
    return gaid


def coarsen_ip(ip: str | None) -> str | None:
    """The column is `ip_coarse`, so a full address does not belong in it.

    IPv4 keeps three octets, IPv6 keeps the first three hextets — enough for the rollout and
    support context §4.1 wants, not enough to single out a merchant.
    """
    if not ip:
        return None
    if ":" in ip:
        parts = ip.split(":")
        return ":".join(parts[:3]) + "::" if len(parts) >= 3 else ip
    parts = ip.split(".")
    if len(parts) != 4:
        return None
    return ".".join(parts[:3]) + ".0"


# --- rotation and flap control -------------------------------------------------------------


def _rotation_times(session: Session, account_id: str, now: datetime) -> list[datetime]:
    """When this account's token rotated inside §4.5's rolling hour.

    Derived from `device`, per the 2026-07-27 rate-limit entry, rather than from an
    in-process counter: every rotation stamps `deactivated_reason='rotated'` on the row it
    replaced, so the evidence is already on disk and survives the restart that would reset a
    counter. A flap cap that forgets across a deploy is not a flap cap.

    **Rows, not distinct timestamps.** Deduplicating by timestamp looks tidier — one
    rotation deactivates every active row for the account, so in principle a single event
    can stamp several. It is also wrong in the only direction that matters: `utc_now()` is
    whole-second, so three claims inside one second collapse to one and the cap never fires.
    Sub-second hammering is precisely what a cloned app ping-ponging the token looks like.

    Counting rows can over-count instead, but only on an account that already had two live
    devices — the state this phase exists to make impossible — and the cost there is a
    merchant getting his 429 one rotation early and recovering after the cooldown. Between
    firing early in a state that should not exist and never firing during the attack, the
    first is the safe failure.
    """
    stamps = session.scalars(
        select(Device.deactivated_at).where(
            Device.account_id == account_id,
            Device.deactivated_reason == DeactivatedReason.ROTATED,
            Device.deactivated_at.is_not(None),
            Device.deactivated_at > now - ROTATION_WINDOW,
        )
    ).all()
    return sorted(stamp for stamp in stamps if stamp is not None)


def _enforce_flap_cap(session: Session, account: Account, now: datetime) -> None:
    """§4.5. This is what stops a cloned app and the original ping-ponging the token.

    §3.2 lists `session/claim` at "3 per account per hour, then `rotation_flap`" and this is
    that limit — it lives here rather than in `core/ratelimit` because the count comes off
    the `device` table, and because it now has to cover rotations that never went through
    claim at all.
    """
    rotations = _rotation_times(session, account.id, now)
    if len(rotations) < ROTATION_LIMIT:
        return

    if account.phone_verified_at is not None:
        # §4.5: *"Recovery requires OTP if a phone exists"*. `otp/verify` is phase 6, so
        # until it exists the only way back is the window ageing out. Deliberately the
        # stricter of the two readings — handing these accounts the no-phone cooldown would
        # give the weaker recovery to exactly the accounts §4.5 wants the stronger one on.
        release = rotations[0] + ROTATION_WINDOW
    else:
        release = rotations[-1] + ROTATION_COOLDOWN

    if now >= release:
        return

    raise ApiError(
        ErrorCode.ROTATION_FLAP,
        f"{len(rotations)} rotations in the last hour for account {account.id}",
        retry_after=max(1, int((release - now).total_seconds()) + 1),
    )


def rotate_token(
    session: Session,
    account: Account,
    fields: DeviceFields,
    now: datetime,
    *,
    enforce_cap: bool = True,
) -> str:
    """§4.5: issue a new token, deactivate what it replaces. Does not commit.

    **`enforce_cap=False` belongs to `otp/verify` and to nothing else.** §4.5 makes a verified
    OTP the documented way back from `rotation_flap` — *"recovery requires OTP if a phone
    exists"* — and §3.2's cap is on `session/claim`, claim calls per account per hour. A
    rotation bought with a code sent to the merchant's SIM is neither a claim nor a validate,
    so it is outside the counter phase 5 built, and the recovery route works as written. The
    rotation is still *recorded*, so it counts against the next claim or validate: outside the
    cap means not blocked by it, not invisible to it.

    **Every active row goes, not only the matched one.** Invariant 2 says one active device
    token per account; deactivating just the row we happened to find would leave a second
    live token behind on any account that had somehow acquired one, which is the exact
    condition this phase exists to close.

    The new row carries the presented fingerprint — §4.1's "written at `bootstrap/create`,
    `session/claim` and daily sync". A validate rotation writes it too, necessarily: the
    fingerprint having changed is the whole reason it rotated.
    """
    if enforce_cap:
        _enforce_flap_cap(session, account, now)

    previous = session.scalars(
        select(Device).where(Device.account_id == account.id, Device.is_active.is_(True))
    ).all()
    for device in previous:
        device.is_active = False
        device.deactivated_at = now
        device.deactivated_reason = DeactivatedReason.ROTATED

    token = new_device_token()
    session.add(
        Device(
            id=str(uuid.uuid4()),
            account_id=account.id,
            token_hash=hash_token(token),
            is_active=True,
            ssaid=fields.ssaid,
            build_fp=fields.build_fp,
            model=fields.model,
            manufacturer=fields.manufacturer,
            os_version=fields.os_version,
            app_version=fields.app_version,
            integrity_verdict=decode_integrity_token(fields.integrity_token),
            first_install_at=to_naive_utc(fields.first_install_at),
            last_seen_at=now,
        )
    )
    logger.info("rotated token for %s, deactivating %d device(s)", account.id, len(previous))
    return token


# --- claim -------------------------------------------------------------------------------


def claim_session(session: Session, request: ClaimRequest, bearer: str | None) -> ClaimResponse:
    """§3.4 and §4.4 — take this khata onto this handset.

    Two credentials, because §4.4 reaches this endpoint from two states. ACTIVE_ELSEWHERE
    arrives holding a token that has already been rotated away from it; RESTORE_PROMPT
    arrives holding nothing at all.
    """
    now = utc_now()
    account = (
        _account_for_bearer(session, bearer)
        if bearer is not None
        else _account_for_ssaid(session, request.device)
    )
    token = rotate_token(session, account, request.device, now)
    session.commit()
    return ClaimResponse(device_token=token, account_id=account.id)


def _account_for_bearer(session: Session, bearer: str) -> Account:
    """§4.4's ACTIVE_ELSEWHERE reclaim: the merchant's own token, already rotated away."""
    device = session.scalar(select(Device).where(Device.token_hash == hash_token(bearer)))
    if device is None:
        raise ApiError(ErrorCode.TOKEN_INVALID, "no device matches this token")

    # Active, or rotated, and nothing else. A rotated token is precisely what this endpoint
    # is for. `revoked`, `user_signout` and `account_deleted` are not: each was a deliberate
    # end to that session, and letting the old token buy a new one would quietly undo it.
    if not device.is_active and device.deactivated_reason is not DeactivatedReason.ROTATED:
        code = CODE_BY_REASON.get(device.deactivated_reason, ErrorCode.TOKEN_REVOKED)
        raise ApiError(code, f"device deactivated: {device.deactivated_reason}")

    account = session.get(Account, device.account_id)
    if account is None or account.status is not AccountStatus.ACTIVE:
        raise ApiError(ErrorCode.ACCOUNT_DELETED, "account is not active")
    return account


def _account_for_ssaid(session: Session, fields: DeviceFields) -> Account:
    """§4.4's RESTORE_PROMPT path, where the SSAID match is the entire credential.

    Which is why the guard at the end is not optional. Without it an `ANDROID_ID` would be a
    bearer token for someone else's ledger, and §4.1 is explicit that no fingerprint field
    is an identity — they are corroborating evidence for a *prompt*, and a prompt is all the
    merchant saw before he got here.
    """
    # §4.1: null or empty is never a match key. With no bearer either, there is no credential.
    if not fields.ssaid:
        raise ApiError(ErrorCode.TOKEN_INVALID, "no bearer token and no ssaid to match on")

    matched = matched_device(session, fields.ssaid)
    if matched is None:
        raise ApiError(ErrorCode.TOKEN_INVALID, "no active device matches this ssaid")

    account = session.get(Account, matched.account_id)
    if account is None:  # pragma: no cover — the join in matched_device already required it
        raise ApiError(ErrorCode.TOKEN_INVALID, "matched device has no active account")

    if account.phone_verified_at is not None:
        # I8, and the reason this fallback is not a hole: once an account has value, a device
        # identifier alone must never unlock it. §4.4 routes these accounts to
        # SIGN_IN_TO_RESTORE, and `token_invalid` sends the app back to bootstrap, which
        # probes again, sees `requires_otp` and lands there.
        logger.info("ssaid-only claim refused: account %s has a verified phone", account.id)
        raise ApiError(ErrorCode.TOKEN_INVALID, "account has a verified phone; otp required")

    return account


# --- the account payload -------------------------------------------------------------------


def _referred_count(session: Session, referral_code: str) -> int:
    """§11: how many accounts joined carrying this merchant's code.

    **One table.** `account.referred_by` is the resolved, validated answer — written at
    `bootstrap/create` only when the referrer string contained a real existing code — so
    counting it needs nothing else.

    **`attribution` is never read here, and that is the point of this function existing.**
    The install referrer sits in that table beside the GAID, and it is the most natural-looking
    place to count referrals from: it is literally the string Play hands over. Reading it would
    put a merchant-facing count one join away from an advertising identifier, which invariant 5
    and D11 forbid outright — *"once an ad identifier attaches to a borrower record it becomes
    a compliance problem"*. §11 says that isolation is enforced in code review rather than by
    the schema, so it is stated here where the review would happen.

    Every status counts. A merchant who joined through a referral and later deleted his khata
    still joined; §11 measures distribution, and a count that shrank when someone left would
    answer a different question from the one it is asked.
    """
    return (
        session.scalar(select(func.count(Account.id)).where(Account.referred_by == referral_code))
        or 0
    )


def account_payload(session: Session, account: Account) -> AccountOut:
    """The account block every endpoint returns, with §11's count filled in.

    One builder rather than `AccountOut.model_validate` at each call site: the count is not on
    the ORM row, so a direct validate silently yields zero — a referral screen that reads
    "nobody joined through you" for a merchant who referred nine people.
    """
    return AccountOut.model_validate(account).model_copy(
        update={"referred_count": _referred_count(session, account.referral_code)}
    )


# --- validate ----------------------------------------------------------------------------


def validate_session(
    session: Session, auth: AuthContext, request: ValidateRequest | None = None
) -> ValidateResponse:
    """§3.4. Reaching here at all means the token was live — `core/deps` has already raised
    the right 401 otherwise.

    The one thing that can change under it is §4.5's third rotation trigger: a fingerprint
    whose SSAID is not the one on the device row means this token is being presented by a
    *different handset*, which is what a Block Store cloud restore produces.
    """
    presented = request.device if request is not None else None
    rotated_token: str | None = None

    if presented is not None:
        now = utc_now()
        # The decision is intentionally first. Never refresh evidence before evaluating it:
        # doing so would repeat phase 4's probe bug and make every future SSAID compare equal.
        if _ssaid_changed(auth.device, presented):
            logger.info(
                "ssaid changed on a live token (device %s); rotating per §4.5",
                auth.device.id,
            )
            rotated_token = rotate_token(session, auth.account, presented, now)
            session.commit()
        elif _refresh_due(auth.device, now):
            _refresh_active_device(auth.device, presented, now)
            session.commit()

    shops = session.scalars(
        select(Shop)
        .where(Shop.account_id == auth.account.id, Shop.status == RowStatus.ACTIVE)
        .order_by(Shop.created_at, Shop.id)
    ).all()

    return ValidateResponse(
        account=account_payload(session, auth.account),
        shops=[ShopOut.model_validate(shop) for shop in shops],
        device_token=rotated_token,
    )


def _ssaid_changed(device: Device, presented: DeviceFields) -> bool:
    """Both sides must hold a real value before this can be true.

    §4.1: a null or empty SSAID is never a match key, and it is not a mismatch key either.
    Reading "absent" as "different" would rotate the token of every device with no SSAID on
    every single cold start — a permanent rotation loop for the exact population §4.1 warns
    about, and every one of them would land on ACTIVE_ELSEWHERE for no reason.
    """
    stored = (device.ssaid or "").strip()
    incoming = (presented.ssaid or "").strip()
    if not stored or not incoming:
        return False
    return stored != incoming


DEVICE_REFRESH_INTERVAL = timedelta(hours=24)


def _refresh_due(device: Device, now: datetime) -> bool:
    return device.last_seen_at is None or device.last_seen_at <= now - DEVICE_REFRESH_INTERVAL


def _refresh_active_device(device: Device, presented: DeviceFields, now: datetime) -> None:
    """Refresh authenticated context and **never** the row's SSAID.

    The incoming SSAID has already been evaluated by `_ssaid_changed`. Writing it here would
    destroy the detector for the next validate. A new SSAID belongs only on the new row
    `rotate_token` creates.
    """
    device.last_seen_at = now
    device.build_fp = presented.build_fp
    device.model = presented.model
    device.manufacturer = presented.manufacturer
    device.os_version = presented.os_version
    device.app_version = presented.app_version
    device.integrity_verdict = decode_integrity_token(presented.integrity_token)
