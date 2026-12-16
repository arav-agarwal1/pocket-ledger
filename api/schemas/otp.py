"""`POST /v1/otp/send` and `POST /v1/otp/verify` — `docs/SPEC.md` §3.3 and §5."""

from datetime import date

from pydantic import BaseModel, ConfigDict, Field

from models.enums import OtpPurpose
from schemas.common import DeviceFields, UtcDateTime


class SendRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    # Validated against §5's India-only rule in the service, not by a pattern here, so the
    # failure arrives as §3.1's envelope rather than as pydantic's own 422 shape. The bounds
    # are still worth stating: `normalise_phone` strips separators before it matches, so a
    # long enough string of punctuation is work done before the rule that refuses it.
    phone_e164: str = Field(min_length=1, max_length=16)
    purpose: OtpPurpose


class SendResponse(BaseModel):
    challenge_id: str
    expires_at: UtcDateTime
    # Seconds until `otp_resend` is offered again — §5's 30-second cooldown. A number rather
    # than an instant because `otp_resend_in` counts down in seconds on the device.
    resend_after: int


class ConflictSummary(BaseModel):
    """§5: *"Both summaries are `{ shop_name, customer_count, total_outstanding_paise,
    last_used_date }`"*.

    Returned in full even though the client cannot render it yet — the four fields have one
    `%1$s` between them and composing a sentence in Kotlin is forbidden. That gap is a copy
    decision; the contract is complete on
    this side so the screen is the only thing left to build when the copy exists.
    """

    shop_name: str
    customer_count: int
    # Receivable only: the sum of positive customer balances. §7.2 forbids netting a
    # receivable against a payable into one figure, so this is not "the balance".
    total_outstanding_paise: int
    # A bare calendar date, exactly as `ProbeMasked.last_used_date` is — the two answer the
    # same question and a client that formats one formats the other.
    last_used_date: date | None


class VerifyConflict(BaseModel):
    existing_summary: ConflictSummary
    local_summary: ConflictSummary


class VerifyRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    # A UUID, as `otp_challenge.id` is. Bounded so a lookup cannot be attempted with an
    # arbitrarily long string — the miss is the same either way, but the work before it is not.
    challenge_id: str = Field(min_length=1, max_length=36)
    code: str = Field(min_length=1, max_length=16)
    device: DeviceFields
    # The merchant's answer to §5's collision, carried on a second call against the same
    # challenge. Absent on the first — The two values
    # it may take are `services.otp`'s `CHOICE_KEEP_THIS` and `CHOICE_KEEP_OLD`; anything
    # else is refused there, and this is only the length in front of it.
    choice: str | None = Field(default=None, max_length=16)


class VerifyResponse(BaseModel):
    """§3.3's `{ device_token, account_id, mode, conflict? }`, with the first two optional.

    They have to be: a `change_number_*` verification issues no token, and a conflict has not
    decided which account the caller belongs to yet. Both were implicitly non-null when
    `signin` was the only purpose that reached here.
    """

    mode: str
    device_token: str | None = None
    account_id: str | None = None
    conflict: VerifyConflict | None = None
