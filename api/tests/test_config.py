import pytest
from pydantic import ValidationError

from core.config import Settings


def test_local_environment_refuses_a_remote_database():
    with pytest.raises(ValidationError, match="may only reach a local database"):
        Settings(
            environment="local",
            database_url="mysql+pymysql://ledger:not-a-real-password@db.example.com:3306/ledger",
        )


def test_local_environment_accepts_the_docker_database():
    settings = Settings(
        environment="local",
        database_url="mysql+pymysql://ledger:ledger-change-me@127.0.0.1:3307/ledger",
    )

    assert settings.api_prefix == "/v1"


def test_non_local_environments_are_not_restricted():
    settings = Settings(
        environment="staging",
        database_url="mysql+pymysql://ledger:not-a-real-password@db.example.com:3306/ledger",
    )

    assert settings.environment == "staging"
