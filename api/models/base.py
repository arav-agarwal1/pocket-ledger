"""Shared column shapes. `docs/SPEC.md` §2 is the authority for every one of them."""

from datetime import datetime

from sqlalchemy import DateTime, text
from sqlalchemy.orm import Mapped, mapped_column

# Every table in §2 is InnoDB. utf8mb4 so a shop name in Devanagari — or an emoji in a
# note — stores without truncation.
TABLE_ARGS = {"mysql_engine": "InnoDB", "mysql_charset": "utf8mb4"}


def created_at_column() -> Mapped[datetime]:
    """Server-assigned and immutable — invariant 8."""
    return mapped_column(DateTime, nullable=False, server_default=text("CURRENT_TIMESTAMP"))


def updated_at_column() -> Mapped[datetime]:
    return mapped_column(
        DateTime,
        nullable=False,
        server_default=text("CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP"),
    )
