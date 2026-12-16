from datetime import datetime

from sqlalchemy import CHAR, DateTime, Index, String, text
from sqlalchemy.dialects.mysql import TINYINT
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column
from models.enums import OtpPurpose, sa_enum


class OtpChallenge(Base):
    """`docs/SPEC.md` §2 and §5. Stood up in phase 1 as part of the schema; the send and
    verify flows are phase 6.

    `attempts` is where §3.2's "5 attempts per challenge, then the challenge is dead" lives
    — a column, not a rate-limit store.
    """

    __tablename__ = "otp_challenge"
    __table_args__ = (Index("idx_phone", "phone_e164", "created_at"), TABLE_ARGS)

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    phone_e164: Mapped[str] = mapped_column(String(16), nullable=False)
    # sha256(code + challenge_id), never the plaintext code (§5).
    code_hash: Mapped[str] = mapped_column(CHAR(64), nullable=False)
    purpose: Mapped[OtpPurpose] = mapped_column(sa_enum(OtpPurpose), nullable=False)
    attempts: Mapped[int] = mapped_column(TINYINT, nullable=False, server_default=text("0"))
    consumed_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    created_at: Mapped[datetime] = created_at_column()
