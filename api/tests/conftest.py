"""Test fixtures.

Tests run against the Docker MySQL from `docker-compose.yml` and nowhere else — E6, and
`LEDGER_DATABASE_URL` is redirected before anything imports the app, so a stray `.env` cannot
point a test run at something real. They run through the Alembic migration rather than
`create_all`, so the migration itself is under test: a schema that only exists in the models
is a schema that has never been deployed.

A separate `ledger_test` database keeps a developer's local dev data out of the truncation
that runs between every test.
"""

import os
from collections.abc import Iterator

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.exc import SQLAlchemyError

TEST_DATABASE_NAME = "ledger_test"

# Root is needed once, to create the database and grant it to the app user. The credentials
# are the ones in docker-compose.yml — a container bound to 127.0.0.1 with a throwaway
# password, not a secret.
ROOT_URL = os.environ.get(
    "LEDGER_TEST_ROOT_URL", "mysql+pymysql://root:ledger-root-change-me@127.0.0.1:3307/"
)
TEST_DATABASE_URL = os.environ.get(
    "LEDGER_TEST_DATABASE_URL",
    f"mysql+pymysql://ledger:ledger-change-me@127.0.0.1:3307/{TEST_DATABASE_NAME}",
)

# Before any import of core.db, core.config or main.
os.environ["LEDGER_DATABASE_URL"] = TEST_DATABASE_URL


def _database_is_reachable() -> bool:
    try:
        engine = create_engine(ROOT_URL, connect_args={"connect_timeout": 2})
        with engine.connect():
            return True
    except SQLAlchemyError:
        return False


DATABASE_UP = _database_is_reachable()

requires_database = pytest.mark.skipif(
    not DATABASE_UP, reason="docker compose up -d first — these tests use MySQL 8"
)


@pytest.fixture(scope="session", autouse=True)
def _test_database() -> Iterator[None]:
    """Create `ledger_test` and migrate it to head, once per session."""
    if not DATABASE_UP:
        yield
        return

    root_engine = create_engine(ROOT_URL, isolation_level="AUTOCOMMIT")
    with root_engine.connect() as connection:
        connection.execute(
            text(
                f"CREATE DATABASE IF NOT EXISTS {TEST_DATABASE_NAME} "
                "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
            )
        )
        connection.execute(text(f"GRANT ALL PRIVILEGES ON {TEST_DATABASE_NAME}.* TO 'ledger'@'%'"))
        connection.execute(text("FLUSH PRIVILEGES"))
    root_engine.dispose()

    from alembic.config import Config

    from alembic import command

    config = Config("alembic.ini")
    config.set_main_option("sqlalchemy.url", TEST_DATABASE_URL)
    command.upgrade(config, "head")

    yield


@pytest.fixture(autouse=True)
def _clean_state() -> Iterator[None]:
    """Empty every table and reset the limiter, so no test can pass because of another one."""
    from core.ratelimit import limiter

    limiter.reset()
    if DATABASE_UP:
        _truncate_all()
    yield


def _truncate_all() -> None:
    from core.db import Base, engine

    with engine.begin() as connection:
        connection.execute(text("SET FOREIGN_KEY_CHECKS = 0"))
        for table in Base.metadata.sorted_tables:
            connection.execute(text(f"TRUNCATE TABLE {table.name}"))
        connection.execute(text("SET FOREIGN_KEY_CHECKS = 1"))


@pytest.fixture
def client() -> Iterator["TestClient"]:  # noqa: F821
    from fastapi.testclient import TestClient

    from main import app

    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture
def session() -> Iterator["Session"]:  # noqa: F821
    from core.db import SessionLocal

    with SessionLocal() as db_session:
        yield db_session


def reread(session: "Session", model: type, primary_key: object):  # noqa: F821
    """Read a row the *application* committed, from a session that has already read.

    MySQL's default REPEATABLE READ opens a consistent snapshot at a session's first read and
    holds it until that transaction ends. A test that asserts on a row, calls the API again,
    and asserts on the new row therefore reads the second one out of a snapshot taken before
    it existed — and gets `None`, or the old values, with nothing to indicate why.

    Rolling back first ends the transaction so the next read opens a fresh snapshot. It rolls
    back nothing of consequence: the test session only reads, and everything under test was
    committed by the request that made it.

    `expire_all` is the second half and is not redundant. `SessionLocal` sets
    `expire_on_commit=False`, so a factory's `commit()` leaves its objects fully populated in
    the identity map — and `session.get` hands back that cached instance without going near
    the database. Ending the snapshot alone would still read the row as it was before the API
    touched it.
    """
    session.rollback()
    session.expire_all()
    return session.get(model, primary_key)


# --- payload builders --------------------------------------------------------------------

# A plausible handset. Every fingerprint key is present because §3.3 requires the keys —
# values may be null, the keys may not be missing.
DEVICE_FIELDS = {
    "ssaid": "a1b2c3d4e5f60718",
    "build_fp": "google/sunfish/sunfish:14/UQ1A.240105.004/11089009:user/release-keys",
    "model": "Pixel 4a",
    "manufacturer": "Google",
    "os_version": "14/34",
    "app_version": "1.0.0",
    "first_install_at": "2026-07-01T09:00:00Z",
    "integrity_token": None,
}


def device_fields(**overrides: object) -> dict[str, object]:
    return {**DEVICE_FIELDS, **overrides}


def create_payload(**overrides: object) -> dict[str, object]:
    return {**DEVICE_FIELDS, "locale": "en", **overrides}
