"""The sync protocol — `docs/SPEC.md` §6.

Single active device (I3) means no conflict resolution: there is never a second writer to
disagree with, so the server's job is to apply what arrives, in the order it arrives, and to
say what it did.

Three properties carry the whole protocol and each one is load-bearing:

1. **Ordering.** §6: *"Ops are sent in outbox insertion order and applied by the server in
   the order received, inside one transaction per batch."* A merchant offline creates a
   customer and then an entry against him; applying the entry first violates the foreign
   key. Nothing here sorts, groups or parallelises a batch.
2. **Per-op rejection inside one transaction.** A rejected op must not roll back the ops
   around it (§6 rejects *that op only* and continues), so every op runs inside its own
   SAVEPOINT within the batch transaction.
3. **Idempotency.** D4: duplicate entries destroy trust faster than any other defect. A
   repeat of an op that has already been applied is accepted, writes nothing, and does not
   bump a version. That last clause is not a nicety: a redelivered batch that bumped
   versions would push every client into a pull for rows that had not changed.
"""

import logging
import re
from datetime import timedelta

from sqlalchemy import select
from sqlalchemy.orm import Session

from core.clock import to_naive_utc, utc_now
from core.deps import AuthContext
from core.errors import ApiError, ErrorCode
from models.customer import Customer
from models.entry import Entry
from models.enums import EntryStatus, RowStatus
from models.shop import Shop
from schemas.sync import (
    MAX_AMOUNT_PAISE,
    MAX_ENTRY_DATE,
    MAX_PULL_LIMIT,
    MIN_ENTRY_DATE,
    CustomerOut,
    DeleteCustomerOp,
    DeleteEntryOp,
    EntryOut,
    PullResponse,
    PushRequest,
    PushResponse,
    Rejection,
    ShopOut,
    SupersedeEntryOp,
    SyncOp,
    UpsertAccountProfileOp,
    UpsertCustomerOp,
    UpsertEntryOp,
    UpsertShopOp,
)

logger = logging.getLogger(__name__)

# §7.5: "If |client_ts - server_time| > 24h, the push response sets clock_skew: true."
CLOCK_SKEW_LIMIT = timedelta(hours=24)

MISSING_PARENT = "missing_parent"
VALIDATION_FAILED = "validation_failed"

# E.164 in the general case — a leading `+`, a non-zero country code, 8 to 15 digits. See
# `_require_phone` for why this is not §5's stricter India-only pattern.
E164_SHAPE = re.compile(r"^\+[1-9]\d{7,14}$")


class _Rejected(Exception):
    """Raised inside an op's SAVEPOINT so the partial write is rolled back with it."""

    def __init__(self, reason: str, detail: str) -> None:
        super().__init__(detail)
        self.reason = reason
        self.detail = detail


# --- push ---------------------------------------------------------------------------------


def push(session: Session, auth: AuthContext, request: PushRequest) -> PushResponse:
    """Apply a batch in order, in one transaction, rejecting per op.

    The shop cache doubles as the row-lock set: a shop is loaded `FOR UPDATE` the first time
    the batch touches it and held until commit. `shop.version` is a counter that every
    accepted write increments, so two overlapping pushes from the same device — a retry
    racing the request it is retrying — must not interleave on it.
    """
    accepted: list[str] = []
    rejected: list[Rejection] = []
    shops: dict[str, Shop] = {}

    for op in request.ops:
        try:
            with session.begin_nested():
                _apply(session, auth, op, shops)
        except _Rejected as rejection:
            logger.info("op %s rejected: %s (%s)", op.op, rejection.reason, rejection.detail)
            rejected.append(Rejection(uuid=op.id, reason=rejection.reason))
        else:
            accepted.append(op.id)

    session.commit()

    return PushResponse(
        accepted=accepted,
        rejected=rejected,
        shop_versions={shop_id: shop.version for shop_id, shop in shops.items()},
        clock_skew=_has_clock_skew(request),
    )


def _has_clock_skew(request: PushRequest) -> bool:
    """§7.5, over the whole batch.

    The comparison is against the op's own `client_ts` — the moment the merchant tapped save
    — not against the moment the batch was sent, because a batch written offline on Tuesday
    and pushed on Wednesday is not a wrong clock.
    """
    now = utc_now()
    for op in request.ops:
        client_ts = to_naive_utc(op.client_ts)
        if client_ts is not None and abs(client_ts - now) > CLOCK_SKEW_LIMIT:
            return True
    return False


def _apply(session: Session, auth: AuthContext, op: SyncOp, shops: dict[str, Shop]) -> None:
    if isinstance(op, UpsertShopOp):
        _upsert_shop(session, auth, op, shops)
    elif isinstance(op, UpsertCustomerOp):
        _upsert_customer(session, auth, op, shops)
    elif isinstance(op, UpsertEntryOp):
        _upsert_entry(session, auth, op, shops)
    elif isinstance(op, UpsertAccountProfileOp):
        _upsert_account_profile(auth, op)
    elif isinstance(op, DeleteCustomerOp):
        _delete_customer(session, auth, op, shops)
    elif isinstance(op, DeleteEntryOp):
        _set_entry_status(session, auth, op, shops, EntryStatus.DELETED)
    elif isinstance(op, SupersedeEntryOp):
        _set_entry_status(session, auth, op, shops, EntryStatus.SUPERSEDED)
    else:  # pragma: no cover — the discriminated union admits nothing else
        raise _Rejected(VALIDATION_FAILED, f"unsupported op {op!r}")


def _load_shop(
    session: Session, auth: AuthContext, shops: dict[str, Shop], shop_id: str
) -> Shop | None:
    """This account's shop, locked for the rest of the batch, or None.

    Ownership is part of the lookup rather than a check after it. Invariant 12 makes every
    ledger row owned by an `account_id`, and a query that can return another account's shop
    is one forgotten `if` away from writing into it.
    """
    if shop_id in shops:
        return shops[shop_id]
    shop = session.scalar(
        select(Shop).where(Shop.id == shop_id, Shop.account_id == auth.account.id).with_for_update()
    )
    if shop is not None:
        shops[shop_id] = shop
    return shop


def _bump(shop: Shop) -> int:
    """§6: *"`shop.version` is bumped on every accepted write."*

    The bumped value is stamped on the row that caused it, which is what makes
    `since_version` a total order over a shop's rows: versions are unique within a shop, so
    a pull can page on them without a tie-break and without ever skipping a row.
    """
    shop.version += 1
    return shop.version


def _require_text(value: str, field: str) -> str:
    """§6's per-op rejection for a field that arrived with nothing in it.

    The schema has already stripped the whitespace, so this sees `""` rather than `"   "`.
    Here rather than as a `min_length` constraint because a schema failure is a 400 for the
    *batch*: one blank name would cost a merchant the ninety-nine good ops queued beside it,
    and §6 rejects that op only. Not retryable — nothing about sending the same empty string
    again changes the answer — so `validation_failed`, not `missing_parent`.
    """
    if not value:
        raise _Rejected(VALIDATION_FAILED, f"{field} is empty")
    return value


def _require_phone(phone_e164: str | None) -> None:
    """The **customer's** number (§6.4), which is never verified and never sent an OTP.

    So this is not §5's India-only rule — `services.otp.normalise_phone` owns that, for the
    merchant's own number, and applying it here would refuse a number a merchant legitimately
    keeps for a customer abroad. What it refuses is free text: this column is what
    `customer_send_statement` hands to WhatsApp, and "a phone number" and "up to sixteen
    characters" are different statements.
    """
    if phone_e164 is not None and not E164_SHAPE.match(phone_e164):
        raise _Rejected(VALIDATION_FAILED, "phone_e164 is not an E.164 number")


def _upsert_shop(
    session: Session, auth: AuthContext, op: UpsertShopOp, shops: dict[str, Shop]
) -> None:
    _require_text(op.name, "shop name")
    existing = _load_shop(session, auth, shops, op.id)

    if existing is None:
        if session.get(Shop, op.id) is not None:
            # A client UUID colliding with another account's row. Not retryable, and not
            # "missing" — the row is there, it is simply not this account's.
            raise _Rejected(VALIDATION_FAILED, "shop id belongs to another account")
        shop = Shop(
            id=op.id,
            account_id=auth.account.id,
            name=op.name,
            city=op.city,
            status=op.status,
            version=0,
        )
        session.add(shop)
        # Cached before the flush so a customer op later in this same batch finds its
        # parent. §6's whole reason for ordering a batch is that the parent arrives first.
        shops[shop.id] = shop
        _bump(shop)
        return

    if (existing.name, existing.city, existing.status) == (op.name, op.city, op.status):
        return
    existing.name, existing.city, existing.status = op.name, op.city, op.status
    _bump(existing)


def _upsert_customer(
    session: Session, auth: AuthContext, op: UpsertCustomerOp, shops: dict[str, Shop]
) -> None:
    _require_text(op.name, "customer name")
    _require_phone(op.phone_e164)

    shop = _load_shop(session, auth, shops, op.shop_id)
    if shop is None:
        raise _Rejected(MISSING_PARENT, f"shop {op.shop_id} not found for this account")

    existing = session.get(Customer, op.id)
    if existing is None:
        session.add(
            Customer(
                id=op.id,
                shop_id=op.shop_id,
                name=op.name,
                phone_e164=op.phone_e164,
                status=op.status,
                version=_bump(shop),
            )
        )
        return

    if existing.shop_id != op.shop_id:
        # A customer belongs to the shop he was created in. Moving him would silently
        # restate two shops' totals, and §3.4 has no op that means "move".
        raise _Rejected(VALIDATION_FAILED, "customer cannot change shop")

    if (existing.name, existing.phone_e164, existing.status) == (
        op.name,
        op.phone_e164,
        op.status,
    ):
        # An already-applied op arriving again. Accepted, written nowhere, and — the part
        # that matters — no version bump: a redelivered batch that bumped versions would
        # push every other client into a pull for rows that did not change.
        return

    existing.name, existing.phone_e164, existing.status = op.name, op.phone_e164, op.status
    existing.version = _bump(shop)


def _upsert_entry(
    session: Session, auth: AuthContext, op: UpsertEntryOp, shops: dict[str, Shop]
) -> None:
    customer = session.get(Customer, op.customer_id)
    if customer is None:
        raise _Rejected(MISSING_PARENT, f"customer {op.customer_id} not found")

    shop = _load_shop(session, auth, shops, customer.shop_id)
    if shop is None:
        raise _Rejected(MISSING_PARENT, "customer's shop not found for this account")

    # §6's referential validation, verbatim: "the server asserts
    # entry.shop_id == customer.shop_id and rejects with validation_failed on mismatch".
    if op.shop_id != customer.shop_id:
        raise _Rejected(VALIDATION_FAILED, "entry.shop_id disagrees with customer.shop_id")

    # §7.5. The other half of §7.5 — entry_date not in the future — is deliberately not
    # enforced here: the client blocks it at the form, and a device whose clock is wrong
    # would otherwise have real entries rejected outright. `clock_skew` on the response is
    # what §7.5 gives that case, and it costs the merchant nothing he typed.
    if op.amount_paise <= 0:
        raise _Rejected(VALIDATION_FAILED, "amount_paise must be positive")
    # The ceiling, which §7.5 never had. Not a judgement about how much udhaar a shop can
    # carry — it is four orders of magnitude past any real one — but the device totals a
    # customer's entries into a signed 64-bit value, so entries near `BIGINT`'s ceiling
    # overflow a *balance* rather than merely looking wrong. `AmountEntry`'s keypad tops out
    # below this, so no amount a merchant can type reaches it.
    if op.amount_paise > MAX_AMOUNT_PAISE:
        raise _Rejected(VALIDATION_FAILED, f"amount_paise exceeds {MAX_AMOUNT_PAISE}")
    # Backdating stays allowed without limit (D8) and future-dating stays the device's rule.
    # This is only the range in which a date could describe a transaction at all — a year
    # outside it is a corrupt field, and it would sort ahead of or behind every real row in
    # a statement forever.
    if not MIN_ENTRY_DATE <= op.entry_date < MAX_ENTRY_DATE:
        raise _Rejected(VALIDATION_FAILED, f"entry_date {op.entry_date} is out of range")

    existing = session.get(Entry, op.id)
    if existing is not None:
        # §7.1 makes an entry immutable once written: an edit supersedes it and inserts a
        # new row with a new UUID, a delete changes status. So a second op on an existing
        # id is always a redelivery, and the first write wins. This is what makes §19's
        # "push the same entry UUID three times, expect one row" hold — and it is why a
        # redelivered upsert cannot resurrect a row that a later delete already closed.
        return

    session.add(
        Entry(
            id=op.id,
            customer_id=op.customer_id,
            shop_id=op.shop_id,
            direction=op.direction,
            amount_paise=op.amount_paise,
            entry_date=op.entry_date,
            note=op.note,
            note_source=op.note_source,
            kind=op.kind,
            status=EntryStatus.ACTIVE,
            supersedes_id=op.supersedes_id,
            version=_bump(shop),
            # Invariant 8: client-declared, and the only timestamp on this row that is.
            client_created_at=to_naive_utc(op.client_ts),
        )
    )


def _upsert_account_profile(auth: AuthContext, op: UpsertAccountProfileOp) -> None:
    """§3.4's `upsert_account_profile`: `owner_name` and `locale`, and nothing else.

    **No version bump, and no shop touched.** `account` is not in a shop's version stream, so
    there is nothing here for `since_version` to page over — the profile comes back to the
    device through `session/validate`'s `{ account, shops[] }`, which every cold start already
    calls. Bumping a shop for a change to the account row would push every client into a pull
    for rows that had not changed.

    Idempotent on the account id under §6's apply-if-content-differs rule, like every other
    `upsert_*`. There is no version to leave alone here, but the rule still earns its keep:
    `updated_at` is `ON UPDATE CURRENT_TIMESTAMP`, and a redelivered batch that restamped it
    would make an untouched profile look freshly edited.
    """
    if op.id != auth.account.id:
        # The op names the row it writes, so the name is checked rather than trusted. Every
        # other op in this batch has its ownership verified before it is touched; this one
        # would otherwise be the single write in the protocol that takes the client's word.
        raise _Rejected(VALIDATION_FAILED, "account profile op names another account")

    fields = op.model_fields_set
    changed = False

    # Absent means "leave alone"; an explicit null means "clear". `owner_name` is nullable in
    # §2, so both are real intentions and only `model_fields_set` can tell them apart — a
    # merchant clearing his name must not have the op read as "no opinion".
    if "owner_name" in fields:
        owner_name = op.owner_name.strip() if op.owner_name else None
        if owner_name != auth.account.owner_name:
            auth.account.owner_name = owner_name
            changed = True

    # Invariant 9: the locale the merchant chose, never one derived from his handset. The
    # value is not checked against a list of known languages — the app ships locales the
    # server has no opinion about, and refusing an unknown one would make adding a
    # translation a server release. §2 makes the column NOT NULL, so unlike `owner_name`
    # there is no "clear it" here and a null is the same as an absent key.
    if "locale" in fields and op.locale and op.locale != auth.account.locale:
        auth.account.locale = op.locale
        changed = True

    if not changed:
        logger.info("account profile op for %s changed nothing", auth.account.id)


def _delete_customer(
    session: Session, auth: AuthContext, op: DeleteCustomerOp, shops: dict[str, Shop]
) -> None:
    customer = session.get(Customer, op.id)
    if customer is None:
        raise _Rejected(MISSING_PARENT, f"customer {op.id} not found")

    shop = _load_shop(session, auth, shops, customer.shop_id)
    if shop is None:
        raise _Rejected(MISSING_PARENT, "customer's shop not found for this account")

    # §3.4: idempotent on `(id, status)`. Already deleted is already done.
    if customer.status is RowStatus.DELETED:
        return

    # Invariant 3: a status change, never a row removal. His entries are untouched, which is
    # what `customer_delete_confirm` promises the merchant.
    customer.status = RowStatus.DELETED
    customer.version = _bump(shop)


def _set_entry_status(
    session: Session,
    auth: AuthContext,
    op: DeleteEntryOp | SupersedeEntryOp,
    shops: dict[str, Shop],
    status: EntryStatus,
) -> None:
    entry = session.get(Entry, op.id)
    if entry is None:
        # The entry's own `upsert_entry` has not landed — usually because it was rejected
        # earlier in this same batch. Retryable, and the client's repair path re-enqueues
        # the parent ahead of it.
        raise _Rejected(MISSING_PARENT, f"entry {op.id} not found")

    shop = _load_shop(session, auth, shops, entry.shop_id)
    if shop is None:
        raise _Rejected(MISSING_PARENT, "entry's shop not found for this account")

    if entry.status is status:
        return

    if entry.status is not EntryStatus.ACTIVE:
        # Already closed, by the other of the two. Neither reopens a row nor rewrites which
        # way it was closed: a delete that arrived after a supersede does not make the row
        # deleted, and a supersede after a delete does not lose the deletion. Both are
        # accepted so the client stops retrying.
        logger.info("entry %s already %s; leaving it", op.id, entry.status)
        return

    entry.status = status
    entry.version = _bump(shop)


# --- pull ---------------------------------------------------------------------------------


def pull(
    session: Session,
    auth: AuthContext,
    shop_id: str,
    since_version: int,
    limit: int,
) -> PullResponse:
    """§6: *"`since_version` returns everything above it ordered by `version`, paged at 500."*

    `since_version = 0` is a full pull, which is both a first sync and §6's re-pull remedy.
    It is the same code path either way — there is no separate "restore" query to drift.
    """
    shop = session.scalar(
        select(Shop).where(Shop.id == shop_id, Shop.account_id == auth.account.id)
    )
    if shop is None:
        raise ApiError(ErrorCode.NOT_FOUND, f"shop {shop_id} not found for this account")

    page_size = max(1, min(limit, MAX_PULL_LIMIT))
    # One more than the page, from each side, so "is there anything after this page" is
    # answered without a second round trip or a count.
    probe = page_size + 1

    customers = list(
        session.scalars(
            select(Customer)
            .where(Customer.shop_id == shop_id, Customer.version > since_version)
            .order_by(Customer.version)
            .limit(probe)
        )
    )
    entries = list(
        session.scalars(
            select(Entry)
            .where(Entry.shop_id == shop_id, Entry.version > since_version)
            .order_by(Entry.version)
            .limit(probe)
        )
    )

    # Versions are unique within a shop — one counter, incremented per accepted write — so
    # merging the two streams on `version` is a total order with no tie-break needed, and
    # paging on it can never skip or repeat a row.
    merged = sorted([*customers, *entries], key=lambda row: row.version)
    has_more = len(merged) > page_size
    page = merged[:page_size]

    return PullResponse(
        shop=ShopOut.model_validate(shop),
        customers=[CustomerOut.model_validate(row) for row in page if isinstance(row, Customer)],
        entries=[EntryOut.model_validate(row) for row in page if isinstance(row, Entry)],
        # With a page left over, the cursor is the last row actually delivered. With
        # nothing left over it is the shop's counter, which is the high-water mark for
        # everything in the shop — including a shop rename, which touches no child row.
        version=page[-1].version if has_more else shop.version,
        has_more=has_more,
    )
