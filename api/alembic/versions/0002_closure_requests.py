"""closure requests and the deactivated status

`docs/SPEC.md` §2 and §15, as changed. Two things, one
migration, because neither is any use without the other:

- `account_closure_request`, one row per time a merchant asks to close his khata. A table
  rather than columns on `account` because he may ask more than once and nothing is ever
  deleted, so the history has to hold more than one row.
- `account.status` gains `deactivated` — the value an operator sets by hand after
  reviewing a request. No code path writes it.

`deleted` stays in the ENUM. Invariant 3 is unconditional now, so nothing can reach it, but
dropping a member rewrites the column on every existing row to buy nothing.

Revision ID: 0002
Revises: 0001
Create Date: 2026-07-30

"""

from collections.abc import Sequence

import sqlalchemy as sa
from sqlalchemy.dialects import mysql

from alembic import op

# revision identifiers, used by Alembic.
revision: str = "0002"
down_revision: str | Sequence[str] | None = "0001"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    """Upgrade schema."""
    op.create_table(
        "account_closure_request",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("account_id", sa.CHAR(length=36), nullable=False),
        sa.Column(
            "reason_code",
            sa.Enum(
                "not_using",
                "using_another_app",
                "business_closed",
                "privacy_concern",
                "other",
                name="closurereason",
            ),
            nullable=False,
        ),
        sa.Column("reason_note", sa.String(length=500), nullable=True),
        sa.Column(
            "status",
            sa.Enum("open", "actioned", name="closurerequeststatus"),
            server_default=sa.text("'open'"),
            nullable=False,
        ),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.Column("actioned_at", sa.DateTime(), nullable=True),
        sa.ForeignKeyConstraint(
            ["account_id"],
            ["account.id"],
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_account", "account_closure_request", ["account_id"], unique=False)
    op.alter_column(
        "account",
        "status",
        existing_type=mysql.ENUM("active", "pending_delete", "deleted"),
        type_=sa.Enum("active", "pending_delete", "deactivated", "deleted", name="accountstatus"),
        existing_nullable=False,
        existing_server_default=sa.text("'active'"),
    )


def downgrade() -> None:
    """Downgrade schema — a local rollback, and it discards the closure history.

    Structural, like `0001`'s, and it is the only shape a downgrade of a new table can take.
    Invariant 3 governs what the *application* does with merchant records; it does not make a
    schema rollback impossible. Running this against anything holding real requests loses them,
    which is a reason not to run it there rather than a reason for it not to exist.
    """
    op.alter_column(
        "account",
        "status",
        existing_type=sa.Enum(
            "active", "pending_delete", "deactivated", "deleted", name="accountstatus"
        ),
        type_=mysql.ENUM("active", "pending_delete", "deleted"),
        existing_nullable=False,
        existing_server_default=sa.text("'active'"),
    )
    op.drop_index("idx_account", table_name="account_closure_request")
    op.drop_table("account_closure_request")
