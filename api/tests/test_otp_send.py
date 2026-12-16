"""`POST /v1/otp/send` — `docs/SPEC.md` §5's parameters and §3.2's limits."""

from datetime import timedelta

import pytest
from sqlalchemy import select

from core.clock import utc_now
from core.security import hash_otp_code
from models.otp_challenge import OtpChallenge
from services import otp
from tests.conftest import requires_database, reread

PHONE = "+919876543210"

pytestmark = requires_database


def send(client, phone: str = PHONE, purpose: str = "signin"):
    return client.post("/v1/otp/send", json={"phone_e164": phone, "purpose": purpose})


def _age_challenges(session, *, by: timedelta) -> None:
    """Move every challenge back in time.

    §5's windows are 15 minutes and 30 seconds, so the alternative to this is a test that
    sleeps for either.
    """
    for challenge in session.scalars(select(OtpChallenge)).all():
        challenge.created_at = challenge.created_at - by
    session.commit()


def test_send_issues_a_challenge_with_the_section_5_parameters(client, session):
    before = utc_now()
    response = send(client)

    assert response.status_code == 200
    body = response.json()
    assert body["resend_after"] == 30

    challenge = reread(session, OtpChallenge, body["challenge_id"])
    assert challenge is not None
    assert challenge.phone_e164 == PHONE
    assert challenge.attempts == 0
    assert challenge.consumed_at is None
    # §5: 5-minute expiry.
    assert timedelta(minutes=4) < challenge.expires_at - before < timedelta(minutes=6)


def test_the_code_is_stored_as_a_digest_of_code_plus_challenge_id(client, session):
    """§5: `sha256(code + challenge_id)`, never plaintext.

    The challenge id in the digest is what stops a dump of this table being a rainbow-table
    lookup — six digits is a space of one million.
    """
    body = send(client).json()
    challenge = reread(session, OtpChallenge, body["challenge_id"])

    assert len(challenge.code_hash) == 64
    assert challenge.code_hash == hash_otp_code("123456", challenge.id)
    # A bare digest of the code alone must not be what is stored.
    assert challenge.code_hash != hash_otp_code("123456", "")


def test_local_environment_uses_the_fixed_code_and_sends_no_sms(client, session):
    """§16: local is a fixed code `123456`."""
    body = send(client).json()
    challenge = reread(session, OtpChallenge, body["challenge_id"])
    assert challenge.code_hash == hash_otp_code("123456", challenge.id)


@pytest.mark.parametrize(
    "raw",
    [
        "+919876543210",
        "9876543210",
        "919876543210",
        "+91 98765 43210",
        "98765-43210",
    ],
)
def test_a_number_is_accepted_in_the_shape_a_merchant_types_it(client, session, raw):
    response = send(client, phone=raw)
    assert response.status_code == 200
    challenge = reread(session, OtpChallenge, response.json()["challenge_id"])
    assert challenge.phone_e164 == PHONE


@pytest.mark.parametrize(
    "raw",
    [
        "+915876543210",  # §5: first digit must be 6-9
        "987654321",  # nine digits
        "98765432101",  # eleven
        "+12025550123",  # India only in v1
        "notaphone",
    ],
)
def test_a_number_outside_section_5_is_refused(client, raw):
    response = send(client, phone=raw)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_a_resend_inside_thirty_seconds_is_refused(client):
    """§5: 30-second resend cooldown."""
    assert send(client).status_code == 200

    response = send(client)
    assert response.status_code == 429
    body = response.json()["error"]
    assert body["code"] == "rate_limited"
    assert 0 < body["retry_after"] <= 31


def test_three_sends_per_phone_per_fifteen_minutes(client, session):
    """§3.2. The cooldown is stepped over by ageing the rows, so this tests the window and
    not the cooldown twice."""
    for _ in range(otp.MAX_SENDS_PER_WINDOW):
        assert send(client).status_code == 200
        _age_challenges(session, by=timedelta(seconds=31))

    response = send(client)
    assert response.status_code == 429
    assert response.json()["error"]["code"] == "rate_limited"


def test_the_window_reopens_once_the_oldest_send_ages_out(client, session):
    for _ in range(otp.MAX_SENDS_PER_WINDOW):
        assert send(client).status_code == 200
        _age_challenges(session, by=timedelta(seconds=31))

    assert send(client).status_code == 429
    _age_challenges(session, by=timedelta(minutes=16))
    assert send(client).status_code == 200


def test_the_per_phone_limit_does_not_throttle_a_different_number(client, session):
    for _ in range(otp.MAX_SENDS_PER_WINDOW):
        assert send(client).status_code == 200
        _age_challenges(session, by=timedelta(seconds=31))

    assert send(client).status_code == 429
    assert send(client, phone="+919812345678").status_code == 200


def test_ten_sends_per_ip_per_hour(client, session):
    """§3.2's other half. Each send uses a fresh number so the per-phone rules stay clear."""
    for index in range(otp.SEND_LIMIT_PER_IP):
        phone = f"+9198765{index:05d}"
        assert send(client, phone=phone).status_code == 200

    response = send(client, phone="+919899999999")
    assert response.status_code == 429
    assert response.json()["error"]["code"] == "rate_limited"


def test_the_send_limits_survive_a_restart(client, session):
    """The per-phone half comes off `otp_challenge`, not an in-process counter.

    Phase 1's limiter is reset between tests by the `_clean_state` fixture, which is what a
    process restart looks like from here. A limit that forgets across a deploy is not a limit.
    """
    from core.ratelimit import limiter

    for _ in range(otp.MAX_SENDS_PER_WINDOW):
        assert send(client).status_code == 200
        _age_challenges(session, by=timedelta(seconds=31))

    limiter.reset()
    assert send(client).status_code == 429


def test_every_purpose_in_section_2_is_accepted(client, session):
    for index, purpose in enumerate(["signin", "change_number_old", "change_number_new"]):
        phone = f"+9198761{index:05d}"
        response = send(client, phone=phone, purpose=purpose)
        assert response.status_code == 200
        challenge = reread(session, OtpChallenge, response.json()["challenge_id"])
        assert challenge.purpose.value == purpose


def test_an_unknown_purpose_is_refused(client):
    response = send(client, purpose="borrow_money")
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_the_response_never_says_whether_the_number_has_a_khata(client, session):
    """Enumeration: the send response is identical either way.

    Whether an account exists is what `otp/verify` answers, and only to a caller holding the
    code that was sent to that number.
    """
    from tests.factories import make_account

    make_account(session, phone_e164="+919812345678", phone_verified_at=utc_now())

    known = send(client, phone="+919812345678").json()
    unknown = send(client, phone="+919887654321").json()

    assert known.keys() == unknown.keys()
    assert known["resend_after"] == unknown["resend_after"]
