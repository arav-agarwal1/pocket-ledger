from datetime import datetime

from sqlalchemy import CHAR, BigInteger, ForeignKey, Index, String, text
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column, updated_at_column
from models.enums import RowStatus, sa_enum


class Customer(Base):
    """`docs/SPEC.md` §2. Deleted customers keep `status='deleted'` forever — invariant 3."""

    __tablename__ = "customer"
    __table_args__ = (Index("idx_shop", "shop_id", "status"), TABLE_ARGS)

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    shop_id: Mapped[str] = mapped_column(CHAR(36), ForeignKey("shop.id"), nullable=False)
    name: Mapped[str] = mapped_column(String(120), nullable=False)
    phone_e164: Mapped[str | None] = mapped_column(String(16), nullable=True)
    status: Mapped[RowStatus] = mapped_column(
        sa_enum(RowStatus), nullable=False, server_default=text("'active'")
    )
    version: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default=text("0"))
    created_at: Mapped[datetime] = created_at_column()
    updated_at: Mapped[datetime] = updated_at_column()
