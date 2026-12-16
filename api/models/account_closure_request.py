from datetime import datetime

from sqlalchemy import CHAR, DateTime, ForeignKey, Index, String, text
from sqlalchemy.orm import Mapped, mapped_column

from core.db import Base
from models.base import TABLE_ARGS, created_at_column
from models.enums import ClosureReason, ClosureRequestStatus, sa_enum


class AccountClosureRequest(Base):
    """`docs/SPEC.md` §2 and §15 — one row per time a merchant asks to close his khata.

    **A table rather than columns on `account`, and the reason is the policy itself.** A
    merchant may request closure, sign back in inside §15.4's window and cancel, then ask again
    months later; and nothing in this product is ever deleted. Columns on `account` could hold
    only the most recent reason and would overwrite the earlier one, which is exactly the thing
    invariant 3 forbids. The history has to be able to hold more than one row.

    Nothing here is a deletion marker. `status` tracks whether a person has looked at the
    request yet; the account it points at, and everything under it, stays on disk either way.
    """

    __tablename__ = "account_closure_request"
    __table_args__ = (Index("idx_account", "account_id"), TABLE_ARGS)

    id: Mapped[str] = mapped_column(CHAR(36), primary_key=True)
    account_id: Mapped[str] = mapped_column(CHAR(36), ForeignKey("account.id"), nullable=False)
    reason_code: Mapped[ClosureReason] = mapped_column(sa_enum(ClosureReason), nullable=False)
    # Optional, trimmed and capped at the column width before it ever reaches here. Never read
    # back to the merchant — §15.2 — so nothing in the API renders it.
    reason_note: Mapped[str | None] = mapped_column(String(500), nullable=True)
    status: Mapped[ClosureRequestStatus] = mapped_column(
        sa_enum(ClosureRequestStatus), nullable=False, server_default=text("'open'")
    )
    created_at: Mapped[datetime] = created_at_column()
    # Stamped by hand alongside `account.status='deactivated'`. No code path writes it (§15.5).
    actioned_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
