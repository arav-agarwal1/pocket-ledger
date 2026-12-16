"""`POST /v1/account/closure-request` — `docs/SPEC.md` §15.

Every assertion in this file is about the same thing said two ways: the merchant's request is
recorded, and **nothing of his is destroyed**. Invariant 3 has been unconditional since
2026-07-30 and this route is the one that most looks like it ought to be the exception, so the
tests spend their time proving it is not — the account, its shops, its customers, its entries,
its photos and its attribution are all read back afterwards and compared to what they were.

The other half is that a request is a *fact*, not a state. Asking twice writes two rows, and
the second one does not overwrite the first.
"""

import uuid
from datetime import datetime

import pytest
from sqlalchemy import select

from core.clock import utc_now
from models.account import Account
from models.account_closure_request import AccountClosureRequest
from models.attribution import Attribution
from models.customer import Customer
from models.device import Device
from models.entry import Entry
from models.enums import AccountStatus, ClosureRequestStatus, DeactivatedReason
from models.photo import Photo
from models.shop import Shop
from schemas.account import REASON_NOTE_MAX_LENGTH
from tests.conftest import device_fields, requires_database, reread
from tests.factories import make_account, make_customers, make_device, make_entry, make_shop

pytestmark = requires_database

ENDPOINT = "/v1/account/closure-request"
PHONE = "+919876543210"
FIXED_CODE = "123456"

REASON_CODES = (
    "not_using",
    "using_another_app",
    "business_closed",
    "privacy_concern",
    "other",
)


@pytest.fixture
def khata(session):
    """A khata with a shop, a customer, an entry, a photo and an attribution row.

    All five are here so "destroyed nothing" can be asserted rather than asserted about the
    account row alone — the account surviving while its ledger went would be the worst of both.
    """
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
    """§4.4's SIGN_IN_TO_RESTORE, which is also §15.4's cancellation."""
    send = client.post("/v1/otp/send", json={"phone_e164": phone, "purpose": "signin"})
    assert send.status_code == 200, send.json()
    response = client.post(
        "/v1/otp/verify",
        json={
            "challenge_id": send.json()["challenge_id"],
            "code": FIXED_CODE,
            "device": device_fields(ssaid=ssaid),
        },
    )
    assert response.status_code == 200, response.json()
    return response


def cancel_by_hand(session, account_id: str) -> str:
    """§15.4's cancellation without the OTP round trip, plus the device it leaves behind.

    `POST /otp/send` is itself capped at 3 per phone per 15 minutes (§3.2), so a test that
    needs to go round this loop six times cannot get there by signing in — and resetting the
    limiter would clear the very bucket under test. This writes what `services.account.restore`
    writes and mints the device that sign-in would have rotated in.
    """
    account = reread(session, Account, account_id)
    account.status = AccountStatus.ACTIVE
    account.delete_requested_at = None
    session.commit()
    _, token = make_device(session, account, ssaid=uuid.uuid4().hex[:16])
    return token


def requests_for(session, account_id: str) -> list[AccountClosureRequest]:
    session.rollback()
    session.expire_all()
    return list(
        session.scalars(
            select(AccountClosureRequest)
            .where(AccountClosureRequest.account_id == account_id)
            .order_by(AccountClosureRequest.created_at, AccountClosureRequest.id)
        ).all()
    )


# --- the request is recorded ---------------------------------------------------------------


def test_a_request_writes_one_row_with_the_submitted_code_and_note(client, session, khata):
    response = client.post(
        ENDPOINT,
        json={"reason_code": "business_closed", "reason_note": "Shop ki jagah chali gayi"},
        headers=auth(khata["token"]),
    )

    assert response.status_code == 204
    assert response.content == b""

    rows = requests_for(session, khata["account"].id)
    assert len(rows) == 1
    assert rows[0].reason_code.value == "business_closed"
    assert rows[0].reason_note == "Shop ki jagah chali gayi"
    assert rows[0].status is ClosureRequestStatus.OPEN
    # §15.5: a person stamps this, and no code path in the repository does.
    assert rows[0].actioned_at is None
    assert isinstance(rows[0].created_at, datetime)


def test_the_note_is_optional(client, session, khata):
    response = client.post(
        ENDPOINT, json={"reason_code": "not_using"}, headers=auth(khata["token"])
    )

    assert response.status_code == 204
    rows = requests_for(session, khata["account"].id)
    assert len(rows) == 1
    assert rows[0].reason_note is None


def test_a_blank_note_is_stored_as_no_note(client, session, khata):
    """A box the merchant tapped into and left is not a note, and should not read as one."""
    response = client.post(
        ENDPOINT,
        json={"reason_code": "other", "reason_note": "   \n  "},
        headers=auth(khata["token"]),
    )

    assert response.status_code == 204
    assert requests_for(session, khata["account"].id)[0].reason_note is None


def test_the_note_is_trimmed(client, session, khata):
    client.post(
        ENDPOINT,
        json={"reason_code": "other", "reason_note": "  bahut mehnga hai  "},
        headers=auth(khata["token"]),
    )

    assert requests_for(session, khata["account"].id)[0].reason_note == "bahut mehnga hai"


def test_every_documented_reason_code_is_accepted(client, session):
    """One account per code, because the first request signs its own account out.

    That is not a limitation of the test — it is §15.3 doing its job, and the closure of a
    khata is not something an account gets to do twice without coming back through the door.
    """
    for index, code in enumerate(REASON_CODES):
        account = make_account(session)
        _, token = make_device(session, account, ssaid=f"1111222233334{index:03d}")

        response = client.post(ENDPOINT, json={"reason_code": code}, headers=auth(token))

        assert response.status_code == 204, (code, response.json())
        rows = requests_for(session, account.id)
        assert [row.reason_code.value for row in rows] == [code]


def test_the_response_never_carries_the_note_back(client, khata):
    """§15.2. 204 and an empty body — there is nothing here the merchant did not just type."""
    response = client.post(
        ENDPOINT,
        json={"reason_code": "privacy_concern", "reason_note": "mera data mat rakho"},
        headers=auth(khata["token"]),
    )

    assert response.status_code == 204
    assert response.content == b""


# --- the request destroys nothing ----------------------------------------------------------


def test_the_account_and_its_whole_ledger_survive_unchanged(client, session, khata):
    """The one that matters. Invariant 3, with no carve-out left in it."""
    before = {
        "shop_name": khata["shop"].name,
        "customer_name": khata["customer"].name,
        "amount_paise": khata["entry"].amount_paise,
        "photo_bytes": khata["photo"].byte_size,
    }

    response = client.post(
        ENDPOINT, json={"reason_code": "not_using"}, headers=auth(khata["token"])
    )

    assert response.status_code == 204

    account = reread(session, Account, khata["account"].id)
    assert account is not None
    assert account.status is AccountStatus.PENDING_DELETE
    assert account.delete_requested_at is not None

    shop = reread(session, Shop, khata["shop"].id)
    customer = reread(session, Customer, khata["customer"].id)
    entry = reread(session, Entry, khata["entry"].id)
    photo = reread(session, Photo, khata["photo"].id)
    assert shop is not None and shop.name == before["shop_name"]
    assert customer is not None and customer.name == before["customer_name"]
    assert entry is not None and entry.amount_paise == before["amount_paise"]
    assert photo is not None and photo.byte_size == before["photo_bytes"]
    assert (
        session.scalars(
            select(Attribution).where(Attribution.account_id == khata["account"].id)
        ).all()
        != []
    )


def test_a_request_deactivates_every_device(client, session, khata):
    """§15.3, and it reuses `request_deletion` rather than repeating it."""
    second, _ = make_device(session, khata["account"], ssaid="0123456789abcdef")

    client.post(ENDPOINT, json={"reason_code": "not_using"}, headers=auth(khata["token"]))

    device = reread(session, Device, second.id)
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


def test_the_devices_token_stops_working_afterwards(client, khata):
    """§3.1's `account_deleted`, unchanged: a shipped code old builds already branch on."""
    client.post(ENDPOINT, json={"reason_code": "not_using"}, headers=auth(khata["token"]))

    response = client.post("/v1/session/validate", headers=auth(khata["token"]))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "account_deleted"


# --- asking twice ---------------------------------------------------------------------------


def test_a_second_request_is_accepted_and_writes_a_second_row(client, session, khata):
    """The whole reason this is a table, walked end to end the way a merchant would.

    Ask, change your mind and sign back in inside §15.4's window, then ask again months later
    for a different reason. Two rows, neither overwriting the other. Columns on `account` could
    not hold this, and losing the first reason is exactly the kind of erasure this policy is
    about.
    """
    first = client.post(
        ENDPOINT,
        json={"reason_code": "not_using", "reason_note": "pehli baar"},
        headers=auth(khata["token"]),
    )
    assert first.status_code == 204

    # §15.4: the verified number cancels the request, and the sign-in rotates a live token in.
    second_token = sign_in(client).json()["device_token"]
    assert reread(session, Account, khata["account"].id).status is AccountStatus.ACTIVE

    second = client.post(
        ENDPOINT,
        json={"reason_code": "using_another_app", "reason_note": "doosri baar"},
        headers=auth(second_token),
    )

    assert second.status_code == 204

    rows = requests_for(session, khata["account"].id)
    assert len(rows) == 2
    # As a set of pairs, not a list: `created_at` is a MySQL DATETIME with second granularity
    # and both rows land inside the same second, so there is no order here to assert on. What
    # matters is that both reasons survived, each still attached to its own note.
    assert {(row.reason_code.value, row.reason_note) for row in rows} == {
        ("not_using", "pehli baar"),
        ("using_another_app", "doosri baar"),
    }


# --- validation and auth ---------------------------------------------------------------------


def test_an_unknown_reason_code_is_validation_failed(client, session, khata):
    response = client.post(
        ENDPOINT, json={"reason_code": "moved_to_excel"}, headers=auth(khata["token"])
    )

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"
    assert requests_for(session, khata["account"].id) == []
    # Nothing half-happened: the account is untouched.
    assert reread(session, Account, khata["account"].id).status is AccountStatus.ACTIVE


def test_a_missing_reason_code_is_validation_failed(client, session, khata):
    response = client.post(ENDPOINT, json={}, headers=auth(khata["token"]))

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"
    assert requests_for(session, khata["account"].id) == []


def test_an_over_length_note_is_validation_failed(client, session, khata):
    response = client.post(
        ENDPOINT,
        json={"reason_code": "other", "reason_note": "x" * (REASON_NOTE_MAX_LENGTH + 1)},
        headers=auth(khata["token"]),
    )

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"
    assert requests_for(session, khata["account"].id) == []


def test_a_note_at_the_cap_is_accepted(client, session, khata):
    note = "x" * REASON_NOTE_MAX_LENGTH

    response = client.post(
        ENDPOINT,
        json={"reason_code": "other", "reason_note": note},
        headers=auth(khata["token"]),
    )

    assert response.status_code == 204
    assert requests_for(session, khata["account"].id)[0].reason_note == note


def test_the_error_envelope_never_carries_the_note(client, khata):
    """§3.1: `message` is for logs, and a merchant's own sentence is not a field name."""
    response = client.post(
        ENDPOINT,
        json={"reason_code": "nonsense", "reason_note": "meri niji baat"},
        headers=auth(khata["token"]),
    )

    assert response.status_code == 400
    assert "meri niji baat" not in response.text


def test_closure_needs_a_token(client):
    assert client.post(ENDPOINT, json={"reason_code": "not_using"}).status_code == 401


def test_the_rate_limit_is_five_per_account_per_hour(client, session, khata):
    """§3.2. Five is ample for a decision a merchant makes once; the sixth is a retry loop.

    Getting here at all takes cancelling between each request, because §15.3 signs the account
    out every time — so the limit is a second line of defence behind that, not the first.
    """
    account_id = khata["account"].id
    token = khata["token"]
    codes = []
    for _ in range(6):
        codes.append(
            client.post(
                ENDPOINT, json={"reason_code": "not_using"}, headers=auth(token)
            ).status_code
        )
        token = cancel_by_hand(session, account_id)

    assert codes == [204, 204, 204, 204, 204, 429]
    # The refused one wrote nothing.
    assert len(requests_for(session, account_id)) == 5


# --- the operator's review step ---------------------------------------------------------------


def test_the_deactivated_status_round_trips(client, session, khata):
    """§15.5, done the way the operator does it: by hand, with an UPDATE.

    Nothing in the API sets this. The test exists to prove the ENUM member the migration added
    is real, storable and readable — a status the database rejects would turn the review step
    into a support ticket at the worst possible moment.
    """
    client.post(ENDPOINT, json={"reason_code": "not_using"}, headers=auth(khata["token"]))

    account = reread(session, Account, khata["account"].id)
    account.status = AccountStatus.DEACTIVATED
    session.commit()

    reread_account = reread(session, Account, khata["account"].id)
    assert reread_account.status is AccountStatus.DEACTIVATED
    # And the ledger is still there under it. Deactivating an account is not erasing one.
    assert reread(session, Shop, khata["shop"].id) is not None
    assert reread(session, Entry, khata["entry"].id) is not None


def test_a_reviewed_request_can_be_marked_actioned_by_hand(session, khata):
    """The other half of §15.5. `actioned_at` and `status` are the operator's columns."""
    request = AccountClosureRequest(
        id=str(uuid.uuid4()), account_id=khata["account"].id, reason_code="other"
    )
    session.add(request)
    session.commit()

    request.status = ClosureRequestStatus.ACTIONED
    request.actioned_at = utc_now()
    session.commit()

    stored = requests_for(session, khata["account"].id)[0]
    assert stored.status is ClosureRequestStatus.ACTIONED
    assert stored.actioned_at is not None
