from datetime import datetime

from sqlalchemy import CHAR, BigInteger, DateTime, Index, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column


class Attribution(Base):
    """`docs/SPEC.md` §2 and §11. Deliberately isolated.

    Invariant 5 and D11: advertising identifiers never join ledger tables. There
    is no foreign key to `account` on purpose — §2 declares none, and the absence is the
    point. Once an ad identifier attaches to a borrower record it becomes a compliance
    problem. Enforce the isolation in code review, not just intent.
    """

    __tablename__ = "attribution"
    __table_args__ = (Index("idx_account", "account_id"), TABLE_ARGS)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    account_id: Mapped[str] = mapped_column(CHAR(36), nullable=False)
    gaid: Mapped[str | None] = mapped_column(String(64), nullable=True)
    install_referrer: Mapped[str | None] = mapped_column(Text, nullable=True)
    referrer_click_ts: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    install_begin_ts: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    ip_coarse: Mapped[str | None] = mapped_column(String(64), nullable=True)
    created_at: Mapped[datetime] = created_at_column()
