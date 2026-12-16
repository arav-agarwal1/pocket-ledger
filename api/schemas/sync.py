"""`POST /v1/sync/push` and `GET /v1/sync/pull` — `docs/SPEC.md` §3.4 and §6.

The op union below is a discriminated union on `op`, which is what makes an op name and a
payload shape impossible to pair up wrongly: `upsert_entry` can only ever carry an entry
body, and a body that does not match its name is a 400 before any code runs.

**Seven of §3.4's nine op names are here.** The two photo ops arrive with phase 8. An op
name outside this union fails
schema validation and takes the whole batch with it, which is the correct loudness: an op
the server cannot apply is a client/server version mismatch, not a data condition, and the
server is always deployed ahead of the app.
"""

from datetime import date, datetime
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints

from models.enums import EntryDirection, EntryKind, EntryStatus, NoteSource, RowStatus
from schemas.bootstrap import LOCALE_PATTERN
from schemas.common import UtcDateTime

# §6: "Outbox batches up to 100 ops."
MAX_OPS_PER_BATCH = 100

# §6: "since_version returns everything above it ordered by version, paged at 500."
MAX_PULL_LIMIT = 500

# --- text ----------------------------------------------------------------------------------
#
# **Whitespace is stripped here; emptiness is refused in `services.sync`.** The split is §6's
# per-op rejection rule and it is not a stylistic one: a schema constraint that fails takes the
# *whole batch* with it as a 400, so a merchant with one blank name in a hundred queued ops
# would lose the ninety-nine good writes around it. Stripping cannot fail, so it belongs here;
# "this op has nothing in its name field" is a data condition about one op and belongs where
# §6 puts every other one, in a `_Rejected` that leaves its neighbours alone.

# §2: `shop.name VARCHAR(120)`, `customer.name VARCHAR(120)`, `account.owner_name VARCHAR(120)`.
Name = Annotated[str, StringConstraints(strip_whitespace=True, max_length=120)]

# §2: `shop.city VARCHAR(80)`.
City = Annotated[str, StringConstraints(strip_whitespace=True, max_length=80)]

# §7.5 and §2: `entry.note VARCHAR(160)`.
Note = Annotated[str, StringConstraints(strip_whitespace=True, max_length=160)]

# A client-generated UUID (invariant 4). Sized to `CHAR(36)` and never empty.
EntityId = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=36)]

# Invariant 10: integer paise, and a ceiling. There was none, which left `amount_paise` the
# one merchant-supplied number in the protocol with no upper bound at all — and the device
# sums a customer's entries into a `Long`, so a handful of rows near `BIGINT`'s ceiling
# overflow a balance rather than merely looking absurd. ₹100 crore is far past any khata this
# app is for and is what `AmountEntry`'s keypad on the device now tops out below.
MAX_AMOUNT_PAISE = 100_000_000_000

# `entry_date` is client-declared (D7) and backdating is deliberate (D8), so this is not a
# clock check — §7.5's future-date rule stays on the device and `clock_skew` stays the
# server's only answer to a wrong clock. These are the bounds of a date that could describe a
# real transaction at all.
MIN_ENTRY_DATE = date(2000, 1, 1)
MAX_ENTRY_DATE = date(2100, 1, 1)


class OpBase(BaseModel):
    """§3.4: *"Every op payload carries the entity `id` (client-generated UUID) and a
    `client_ts`."* Both are here rather than on each op, because both are the protocol.

    `client_ts` is stamped when the merchant tapped save, not when the op was pushed —
    §7.5's clock-skew check compares it against server time, and a re-stamped value would
    hide exactly the wrong clock it exists to catch.
    """

    model_config = ConfigDict(extra="forbid")

    id: EntityId
    client_ts: datetime


class UpsertShopOp(OpBase):
    op: Literal["upsert_shop"]
    name: Name
    city: City | None = None
    status: RowStatus


class UpsertCustomerOp(OpBase):
    op: Literal["upsert_customer"]
    shop_id: EntityId
    name: Name
    phone_e164: str | None = Field(default=None, min_length=1, max_length=16)
    status: RowStatus


class UpsertEntryOp(OpBase):
    op: Literal["upsert_entry"]
    customer_id: EntityId
    # §6: denormalised for indexing and version bumping, and asserted against the
    # customer's shop. A mismatch is rejected with `validation_failed`.
    shop_id: EntityId
    direction: EntryDirection
    # Bounded in `services.sync._upsert_entry` rather than here, beside the `> 0` rule it
    # belongs with — see the note above [MAX_AMOUNT_PAISE], and §6's per-op rejection.
    amount_paise: int
    entry_date: date
    note: Note | None = None
    note_source: NoteSource | None = None
    kind: EntryKind
    supersedes_id: EntityId | None = None


class UpsertAccountProfileOp(OpBase):
    """§3.4's `upsert_account_profile` — the only write path for `owner_name` and `locale`.

    `PATCH /v1/account` is documented in §3.4 and deliberately not implemented in v1: a
    settings edit has to survive being made offline, and the outbox is the machinery that
    makes that true.

    `id` is the `account_id`, and it is checked against the bearer's rather than trusted —
    the op names the row it writes, and every other op in this union names a row whose
    ownership is verified before it is touched.

    Both fields are optional and **absent means "leave alone"**, which is the one place this
    op differs from the others. `owner_name` is nullable in §2, so `null` is a real value the
    merchant can set by clearing the field; the client's `Json` is configured
    `encodeDefaults = false` and writes an explicit `null` for a cleared field and omits the
    key entirely for one it is not touching.
    """

    op: Literal["upsert_account_profile"]
    owner_name: Name | None = None
    # Shaped as well as bounded, matching `bootstrap.LOCALE_PATTERN`. The value is not checked
    # against a list of known languages — `services.sync` explains why — but "a language tag"
    # and "any eight characters" are different statements, and this column is read back by
    # every client on every cold start.
    locale: str | None = Field(default=None, max_length=8, pattern=LOCALE_PATTERN)


class DeleteCustomerOp(OpBase):
    op: Literal["delete_customer"]


class DeleteEntryOp(OpBase):
    op: Literal["delete_entry"]


class SupersedeEntryOp(OpBase):
    op: Literal["supersede_entry"]


SyncOp = Annotated[
    UpsertShopOp
    | UpsertCustomerOp
    | UpsertEntryOp
    | UpsertAccountProfileOp
    | DeleteCustomerOp
    | DeleteEntryOp
    | SupersedeEntryOp,
    Field(discriminator="op"),
]


class PushRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    # §6 caps the batch at 100. Enforced here so an oversized batch is a 400 rather than a
    # transaction that holds row locks for however long the client felt like sending.
    #
    # **No `min_length`, deliberately.** An empty batch was considered as abuse surface and
    # is not one: it writes nothing, commits nothing, and is already bounded by §3.2's 60 per
    # minute, which is the limit that actually governs how often it can be sent. Refusing it
    # would narrow the §3.4 contract for no gain, against `docs/CONVENTIONS.md`'s permanent long
    # tail of old app versions — and the current client cannot send one anyway
    # (`SyncEngine.pushEverything` breaks on an empty queue).
    ops: list[SyncOp] = Field(max_length=MAX_OPS_PER_BATCH)


class Rejection(BaseModel):
    """§6's `rejected[{uuid, reason}]`.

    Two reasons exist and they mean different things to the client. `missing_parent` is
    retryable — the parent has usually landed by the next push — and drives the repair path
    in §6. `validation_failed` is not: nothing about retrying the same op will change the
    answer.
    """

    uuid: str
    reason: Literal["missing_parent", "validation_failed"]


class PushResponse(BaseModel):
    accepted: list[str]
    rejected: list[Rejection]
    # Every shop the batch touched, at its version after the batch. The client compares
    # these against `sync_state` to decide whether a pull is owed.
    shop_versions: dict[str, int]
    # §7.5, added to §3.4. True when any op in this
    # batch carried a `client_ts` more than 24h from server time, in either direction.
    clock_skew: bool = False


class ShopOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    name: str
    city: str | None
    status: RowStatus
    version: int
    created_at: UtcDateTime
    updated_at: UtcDateTime


class CustomerOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    shop_id: str
    name: str
    phone_e164: str | None
    status: RowStatus
    version: int
    created_at: UtcDateTime
    updated_at: UtcDateTime


class EntryOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    customer_id: str
    shop_id: str
    direction: EntryDirection
    amount_paise: int
    entry_date: date
    note: str | None
    note_source: NoteSource | None
    kind: EntryKind
    status: EntryStatus
    supersedes_id: str | None
    version: int
    client_created_at: UtcDateTime
    created_at: UtcDateTime
    updated_at: UtcDateTime


class PullResponse(BaseModel):
    """§3.4's `{ shop, customers[], entries[], version, has_more }`.

    **No status filter anywhere.** Invariant 12 puts `superseded` and `deleted` rows on the
    device too — a merchant whose phone is destroyed gets his whole record back, edit chains
    and deletions included, not a filtered view of it.
    """

    shop: ShopOut
    customers: list[CustomerOut]
    entries: list[EntryOut]
    # The cursor the client stores in `sync_state`: the highest version it has now seen.
    version: int
    has_more: bool
