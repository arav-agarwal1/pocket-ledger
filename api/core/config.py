import re
from functools import lru_cache

from pydantic import Field, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict
from sqlalchemy.engine import make_url

# Docker MySQL, and nothing else. See _validate_local_database below.
LOCAL_DATABASE_HOSTS = frozenset({"127.0.0.1", "localhost", "::1", "mysql", "db"})

# `versionName` is semver and is what /config compares against (`docs/SPEC.md` §12).
SEMVER_PATTERN = re.compile(r"^\d+\.\d+\.\d+$")


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_prefix="LEDGER_", extra="ignore")

    environment: str = "local"
    api_prefix: str = "/v1"
    database_url: str = "mysql+pymysql://ledger:ledger-change-me@127.0.0.1:3307/ledger"

    # --- version gate, `docs/SPEC.md` §12 -------------------------------------------------
    # Environment-driven rather than a table: §12 makes feature_flags read-only in v1 and
    # min_supported_version tracks "current minus five", so both move at release time.
    #
    # Hard blocks are for security and data-integrity fixes only — raising
    # min_supported_version locks every older install out of its own ledger until the
    # merchant updates.
    min_supported_version: str = "0.1.0"
    latest_version: str = "0.1.0"
    feature_flags: dict[str, bool] = Field(default_factory=dict)

    # --- remote settings, `docs/SPEC.md` §12a ---------------------------------------------
    # The non-boolean half of the same idea, added 2026-08-04: a flat string->string map, so a
    # knob that is a list or a number is an operator action rather than a release.
    #
    # Empty by default and deliberately so. §12a puts the compile-time default in the app and
    # makes an absent key resolve to it, which means an operator who has never touched this
    # ships exactly the behaviour that was tested — and the only way to be wrong is to set
    # something, which is visible.
    #
    # Values are strings, not a union. The app parses each key with a typed accessor that
    # falls back on anything it cannot honour, so the wire format has one shape and one
    # failure mode instead of one per key.
    remote_settings: dict[str, str] = Field(default_factory=dict)

    # --- Play Integrity, `docs/SPEC.md` §4.1 and I13 --------------------------------------
    # Both are injected. The JSON is the service-account document itself rather than a path:
    # deployment can mount it into the environment without making application code depend on
    # a filesystem layout. Absent locally, which is the fail-open stub decided 2026-07-28.
    play_integrity_package_name: str = "dev.pocketledger.app"
    play_integrity_credentials_json: str | None = None

    # --- OTP, `docs/SPEC.md` §5 and §16 ---------------------------------------------------
    # §16's environment table: local uses a fixed code and sends no SMS, staging uses MSG91's
    # test route, production the live one. The fixed code is honoured **only** where
    # environment == "local" — see `services.otp_sender.build_sender`, which is the single
    # place that decision is made.
    otp_fixed_code: str = "123456"

    # Injected by CI, never committed (docs/CONVENTIONS.md). Absent locally, which is why the local
    # sender does not need them.
    msg91_auth_key: str | None = None
    msg91_template_id: str | None = None
    msg91_sender_id: str | None = None

    @field_validator("min_supported_version", "latest_version")
    @classmethod
    def _validate_semver(cls, value: str) -> str:
        if not SEMVER_PATTERN.match(value):
            raise ValueError(f"expected semver like 1.2.3, got {value!r}")
        return value

    @model_validator(mode="after")
    def _validate_local_database(self) -> "Settings":
        """Local development never connects to a real dev or production database.

        Enforced here rather than left to discipline: a stray DATABASE_URL is the one
        mistake that reaches live merchant data before anyone notices.
        """
        if self.environment == "local":
            host = make_url(self.database_url).host
            if host not in LOCAL_DATABASE_HOSTS:
                raise ValueError(
                    f"environment=local may only reach a local database, got host {host!r}. "
                    f"Use docker compose up -d, or set LEDGER_ENVIRONMENT."
                )
        return self


@lru_cache
def get_settings() -> Settings:
    return Settings()
