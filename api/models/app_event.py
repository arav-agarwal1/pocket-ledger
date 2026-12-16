from datetime import datetime
from typing import Any

from sqlalchemy import CHAR, BigInteger, DateTime, Index, String
from sqlalchemy.dialects.mysql import JSON
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column


class AppEvent(Base):
    """`docs/SPEC.md` §2 and §10. The catalogue in §10 is complete — anything not listed
    there does not get logged.

    No foreign key on `account_id`: account deletion nulls it rather than deleting the row
    (§15), and `restore_prompt_shown` is written for the matched account by a caller who
    has not authenticated as it (§4.3).
    """

    __tablename__ = "app_event"
    __table_args__ = (
        Index("idx_name_ts", "name", "server_ts"),
        Index("idx_account", "account_id"),
        TABLE_ARGS,
    )

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    account_id: Mapped[str | None] = mapped_column(CHAR(36), nullable=True)
    shop_id: Mapped[str | None] = mapped_column(CHAR(36), nullable=True)
    name: Mapped[str] = mapped_column(String(64), nullable=False)
    props: Mapped[dict[str, Any] | None] = mapped_column(JSON, nullable=True)
    app_version: Mapped[str | None] = mapped_column(String(16), nullable=True)
    client_ts: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    server_ts: Mapped[datetime] = created_at_column()
