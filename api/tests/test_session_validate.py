"""`POST /v1/session/validate` — `docs/SPEC.md` §3.4, and the 401 branches of §4.4.

These four codes are the cold-start decision tree. `token_rotated` sends the merchant to a
screen with a way back; the other three clear local storage. Returning the wrong one either
strands a merchant or wipes a device that did not need wiping.
"""

from datetime import timedelta

from sqlalchemy import select

from core.clock import utc_now
from core.security import hash_token
from models.device import Device
from models.enums import AccountStatus, DeactivatedReason, RowStatus
from tests.conftest import create_payload, device_fields, requires_database
from tests.factories import make_account, make_device, make_shop

pytestmark = requires_database


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def test_a_token_from_bootstrap_validates(client):
    """The phase-1 completion test, end to end: issue a token, then validate it."""
    created = client.post("/v1/bootstrap/create", json=create_payload()).json()

    response = client.post("/v1/session/validate", headers=auth(created["device_token"]))

    assert response.status_code == 200
    body = response.json()
    assert body["account"]["id"] == created["account_id"]
    assert body["account"]["referral_code"] == created["referral_code"]
    assert [shop["id"] for shop in body["shops"]] == [created["shop"]["id"]]


def test_validate_returns_the_account_and_its_active_shops(client, session):
    account = make_account(session)
    _, token = make_device(session, account)
    make_shop(session, account, name="Sharma Kirana Store")
    make_shop(session, account, name="Closed Branch", status=RowStatus.DELETED)

    body = client.post("/v1/session/validate", headers=auth(token)).json()

    assert body["account"]["status"] == AccountStatus.ACTIVE.value
    assert [shop["name"] for shop in body["shops"]] == ["Sharma Kirana Store"]


def test_the_owners_own_number_comes_back_in_full(client, session):
    """Masking protects an account from a caller who has not authenticated as it. This device
    holds the account's token, and settings has to display the number."""
    account = make_account(session, phone_e164="+919876543210")
    _, token = make_device(session, account)

    body = client.post("/v1/session/validate", headers=auth(token)).json()

    assert body["account"]["phone_e164"] == "+919876543210"


def test_timestamps_are_iso_8601_with_a_z(client, session):
    """§14: UTC instants, ISO-8601 with `Z`. The app parses one format and only one."""
    account = make_account(session)
    _, token = make_device(session, account)
    make_shop(session, account)

    body = client.post("/v1/session/validate", headers=auth(token)).json()

    assert body["account"]["created_at"].endswith("Z")
    assert body["shops"][0]["updated_at"].endswith("Z")


def test_validate_refreshes_last_seen_at(client, session):
    account = make_account(session)
    device, token = make_device(
        session,
        account,
        last_seen_at=utc_now() - timedelta(hours=25),
    )

    client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid=device.ssaid)},
        headers=auth(token),
    )

    session.expire_all()
    assert session.get(type(device), device.id).last_seen_at > utc_now() - timedelta(minutes=1)


def test_daily_refresh_updates_context_but_never_ssaid(client, session):
    account = make_account(session)
    device, token = make_device(
        session,
        account,
        ssaid="1111111111111111",
        build_fp="old/fingerprint",
        model="Old model",
        last_seen_at=utc_now() - timedelta(hours=25),
    )

    response = client.post(
        "/v1/session/validate",
        json={
            "device": device_fields(
                ssaid="1111111111111111",
                build_fp="new/fingerprint",
                model="New model",
                manufacturer="New maker",
                os_version="15/35",
                app_version="1.1.0",
            )
        },
        headers=auth(token),
    )

    assert response.status_code == 200
    assert response.json()["device_token"] is None
    session.expire_all()
    refreshed = session.get(Device, device.id)
    assert refreshed.ssaid == "1111111111111111"
    assert refreshed.build_fp == "new/fingerprint"
    assert refreshed.model == "New model"
    assert refreshed.manufacturer == "New maker"
    assert refreshed.os_version == "15/35"
    assert refreshed.app_version == "1.1.0"


def test_context_does_not_refresh_inside_rolling_24_hours(client, session):
    account = make_account(session)
    device, token = make_device(
        session,
        account,
        ssaid="1111111111111111",
        build_fp="stored/fingerprint",
        last_seen_at=utc_now() - timedelta(hours=23),
    )
    original_last_seen = device.last_seen_at

    client.post(
        "/v1/session/validate",
        json={
            "device": device_fields(
                ssaid="1111111111111111",
                build_fp="presented/fingerprint",
            )
        },
        headers=auth(token),
    )

    session.expire_all()
    unchanged = session.get(Device, device.id)
    assert unchanged.build_fp == "stored/fingerprint"
    assert unchanged.last_seen_at == original_last_seen


# --- §4.5's third rotation trigger ---------------------------------------------------------
#
# A Block Store cloud restore hands a new handset the *same* token. Without this, both phones
# validate 200 and invariant 2 is quietly false.


def test_a_changed_ssaid_rotates_the_token(client, session):
    account = make_account(session)
    _, token = make_device(session, account, ssaid="1111111111111111")

    response = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="2222222222222222")},
        headers=auth(token),
    )

    assert response.status_code == 200
    assert response.json()["device_token"] not in (None, token)


def test_two_consecutive_different_ssaids_rotate_on_the_second_validate(client, session):
    """Refresh must never overwrite the evidence before the rotation decision."""
    account = make_account(session)
    _, token_a = make_device(session, account, ssaid="1111111111111111")

    token_b = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="2222222222222222")},
        headers=auth(token_a),
    ).json()["device_token"]
    second = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="3333333333333333")},
        headers=auth(token_b),
    )

    assert second.status_code == 200
    assert second.json()["device_token"] not in (None, token_b)


def test_the_first_handset_loses_the_token(client, session):
    """Which is the point: the old phone lands on ACTIVE_ELSEWHERE, a screen that already
    exists and already offers the way back."""
    account = make_account(session)
    _, first = make_device(session, account, ssaid="1111111111111111")

    client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="2222222222222222")},
        headers=auth(first),
    )

    stale = client.post("/v1/session/validate", headers=auth(first))
    assert stale.status_code == 401
    assert stale.json()["error"]["code"] == "token_rotated"


def test_the_same_ssaid_never_rotates(client, session):
    """The overwhelmingly common case — the same phone, every cold start, forever."""
    account = make_account(session)
    _, token = make_device(session, account, ssaid="1111111111111111")

    body = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="1111111111111111")},
        headers=auth(token),
    ).json()

    assert body["device_token"] is None
    assert client.post("/v1/session/validate", headers=auth(token)).status_code == 200


def test_a_null_ssaid_is_never_a_rotation(client, session):
    """§19, and §4.1: null is never a match key and it is not a mismatch key either. Reading
    absent as different would rotate this device on every single cold start."""
    account = make_account(session)
    _, token = make_device(session, account, ssaid="1111111111111111")

    for _ in range(3):
        body = client.post(
            "/v1/session/validate",
            json={"device": device_fields(ssaid=None)},
            headers=auth(token),
        ).json()
        assert body["device_token"] is None


def test_an_empty_ssaid_is_never_a_rotation(client, session):
    account = make_account(session)
    _, token = make_device(session, account, ssaid="1111111111111111")

    body = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="")},
        headers=auth(token),
    ).json()

    assert body["device_token"] is None


def test_a_stored_null_ssaid_is_never_a_rotation(client, session):
    """The other side of the same rule: a device row with no SSAID cannot be diverged from."""
    account = make_account(session)
    _, token = make_device(session, account, ssaid=None)

    body = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="2222222222222222")},
        headers=auth(token),
    ).json()

    assert body["device_token"] is None


def test_a_body_less_validate_behaves_exactly_as_before(client, session):
    """§3's permanent long tail: an app built before this field existed must keep working."""
    account = make_account(session)
    _, token = make_device(session, account, ssaid="1111111111111111")
    make_shop(session, account)

    body = client.post("/v1/session/validate", headers=auth(token)).json()

    assert body["device_token"] is None
    assert body["account"]["id"] == account.id
    assert len(body["shops"]) == 1


def test_a_rotation_writes_the_new_fingerprint(client, session):
    """§4.1's fingerprint write, on the trigger that exists because the fingerprint changed."""
    account = make_account(session)
    _, token = make_device(session, account, ssaid="1111111111111111", model="Pixel 4a")

    new_token = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid="2222222222222222", model="Redmi 9A")},
        headers=auth(token),
    ).json()["device_token"]

    session.expire_all()
    device = session.scalar(select(Device).where(Device.token_hash == hash_token(new_token)))
    assert device.ssaid == "2222222222222222"
    assert device.model == "Redmi 9A"
    assert device.is_active is True


# --- the 401s ----------------------------------------------------------------------------


def test_a_missing_token_is_token_invalid(client):
    response = client.post("/v1/session/validate")

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_an_unknown_token_is_token_invalid(client):
    response = client.post("/v1/session/validate", headers=auth("not-a-real-token"))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_a_rotated_device_is_token_rotated(client, session):
    """I9 and §4.5: the app offers a reclaim here rather than clearing anything."""
    account = make_account(session)
    _, token = make_device(
        session, account, is_active=False, deactivated_reason=DeactivatedReason.ROTATED
    )

    response = client.post("/v1/session/validate", headers=auth(token))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_rotated"


def test_a_revoked_device_is_token_revoked(client, session):
    account = make_account(session)
    _, token = make_device(
        session, account, is_active=False, deactivated_reason=DeactivatedReason.REVOKED
    )

    assert (
        client.post("/v1/session/validate", headers=auth(token)).json()["error"]["code"]
        == "token_revoked"
    )


def test_a_signed_out_device_is_token_revoked(client, session):
    """Same app behaviour as revoked: clear the stores and go back to bootstrap."""
    account = make_account(session)
    _, token = make_device(
        session, account, is_active=False, deactivated_reason=DeactivatedReason.USER_SIGNOUT
    )

    assert (
        client.post("/v1/session/validate", headers=auth(token)).json()["error"]["code"]
        == "token_revoked"
    )


def test_a_device_deactivated_by_account_deletion_is_account_deleted(client, session):
    account = make_account(session, status=AccountStatus.PENDING_DELETE)
    _, token = make_device(
        session,
        account,
        is_active=False,
        deactivated_reason=DeactivatedReason.ACCOUNT_DELETED,
    )

    assert (
        client.post("/v1/session/validate", headers=auth(token)).json()["error"]["code"]
        == "account_deleted"
    )


def test_an_account_in_the_grace_window_holds_no_live_session(client, session):
    """§15: a live device on a `pending_delete` account still gets `account_deleted`. The
    account is recoverable by verified phone; this device's session is not."""
    account = make_account(session, status=AccountStatus.PENDING_DELETE)
    _, token = make_device(session, account, is_active=True)

    response = client.post("/v1/session/validate", headers=auth(token))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "account_deleted"
