"""Which sender each environment gets — `docs/SPEC.md` §16.

Pure unit tests: no database, and nothing here ever reaches MSG91.
"""

import pytest

from core.config import Settings
from core.errors import ApiError, ErrorCode
from services.otp_sender import FixedCodeSender, Msg91Sender, build_sender

LOCAL_DATABASE_URL = "mysql+pymysql://ledger:ledger-change-me@127.0.0.1:3307/ledger"


def settings(**overrides: object) -> Settings:
    return Settings(database_url=LOCAL_DATABASE_URL, **overrides)


def test_local_gets_the_fixed_code_sender():
    """§16: local is a fixed code and no SMS."""
    sender = build_sender(settings(environment="local"))

    assert isinstance(sender, FixedCodeSender)
    assert sender.issue("+919876543210") == "123456"


def test_the_fixed_code_is_configurable_but_defaults_to_the_documented_one():
    """`docs/CONVENTIONS.md`: *"Debug builds use the fixed OTP 123456"*. A developer can move
    it; the default is the number the app's own documentation names."""
    assert build_sender(settings(environment="local")).issue("+919876543210") == "123456"
    moved = build_sender(settings(environment="local", otp_fixed_code="654321"))
    assert moved.issue("+919876543210") == "654321"


@pytest.mark.parametrize("environment", ["staging", "production"])
def test_a_non_local_environment_gets_msg91(environment):
    sender = build_sender(
        settings(
            environment=environment,
            msg91_auth_key="not-a-real-key",
            msg91_template_id="template",
            msg91_sender_id="LEDGER",
        )
    )
    assert isinstance(sender, Msg91Sender)


@pytest.mark.parametrize("environment", ["staging", "production"])
def test_an_unconfigured_non_local_environment_fails_loudly(environment):
    """It must never fall back to the fixed code.

    Silently accepting `123456` in staging would be every khata unlocked by a constant, and
    the thing that revealed it would be a support ticket rather than a log line.
    """
    with pytest.raises(ApiError) as raised:
        build_sender(settings(environment=environment))

    assert raised.value.code is ErrorCode.SERVER_ERROR


def test_the_fixed_code_sender_is_unreachable_outside_local():
    """The one property that matters: no non-local environment can produce it, however it is
    configured."""
    for environment in ("staging", "production", "prod", "dev"):
        try:
            sender = build_sender(
                settings(
                    environment=environment,
                    msg91_auth_key="key",
                    msg91_template_id="template",
                )
            )
        except ApiError:
            continue
        assert not isinstance(sender, FixedCodeSender)


def test_a_generated_code_is_six_digits_and_keeps_its_leading_zeros():
    """§5: 6 digits, numeric. A code is a string end to end — `int("012345")` is 12345, which
    is a code the merchant cannot type."""
    from core.security import new_otp_code

    codes = [new_otp_code() for _ in range(500)]
    assert all(len(code) == 6 and code.isdigit() for code in codes)
    # 500 draws from a million values: a generator stuck on one value is caught, and a real
    # generator effectively never collides into a single value here.
    assert len(set(codes)) > 1
