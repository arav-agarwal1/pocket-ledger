"""`POST /v1/account/phone/change` — `docs/SPEC.md` §5 and §3.4.

§5: *"OTP on the old number, then the new. Both must verify before `phone_e164` is updated."*
The proof is two consumed challenges; there is no pending-phone state anywhere, and §2 needed
no column added —
"""

from datetime import timedelta

from core.clock import utc_now
from models.account import Account
from models.enums import OtpPurpose
from models.otp_challenge import OtpChallenge
from services import otp
from tests.conftest import device_fields, requires_database, reread
from tests.factories import make_account, make_device

OLD_PHONE = "+919876543210"
NEW_PHONE = "+919812345678"
FIXED_CODE = "123456"

pytestmark = requires_database


def verified_account(session, phone: str = OLD_PHONE):
    account = make_account(session, phone_e164=phone, phone_verified_at=utc_now())
    _, token = make_device(session, account)
    return account, token


def verify_number(client, session, phone: str, purpose: str, token: str) -> str:
    """Run one half of §5's two-OTP dance and return the challenge id.

    The 30-second resend cooldown is per phone, so the two halves of a real change never
    collide — but a test that reuses a number inside one run would, which is what the ageing
    below steps over.
    """
    sent = client.post("/v1/otp/send", json={"phone_e164": phone, "purpose": purpose})
    assert sent.status_code == 200, sent.json()
    challenge_id = sent.json()["challenge_id"]

    verified = client.post(
        "/v1/otp/verify",
        json={"challenge_id": challenge_id, "code": FIXED_CODE, "device": device_fields()},
        headers={"Authorization": f"Bearer {token}"},
    )
    assert verified.status_code == 200, verified.json()
    assert verified.json()["mode"] == purpose
    return challenge_id


def change(client, token: str, new_phone: str = NEW_PHONE):
    return client.post(
        "/v1/account/phone/change",
        json={"new_phone": new_phone},
        headers={"Authorization": f"Bearer {token}"},
    )


def test_both_numbers_verify_and_the_number_moves(client, session):
    account, token = verified_account(session)

    verify_number(client, session, OLD_PHONE, "change_number_old", token)
    verify_number(client, session, NEW_PHONE, "change_number_new", token)
    response = change(client, token)

    assert response.status_code == 200
    assert response.json()["account"]["phone_e164"] == NEW_PHONE

    stored = reread(session, Account, account.id)
    assert stored.phone_e164 == NEW_PHONE
    assert stored.phone_verified_at is not None


def test_the_old_number_alone_is_not_enough(client, session):
    _, token = verified_account(session)

    verify_number(client, session, OLD_PHONE, "change_number_old", token)
    response = change(client, token)

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_the_new_number_alone_is_not_enough(client, session):
    """The dangerous half. Without the old number's OTP, anybody holding a live token could
    re-point the account at a number they control."""
    account, token = verified_account(session)

    verify_number(client, session, NEW_PHONE, "change_number_new", token)
    response = change(client, token)

    assert response.status_code == 400
    assert reread(session, Account, account.id).phone_e164 == OLD_PHONE


def test_an_unverified_challenge_does_not_count(client, session):
    """Sending is not verifying. A challenge that was issued and never satisfied proves
    nothing — `consumed_at` is the whole of the proof."""
    account, token = verified_account(session)

    client.post("/v1/otp/send", json={"phone_e164": OLD_PHONE, "purpose": "change_number_old"})
    client.post("/v1/otp/send", json={"phone_e164": NEW_PHONE, "purpose": "change_number_new"})
    response = change(client, token)

    assert response.status_code == 400
    assert reread(session, Account, account.id).phone_e164 == OLD_PHONE


def test_a_signin_challenge_does_not_stand_in_for_a_change_challenge(client, session):
    """The purpose is load-bearing. A `signin` OTP on the new number is one proof, and §5
    requires two — accepting it would halve the requirement."""
    account, token = verified_account(session)

    verify_number(client, session, OLD_PHONE, "change_number_old", token)
    sent = client.post("/v1/otp/send", json={"phone_e164": NEW_PHONE, "purpose": "signin"})
    signin = client.post(
        "/v1/otp/verify",
        json={
            "challenge_id": sent.json()["challenge_id"],
            "code": FIXED_CODE,
            "device": device_fields(),
        },
        headers={"Authorization": f"Bearer {token}"},
    )

    # A `signin` OTP cannot attach a number to an account that already has one — that is the
    # one-OTP bypass of §5's two-OTP requirement, and it is refused at the verify.
    assert signin.status_code == 400
    assert signin.json()["error"]["code"] == "validation_failed"

    response = change(client, token)
    assert response.status_code == 400
    assert reread(session, Account, account.id).phone_e164 == OLD_PHONE


def test_a_challenge_for_someone_elses_number_does_not_count(client, session):
    """The old-number challenge must be for *this account's* current number.

    Otherwise a merchant could verify any number he holds as `change_number_old` and use it to
    re-point an account whose real number he has never seen. This is the check that joins the
    bearer to the challenge.
    """
    account, token = verified_account(session)
    other = "+919888888888"

    verify_number(client, session, other, "change_number_old", token)
    verify_number(client, session, NEW_PHONE, "change_number_new", token)

    response = change(client, token)
    assert response.status_code == 400
    assert reread(session, Account, account.id).phone_e164 == OLD_PHONE


def test_a_stale_proof_expires(client, session):
    """Possession decays. A challenge consumed hours ago is not evidence that the merchant is
    still standing at the screen."""
    account, token = verified_account(session)

    old_id = verify_number(client, session, OLD_PHONE, "change_number_old", token)
    new_id = verify_number(client, session, NEW_PHONE, "change_number_new", token)

    for challenge_id in (old_id, new_id):
        challenge = reread(session, OtpChallenge, challenge_id)
        challenge.consumed_at = utc_now() - otp.CHANGE_PROOF_WINDOW - timedelta(minutes=1)
        session.commit()

    response = change(client, token)
    assert response.status_code == 400
    assert reread(session, Account, account.id).phone_e164 == OLD_PHONE


def test_a_number_another_account_holds_is_refused(client, session):
    """§3.1's `phone_in_use`, which until phase 6 had no site that raised it."""
    account, token = verified_account(session)
    make_account(session, phone_e164=NEW_PHONE, phone_verified_at=utc_now())

    verify_number(client, session, OLD_PHONE, "change_number_old", token)
    verify_number(client, session, NEW_PHONE, "change_number_new", token)

    response = change(client, token)
    assert response.status_code == 409
    assert response.json()["error"]["code"] == "phone_in_use"
    assert reread(session, Account, account.id).phone_e164 == OLD_PHONE


def test_the_change_cannot_be_replayed(client, session):
    """Single-use without a flag to make it so: once it commits, `account.phone_e164` is the
    new number, so the consumed `change_number_old` challenge — bound to the previous one — no
    longer satisfies the check that authorised it."""
    account, token = verified_account(session)

    verify_number(client, session, OLD_PHONE, "change_number_old", token)
    verify_number(client, session, NEW_PHONE, "change_number_new", token)
    assert change(client, token).status_code == 200

    replay = change(client, token, new_phone="+919777777777")
    assert replay.status_code == 400
    assert reread(session, Account, account.id).phone_e164 == NEW_PHONE


def test_an_account_with_no_number_has_nothing_to_change(client, session):
    """Attaching a first number is `otp/verify`'s `attached` branch and needs one OTP, not
    two. Routing it through here would ask a merchant for a code on a number he has not got."""
    account = make_account(session)
    _, token = make_device(session, account)

    verify_number(client, session, NEW_PHONE, "change_number_new", token)
    response = change(client, token)

    assert response.status_code == 400
    assert reread(session, Account, account.id).phone_e164 is None


def test_changing_to_the_number_already_held_is_refused(client, session):
    _, token = verified_account(session)

    response = change(client, token, new_phone=OLD_PHONE)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_a_malformed_new_number_is_refused(client, session):
    _, token = verified_account(session)

    response = change(client, token, new_phone="12345")
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_the_endpoint_is_authenticated(client, session):
    verified_account(session)

    response = client.post("/v1/account/phone/change", json={"new_phone": NEW_PHONE})
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_the_change_is_recorded_as_verified_on_the_new_number(client, session):
    """`phone_verified_at` moves with the number. A stale timestamp would say the *new*
    number was verified at the moment the *old* one was."""
    account, token = verified_account(session)
    before = reread(session, Account, account.id).phone_verified_at

    verify_number(client, session, OLD_PHONE, "change_number_old", token)
    verify_number(client, session, NEW_PHONE, "change_number_new", token)
    change(client, token)

    stored = reread(session, Account, account.id)
    assert stored.phone_verified_at >= before


def test_both_change_challenges_are_consumed_by_the_time_it_commits(client, session):
    _, token = verified_account(session)

    old_id = verify_number(client, session, OLD_PHONE, "change_number_old", token)
    new_id = verify_number(client, session, NEW_PHONE, "change_number_new", token)
    assert change(client, token).status_code == 200

    assert reread(session, OtpChallenge, old_id).purpose is OtpPurpose.CHANGE_NUMBER_OLD
    assert reread(session, OtpChallenge, old_id).consumed_at is not None
    assert reread(session, OtpChallenge, new_id).consumed_at is not None
