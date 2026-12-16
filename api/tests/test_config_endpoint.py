"""`GET /v1/config` — `docs/SPEC.md` §12 and §12a, invariant 7."""

import pytest
from sqlalchemy.exc import OperationalError

from core.config import Settings


def test_config_reports_the_version_gate(client):
    response = client.get("/v1/config?app_version=0.1.0")

    assert response.status_code == 200
    body = response.json()
    assert body["min_supported_version"] == "0.1.0"
    assert body["latest_version"] == "0.1.0"
    assert body["server_time"].endswith("Z")  # §14
    assert isinstance(body["feature_flags"], dict)
    assert isinstance(body["settings"], dict)


def test_config_carries_remote_settings(client, monkeypatch):
    """§12a: the non-boolean knobs travel in the same response as the flags."""
    from core import config as config_module

    config_module.get_settings.cache_clear()
    monkeypatch.setenv("LEDGER_REMOTE_SETTINGS", '{"enabled_locales": "en"}')
    try:
        body = client.get("/v1/config").json()
        assert body["settings"] == {"enabled_locales": "en"}
    finally:
        config_module.get_settings.cache_clear()


def test_remote_settings_default_to_empty(monkeypatch):
    """An operator who has never set one ships exactly the behaviour that was tested.

    §12a puts every compile-time default in the app, so the empty map is not a gap — it is the
    state in which the only way to be wrong is a value someone deliberately typed.
    """
    monkeypatch.delenv("LEDGER_REMOTE_SETTINGS", raising=False)

    assert Settings().remote_settings == {}


def test_remote_settings_values_stay_strings(monkeypatch):
    """One wire shape, one failure mode.

    A number here is a string carrying digits, parsed by the app's typed accessor. Letting the
    map hold mixed types would put the parse on the server, where a bad value becomes a 500 on
    the one endpoint invariant 7 says must never fail.
    """
    monkeypatch.setenv("LEDGER_REMOTE_SETTINGS", '{"tips_max_steps": "5"}')

    assert Settings().remote_settings == {"tips_max_steps": "5"}


def test_config_needs_no_token(client):
    """It runs before the app knows whether it has an account (§4.4)."""
    assert client.get("/v1/config").status_code == 200


def test_config_survives_a_dead_database(client, monkeypatch):
    """Invariant 7: a `/config` failure must never lock a merchant out of his own ledger.

    The surest way to honour that is to give the endpoint nothing that can fail — so with
    MySQL unreachable, `/config` still answers and `/health` is the thing that reports it.
    """
    import core.db

    class DeadSession:
        def __enter__(self):
            return self

        def __exit__(self, *exc_info):
            return False

        def execute(self, *args, **kwargs):
            raise OperationalError("select 1", {}, Exception("connection refused"))

    monkeypatch.setattr(core.db, "SessionLocal", lambda: DeadSession())

    assert client.get("/v1/config").status_code == 200

    health = client.get("/v1/health")
    assert health.status_code == 503
    assert health.json()["error"]["code"] == "server_error"


def test_a_non_semver_gate_is_refused_at_startup(monkeypatch):
    """`versionName` is semver and is what /config compares against. A typo in an environment
    variable would silently mis-gate every install, so it fails at load instead."""
    with pytest.raises(ValueError, match="expected semver"):
        Settings(min_supported_version="1.0")


def test_version_gate_environment_overrides_remain_authoritative(monkeypatch):
    monkeypatch.setenv("LEDGER_MIN_SUPPORTED_VERSION", "1.2.3")
    monkeypatch.setenv("LEDGER_LATEST_VERSION", "1.4.0")

    settings = Settings()

    assert settings.min_supported_version == "1.2.3"
    assert settings.latest_version == "1.4.0"


def test_feature_flags_default_to_empty(monkeypatch):
    monkeypatch.delenv("LEDGER_FEATURE_FLAGS", raising=False)

    assert Settings().feature_flags == {}
