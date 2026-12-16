from datetime import datetime

from sqlalchemy import CHAR, BigInteger, ForeignKey, Index, String, text
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column, updated_at_column
from models.enums import RowStatus, sa_enum


class Shop(Base):
    """`docs/SPEC.md` §2.

    `bootstrap/create` links the client's empty-named provisional shop, so the ledger never
    waits on onboarding (§4.2). Empty means "not yet named" and the client renders its own
    label —
    """

    __tablename__ = "shop"
    __table_args__ = (Index("idx_account", "account_id", "status"), TABLE_ARGS)

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    account_id: Mapped[str] = mapped_column(CHAR(36), ForeignKey("account.id"), nullable=False)
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    city: Mapped[str | None] = mapped_column(String(80), nullable=True)
    status: Mapped[RowStatus] = mapped_column(
        sa_enum(RowStatus), nullable=False, server_default=text("'active'")
    )
    # Bumped on every accepted write; the client's pull cursor (§6).
    version: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default=text("0"))
    created_at: Mapped[datetime] = created_at_column()
    updated_at: Mapped[datetime] = updated_at_column()
