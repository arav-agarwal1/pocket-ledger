"""Shapes shared across request and response models."""

from datetime import datetime
from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, PlainSerializer

from core.clock import to_utc_aware


def _iso_z(value: datetime) -> str:
    """ISO-8601 with a `Z`, per `docs/SPEC.md` §14 — not `+00:00`.

    Stored instants are naive UTC, so they are made aware before formatting. The app parses
    one timestamp format and only one.
    """
    aware = to_utc_aware(value)
    assert aware is not None
    return aware.isoformat().replace("+00:00", "Z")


UtcDateTime = Annotated[datetime, PlainSerializer(_iso_z, return_type=str)]

# A Play Integrity verdict is a JWS — three base64 segments, a few kilobytes in practice.
# Generous enough that a real token is never the thing refused.
MAX_INTEGRITY_TOKEN_CHARS = 8192

# The Play Install Referrer string. Play itself builds it from the `referrer` query parameter
# on a store link (§11), and it reaches three endpoints unvalidated because the app passes on
# whatever Play hands it. A bound is the only thing that can be said about it safely.
MAX_INSTALL_REFERRER_CHARS = 1024


def blank_to_none(value: str | None) -> str | None:
    """`""` is a field that was sent and left empty, which is not a value.

    Used by every optional text field whose constraint strips whitespace first, so a box the
    merchant tapped into and left blank stores `NULL` rather than an empty string — the same
    rule `schemas.account.ClosureRequest` applies to its note, applied everywhere else.
    """
    return value or None


class DeviceFields(BaseModel):
    """The fingerprint from §4.1, as it arrives at probe, create and claim.

    Every field is nullable, and that is not laziness: `ssaid` is null or empty on a small
    number of devices and on some emulators, and §4.1 is explicit that null means "no match
    possible", never a match key. The keys are required so a client that has not wired a
    field up fails loudly in development instead of silently degrading every restore.

    No field here is an identity. They are corroborating evidence for a restore prompt.
    """

    model_config = ConfigDict(extra="forbid")

    ssaid: str | None = Field(max_length=32)
    build_fp: str | None = Field(max_length=255)
    model: str | None = Field(max_length=80)
    manufacturer: str | None = Field(max_length=80)
    os_version: str | None = Field(max_length=16)
    app_version: str | None = Field(max_length=16)
    first_install_at: datetime | None = None
    # Accepted and stored nowhere in v1. Decoding a Play Integrity token needs Google API
    # credentials, and §4.1 says the verdict is logged and never used to block — that
    # logging is phase 9.
    #
    # Bounded even though nothing reads it. Every other field here has a length because §2
    # gives it a column; this one had none for the opposite reason — there is no column — and
    # an unbounded string on the one endpoint that mints accounts is a field a caller can
    # make as large as the body limit allows. A real Play Integrity verdict is a JWS of a
    # few kilobytes.
    integrity_token: str | None = Field(default=None, max_length=MAX_INTEGRITY_TOKEN_CHARS)
