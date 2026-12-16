from datetime import datetime

from sqlalchemy import CHAR, DateTime, Index, String, text
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column, updated_at_column
from models.enums import AccountStatus, sa_enum


class Account(Base):
    """`docs/SPEC.md` §2.

    Linked by `bootstrap/create` from the client's provisional identity before the merchant
    knows an account exists — the point of the zero-signup design (§4.2).
    """

    __tablename__ = "account"
    __table_args__ = (
        Index("idx_phone", "phone_e164"),
        Index("idx_referral", "referral_code"),
        TABLE_ARGS,
    )

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    referral_code: Mapped[str] = mapped_column(CHAR(6), nullable=False, unique=True)
    referred_by: Mapped[str | None] = mapped_column(CHAR(6), nullable=True)
    phone_e164: Mapped[str | None] = mapped_column(String(16), nullable=True, unique=True)
    phone_verified_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    owner_name: Mapped[str | None] = mapped_column(String(120), nullable=True)
    locale: Mapped[str] = mapped_column(String(8), nullable=False, server_default=text("'en'"))
    status: Mapped[AccountStatus] = mapped_column(
        sa_enum(AccountStatus), nullable=False, server_default=text("'active'")
    )
    delete_requested_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    created_at: Mapped[datetime] = created_at_column()
    updated_at: Mapped[datetime] = updated_at_column()
