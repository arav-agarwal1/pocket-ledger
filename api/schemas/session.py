"""`POST /v1/session/validate` and `POST /v1/session/claim` — `docs/SPEC.md` §3.4."""

from pydantic import BaseModel, ConfigDict

from models.enums import AccountStatus, RowStatus
from schemas.common import DeviceFields, UtcDateTime


class AccountOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    referral_code: str
    referred_by: str | None
    # In full, unmasked: this is the merchant's own number going back to the device that
    # holds his token, and settings has to display it. Masking applies where an
    # unauthenticated caller could see it — see `phone_masked` at probe.
    phone_e164: str | None
    phone_verified_at: UtcDateTime | None
    owner_name: str | None
    locale: str
    status: AccountStatus
    created_at: UtcDateTime
    # §11, added 2026-07-28: how many accounts carry this merchant's referral code. Derived
    # from `account.referred_by` and **never** from `attribution` — invariant 5 and D11 keep
    # advertising identifiers off every surface the ledger side reads, and the
    # install-referrer string is the most obvious-looking wrong place to count this from.
    #
    # Defaulted rather than required so `model_validate` on an ORM row cannot fail; every
    # caller goes through `services.identity.account_payload`, which fills it in.
    referred_count: int = 0


class ShopOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    name: str
    city: str | None
    status: RowStatus
    version: int
    created_at: UtcDateTime
    updated_at: UtcDateTime


class ValidateRequest(BaseModel):
    """Optional, and optional on purpose.

    §3.4 originally gave validate no body; §4.5 added one. A client
    that sends nothing behaves exactly as it did before and never rotates — which is what
    keeps §3's permanent long tail of old app versions working.
    """

    device: DeviceFields | None = None


class ValidateResponse(BaseModel):
    account: AccountOut
    # Active shops only. Deleted rows are retained forever (invariant 3) but this endpoint
    # answers "what is this device working with", not "what has ever existed" — the full
    # record, deletions included, comes back through /sync/pull and /account/export.
    shops: list[ShopOut]
    # Present only when presenting the fingerprint caused a §4.5 rotation — the Block Store
    # cloud-restore case, where a second handset arrives holding the first one's token.
    # Absent on every other 200, and the client then keeps the token it has.
    device_token: str | None = None


class ClaimRequest(BaseModel):
    """§3.4's `{ device{} }`.

    The bearer is optional here and nowhere else in §3.4 — see `core/deps.optional_bearer`.
    """

    device: DeviceFields


class ClaimResponse(BaseModel):
    # Returned exactly once, like every other token in the API (§3).
    device_token: str
    account_id: str
