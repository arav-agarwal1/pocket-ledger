"""`DELETE /v1/account` — retained unchanged for the long tail of old app versions.

§15 is a closure *request* and nothing is ever hard-deleted (invariant 3). This route predates
that policy and keeps working under it without a single change, because it never destroyed
anything itself: it marks `pending_delete`, stamps the time and deactivates every device. What
was removed on 2026-07-30 is the job that used to run afterwards.

The current app calls `POST /v1/account/closure-request` instead — `test_account_closure.py`.
`docs/CONVENTIONS.md` assumes a permanent long tail of old builds, so this stays.
"""

import uuid
from datetime import timedelta

import pytest
from sqlalchemy import select

from core.clock import utc_now
from models.account import Account
from models.app_event import AppEvent
from models.attribution import Attribution
from models.customer import Customer
from models.device import Device
from models.entry import Entry
from models.enums import AccountStatus, DeactivatedReason
from models.photo import Photo
from models.shop import Shop
from services.account import GRACE_WINDOW
from tests.conftest import device_fields, requires_database, reread
from tests.factories import make_account, make_customers, make_device, make_entry, make_shop

pytestmark = requires_database

PHONE = "+919876543210"
FIXED_CODE = "123456"


@pytest.fixture
def khata(session):
    """A khata with something in it, so "nothing was destroyed" has something to be about."""
    account = make_account(session, phone_e164=PHONE, phone_verified_at=utc_now())
    _, token = make_device(session, account)
    shop = make_shop(session, account)
    customer = make_customers(session, shop, 1)[0]
    entry = make_entry(session, shop, customer)
    photo = Photo(
        id=str(uuid.uuid4()),
        account_id=account.id,
        shop_id=shop.id,
        slot="nameboard",
        content_type="image/jpeg",
        data=b"\xff\xd8bytes",
        byte_size=7,
    )
    session.add(photo)
    session.add(Attribution(account_id=account.id, gaid=None, install_referrer=None))
    session.add(
        AppEvent(account_id=account.id, name="app_open", props={"cold": True}, client_ts=utc_now())
    )
    # §6 stamps a version on every accepted write and `/sync/pull` returns rows *above*
    # `since_version`, so factory rows left at the column default of 0 are invisible to a
    # full pull. Real rows never sit at 0; these are built around the API rather than
    # through it, so the versions are set here.
    customer.version = 1
    entry.version = 2
    shop.version = 2
    session.commit()
    return {
        "account": account,
        "token": token,
        "shop": shop,
        "customer": customer,
        "entry": entry,
        "photo": photo,
    }


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def sign_in(client, phone: str = PHONE, ssaid: str = "ffffffffffffffff"):
    """§4.4's SIGN_IN_TO_RESTORE: no bearer, a number, a code."""
    send = client.post("/v1/otp/send", json={"phone_e164": phone, "purpose": "signin"})
    assert send.status_code == 200, send.json()
    return client.post(
        "/v1/otp/verify",
        json={
            "challenge_id": send.json()["challenge_id"],
            "code": FIXED_CODE,
            "device": device_fields(ssaid=ssaid),
        },
    )


def age_request(session, account: Account, by: timedelta) -> None:
    """Move the request into the past. §15's window is seven days and no test sleeps."""
    account.delete_requested_at = utc_now() - by
    session.commit()


# --- the request -------------------------------------------------------------------------


def test_delete_marks_pending_and_destroys_nothing(client, session, khata):
    """§15.3. The row survives, and so does every row under it — permanently."""
    response = client.delete("/v1/account", headers=auth(khata["token"]))

    assert response.status_code == 204
    account = reread(session, Account, khata["account"].id)
    assert account.status is AccountStatus.PENDING_DELETE
    assert account.delete_requested_at is not None
    assert reread(session, Shop, khata["shop"].id) is not None
    assert reread(session, Entry, khata["entry"].id) is not None
    assert reread(session, Customer, khata["customer"].id) is not None
    assert reread(session, Photo, khata["photo"].id) is not None
    assert (
        session.scalars(
            select(Attribution).where(Attribution.account_id == khata["account"].id)
        ).all()
        != []
    )


def test_delete_deactivates_every_device_with_the_documented_reason(client, session, khata):
    """§15.3. Every device, not only the one that asked: a merchant closing his khata from
    one handset would not expect a second to keep syncing it."""
    second, _ = make_device(session, khata["account"], ssaid="0123456789abcdef")

    client.delete("/v1/account", headers=auth(khata["token"]))

    for device_id in (second.id,):
        device = reread(session, Device, device_id)
        assert device.is_active is False
        assert device.deactivated_reason is DeactivatedReason.ACCOUNT_DELETED
    assert (
        session.scalars(
            select(Device).where(
                Device.account_id == khata["account"].id, Device.is_active.is_(True)
            )
        ).all()
        == []
    )


def test_the_next_call_gets_account_deleted(client, khata):
    """§3.1: the code that clears the app's stores and sends it back to bootstrap (§4.4).

    The wire code is unchanged even though the policy is. It is a shipped contract that old
    builds branch on, and what it means to a client — this token can no longer act for the
    account — is exactly as true as it ever was.
    """
    client.delete("/v1/account", headers=auth(khata["token"]))

    response = client.post("/v1/session/validate", headers=auth(khata["token"]))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "account_deleted"


def test_delete_needs_a_token(client):
    assert client.delete("/v1/account").status_code == 401


def test_a_pending_account_stops_matching_a_probe(client, session, khata):
    """§4.3 joins on an active account, so the handset that closed its khata mints a fresh
    one on the next cold start rather than being offered the khata it just closed."""
    client.delete("/v1/account", headers=auth(khata["token"]))

    response = client.post("/v1/bootstrap/probe", json=device_fields())

    assert response.json()["match_found"] is False


# --- the cancellation window -------------------------------------------------------------


def test_signing_in_inside_the_window_cancels_the_request(client, session, khata):
    """§15.4: the merchant changed his mind, and his ledger never went anywhere."""
    client.delete("/v1/account", headers=auth(khata["token"]))
    age_request(session, reread(session, Account, khata["account"].id), timedelta(days=6))

    response = sign_in(client)

    assert response.status_code == 200, response.json()
    assert response.json()["mode"] == "restored"
    assert response.json()["account_id"] == khata["account"].id

    account = reread(session, Account, khata["account"].id)
    assert account.status is AccountStatus.ACTIVE
    assert account.delete_requested_at is None


def test_a_cancelled_request_leaves_the_ledger_where_it_was(client, session, khata):
    client.delete("/v1/account", headers=auth(khata["token"]))
    token = sign_in(client).json()["device_token"]

    response = client.get(
        "/v1/sync/pull",
        params={"shop_id": khata["shop"].id, "since_version": 0},
        headers=auth(token),
    )

    assert response.status_code == 200
    assert len(response.json()["entries"]) == 1
    assert len(response.json()["customers"]) == 1


def test_a_cancelled_request_holds_exactly_one_device(client, session, khata):
    """Invariant 2, reached by the ordinary path: §15.3 deactivated them all and the sign-in
    rotates a new one in."""
    client.delete("/v1/account", headers=auth(khata["token"]))

    sign_in(client)

    active = session.scalars(
        select(Device).where(Device.account_id == khata["account"].id, Device.is_active.is_(True))
    ).all()
    assert len(active) == 1


def test_after_the_window_sign_in_is_phone_not_found_and_the_ledger_is_still_there(
    client, session, khata
):
    """Seven days, and self-service cancellation is over — but nothing was erased at the end
    of it. The account and every row under it are still on disk, waiting for a person to look
    at the request (§15.5). That is the difference this policy makes."""
    client.delete("/v1/account", headers=auth(khata["token"]))
    age_request(
        session, reread(session, Account, khata["account"].id), GRACE_WINDOW + timedelta(hours=1)
    )

    response = sign_in(client)

    assert response.status_code == 404
    assert response.json()["error"]["code"] == "phone_not_found"
    assert reread(session, Account, khata["account"].id) is not None
    assert reread(session, Shop, khata["shop"].id) is not None
    assert reread(session, Customer, khata["customer"].id) is not None
    assert reread(session, Entry, khata["entry"].id) is not None


def test_a_pending_account_still_holds_its_number(client, session, khata):
    """§2's `phone_e164` is UNIQUE and a pending row keeps it — now forever, since the row is
    never removed.

    Letting a second account take it would fail at the database rather than at the contract,
    so the `phone_in_use` check asks the broader question than sign-in does.
    """
    client.delete("/v1/account", headers=auth(khata["token"]))
    age_request(
        session, reread(session, Account, khata["account"].id), GRACE_WINDOW + timedelta(hours=1)
    )
    other = make_account(session, phone_e164="+919812345678", phone_verified_at=utc_now())
    _, other_token = make_device(session, other, ssaid="aaaabbbbccccdddd")
    for purpose, phone in (("change_number_old", "+919812345678"), ("change_number_new", PHONE)):
        send = client.post("/v1/otp/send", json={"phone_e164": phone, "purpose": purpose})
        client.post(
            "/v1/otp/verify",
            json={
                "challenge_id": send.json()["challenge_id"],
                "code": FIXED_CODE,
                "device": device_fields(ssaid="aaaabbbbccccdddd"),
            },
            headers=auth(other_token),
        )

    response = client.post(
        "/v1/account/phone/change", json={"new_phone": PHONE}, headers=auth(other_token)
    )

    assert response.status_code == 409
    assert response.json()["error"]["code"] == "phone_in_use"


def test_an_unverified_account_cannot_cancel_its_own_request(client, session):
    """Not a defect, and no longer a one-way door. §15.4's window is reachable only with a
    verified number, and an anonymous khata has no second credential to present — but the rows
    are all still there, so the operator's review (§15.5) is the way back rather than the end
    of the story."""
    account = make_account(session)
    _, token = make_device(session, account, ssaid="1111222233334444")
    shop = make_shop(session, account)

    client.delete("/v1/account", headers=auth(token))

    assert reread(session, Account, account.id).status is AccountStatus.PENDING_DELETE
    assert reread(session, Shop, shop.id) is not None
    probe = client.post("/v1/bootstrap/probe", json=device_fields(ssaid="1111222233334444"))
    assert probe.json()["match_found"] is False
