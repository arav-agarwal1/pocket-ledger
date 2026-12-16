"""`POST /v1/events` — `docs/SPEC.md` §10."""

from datetime import UTC, datetime

from sqlalchemy import select

from models.app_event import AppEvent
from tests.conftest import requires_database
from tests.factories import make_account, make_device, make_shop

pytestmark = requires_database


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def event(name: str = "app_open", props: dict | None = None) -> dict:
    return {
        "name": name,
        "props": props if props is not None else {"cold": True, "locale": "en"},
        "shop_id": None,
        "app_version": "0.1.0",
        "client_ts": datetime(2026, 7, 28, 12, 0, tzinfo=UTC).isoformat(),
    }


def test_authenticated_events_land_in_app_event(client, session):
    account = make_account(session)
    _, token = make_device(session, account)

    response = client.post("/v1/events", json={"events": [event()]}, headers=auth(token))

    assert response.status_code == 204
    session.expire_all()
    stored = session.scalar(select(AppEvent))
    assert stored.account_id == account.id
    assert stored.name == "app_open"
    assert stored.props == {"cold": True, "locale": "en"}
    assert stored.app_version == "0.1.0"


def test_account_id_cannot_be_spoofed_in_an_event(client, session):
    account = make_account(session)
    _, token = make_device(session, account)
    payload = event()
    payload["account_id"] = "00000000-0000-0000-0000-000000000000"

    response = client.post("/v1/events", json={"events": [payload]}, headers=auth(token))

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_shop_id_must_belong_to_the_authenticated_account(client, session):
    account = make_account(session)
    _, token = make_device(session, account)
    other = make_account(session)
    foreign_shop = make_shop(session, other)
    payload = event()
    payload["shop_id"] = foreign_shop.id

    response = client.post("/v1/events", json={"events": [payload]}, headers=auth(token))

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_restore_prompt_event_cannot_be_fabricated_by_the_client(client, session):
    account = make_account(session)
    _, token = make_device(session, account)

    response = client.post(
        "/v1/events",
        json={
            "events": [
                event(
                    "restore_prompt_shown",
                    {
                        "requires_otp": False,
                        "confidence": "strong",
                        "probe_build_fp": "fp",
                        "probe_model": "model",
                        "probe_first_install_at": None,
                        "matched_device_id": "00000000-0000-0000-0000-000000000000",
                    },
                )
            ]
        },
        headers=auth(token),
    )

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_unknown_event_name_is_rejected(client, session):
    account = make_account(session)
    _, token = make_device(session, account)

    response = client.post(
        "/v1/events",
        json={"events": [event("made_up", {})]},
        headers=auth(token),
    )

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_catalogue_props_are_exact_and_flat(client, session):
    account = make_account(session)
    _, token = make_device(session, account)

    missing = client.post(
        "/v1/events",
        json={"events": [event("entry_created", {"direction": "given"})]},
        headers=auth(token),
    )
    nested = client.post(
        "/v1/events",
        json={"events": [event("app_open", {"cold": True, "locale": {"tag": "en"}})]},
        headers=auth(token),
    )

    assert missing.status_code == 400
    assert nested.status_code == 400


def test_batch_is_capped_at_fifty(client, session):
    account = make_account(session)
    _, token = make_device(session, account)

    response = client.post(
        "/v1/events",
        json={"events": [event() for _ in range(51)]},
        headers=auth(token),
    )

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_events_are_rate_limited_per_account(client, session):
    account = make_account(session)
    _, token = make_device(session, account)

    for _ in range(30):
        response = client.post("/v1/events", json={"events": [event()]}, headers=auth(token))
        assert response.status_code == 204

    limited = client.post("/v1/events", json={"events": [event()]}, headers=auth(token))
    assert limited.status_code == 429
    assert limited.json()["error"]["code"] == "rate_limited"
