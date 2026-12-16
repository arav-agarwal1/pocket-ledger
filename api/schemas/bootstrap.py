"""`POST /v1/bootstrap/probe` and `POST /v1/bootstrap/create` — `docs/SPEC.md` §3.3, §4.2, §4.3."""

from datetime import date
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, model_validator

from schemas.common import MAX_INSTALL_REFERRER_CHARS, DeviceFields

# Invariant 9: English is the default and there is no auto-switching on device locale.
LOCALE_PATTERN = r"^[a-z]{2}(-[A-Za-z0-9]{2,8})?$"


class ProbeRequest(DeviceFields):
    install_referrer: str | None = Field(default=None, max_length=MAX_INSTALL_REFERRER_CHARS)


class ProbeMasked(BaseModel):
    """Enough for the owner to recognise his khata, not enough for a stranger to learn
    about someone's business (I7).

    §4.3's masking rules: never a customer name, never an amount, never a phone number in
    full. Adding a field here is a privacy decision, not a convenience.
    """

    customer_count: int
    last_used_date: date | None
    shop_name_masked: str


class ProbeResponse(BaseModel):
    match_found: bool
    # Absent when nothing matched. `strong` puts "Open this khata" first, `weak` puts
    # "Start a new khata" first — and that is the whole of its effect (§4.3). It never
    # bypasses OTP and never causes a silent restore.
    confidence: Literal["strong", "weak"] | None = None
    requires_otp: bool = False
    # The last four digits, never a composed mask —
    # `restore_signin_body` takes it directly: "Enter the number ending %1$s."
    phone_masked: str | None = None
    masked: ProbeMasked | None = None


class CreateRequest(DeviceFields):
    # Only honoured if it resolves to a real referral code. Never editable afterwards (§4.2).
    # Length only. The shape is `core.security.normalise_referral_code`'s job and it already
    # refuses anything that is not six characters of §11's alphabet — a pattern here would be
    # a second, subtly different copy of that rule, and it would have to tolerate the case
    # folding and surrounding whitespace that function deliberately accepts.
    referred_by: str | None = Field(default=None, max_length=32)
    locale: str = Field(default="en", pattern=LOCALE_PATTERN, max_length=8)
    gaid: str | None = Field(default=None, max_length=64)
    install_referrer: str | None = Field(default=None, max_length=MAX_INSTALL_REFERRER_CHARS)
    # Current clients create these locally before the first screen (§4.2). All three are
    # optional only for the permanent /v1 long tail: legacy clients omit all three and keep
    # the server-generated flow. A partial set cannot be interpreted safely.
    account_id: UUID | None = None
    shop_id: UUID | None = None
    device_token: str | None = Field(
        default=None,
        min_length=43,
        max_length=43,
        pattern=r"^[A-Za-z0-9_-]+$",
    )

    @model_validator(mode="after")
    def local_identity_is_all_present_or_all_absent(self) -> "CreateRequest":
        supplied = (
            self.account_id is not None,
            self.shop_id is not None,
            self.device_token is not None,
        )
        if any(supplied) and not all(supplied):
            raise ValueError("account_id, shop_id and device_token must be supplied together")
        return self

    @property
    def links_local_identity(self) -> bool:
        return self.account_id is not None


class CreateShop(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: str
    # Empty at creation. The client treats empty as "not yet named" and renders its own
    # label —
    name: str


class CreateResponse(BaseModel):
    account_id: str
    # Legacy mode returns a server-generated token once. Local-link mode returns the
    # client-supplied pending token on every identical retry; the server still stores only
    # its sha256 (§3, §4.2).
    device_token: str
    referral_code: str
    shop: CreateShop
