from datetime import datetime

from sqlalchemy import CHAR, ForeignKey, Index, Integer, String, text
from sqlalchemy.dialects.mysql import MEDIUMBLOB
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column
from models.enums import PhotoSlot, RowStatus, StorageKind, sa_enum


class Photo(Base):
    """`docs/SPEC.md` §2 and §9.

    Binary in the column, never base64 — base64 wastes a third of the space (D13).
    `storage_kind` exists so a later move to S3 is a per-row migration, not a schema change.
    """

    __tablename__ = "photo"
    __table_args__ = (Index("idx_account_slot", "account_id", "slot", "status"), TABLE_ARGS)

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    account_id: Mapped[str] = mapped_column(CHAR(36), ForeignKey("account.id"), nullable=False)
    # No foreign key: §2 declares none, and the owner slot has no shop.
    shop_id: Mapped[str | None] = mapped_column(CHAR(36), nullable=True)
    slot: Mapped[PhotoSlot] = mapped_column(sa_enum(PhotoSlot), nullable=False)
    storage_kind: Mapped[StorageKind] = mapped_column(
        sa_enum(StorageKind), nullable=False, server_default=text("'inline'")
    )
    content_type: Mapped[str] = mapped_column(
        String(32), nullable=False, server_default=text("'image/jpeg'")
    )
    # Attribute renamed off the column name so it does not shadow the builtin.
    data: Mapped[bytes | None] = mapped_column("bytes", MEDIUMBLOB, nullable=True)
    s3_key: Mapped[str | None] = mapped_column(String(255), nullable=True)
    byte_size: Mapped[int] = mapped_column(Integer, nullable=False)
    status: Mapped[RowStatus] = mapped_column(
        sa_enum(RowStatus), nullable=False, server_default=text("'active'")
    )
    created_at: Mapped[datetime] = created_at_column()
