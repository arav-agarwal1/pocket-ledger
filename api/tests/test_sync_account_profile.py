"""`upsert_account_profile` — `docs/SPEC.md` §3.4.

The op that closes invariant 9's second half: *"Persist the choice locally and to
`account.locale`"*. Until phase 7 there was no implemented mechanism on either side —
`PATCH /v1/account` was listed in §3.4, given no phase by §18, and never built.

What is worth testing here is not that two columns can be written. It is the three rules
that make the op safe to redeliver and safe to trust: it writes only the bearer's own row,
an absent field is not the same as a null one, and an op that changes nothing changes
nothing — including `updated_at`.
"""

import uuid
from datetime import UTC, datetime

import pytest

from core.clock import utc_now
from models.account import Account
from models.shop import Shop
from tests.conftest import requires_database, reread
from tests.factories import make_account, make_device, make_shop

pytestmark = requires_database


def iso(moment: datetime) -> str:
    return moment.replace(tzinfo=UTC).isoformat().replace("+00:00", "Z")


NOW = iso(utc_now())


@pytest.fixture
def khata(session):
    account = make_account(session)
    _, token = make_device(session, account)
    shop = make_shop(session, account)
    return {"account": account, "token": token, "shop": shop}


def profile_op(account_id: str, **fields) -> dict:
    """Only the keys the caller names, which is the whole point — see the absent/null test."""
    return {"op": "upsert_account_profile", "id": account_id, "client_ts": NOW, **fields}


def push(client, token: str, ops: list[dict]):
    headers = {"Authorization": f"Bearer {token}"}
    return client.post("/v1/sync/push", json={"ops": ops}, headers=headers)


def test_owner_name_and_locale_are_written(client, session, khata):
    response = push(
        client,
        khata["token"],
        [profile_op(khata["account"].id, owner_name="Ramesh Sharma", locale="hi")],
    )

    assert response.status_code == 200
    assert response.json()["rejected"] == []

    account = reread(session, Account, khata["account"].id)
    assert account.owner_name == "Ramesh Sharma"
    assert account.locale == "hi"


def test_an_absent_field_is_left_alone_and_an_explicit_null_clears_it(client, session, khata):
    """The one place this op differs from the other `upsert_*`s.

    `owner_name` is nullable in §2, so "I am not touching this" and "I am clearing this" are
    both real intentions and the payload has to be able to say each. A merchant who clears
    his name must not have the op read as no opinion.
    """
    first = profile_op(khata["account"].id, owner_name="Ramesh", locale="hi")
    push(client, khata["token"], [first])

    # Locale only: the name is not in the payload at all and must survive.
    push(client, khata["token"], [profile_op(khata["account"].id, locale="en")])
    account = reread(session, Account, khata["account"].id)
    assert account.owner_name == "Ramesh"
    assert account.locale == "en"

    # An explicit null is the merchant clearing the field.
    push(client, khata["token"], [profile_op(khata["account"].id, owner_name=None)])
    account = reread(session, Account, khata["account"].id)
    assert account.owner_name is None
    assert account.locale == "en"


def test_a_redelivered_op_changes_nothing_including_updated_at(client, session, khata):
    """§6's apply-if-content-differs rule, and D4's idempotency.

    `account.updated_at` is `ON UPDATE CURRENT_TIMESTAMP`, so a redelivery that rewrote the
    same values would make an untouched profile look freshly edited on every retry.
    """
    op = profile_op(khata["account"].id, owner_name="Ramesh", locale="hi")
    push(client, khata["token"], [op])
    first = reread(session, Account, khata["account"].id).updated_at

    for _ in range(3):
        assert push(client, khata["token"], [op]).status_code == 200

    account = reread(session, Account, khata["account"].id)
    assert account.owner_name == "Ramesh"
    assert account.locale == "hi"
    assert account.updated_at == first


def test_the_op_cannot_name_another_account(client, session, khata):
    """Invariant 12: every row is owned by an `account_id`, and this op names its own row.

    The rejection is per-op, so the rest of the batch still applies — §6, and the reason
    every op runs inside its own SAVEPOINT.
    """
    victim = make_account(session)
    victim_id = victim.id

    response = push(
        client,
        khata["token"],
        [
            profile_op(victim_id, owner_name="Not his"),
            profile_op(khata["account"].id, owner_name="His own"),
        ],
    )

    body = response.json()
    assert body["rejected"] == [{"uuid": victim_id, "reason": "validation_failed"}]
    assert body["accepted"] == [khata["account"].id]

    assert reread(session, Account, victim_id).owner_name is None
    assert reread(session, Account, khata["account"].id).owner_name == "His own"


def test_the_op_bumps_no_shop_version(client, session, khata):
    """`account` is not in a shop's version stream, so there is nothing to page over.

    The profile reaches the device through `session/validate`'s `{ account, shops[] }`.
    Bumping a shop here would push every client into a pull for rows that had not changed.
    """
    response = push(client, khata["token"], [profile_op(khata["account"].id, locale="hi")])

    assert response.json()["shop_versions"] == {}
    assert reread(session, Shop, khata["shop"].id).version == 0


def test_an_unknown_extra_field_is_refused_by_the_schema(client, khata):
    """`extra="forbid"` on `OpBase`: an op the server cannot fully apply is a version
    mismatch, not a data condition, and it should be loud."""
    response = push(
        client,
        khata["token"],
        [profile_op(khata["account"].id, owner_name="Ramesh", pan="ABCDE1234F")],
    )

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_a_locale_the_server_has_never_heard_of_is_accepted(client, session, khata):
    """Refusing an unknown locale would make adding a translation a server release.

    The server has no opinion about which languages the app ships; §2 gives the column eight
    characters and invariant 9 puts the choice with the merchant.
    """
    response = push(client, khata["token"], [profile_op(khata["account"].id, locale="mr")])

    assert response.status_code == 200
    assert reread(session, Account, khata["account"].id).locale == "mr"


def test_an_account_profile_op_needs_a_bearer(client, khata):
    response = client.post(
        "/v1/sync/push",
        json={"ops": [profile_op(khata["account"].id, locale="hi")]},
    )

    assert response.status_code == 401


def test_a_profile_op_alongside_ledger_ops_applies_in_order(client, session, khata):
    """§6: one batch, applied in the order received. The profile op is not special."""
    customer_id = str(uuid.uuid4())
    response = push(
        client,
        khata["token"],
        [
            {
                "op": "upsert_customer",
                "id": customer_id,
                "client_ts": NOW,
                "shop_id": khata["shop"].id,
                "name": "Sunita",
                "phone_e164": None,
                "status": "active",
            },
            profile_op(khata["account"].id, owner_name="Ramesh"),
        ],
    )

    body = response.json()
    assert body["rejected"] == []
    assert body["accepted"] == [customer_id, khata["account"].id]
    assert reread(session, Account, khata["account"].id).owner_name == "Ramesh"
