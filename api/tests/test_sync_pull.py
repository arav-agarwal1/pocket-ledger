"""`GET /v1/sync/pull` — `docs/SPEC.md` §6.

The cursor is the whole of this endpoint: `since_version` in, the highest version seen out,
and nothing skipped or repeated in between. Invariant 12 adds the second requirement —
`superseded` and `deleted` rows come back too, because what a destroyed phone gets back is
the merchant's record and not a filtered view of it.
"""

import uuid

import pytest

from core.clock import utc_now
from tests.conftest import requires_database
from tests.factories import make_account, make_device, make_shop
from tests.test_sync_push import auth, customer_op, entry_op, iso, push

pytestmark = requires_database

NOW = iso(utc_now())


@pytest.fixture
def khata(session):
    account = make_account(session)
    _, token = make_device(session, account)
    shop = make_shop(session, account)
    return {"account": account, "token": token, "shop": shop}


def pull(client, token: str, shop_id: str, since_version: int = 0, limit: int | None = None):
    params = {"shop_id": shop_id, "since_version": since_version}
    if limit is not None:
        params["limit"] = limit
    return client.get("/v1/sync/pull", params=params, headers=auth(token))


def test_a_full_pull_returns_the_shop_its_customers_and_its_entries(client, khata):
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    entry = entry_op(customer["id"], shop_id)
    push(client, khata["token"], [customer, entry])

    body = pull(client, khata["token"], shop_id).json()

    assert body["shop"]["id"] == shop_id
    assert [row["id"] for row in body["customers"]] == [customer["id"]]
    assert [row["id"] for row in body["entries"]] == [entry["id"]]
    assert body["has_more"] is False


def test_the_cursor_advances_to_the_shop_version(client, khata):
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    push(client, khata["token"], [customer, entry_op(customer["id"], shop_id)])

    body = pull(client, khata["token"], shop_id).json()

    assert body["version"] == 2
    assert body["shop"]["version"] == 2


def test_since_version_returns_only_what_is_above_it(client, khata):
    shop_id = khata["shop"].id
    first = customer_op(shop_id, name="Ramesh")
    push(client, khata["token"], [first])
    second = customer_op(shop_id, name="Sunita")
    push(client, khata["token"], [second])

    body = pull(client, khata["token"], shop_id, since_version=1).json()

    assert [row["id"] for row in body["customers"]] == [second["id"]]


def test_a_pull_after_a_full_pull_is_empty_and_holds_its_cursor(client, khata):
    shop_id = khata["shop"].id
    push(client, khata["token"], [customer_op(shop_id)])
    first = pull(client, khata["token"], shop_id).json()

    second = pull(client, khata["token"], shop_id, since_version=first["version"]).json()

    assert second["customers"] == []
    assert second["entries"] == []
    assert second["version"] == first["version"]
    assert second["has_more"] is False


def test_deleted_and_superseded_rows_come_back(client, khata):
    """Invariant 12. The edit chain and the deletions are the merchant's record."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    original = entry_op(customer["id"], shop_id)
    replacement = entry_op(customer["id"], shop_id, supersedes_id=original["id"])
    deleted = entry_op(customer["id"], shop_id)
    push(client, khata["token"], [customer, original, replacement, deleted])
    push(
        client,
        khata["token"],
        [
            {"op": "supersede_entry", "id": original["id"], "client_ts": NOW},
            {"op": "delete_entry", "id": deleted["id"], "client_ts": NOW},
        ],
    )

    body = pull(client, khata["token"], shop_id).json()

    by_id = {row["id"]: row for row in body["entries"]}
    assert by_id[original["id"]]["status"] == "superseded"
    assert by_id[replacement["id"]]["status"] == "active"
    assert by_id[replacement["id"]]["supersedes_id"] == original["id"]
    assert by_id[deleted["id"]]["status"] == "deleted"


def test_a_deleted_customer_comes_back_too(client, khata):
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    push(client, khata["token"], [customer])
    delete = {"op": "delete_customer", "id": customer["id"], "client_ts": NOW}
    push(client, khata["token"], [delete])

    body = pull(client, khata["token"], shop_id).json()

    assert [row["status"] for row in body["customers"]] == ["deleted"]


def test_paging_walks_the_whole_shop_exactly_once(client, khata):
    """§6 pages at 500; the page size is driven down here so the walk is testable."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    entries = [entry_op(customer["id"], shop_id) for _ in range(5)]
    push(client, khata["token"], [customer, *entries])

    seen: list[str] = []
    cursor = 0
    for _ in range(10):
        body = pull(client, khata["token"], shop_id, since_version=cursor, limit=2).json()
        seen.extend(row["id"] for row in body["customers"])
        seen.extend(row["id"] for row in body["entries"])
        cursor = body["version"]
        if not body["has_more"]:
            break

    assert seen == [customer["id"], *[entry["id"] for entry in entries]]
    assert len(seen) == len(set(seen))


def test_the_client_created_at_the_device_wrote_survives_the_round_trip(client, khata):
    """Invariant 8: `client_created_at` is the client's, `created_at` is the server's."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    entry = entry_op(customer["id"], shop_id, client_ts="2026-07-20T04:30:00Z")
    push(client, khata["token"], [customer, entry])

    body = pull(client, khata["token"], shop_id).json()

    assert body["entries"][0]["client_created_at"] == "2026-07-20T04:30:00Z"
    assert body["entries"][0]["created_at"].endswith("Z")


def test_another_accounts_shop_is_not_pullable(client, session, khata):
    stranger = make_account(session)
    stranger_shop = make_shop(session, stranger, name="Not Yours")

    response = pull(client, khata["token"], stranger_shop.id)

    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


def test_an_unknown_shop_is_not_found(client, khata):
    response = pull(client, khata["token"], str(uuid.uuid4()))

    assert response.status_code == 404


def test_pull_requires_a_token(client, khata):
    response = client.get("/v1/sync/pull", params={"shop_id": khata["shop"].id})

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_a_limit_above_the_cap_is_rejected(client, khata):
    response = pull(client, khata["token"], khata["shop"].id, limit=501)

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"
