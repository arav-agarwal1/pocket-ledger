"""`docs/SPEC.md` §3.4's account request bodies — §5's phone change and §15's closure request."""

from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, field_validator

from models.enums import ClosureReason
from schemas.session import AccountOut

# §15.2's cap. Trimmed first, so trailing whitespace never costs a merchant a character.
REASON_NOTE_MAX_LENGTH = 500


class PhoneChangeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    # The only field. Proof that both numbers were verified is two consumed challenges in
    # `otp_challenge`, not anything carried here —
    new_phone: str = Field(min_length=1, max_length=16)


class PhoneChangeResponse(BaseModel):
    account: AccountOut


class ClosureRequest(BaseModel):
    """§15.2. The reason is required, the note is not, and neither comes back out.

    `reason_code` is typed as the enum, so an unknown code is rejected by validation and leaves
    as §3.1's `400 validation_failed` — the app's five choices are the only five that exist,
    and a sixth arriving from anywhere is a bug rather than a new option.
    """

    model_config = ConfigDict(extra="forbid")

    reason_code: ClosureReason
    # The constraint sits on the `str` branch rather than on the field, so it applies to a
    # note and says nothing about the absence of one. Over-length is `400 validation_failed`
    # rather than a silent truncation: the form already caps the box at 500 characters, so
    # nothing the app sends can reach this, and quietly dropping the end of what a merchant
    # wrote is not better than telling him.
    reason_note: (
        Annotated[str, StringConstraints(strip_whitespace=True, max_length=REASON_NOTE_MAX_LENGTH)]
        | None
    ) = None

    @field_validator("reason_note")
    @classmethod
    def _empty_note_is_no_note(cls, value: str | None) -> str | None:
        """A box the merchant tapped into and left blank is not a note.

        Pydantic strips first, so this sees `""` rather than `"   "`. Storing an empty string
        would make a "did he write anything?" query answer yes.
        """
        return value or None
