from datetime import datetime

from sqlalchemy import CHAR, Boolean, DateTime, ForeignKey, Index, String, text
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column
from models.enums import DeactivatedReason, sa_enum


class Device(Base):
    """`docs/SPEC.md` §2. One active device per account — invariant 2.

    The fingerprint columns are corroborating evidence for a restore prompt, never an
    identity (§4.1). They are written at `bootstrap/create`, `session/claim` and daily
    sync; **`bootstrap/probe` never writes here** —
    """

    __tablename__ = "device"
    __table_args__ = (
        Index("idx_ssaid_active", "ssaid", "is_active"),
        Index("idx_account", "account_id"),
        TABLE_ARGS,
    )

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    account_id: Mapped[str] = mapped_column(CHAR(36), ForeignKey("account.id"), nullable=False)
    # sha256 of the token, hex. The token itself is returned once and never stored (§3).
    token_hash: Mapped[str] = mapped_column(CHAR(64), nullable=False, unique=True)
    # `Boolean` renders as `tinyint(1)` on MySQL — identical DDL to §2's `TINYINT(1)`, but it
    # round-trips as a real bool rather than 0/1. `if not device.is_active` reads the same
    # either way; `is True` does not, and the column gates every authenticated request.
    is_active: Mapped[bool] = mapped_column(Boolean, nullable=False, server_default=text("1"))
    ssaid: Mapped[str | None] = mapped_column(String(32), nullable=True)
    build_fp: Mapped[str | None] = mapped_column(String(255), nullable=True)
    model: Mapped[str | None] = mapped_column(String(80), nullable=True)
    manufacturer: Mapped[str | None] = mapped_column(String(80), nullable=True)
    os_version: Mapped[str | None] = mapped_column(String(16), nullable=True)
    app_version: Mapped[str | None] = mapped_column(String(16), nullable=True)
    integrity_verdict: Mapped[str | None] = mapped_column(String(40), nullable=True)
    first_install_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    last_seen_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    created_at: Mapped[datetime] = created_at_column()
    deactivated_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    deactivated_reason: Mapped[DeactivatedReason | None] = mapped_column(
        sa_enum(DeactivatedReason), nullable=True
    )
