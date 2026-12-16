"""initial schema

Every table in `docs/SPEC.md` §2, phase 1. `account`, `device` and `shop` are written by
bootstrap in this phase; `customer`, `entry`, `photo`, `app_event` (written at probe) and
`otp_challenge` are stood up now because the schema is one unit and later phases fill them.

Two indexes look redundant and are not mistakes: `idx_phone` on `account` and `idx_referral`
duplicate the UNIQUE constraints on the same columns. §2 declares both, so both are here.

Revision ID: 0001
Revises:
Create Date: 2026-07-27

"""

from collections.abc import Sequence

import sqlalchemy as sa
from sqlalchemy.dialects import mysql

from alembic import op

# revision identifiers, used by Alembic.
revision: str = "0001"
down_revision: str | Sequence[str] | None = None
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    """Upgrade schema."""
    op.create_table(
        "account",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("referral_code", sa.CHAR(length=6), nullable=False),
        sa.Column("referred_by", sa.CHAR(length=6), nullable=True),
        sa.Column("phone_e164", sa.String(length=16), nullable=True),
        sa.Column("phone_verified_at", sa.DateTime(), nullable=True),
        sa.Column("owner_name", sa.String(length=120), nullable=True),
        sa.Column("locale", sa.String(length=8), server_default=sa.text("'en'"), nullable=False),
        sa.Column(
            "status",
            sa.Enum("active", "pending_delete", "deleted", name="accountstatus"),
            server_default=sa.text("'active'"),
            nullable=False,
        ),
        sa.Column("delete_requested_at", sa.DateTime(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(),
            server_default=sa.text("CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP"),
            nullable=False,
        ),
        sa.PrimaryKeyConstraint("id"),
        sa.UniqueConstraint("phone_e164"),
        sa.UniqueConstraint("referral_code"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_phone", "account", ["phone_e164"], unique=False)
    op.create_index("idx_referral", "account", ["referral_code"], unique=False)
    op.create_table(
        "app_event",
        sa.Column("id", sa.BigInteger(), autoincrement=True, nullable=False),
        sa.Column("account_id", sa.CHAR(length=36), nullable=True),
        sa.Column("shop_id", sa.CHAR(length=36), nullable=True),
        sa.Column("name", sa.String(length=64), nullable=False),
        sa.Column("props", mysql.JSON(), nullable=True),
        sa.Column("app_version", sa.String(length=16), nullable=True),
        sa.Column("client_ts", sa.DateTime(), nullable=False),
        sa.Column(
            "server_ts", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_account", "app_event", ["account_id"], unique=False)
    op.create_index("idx_name_ts", "app_event", ["name", "server_ts"], unique=False)
    op.create_table(
        "attribution",
        sa.Column("id", sa.BigInteger(), autoincrement=True, nullable=False),
        sa.Column("account_id", sa.CHAR(length=36), nullable=False),
        sa.Column("gaid", sa.String(length=64), nullable=True),
        sa.Column("install_referrer", sa.Text(), nullable=True),
        sa.Column("referrer_click_ts", sa.DateTime(), nullable=True),
        sa.Column("install_begin_ts", sa.DateTime(), nullable=True),
        sa.Column("ip_coarse", sa.String(length=64), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_account", "attribution", ["account_id"], unique=False)
    op.create_table(
        "otp_challenge",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("phone_e164", sa.String(length=16), nullable=False),
        sa.Column("code_hash", sa.CHAR(length=64), nullable=False),
        sa.Column(
            "purpose",
            sa.Enum("signin", "change_number_old", "change_number_new", name="otppurpose"),
            nullable=False,
        ),
        sa.Column("attempts", mysql.TINYINT(), server_default=sa.text("0"), nullable=False),
        sa.Column("consumed_at", sa.DateTime(), nullable=True),
        sa.Column("expires_at", sa.DateTime(), nullable=False),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_phone", "otp_challenge", ["phone_e164", "created_at"], unique=False)
    op.create_table(
        "device",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("account_id", sa.CHAR(length=36), nullable=False),
        sa.Column("token_hash", sa.CHAR(length=64), nullable=False),
        # §2 declares TINYINT(1); MySQL renders sa.Boolean as exactly that, and the model
        # gets a real bool back instead of 0/1.
        sa.Column("is_active", sa.Boolean(), server_default=sa.text("1"), nullable=False),
        sa.Column("ssaid", sa.String(length=32), nullable=True),
        sa.Column("build_fp", sa.String(length=255), nullable=True),
        sa.Column("model", sa.String(length=80), nullable=True),
        sa.Column("manufacturer", sa.String(length=80), nullable=True),
        sa.Column("os_version", sa.String(length=16), nullable=True),
        sa.Column("app_version", sa.String(length=16), nullable=True),
        sa.Column("integrity_verdict", sa.String(length=40), nullable=True),
        sa.Column("first_install_at", sa.DateTime(), nullable=True),
        sa.Column("last_seen_at", sa.DateTime(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.Column("deactivated_at", sa.DateTime(), nullable=True),
        sa.Column(
            "deactivated_reason",
            sa.Enum(
                "rotated", "revoked", "user_signout", "account_deleted", name="deactivatedreason"
            ),
            nullable=True,
        ),
        sa.ForeignKeyConstraint(
            ["account_id"],
            ["account.id"],
        ),
        sa.PrimaryKeyConstraint("id"),
        sa.UniqueConstraint("token_hash"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_account", "device", ["account_id"], unique=False)
    op.create_index("idx_ssaid_active", "device", ["ssaid", "is_active"], unique=False)
    op.create_table(
        "photo",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("account_id", sa.CHAR(length=36), nullable=False),
        sa.Column("shop_id", sa.CHAR(length=36), nullable=True),
        sa.Column(
            "slot",
            sa.Enum("owner", "nameboard", "inside", "inventory", name="photoslot"),
            nullable=False,
        ),
        sa.Column(
            "storage_kind",
            sa.Enum("inline", "s3", name="storagekind"),
            server_default=sa.text("'inline'"),
            nullable=False,
        ),
        sa.Column(
            "content_type",
            sa.String(length=32),
            server_default=sa.text("'image/jpeg'"),
            nullable=False,
        ),
        sa.Column("bytes", mysql.MEDIUMBLOB(), nullable=True),
        sa.Column("s3_key", sa.String(length=255), nullable=True),
        sa.Column("byte_size", sa.Integer(), nullable=False),
        sa.Column(
            "status",
            sa.Enum("active", "deleted", name="rowstatus"),
            server_default=sa.text("'active'"),
            nullable=False,
        ),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.ForeignKeyConstraint(
            ["account_id"],
            ["account.id"],
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_account_slot", "photo", ["account_id", "slot", "status"], unique=False)
    op.create_table(
        "shop",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("account_id", sa.CHAR(length=36), nullable=False),
        sa.Column("name", sa.String(length=120), nullable=False),
        sa.Column("city", sa.String(length=80), nullable=True),
        sa.Column(
            "status",
            sa.Enum("active", "deleted", name="rowstatus"),
            server_default=sa.text("'active'"),
            nullable=False,
        ),
        sa.Column("version", sa.BigInteger(), server_default=sa.text("0"), nullable=False),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(),
            server_default=sa.text("CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP"),
            nullable=False,
        ),
        sa.ForeignKeyConstraint(
            ["account_id"],
            ["account.id"],
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_account", "shop", ["account_id", "status"], unique=False)
    op.create_table(
        "customer",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("shop_id", sa.CHAR(length=36), nullable=False),
        sa.Column("name", sa.String(length=120), nullable=False),
        sa.Column("phone_e164", sa.String(length=16), nullable=True),
        sa.Column(
            "status",
            sa.Enum("active", "deleted", name="rowstatus"),
            server_default=sa.text("'active'"),
            nullable=False,
        ),
        sa.Column("version", sa.BigInteger(), server_default=sa.text("0"), nullable=False),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(),
            server_default=sa.text("CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP"),
            nullable=False,
        ),
        sa.ForeignKeyConstraint(
            ["shop_id"],
            ["shop.id"],
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_shop", "customer", ["shop_id", "status"], unique=False)
    op.create_table(
        "entry",
        sa.Column("id", sa.CHAR(length=36), nullable=False),
        sa.Column("customer_id", sa.CHAR(length=36), nullable=False),
        sa.Column("shop_id", sa.CHAR(length=36), nullable=False),
        sa.Column("direction", sa.Enum("given", "received", name="entrydirection"), nullable=False),
        sa.Column("amount_paise", sa.BigInteger(), nullable=False),
        sa.Column("entry_date", sa.Date(), nullable=False),
        sa.Column("note", sa.String(length=160), nullable=True),
        sa.Column("note_source", sa.Enum("typed", "voice", name="notesource"), nullable=True),
        sa.Column(
            "kind",
            sa.Enum("normal", "opening_balance", name="entrykind"),
            server_default=sa.text("'normal'"),
            nullable=False,
        ),
        sa.Column(
            "status",
            sa.Enum("active", "superseded", "deleted", name="entrystatus"),
            server_default=sa.text("'active'"),
            nullable=False,
        ),
        sa.Column("supersedes_id", sa.CHAR(length=36), nullable=True),
        sa.Column("version", sa.BigInteger(), server_default=sa.text("0"), nullable=False),
        sa.Column("client_created_at", sa.DateTime(), nullable=False),
        sa.Column(
            "created_at", sa.DateTime(), server_default=sa.text("CURRENT_TIMESTAMP"), nullable=False
        ),
        sa.Column(
            "updated_at",
            sa.DateTime(),
            server_default=sa.text("CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP"),
            nullable=False,
        ),
        sa.ForeignKeyConstraint(
            ["customer_id"],
            ["customer.id"],
        ),
        sa.ForeignKeyConstraint(
            ["shop_id"],
            ["shop.id"],
        ),
        sa.PrimaryKeyConstraint("id"),
        mysql_charset="utf8mb4",
        mysql_engine="InnoDB",
    )
    op.create_index("idx_customer", "entry", ["customer_id", "status"], unique=False)
    op.create_index("idx_shop_date", "entry", ["shop_id", "entry_date"], unique=False)
    op.create_index("idx_shop_version", "entry", ["shop_id", "version"], unique=False)


def downgrade() -> None:
    """Downgrade schema."""
    op.drop_index("idx_shop_version", table_name="entry")
    op.drop_index("idx_shop_date", table_name="entry")
    op.drop_index("idx_customer", table_name="entry")
    op.drop_table("entry")
    op.drop_index("idx_shop", table_name="customer")
    op.drop_table("customer")
    op.drop_index("idx_account", table_name="shop")
    op.drop_table("shop")
    op.drop_index("idx_account_slot", table_name="photo")
    op.drop_table("photo")
    op.drop_index("idx_ssaid_active", table_name="device")
    op.drop_index("idx_account", table_name="device")
    op.drop_table("device")
    op.drop_index("idx_phone", table_name="otp_challenge")
    op.drop_table("otp_challenge")
    op.drop_index("idx_account", table_name="attribution")
    op.drop_table("attribution")
    op.drop_index("idx_name_ts", table_name="app_event")
    op.drop_index("idx_account", table_name="app_event")
    op.drop_table("app_event")
    op.drop_index("idx_referral", table_name="account")
    op.drop_index("idx_phone", table_name="account")
    op.drop_table("account")
