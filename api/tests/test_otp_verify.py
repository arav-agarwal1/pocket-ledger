"""`POST /v1/otp/verify` — `docs/SPEC.md` §5's sign-in algorithm, and I8, I11.

The completion test for phase 6 lives in here in miniature: a device with no token, a number
that has a khata, and a code — and the khata comes back.
"""

from datetime import timedelta

from sqlalchemy import select

from core.clock import utc_now
from models.account import Account
from models.device import Device
from models.enums import DeactivatedReason, OtpPurpose
from models.otp_challenge import OtpChallenge
from services import otp
from tests.conftest import device_fields, requires_database, reread
from tests.factories import make_account, make_customers, make_device, make_entry, make_shop

PHONE = "+919876543210"
FIXED_CODE = "123456"

pytestmark = requires_database


# --- helpers -----------------------------------------------------------------------------


def issue_challenge(client, phone: str = PHONE, purpose: str = "signin") -> str:
    response = client.post("/v1/otp/send", json={"phone_e164": phone, "purpose": purpose})
    assert response.status_code == 200, response.json()
    return response.json()["challenge_id"]


def verify(
    client,
    challenge_id: str,
    *,
    code: str = FIXED_CODE,
    token: str | None = None,
    choice: str | None = None,
    ssaid: str | None = "a1b2c3d4e5f60718",
):
    body: dict[str, object] = {
        "challenge_id": challenge_id,
        "code": code,
        "device": device_fields(ssaid=ssaid),
    }
    if choice is not None:
        body["choice"] = choice
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    return client.post("/v1/otp/verify", json=body, headers=headers)


def khata_with_data(session, *, phone: str | None = None, customers: int = 3):
    """An account that has actually been used: a shop, customers, and money on the books."""
    account = make_account(
        session, phone_e164=phone, phone_verified_at=utc_now() if phone else None
    )
    shop = make_shop(session, account)
    people = make_customers(session, shop, customers)
    for person in people:
        make_entry(session, shop, person, amount_paise=50_000)
    return account, shop


# --- the challenge itself ------------------------------------------------------------------


def test_a_wrong_code_is_refused_and_spends_an_attempt(client, session):
    make_account(session, phone_e164=PHONE, phone_verified_at=utc_now())
    challenge_id = issue_challenge(client)

    response = verify(client, challenge_id, code="000000")

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"
    assert reread(session, OtpChallenge, challenge_id).attempts == 1


def test_five_attempts_and_the_challenge_is_dead(client, session):
    """§3.2: *"5 attempts per challenge, then the challenge is dead"*.

    Dead means dead — the correct code does not revive it, only a new challenge does.
    """
    make_account(session, phone_e164=PHONE, phone_verified_at=utc_now())
    challenge_id = issue_challenge(client)

    for _ in range(otp.MAX_VERIFY_ATTEMPTS - 1):
        assert verify(client, challenge_id, code="000000").status_code == 400

    fifth = verify(client, challenge_id, code="000000")
    assert fifth.status_code == 429
    assert fifth.json()["error"]["code"] == "rate_limited"

    with_the_right_code = verify(client, challenge_id)
    assert with_the_right_code.status_code == 429


def test_an_expired_challenge_is_refused(client, session):
    make_account(session, phone_e164=PHONE, phone_verified_at=utc_now())
    challenge_id = issue_challenge(client)

    challenge = reread(session, OtpChallenge, challenge_id)
    challenge.expires_at = utc_now() - timedelta(seconds=1)
    session.commit()

    response = verify(client, challenge_id)
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_a_consumed_challenge_cannot_be_replayed(client, session):
    make_account(session, phone_e164=PHONE, phone_verified_at=utc_now())
    challenge_id = issue_challenge(client)

    assert verify(client, challenge_id).status_code == 200
    assert verify(client, challenge_id).status_code == 400


def test_an_unknown_challenge_is_not_found(client):
    response = verify(client, "11111111-1111-1111-1111-111111111111")
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


# --- restore: the phase-6 completion test, server side --------------------------------------


def test_a_device_with_no_token_recovers_the_khata(client, session):
    """§18 phase 6: *"New device with a number recovers the khata"*.

    No bearer at all — this is §4.4's SIGN_IN_TO_RESTORE, reached from NO_TOKEN.
    """
    account, _ = khata_with_data(session, phone=PHONE)
    old_device, old_token = make_device(session, account, ssaid="oldhandsetssaid0")

    challenge_id = issue_challenge(client)
    response = verify(client, challenge_id, ssaid="newhandsetssaid0")

    assert response.status_code == 200
    body = response.json()
    assert body["mode"] == "restored"
    assert body["account_id"] == account.id
    assert body["device_token"]

    # The new token works, and it is the account's.
    validated = client.post(
        "/v1/session/validate", headers={"Authorization": f"Bearer {body['device_token']}"}
    )
    assert validated.status_code == 200
    assert validated.json()["account"]["id"] == account.id

    # Invariant 2: the previous handset is deactivated, and finds out on its next call.
    assert reread(session, Device, old_device.id).deactivated_reason is DeactivatedReason.ROTATED
    stale = client.post("/v1/session/validate", headers={"Authorization": f"Bearer {old_token}"})
    assert stale.status_code == 401
    assert stale.json()["error"]["code"] == "token_rotated"


def test_exactly_one_device_stays_active_after_a_restore(client, session):
    account, _ = khata_with_data(session, phone=PHONE)
    make_device(session, account, ssaid="handsetone000000")
    make_device(session, account, ssaid="handsettwo000000")

    verify(client, issue_challenge(client), ssaid="handsetthree0000")

    session.rollback()
    active = session.scalars(
        select(Device).where(Device.account_id == account.id, Device.is_active.is_(True))
    ).all()
    assert len(active) == 1


def test_a_bearer_on_an_empty_local_khata_still_restores(client, session):
    """§5: `local_account_has_data` is false, so this is the `existing` branch and not a
    collision. This is the ordinary new-phone path — `bootstrap/create` has already minted an
    empty account before the merchant reaches the sign-in screen."""
    existing, _ = khata_with_data(session, phone=PHONE)
    empty = make_account(session)
    make_shop(session, empty, name="")
    _, empty_token = make_device(session, empty, ssaid="newhandsetssaid0")

    response = verify(client, issue_challenge(client), token=empty_token)

    assert response.status_code == 200
    assert response.json()["mode"] == "restored"
    assert response.json()["account_id"] == existing.id


def test_re_verifying_the_number_already_on_this_device_is_not_a_conflict(client, session):
    """A merchant signing in again on the khata he is already using — after a
    `token_revoked`, say. Conflicting an account with itself would be nonsense."""
    account, _ = khata_with_data(session, phone=PHONE)
    _, token = make_device(session, account)

    response = verify(client, issue_challenge(client), token=token)

    assert response.status_code == 200
    assert response.json()["mode"] == "restored"
    assert response.json()["conflict"] is None


# --- attach ---------------------------------------------------------------------------------


def test_a_number_attaches_to_the_account_this_device_holds(client, session):
    """§5's `else` branch — `mode='attached'`."""
    account, _ = khata_with_data(session)
    _, token = make_device(session, account)

    response = verify(client, issue_challenge(client), token=token)

    assert response.status_code == 200
    body = response.json()
    assert body["mode"] == "attached"
    assert body["account_id"] == account.id
    assert body["device_token"]

    stored = reread(session, Account, account.id)
    assert stored.phone_e164 == PHONE
    assert stored.phone_verified_at is not None


def test_a_second_number_cannot_be_attached_with_one_code(client, session):
    """§5 requires **two** OTPs to move a verified number, and this is the path that would
    otherwise do it with one.

    Found by a change-number test rather than by review: a `signin` challenge on a number the
    account does not hold took the `attached` branch and overwrote `phone_e164` outright. A
    number is the recovery channel for the khata it is on, so re-pointing it on a single code
    strands that khata behind a number the merchant no longer controls.
    """
    account, _ = khata_with_data(session, phone=PHONE)
    _, token = make_device(session, account)

    challenge_id = issue_challenge(client, phone="+919812345678")
    response = verify(client, challenge_id, token=token)

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"
    assert reread(session, Account, account.id).phone_e164 == PHONE
    # Consumed: the code itself was correct, and a verified challenge must not stay live.
    assert reread(session, OtpChallenge, challenge_id).consumed_at is not None


def test_attaching_a_number_closes_the_ssaid_only_claim(client, session):
    """I8, reached through the door phase 6 opens.

    Phase 5 tested the guard against a hand-built verified account. This asserts that a real
    OTP attach is what arms it: the same handset that could claim by SSAID a moment ago
    cannot once the number is on the account.
    """
    account, _ = khata_with_data(session)
    make_device(session, account, ssaid="a1b2c3d4e5f60718")

    before = client.post("/v1/session/claim", json={"device": device_fields()})
    assert before.status_code == 200

    verify(client, issue_challenge(client), token=before.json()["device_token"])

    after = client.post("/v1/session/claim", json={"device": device_fields()})
    assert after.status_code == 401
    assert after.json()["error"]["code"] == "token_invalid"


def test_probe_flips_to_requires_otp_once_a_number_is_attached(client, session):
    account, _ = khata_with_data(session)
    _, token = make_device(session, account, ssaid="a1b2c3d4e5f60718")

    verify(client, issue_challenge(client), token=token)

    probe = client.post("/v1/bootstrap/probe", json=device_fields())
    assert probe.status_code == 200
    body = probe.json()
    assert body["match_found"] is True
    assert body["requires_otp"] is True
    # §4.3, I7: the last four digits and nothing more.
    assert body["phone_masked"] == "3210"


# --- the no-bearer gap ------------------------------------------------------------------------


def test_no_bearer_and_no_khata_on_that_number_is_phone_not_found(client, session):
    """Restore-only verify, and the dedicated 404 for an unknown number.

    With no bearer, verify is restore-only: §5's `else` branch has nothing to attach to, and
    §4.2 makes `bootstrap/create` the only path that mints an account.

    The code is `phone_not_found`, not the general `not_found`. The app maps it to
    `error_phone_not_found` — *"No khata on this number. Check it and try again."* — rather
    than to `error_generic`, on the one screen where what went wrong is the whole of the
    useful information. `not_found` keeps its meaning everywhere else.
    """
    challenge_id = issue_challenge(client)

    response = verify(client, challenge_id)

    assert response.status_code == 404
    assert response.json()["error"]["code"] == "phone_not_found"
    # Nothing was minted.
    session.rollback()
    assert session.scalars(select(Account)).all() == []
    # Consumed anyway — a verified challenge left live is a credential in the table.
    assert reread(session, OtpChallenge, challenge_id).consumed_at is not None


def test_an_unusable_bearer_reads_as_no_current_account(client, session):
    """A rotated token names no account, because the device is no longer on one.

    It must not raise `token_rotated` here: that would throw the merchant onto
    `restore_active_elsewhere_*` — a screen about a different problem — while he is holding
    the SMS that would have fixed this one.
    """
    existing, _ = khata_with_data(session, phone=PHONE)
    dead_account, _ = khata_with_data(session)
    _, dead_token = make_device(
        session,
        dead_account,
        ssaid="deadhandsetssaid",
        is_active=False,
        deactivated_reason=DeactivatedReason.ROTATED,
    )

    response = verify(client, issue_challenge(client), token=dead_token)

    assert response.status_code == 200
    # No current account, so no collision to raise — it restores.
    assert response.json()["mode"] == "restored"
    assert response.json()["account_id"] == existing.id


# --- the collision (§5, I11) --------------------------------------------------------------------


def test_local_data_plus_an_existing_number_is_a_conflict(client, session):
    """§19: *"Sign-in collision: local data plus an existing phone account, expect
    `mode='conflict'` and no merge"*."""
    existing, existing_shop = khata_with_data(session, phone=PHONE, customers=4)
    local, _ = khata_with_data(session, customers=2)
    _, local_token = make_device(session, local, ssaid="localhandsetssai")

    response = verify(client, issue_challenge(client), token=local_token)

    assert response.status_code == 200
    body = response.json()
    assert body["mode"] == "conflict"
    assert body["device_token"] is None

    conflict = body["conflict"]
    assert conflict["existing_summary"]["customer_count"] == 4
    assert conflict["local_summary"]["customer_count"] == 2
    assert conflict["existing_summary"]["shop_name"] == existing_shop.name
    # §7.2: receivable is the sum of the positive balances, never a net figure.
    assert conflict["existing_summary"]["total_outstanding_paise"] == 4 * 50_000
    assert conflict["local_summary"]["total_outstanding_paise"] == 2 * 50_000

    # Nothing moved. Neither account was touched (I11).
    session.rollback()
    assert reread(session, Account, existing.id).phone_e164 == PHONE
    assert reread(session, Account, local.id).phone_e164 is None


def test_a_conflict_neither_consumes_the_challenge_nor_spends_an_attempt(client, session):
    """A conflict leaves the challenge intact.

    The challenge has to survive so the merchant's answer can come back on it, and a correct
    code must never cost him one of his five attempts.
    """
    khata_with_data(session, phone=PHONE)
    local, _ = khata_with_data(session)
    _, local_token = make_device(session, local, ssaid="localhandsetssai")

    challenge_id = issue_challenge(client)
    assert verify(client, challenge_id, token=local_token).json()["mode"] == "conflict"

    challenge = reread(session, OtpChallenge, challenge_id)
    assert challenge.consumed_at is None
    assert challenge.attempts == 0


def test_keep_old_restores_the_older_khata(client, session):
    existing, _ = khata_with_data(session, phone=PHONE)
    local, _ = khata_with_data(session)
    _, local_token = make_device(session, local, ssaid="localhandsetssai")

    challenge_id = issue_challenge(client)
    assert verify(client, challenge_id, token=local_token).json()["mode"] == "conflict"

    resolved = verify(client, challenge_id, token=local_token, choice="keep_old")

    assert resolved.status_code == 200
    body = resolved.json()
    assert body["mode"] == "restored"
    assert body["account_id"] == existing.id
    assert body["device_token"]
    assert reread(session, OtpChallenge, challenge_id).consumed_at is not None

    # I11: the local account is not deleted, it is simply no longer this device's.
    assert reread(session, Account, local.id) is not None


def test_keep_this_leaves_the_number_where_it_was(client, session):
    """The half most likely to be quietly reversed.

    "Keep this phone's khata" does **not** move the number across. The spec is explicit that a
    number is never re-pointed at a new account, because it is the recovery channel for the
    khata it is already on.
    """
    existing, _ = khata_with_data(session, phone=PHONE)
    local, _ = khata_with_data(session)
    _, local_token = make_device(session, local, ssaid="localhandsetssai")

    challenge_id = issue_challenge(client)
    assert verify(client, challenge_id, token=local_token).json()["mode"] == "conflict"

    resolved = verify(client, challenge_id, token=local_token, choice="keep_this")

    assert resolved.status_code == 200
    body = resolved.json()
    assert body["mode"] == "kept_local"
    assert body["account_id"] == local.id
    # No token: nothing rotated, and this device keeps the one it already had.
    assert body["device_token"] is None

    session.rollback()
    assert reread(session, Account, existing.id).phone_e164 == PHONE
    assert reread(session, Account, local.id).phone_e164 is None
    assert reread(session, Account, local.id).phone_verified_at is None


def test_keep_this_never_attaches_even_where_there_is_no_collision(client, session):
    """The intent is honoured wherever it appears, not only on the branch that produced it."""
    local, _ = khata_with_data(session)
    _, local_token = make_device(session, local, ssaid="localhandsetssai")

    response = verify(client, issue_challenge(client), token=local_token, choice="keep_this")

    assert response.status_code == 200
    assert response.json()["mode"] == "kept_local"
    assert reread(session, Account, local.id).phone_e164 is None


def test_an_unknown_choice_is_refused(client, session):
    khata_with_data(session, phone=PHONE)
    local, _ = khata_with_data(session)
    _, local_token = make_device(session, local, ssaid="localhandsetssai")

    response = verify(client, issue_challenge(client), token=local_token, choice="merge_them")

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_two_khatas_are_never_merged(client, session):
    """I11 stated as an assertion. Whichever way the merchant answers, both survive and
    neither gains the other's rows."""
    existing, _ = khata_with_data(session, phone=PHONE, customers=4)
    local, _ = khata_with_data(session, customers=2)
    _, local_token = make_device(session, local, ssaid="localhandsetssai")

    challenge_id = issue_challenge(client)
    verify(client, challenge_id, token=local_token)
    verify(client, challenge_id, token=local_token, choice="keep_old")

    session.rollback()
    assert otp._summarise(session, reread(session, Account, existing.id)).customer_count == 4
    assert otp._summarise(session, reread(session, Account, local.id)).customer_count == 2


# --- the flap cap (§4.5) ----------------------------------------------------------------------


def test_otp_recovers_an_account_that_is_over_the_rotation_cap(client, session):
    """§4.5: *"Recovery requires OTP if a phone exists"*.

    Phase 5 left these accounts waiting the full hour because `otp/verify` did not exist. It
    does now, and it is outside the counter phase 5 built — a rotation bought with a code sent
    to the merchant's SIM is neither a claim nor a validate.
    """
    account, _ = khata_with_data(session, phone=PHONE)
    now = utc_now()
    for index in range(otp.MAX_VERIFY_ATTEMPTS):
        make_device(
            session,
            account,
            ssaid=f"cappedhandset{index:03d}",
            is_active=False,
            deactivated_reason=DeactivatedReason.ROTATED,
            deactivated_at=now - timedelta(minutes=index + 1),
        )
    # The reclaim has to carry a bearer: I8 forbids an SSAID-only claim against an account
    # with a verified phone, so on this account the ACTIVE_ELSEWHERE path is the only claim
    # that reaches the cap at all.
    _, rotated_token = make_device(
        session,
        account,
        ssaid="a1b2c3d4e5f60718",
        is_active=False,
        deactivated_reason=DeactivatedReason.ROTATED,
        deactivated_at=now - timedelta(minutes=1),
    )

    # A claim is capped, as phase 5 built it.
    capped = client.post(
        "/v1/session/claim",
        json={"device": device_fields()},
        headers={"Authorization": f"Bearer {rotated_token}"},
    )
    assert capped.status_code == 429
    assert capped.json()["error"]["code"] == "rotation_flap"

    # The documented way back works.
    recovered = verify(client, issue_challenge(client), ssaid="newhandsetssaid0")
    assert recovered.status_code == 200
    assert recovered.json()["mode"] == "restored"
    assert recovered.json()["device_token"]


def test_an_otp_rotation_is_still_recorded_against_the_cap(client, session):
    """Outside the cap means not blocked by it, not invisible to it.

    The loop still has to terminate for whichever handset lost the token — otherwise an OTP
    sign-in would silently hand a fresh three claims back to a ping-pong.
    """
    account, _ = khata_with_data(session, phone=PHONE)
    make_device(session, account, ssaid="a1b2c3d4e5f60718")

    recovered = verify(client, issue_challenge(client), ssaid="newhandsetssaid0")
    assert recovered.status_code == 200
    token = recovered.json()["device_token"]

    # The OTP rotation used one of the three shared events. Two claims still fit; the next
    # rotation request does not. This distinguishes "OTP bypasses the pre-check" from the
    # incorrect interpretation that an OTP rotation disappears from shared history.
    for _ in range(2):
        claimed = client.post(
            "/v1/session/claim",
            json={"device": device_fields()},
            headers={"Authorization": f"Bearer {token}"},
        )
        assert claimed.status_code == 200
        token = claimed.json()["device_token"]

    capped = client.post(
        "/v1/session/claim",
        json={"device": device_fields()},
        headers={"Authorization": f"Bearer {token}"},
    )
    assert capped.status_code == 429
    assert capped.json()["error"]["code"] == "rotation_flap"

    session.rollback()
    rotations = session.scalars(
        select(Device).where(
            Device.account_id == account.id,
            Device.deactivated_reason == DeactivatedReason.ROTATED,
        )
    ).all()
    assert len(rotations) == 3  # one OTP recovery plus the two allowed claims


# --- change-number purposes -------------------------------------------------------------------


def test_a_change_number_verification_issues_no_token(client, session):
    """§5's change-number halves consume and prove possession; they attach nothing and mint
    nothing. All the binding happens at `/account/phone/change`."""
    account, _ = khata_with_data(session, phone=PHONE)
    _, token = make_device(session, account)

    challenge_id = issue_challenge(client, purpose="change_number_old")
    response = verify(client, challenge_id, token=token)

    assert response.status_code == 200
    body = response.json()
    assert body["mode"] == "change_number_old"
    assert body["device_token"] is None
    assert reread(session, OtpChallenge, challenge_id).consumed_at is not None
    # Nothing rotated: the device keeps the token it had.
    assert reread(session, Account, account.id).phone_e164 == PHONE


def test_a_change_number_verification_does_not_attach_a_number(client, session):
    """The dangerous confusion: `change_number_new` must never be a back door into `attached`,
    which would move a number onto an account with one OTP instead of two."""
    account, _ = khata_with_data(session)
    _, token = make_device(session, account)

    challenge_id = issue_challenge(client, phone="+919812345678", purpose="change_number_new")
    response = verify(client, challenge_id, token=token)

    assert response.json()["mode"] == "change_number_new"
    assert reread(session, Account, account.id).phone_e164 is None


def test_the_purpose_decides_the_branch_not_the_caller(client, session):
    """A `signin` challenge and a `change_number_old` challenge for the same number take
    different paths, and the challenge row is what decides which."""
    account, _ = khata_with_data(session)
    _, token = make_device(session, account)

    change = issue_challenge(client, purpose="change_number_old")
    assert verify(client, change, token=token).json()["mode"] == "change_number_old"

    session.rollback()
    challenge = session.scalar(
        select(OtpChallenge).where(OtpChallenge.purpose == OtpPurpose.CHANGE_NUMBER_OLD)
    )
    assert challenge.consumed_at is not None
    assert reread(session, Account, account.id).phone_e164 is None
