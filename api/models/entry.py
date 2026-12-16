from datetime import date, datetime

from sqlalchemy import CHAR, BigInteger, Date, DateTime, ForeignKey, Index, String, text
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column, updated_at_column
from models.enums import EntryDirection, EntryKind, EntryStatus, NoteSource, sa_enum


class Entry(Base):
    """`docs/SPEC.md` §2 and §7.

    `amount_paise` is an integer, end to end — invariant 10. `entry_date` is a local
    calendar date the merchant declares and may edit; `created_at` is server-assigned and
    immutable — invariant 8.
    """

    __tablename__ = "entry"
    __table_args__ = (
        Index("idx_customer", "customer_id", "status"),
        Index("idx_shop_date", "shop_id", "entry_date"),
        Index("idx_shop_version", "shop_id", "version"),
        TABLE_ARGS,
    )

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    customer_id: Mapped[str] = mapped_column(CHAR(36), ForeignKey("customer.id"), nullable=False)
    # Denormalised for indexing and version bumping. §6 requires it to agree with the
    # customer's shop; a mismatch is rejected as validation_failed.
    shop_id: Mapped[str] = mapped_column(CHAR(36), ForeignKey("shop.id"), nullable=False)
    direction: Mapped[EntryDirection] = mapped_column(sa_enum(EntryDirection), nullable=False)
    amount_paise: Mapped[int] = mapped_column(BigInteger, nullable=False)
    entry_date: Mapped[date] = mapped_column(Date, nullable=False)
    note: Mapped[str | None] = mapped_column(String(160), nullable=True)
    note_source: Mapped[NoteSource | None] = mapped_column(sa_enum(NoteSource), nullable=True)
    kind: Mapped[EntryKind] = mapped_column(
        sa_enum(EntryKind), nullable=False, server_default=text("'normal'")
    )
    status: Mapped[EntryStatus] = mapped_column(
        sa_enum(EntryStatus), nullable=False, server_default=text("'active'")
    )
    # No foreign key, deliberately: §2 declares none, and an edit chain must survive even
    # if the row it supersedes is later purged by account deletion.
    supersedes_id: Mapped[str | None] = mapped_column(CHAR(36), nullable=True)
    version: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default=text("0"))
    client_created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    created_at: Mapped[datetime] = created_at_column()
    updated_at: Mapped[datetime] = updated_at_column()
