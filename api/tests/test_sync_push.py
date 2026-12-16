"""`POST /v1/sync/push` — `docs/SPEC.md` §6, and the §19 lines that name it.

Ordering, idempotency and per-op rejection are the three properties the protocol rests on,
so each of them is tested against the behaviour the spec describes rather than against the
implementation's shape.
"""

import uuid
from datetime import UTC, datetime, timedelta

import pytest
from sqlalchemy import select

from core.clock import utc_now
from models.customer import Customer
from models.entry import Entry
from models.shop import Shop
from tests.conftest import requires_database
from tests.factories import make_account, make_device, make_shop

pytestmark = requires_database


def iso(moment: datetime) -> str:
    return moment.replace(tzinfo=UTC).isoformat().replace("+00:00", "Z")


NOW = iso(utc_now())


@pytest.fixture
def khata(session):
    """An account with a token and one shop — what every device has after bootstrap."""
    account = make_account(session)
    _, token = make_device(session, account)
    shop = make_shop(session, account)
    return {"account": account, "token": token, "shop": shop}


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def customer_op(shop_id: str, customer_id: str | None = None, **overrides) -> dict:
    return {
        "op": "upsert_customer",
        "id": customer_id or str(uuid.uuid4()),
        "client_ts": NOW,
        "shop_id": shop_id,
        "name": "Ramesh",
        "phone_e164": "+919876504821",
        "status": "active",
        **overrides,
    }


def shop_op(shop_id: str | None = None, **overrides) -> dict:
    return {
        "op": "upsert_shop",
        "id": shop_id or str(uuid.uuid4()),
        "client_ts": NOW,
        "name": "Second Shop",
        "city": "Kanpur",
        "status": "active",
        **overrides,
    }


def entry_op(customer_id: str, shop_id: str, entry_id: str | None = None, **overrides) -> dict:
    return {
        "op": "upsert_entry",
        "id": entry_id or str(uuid.uuid4()),
        "client_ts": NOW,
        "customer_id": customer_id,
        "shop_id": shop_id,
        "direction": "given",
        "amount_paise": 50000,
        "entry_date": "2026-07-27",
        "note": None,
        "note_source": None,
        "kind": "normal",
        "supersedes_id": None,
        **overrides,
    }


def push(client, token: str, ops: list[dict]):
    return client.post("/v1/sync/push", json={"ops": ops}, headers=auth(token))


# --- ordering (D5, §6) --------------------------------------------------------------------


def test_customer_then_entry_in_one_batch_both_apply(client, session, khata):
    """§19: a customer and three entries against it, created offline, all land."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    ops = [customer] + [entry_op(customer["id"], shop_id) for _ in range(3)]

    response = push(client, khata["token"], ops)

    assert response.status_code == 200
    body = response.json()
    assert body["rejected"] == []
    assert len(body["accepted"]) == 4
    assert session.scalar(select(Customer).where(Customer.id == customer["id"])) is not None
    assert len(list(session.scalars(select(Entry).where(Entry.shop_id == shop_id)))) == 3


def test_every_accepted_write_bumps_the_shop_version(client, session, khata):
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    push(client, khata["token"], [customer, entry_op(customer["id"], shop_id)])

    session.expire_all()
    shop = session.get(Shop, shop_id)
    assert shop.version == 2

    stored = session.scalar(select(Customer).where(Customer.id == customer["id"]))
    assert stored.version == 1


def test_shop_versions_reports_every_shop_the_batch_touched(client, session, khata):
    other = make_shop(session, khata["account"], name="Second Shop")
    body = push(
        client,
        khata["token"],
        [customer_op(khata["shop"].id), customer_op(other.id)],
    ).json()

    assert body["shop_versions"] == {khata["shop"].id: 1, other.id: 1}


# --- idempotency (D4, §19) ----------------------------------------------------------------


def test_upsert_shop_is_the_idempotent_create_and_edit_contract(client, session, khata):
    """The second shop has one local-first transport: `upsert_shop` through this route."""
    second = shop_op()

    created = push(client, khata["token"], [second]).json()
    replayed = push(client, khata["token"], [second]).json()
    renamed = push(client, khata["token"], [{**second, "name": "Wholesale Counter"}]).json()

    assert created["accepted"] == [second["id"]]
    assert created["shop_versions"] == {second["id"]: 1}
    assert replayed["accepted"] == [second["id"]]
    assert replayed["shop_versions"] == {second["id"]: 1}
    assert renamed["accepted"] == [second["id"]]
    assert renamed["shop_versions"] == {second["id"]: 2}
    session.expire_all()
    stored = session.get(Shop, second["id"])
    assert stored.account_id == khata["account"].id
    assert stored.name == "Wholesale Counter"
    assert stored.version == 2


def test_a_new_shop_can_parent_a_customer_later_in_the_same_batch(client, session, khata):
    """§6 ordering keeps an offline shop → customer sequence intact."""
    second = shop_op()
    customer = customer_op(second["id"])

    body = push(client, khata["token"], [second, customer]).json()

    assert body["rejected"] == []
    assert body["accepted"] == [second["id"], customer["id"]]
    assert body["shop_versions"] == {second["id"]: 2}
    assert session.scalar(select(Customer).where(Customer.id == customer["id"])) is not None


def test_upsert_shop_rejects_a_uuid_owned_by_another_account(client, session, khata):
    stranger = make_account(session)
    stranger_shop = make_shop(session, stranger, name="Not Yours")

    body = push(client, khata["token"], [shop_op(stranger_shop.id)]).json()

    assert body["accepted"] == []
    assert body["rejected"] == [{"uuid": stranger_shop.id, "reason": "validation_failed"}]


def test_the_same_entry_uuid_three_times_is_one_row(client, session, khata):
    """§19, verbatim: *"push the same entry UUID three times, expect one row"*."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    push(client, khata["token"], [customer])
    entry = entry_op(customer["id"], shop_id)

    for _ in range(3):
        response = push(client, khata["token"], [entry])
        assert response.status_code == 200
        assert response.json()["accepted"] == [entry["id"]]

    rows = list(session.scalars(select(Entry).where(Entry.id == entry["id"])))
    assert len(rows) == 1


def test_a_repeated_op_does_not_bump_the_version(client, session, khata):
    """A redelivered batch that bumped versions would manufacture pull traffic for rows
    that did not change."""
    customer = customer_op(khata["shop"].id)
    push(client, khata["token"], [customer])
    push(client, khata["token"], [customer])

    session.expire_all()
    assert session.get(Shop, khata["shop"].id).version == 1


def test_a_changed_customer_does_apply(client, session, khata):
    """The rename path. §3.4 has no rename op, so `upsert_customer` is the only route."""
    customer = customer_op(khata["shop"].id, name="Ramesh")
    push(client, khata["token"], [customer])
    push(client, khata["token"], [{**customer, "name": "Ramesh Kumar"}])

    session.expire_all()
    stored = session.scalar(select(Customer).where(Customer.id == customer["id"]))
    assert stored.name == "Ramesh Kumar"
    assert session.get(Shop, khata["shop"].id).version == 2


def test_a_redelivered_upsert_does_not_resurrect_a_deleted_entry(client, session, khata):
    """§7.1 makes an entry immutable, so a second op on an existing id is a redelivery."""
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    entry = entry_op(customer["id"], shop_id)
    push(client, khata["token"], [customer, entry])
    push(client, khata["token"], [{"op": "delete_entry", "id": entry["id"], "client_ts": NOW}])

    push(client, khata["token"], [entry])

    session.expire_all()
    assert session.get(Entry, entry["id"]).status.value == "deleted"


def test_delete_is_idempotent_on_id_and_status(client, session, khata):
    customer = customer_op(khata["shop"].id)
    push(client, khata["token"], [customer])
    delete = {"op": "delete_customer", "id": customer["id"], "client_ts": NOW}

    push(client, khata["token"], [delete])
    push(client, khata["token"], [delete])

    session.expire_all()
    # One bump for the create, one for the delete, none for the repeat.
    assert session.get(Shop, khata["shop"].id).version == 2


def test_a_supersede_after_a_delete_does_not_lose_the_deletion(client, session, khata):
    shop_id = khata["shop"].id
    customer = customer_op(shop_id)
    entry = entry_op(customer["id"], shop_id)
    push(client, khata["token"], [customer, entry])
    push(client, khata["token"], [{"op": "delete_entry", "id": entry["id"], "client_ts": NOW}])

    response = push(
        client, khata["token"], [{"op": "supersede_entry", "id": entry["id"], "client_ts": NOW}]
    )

    assert response.json()["accepted"] == [entry["id"]]
    session.expire_all()
    assert session.get(Entry, entry["id"]).status.value == "deleted"


# --- per-op rejection (§6) ----------------------------------------------------------------


def test_missing_parent_rejects_only_that_op(client, session, khata):
    """§19: *"push an entry whose customer op was dropped, assert only that op is rejected
    and the rest of the batch applies"*."""
    shop_id = khata["shop"].id
    good = customer_op(shop_id)
    orphan = entry_op(str(uuid.uuid4()), shop_id)

    body = push(client, khata["token"], [orphan, good]).json()

    assert body["rejected"] == [{"uuid": orphan["id"], "reason": "missing_parent"}]
    assert body["accepted"] == [good["id"]]
    assert session.scalar(select(Customer).where(Customer.id == good["id"])) is not None
    assert session.scalar(select(Entry).where(Entry.id == orphan["id"])) is None


def test_delete_of_an_entry_that_never_landed_is_missing_parent(client, khata):
    """Retryable, deliberately: its `upsert_entry` was probably rejected in the same batch."""
    body = push(
        client, khata["token"], [{"op": "delete_entry", "id": str(uuid.uuid4()), "client_ts": NOW}]
    ).json()

    assert body["rejected"][0]["reason"] == "missing_parent"


def test_entry_shop_id_disagreeing_with_the_customer_is_validation_failed(client, session, khata):
    """§6's referential rule, verbatim."""
    other = make_shop(session, khata["account"], name="Second Shop")
    customer = customer_op(khata["shop"].id)
    push(client, khata["token"], [customer])

    body = push(client, khata["token"], [entry_op(customer["id"], other.id)]).json()

    assert body["rejected"][0]["reason"] == "validation_failed"


def test_a_non_positive_amount_is_rejected(client, khata):
    """§7.5: `amount_paise > 0`."""
    customer = customer_op(khata["shop"].id)
    push(client, khata["token"], [customer])

    body = push(
        client, khata["token"], [entry_op(customer["id"], khata["shop"].id, amount_paise=0)]
    ).json()

    assert body["rejected"][0]["reason"] == "validation_failed"


def test_another_accounts_shop_is_not_reachable(client, session, khata):
    """Invariant 12: every ledger row is owned by an `account_id`."""
    stranger = make_account(session)
    stranger_shop = make_shop(session, stranger, name="Not Yours")

    body = push(client, khata["token"], [customer_op(stranger_shop.id)]).json()

    assert body["rejected"][0]["reason"] == "missing_parent"
    assert session.scalar(select(Customer).where(Customer.shop_id == stranger_shop.id)) is None


def test_a_customer_cannot_change_shop(client, session, khata):
    other = make_shop(session, khata["account"], name="Second Shop")
    customer = customer_op(khata["shop"].id)
    push(client, khata["token"], [customer])

    body = push(client, khata["token"], [{**customer, "shop_id": other.id}]).json()

    assert body["rejected"][0]["reason"] == "validation_failed"


def test_a_rejected_op_rolls_back_only_itself(client, session, khata):
    """One transaction per batch, one savepoint per op."""
    shop_id = khata["shop"].id
    first = customer_op(shop_id, name="Ramesh")
    second = customer_op(shop_id, name="Sunita")

    push(client, khata["token"], [first, entry_op(str(uuid.uuid4()), shop_id), second])

    session.expire_all()
    names = {row.name for row in session.scalars(select(Customer))}
    assert names == {"Ramesh", "Sunita"}


# --- clock skew (§7.5) --------------------------------------------------------------------


def test_a_client_ts_more_than_24h_out_sets_clock_skew(client, khata):
    stale = iso(utc_now() - timedelta(hours=30))
    body = push(client, khata["token"], [customer_op(khata["shop"].id, client_ts=stale)]).json()

    assert body["clock_skew"] is True


def test_a_future_client_ts_also_sets_clock_skew(client, khata):
    ahead = iso(utc_now() + timedelta(hours=30))
    body = push(client, khata["token"], [customer_op(khata["shop"].id, client_ts=ahead)]).json()

    assert body["clock_skew"] is True


def test_an_ordinary_batch_does_not_set_clock_skew(client, khata):
    body = push(client, khata["token"], [customer_op(khata["shop"].id)]).json()

    assert body["clock_skew"] is False


def test_a_backdated_entry_is_not_a_wrong_clock(client, khata):
    """D8 allows backdating. `entry_date` is the merchant's declaration; `client_ts` is when
    he tapped save, and only the second one says anything about his clock."""
    customer = customer_op(khata["shop"].id)
    push(client, khata["token"], [customer])

    body = push(
        client,
        khata["token"],
        [entry_op(customer["id"], khata["shop"].id, entry_date="2025-01-04")],
    ).json()

    assert body["clock_skew"] is False
    assert body["rejected"] == []


# --- envelope and limits ------------------------------------------------------------------


def test_push_requires_a_token(client, khata):
    response = client.post("/v1/sync/push", json={"ops": []})

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_a_batch_over_100_ops_is_rejected(client, khata):
    ops = [customer_op(khata["shop"].id) for _ in range(101)]

    response = push(client, khata["token"], ops)

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_an_op_name_outside_section_3_4_is_rejected(client, khata):
    response = push(client, khata["token"], [{"op": "drop_ledger", "id": "x", "client_ts": NOW}])

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_push_is_rate_limited_at_60_per_minute(client, khata):
    """§3.2, keyed on the account."""
    for _ in range(60):
        assert push(client, khata["token"], []).status_code == 200

    response = push(client, khata["token"], [])

    assert response.status_code == 429
    assert response.json()["error"]["code"] == "rate_limited"
    assert response.json()["error"]["retry_after"] > 0
