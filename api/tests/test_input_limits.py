"""The bounds added 2026-08-02, and the limits that were not in §3.2's table.

Everything here is reachable only by a client that is not ours: the app caps every one of
these fields at the form. That is exactly why the tests exist — the app's own validation is
not a server-side control, and each of these was a field with no upper bound at all.

Grouped by what a caller would actually be doing, not by which module the check lives in.
"""

import uuid

import pytest

from core.limits import MAX_BODY_BYTES
from schemas.common import MAX_INSTALL_REFERRER_CHARS, MAX_INTEGRITY_TOKEN_CHARS
from schemas.event import MAX_PROP_CHARS
from schemas.sync import MAX_AMOUNT_PAISE
from tests.conftest import requires_database
from tests.factories import make_account, make_device, make_shop
from tests.test_sync_push import NOW, auth, customer_op, entry_op, push, shop_op

pytestmark = requires_database


@pytest.fixture
def khata(session):
    account = make_account(session)
    _, token = make_device(session, account)
    shop = make_shop(session, account)
    return {"account": account, "token": token, "shop": shop}


def error_code(response) -> str:
    return response.json()["error"]["code"]


# --- text that is present but empty -------------------------------------------------------
#
# §6's per-op rejection is the point of these three. A blank name is refused, and the ops
# queued beside it are not: a merchant with a hundred writes waiting on a signal must not
# lose ninety-nine of them to one bad row.


def test_a_blank_customer_name_is_rejected_without_taking_the_batch_with_it(client, session, khata):
    shop_id = khata["shop"].id
    blank = customer_op(shop_id, name="   ")
    good = customer_op(shop_id, name="Ramesh")

    response = push(client, khata["token"], [blank, good])

    assert response.status_code == 200
    body = response.json()
    assert body["accepted"] == [good["id"]]
    assert body["rejected"] == [{"uuid": blank["id"], "reason": "validation_failed"}]


def test_a_blank_shop_name_is_rejected(client, khata):
    blank = shop_op(name="")

    response = push(client, khata["token"], [blank])

    assert response.json()["rejected"] == [{"uuid": blank["id"], "reason": "validation_failed"}]


def test_whitespace_around_a_name_is_stripped_rather_than_stored(client, session, khata):
    """Stripping cannot fail, so it belongs in the schema — and it is what makes the
    emptiness check above see `""` rather than three spaces."""
    from models.customer import Customer

    op = customer_op(khata["shop"].id, name="  Ramesh  ")
    assert push(client, khata["token"], [op]).status_code == 200

    session.rollback()
    assert session.get(Customer, op["id"]).name == "Ramesh"


# --- amounts and dates --------------------------------------------------------------------


def test_an_amount_above_the_ceiling_is_rejected(client, khata):
    """The device totals a customer's entries into a signed 64-bit value, so an amount near
    `BIGINT`'s ceiling overflows a *balance* rather than merely looking absurd."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    huge = entry_op(customer["id"], shop_id, amount_paise=MAX_AMOUNT_PAISE + 1)

    response = push(client, khata["token"], [customer, huge])

    assert response.json()["rejected"] == [{"uuid": huge["id"], "reason": "validation_failed"}]


def test_an_amount_at_the_ceiling_is_accepted(client, khata):
    """The cap is a maximum, not a limit one paisa below it."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    at_cap = entry_op(customer["id"], shop_id, amount_paise=MAX_AMOUNT_PAISE)

    response = push(client, khata["token"], [customer, at_cap])

    assert at_cap["id"] in response.json()["accepted"]


@pytest.mark.parametrize("entry_date", ["1899-06-01", "9999-12-31"])
def test_an_entry_date_outside_the_range_is_rejected(client, khata, entry_date):
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    dated = entry_op(customer["id"], shop_id, entry_date=entry_date)

    response = push(client, khata["token"], [customer, dated])

    assert response.json()["rejected"] == [{"uuid": dated["id"], "reason": "validation_failed"}]


def test_backdating_within_the_range_still_works(client, khata):
    """D8 allows backdating without limit, and the range is not a clock check."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    old = entry_op(customer["id"], shop_id, entry_date="2001-04-09")

    response = push(client, khata["token"], [customer, old])

    assert old["id"] in response.json()["accepted"]


def test_a_future_dated_entry_is_still_accepted(client, khata):
    """§7.5's future-date rule stays on the device. A wrong device clock must not cost a
    merchant a real entry — `clock_skew` is the server's answer, and it costs him nothing."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    ahead = entry_op(customer["id"], shop_id, entry_date="2099-01-01")

    response = push(client, khata["token"], [customer, ahead])

    assert ahead["id"] in response.json()["accepted"]


# --- the customer's phone -----------------------------------------------------------------


def test_free_text_in_a_customer_phone_is_rejected(client, khata):
    """This column is what `customer_send_statement` hands to WhatsApp."""
    op = customer_op(khata["shop"].id, phone_e164="call the shop")

    response = push(client, khata["token"], [op])

    assert response.json()["rejected"] == [{"uuid": op["id"], "reason": "validation_failed"}]


def test_a_customer_with_no_phone_is_untouched(client, khata):
    """The number is optional (§6.4) and absence is not a malformed value."""
    op = customer_op(khata["shop"].id, phone_e164=None)

    assert op["id"] in push(client, khata["token"], [op]).json()["accepted"]


# --- fields that had no length at all ------------------------------------------------------


def test_an_oversized_integrity_token_is_refused(client):
    """Accepted and stored nowhere in v1, which is why it had no bound — and why it was an
    unbounded string on the endpoint that mints accounts."""
    response = client.post(
        "/v1/bootstrap/probe",
        json={
            "ssaid": "a" * 32,
            "build_fp": None,
            "model": None,
            "manufacturer": None,
            "os_version": None,
            "app_version": None,
            "integrity_token": "x" * (MAX_INTEGRITY_TOKEN_CHARS + 1),
        },
    )

    assert response.status_code == 400
    assert error_code(response) == "validation_failed"


def test_an_oversized_install_referrer_is_refused(client):
    response = client.post(
        "/v1/bootstrap/create",
        json={
            "ssaid": None,
            "build_fp": None,
            "model": None,
            "manufacturer": None,
            "os_version": None,
            "app_version": None,
            "install_referrer": "r" * (MAX_INSTALL_REFERRER_CHARS + 1),
        },
    )

    assert response.status_code == 400
    assert error_code(response) == "validation_failed"


def test_an_oversized_event_prop_is_refused(client, khata):
    """§10 fixes the prop *keys* exactly, so the value's length was the one dimension a
    caller still controlled — 50 events a batch into a JSON column."""
    response = client.post(
        "/v1/events",
        json={
            "events": [
                {
                    "name": "app_open",
                    "props": {"cold": True, "locale": "e" * (MAX_PROP_CHARS + 1)},
                    "client_ts": NOW,
                }
            ]
        },
        headers=auth(khata["token"]),
    )

    assert response.status_code == 400
    assert error_code(response) == "validation_failed"


def test_a_content_type_that_is_not_a_media_type_is_refused(client, khata):
    """`photo.content_type` is written straight onto a response header by
    `GET /v1/photos/{id}`."""
    response = client.post(
        "/v1/photos",
        json={
            "id": str(uuid.uuid4()),
            "slot": "owner",
            "data_b64": "",
            "content_type": "image/jpeg\r\nX: y",
        },
        headers=auth(khata["token"]),
    )

    assert response.status_code == 400
    assert error_code(response) == "validation_failed"


# --- the body ceiling ----------------------------------------------------------------------


def test_a_body_over_the_ceiling_is_refused_before_it_is_parsed(client, khata):
    """Every bound above runs on a body already in memory. This one does not."""
    response = client.post(
        "/v1/sync/push",
        content=b'{"ops":[' + b"x" * (MAX_BODY_BYTES + 1),
        headers={**auth(khata["token"]), "Content-Type": "application/json"},
    )

    assert response.status_code == 400
    assert error_code(response) == "validation_failed"


def test_an_oversized_body_aimed_at_photos_still_says_photo_too_large(client, khata):
    """The one oversized body a *merchant* can cause, so it keeps §3.1's documented code —
    the app maps `photo_too_large` to a string that tells him so, and `validation_failed` to
    a field error, which is the wrong thing to put on his screen for a photograph."""
    response = client.post(
        "/v1/photos",
        content=b'{"data_b64":"' + b"A" * (MAX_BODY_BYTES + 1),
        headers={**auth(khata["token"]), "Content-Type": "application/json"},
    )

    assert response.status_code == 413
    assert error_code(response) == "photo_too_large"


# --- the limits that were not in §3.2 -------------------------------------------------------


def test_probe_is_rate_limited_per_ip(client):
    """Unauthenticated, and it describes somebody else's khata (§4.3). Writing nothing is
    not the same as costing nothing."""
    from routers.bootstrap import PROBE_LIMIT_PER_IP

    device = {
        "ssaid": None,
        "build_fp": None,
        "model": None,
        "manufacturer": None,
        "os_version": None,
        "app_version": None,
    }
    for _ in range(PROBE_LIMIT_PER_IP):
        assert client.post("/v1/bootstrap/probe", json=device).status_code == 200

    refused = client.post("/v1/bootstrap/probe", json=device)

    assert refused.status_code == 429
    assert error_code(refused) == "rate_limited"


def test_verify_is_rate_limited_per_ip_across_challenges(client):
    """`otp_challenge.attempts` caps guesses against *one* challenge and can see nothing
    else. A caller inventing a fresh challenge id each time is never counted by it."""
    from routers.otp import VERIFY_LIMIT_PER_IP

    body = {
        "challenge_id": str(uuid.uuid4()),
        "code": "000000",
        "device": {
            "ssaid": None,
            "build_fp": None,
            "model": None,
            "manufacturer": None,
            "os_version": None,
            "app_version": None,
        },
    }
    for _ in range(VERIFY_LIMIT_PER_IP):
        body["challenge_id"] = str(uuid.uuid4())
        # A challenge that does not exist — the point is that the attempt is counted anyway.
        assert client.post("/v1/otp/verify", json=body).status_code != 429

    body["challenge_id"] = str(uuid.uuid4())
    refused = client.post("/v1/otp/verify", json=body)

    assert refused.status_code == 429
    assert error_code(refused) == "rate_limited"
