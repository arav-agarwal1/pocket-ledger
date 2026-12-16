"""Every ENUM in `docs/SPEC.md` §2, as Python enums.

Typed rather than bare strings so a wrong value fails at the call site instead of at
the database. The `.value` strings are the contract — they appear in MySQL DDL and in
JSON on the wire, so they are not renamed without a schema
migration.
"""

from enum import StrEnum

from sqlalchemy import Enum as SAEnum


class AccountStatus(StrEnum):
    ACTIVE = "active"
    PENDING_DELETE = "pending_delete"
    # Set by an operator after reviewing a closure request — §15.5. No code path in
    # this repository writes it, deliberately: the review is the human step, and a service
    # that could set it would be a scheduled deactivation wearing a different name.
    DEACTIVATED = "deactivated"
    # Retained and unreachable. Nothing is ever hard-deleted (invariant 3, unconditional as of
    # 2026-07-30), so no account can arrive here — but dropping an ENUM member is a schema
    # migration against every existing row for no gain.
    DELETED = "deleted"


class ClosureReason(StrEnum):
    """§15.2's five codes. The merchant picks exactly one; the labels live in `strings.xml`."""

    NOT_USING = "not_using"
    USING_ANOTHER_APP = "using_another_app"
    BUSINESS_CLOSED = "business_closed"
    PRIVACY_CONCERN = "privacy_concern"
    OTHER = "other"


class ClosureRequestStatus(StrEnum):
    """`open` until a person reviews it and stamps `actioned_at` — §15.5."""

    OPEN = "open"
    ACTIONED = "actioned"


class DeactivatedReason(StrEnum):
    ROTATED = "rotated"
    REVOKED = "revoked"
    USER_SIGNOUT = "user_signout"
    ACCOUNT_DELETED = "account_deleted"


class RowStatus(StrEnum):
    """`shop`, `customer` and `photo`. Nothing is ever hard-deleted — invariant 3."""

    ACTIVE = "active"
    DELETED = "deleted"


class EntryStatus(StrEnum):
    ACTIVE = "active"
    SUPERSEDED = "superseded"
    DELETED = "deleted"


class EntryDirection(StrEnum):
    GIVEN = "given"
    RECEIVED = "received"


class EntryKind(StrEnum):
    NORMAL = "normal"
    OPENING_BALANCE = "opening_balance"


class NoteSource(StrEnum):
    TYPED = "typed"
    VOICE = "voice"


class PhotoSlot(StrEnum):
    OWNER = "owner"
    NAMEBOARD = "nameboard"
    INSIDE = "inside"
    INVENTORY = "inventory"


class StorageKind(StrEnum):
    INLINE = "inline"
    S3 = "s3"


class OtpPurpose(StrEnum):
    SIGNIN = "signin"
    CHANGE_NUMBER_OLD = "change_number_old"
    CHANGE_NUMBER_NEW = "change_number_new"


def sa_enum(enum_cls: type[StrEnum]) -> SAEnum:
    """A native MySQL ENUM carrying the member values, not the member names."""
    return SAEnum(
        enum_cls,
        values_callable=lambda cls: [member.value for member in cls],
        native_enum=True,
    )
