"""`POST /v1/bootstrap/create` — `docs/SPEC.md` §4.2, §11."""

import uuid

from sqlalchemy import select

from core.security import REFERRAL_ALPHABET, hash_token, new_device_token
from models.account import Account
from models.attribution import Attribution
from models.device import Device
from models.enums import AccountStatus, RowStatus
from models.shop import Shop
from tests.conftest import create_payload, requires_database

pytestmark = requires_database


def local_link_payload(**overrides: object) -> dict[str, object]:
    return create_payload(
        account_id="8f14e45f-ceea-467a-9c3a-0f1e2d3c4b5a",
        shop_id="1c4d2b3a-7e8f-4a5b-9c0d-1e2f3a4b5c6d",
        device_token="zP4kR9tB2mX7wL5nQ8vJ3cY6hD1fG0sA5eN8uV2qK7M",
        **overrides,
    )


def test_create_mints_an_account_a_device_and_a_shop(client, session):
    response = client.post("/v1/bootstrap/create", json=create_payload())

    assert response.status_code == 201
    body = response.json()
    assert body["device_token"]
    assert uuid.UUID(body["account_id"])

    account = session.get(Account, body["account_id"])
    assert account.status is AccountStatus.ACTIVE
    assert account.locale == "en"

    device = session.scalar(select(Device).where(Device.account_id == account.id))
    assert device.is_active is True
    assert device.model == "Pixel 4a"
    assert device.last_seen_at is not None

    shop = session.scalar(select(Shop).where(Shop.account_id == account.id))
    assert shop.status is RowStatus.ACTIVE
    assert shop.version == 0


def test_local_link_uses_the_client_account_shop_and_token(client, session):
    payload = local_link_payload()

    response = client.post("/v1/bootstrap/create", json=payload)

    assert response.status_code == 201
    body = response.json()
    assert body["account_id"] == payload["account_id"]
    assert body["shop"]["id"] == payload["shop_id"]
    assert body["device_token"] == payload["device_token"]
    assert session.get(Account, payload["account_id"]) is not None
    assert session.get(Shop, payload["shop_id"]).account_id == payload["account_id"]
    device = session.scalar(select(Device).where(Device.account_id == payload["account_id"]))
    assert device.token_hash == hash_token(payload["device_token"])


def test_repeated_local_link_returns_the_same_identity_without_duplicates_or_rate_limit(
    client, session
):
    payload = local_link_payload()

    responses = [client.post("/v1/bootstrap/create", json=payload) for _ in range(8)]

    assert all(response.status_code == 201 for response in responses)
    bodies = [response.json() for response in responses]
    assert len({body["account_id"] for body in bodies}) == 1
    assert len({body["shop"]["id"] for body in bodies}) == 1
    assert len({body["referral_code"] for body in bodies}) == 1
    session.rollback()
    assert len(session.scalars(select(Account)).all()) == 1
    assert len(session.scalars(select(Shop)).all()) == 1
    assert len(session.scalars(select(Device)).all()) == 1
    assert len(session.scalars(select(Attribution)).all()) == 1


def test_local_link_collision_is_a_conflict_and_changes_nothing(client, session):
    payload = local_link_payload()
    assert client.post("/v1/bootstrap/create", json=payload).status_code == 201

    conflict = client.post(
        "/v1/bootstrap/create",
        json={**payload, "device_token": new_device_token()},
    )

    assert conflict.status_code == 409
    assert conflict.json()["error"]["code"] == "sync_conflict"
    session.rollback()
    assert len(session.scalars(select(Account)).all()) == 1
    assert len(session.scalars(select(Shop)).all()) == 1
    assert len(session.scalars(select(Device)).all()) == 1
    assert session.scalar(select(Device)).token_hash == hash_token(payload["device_token"])


def test_partial_local_link_identity_is_rejected(client):
    response = client.post(
        "/v1/bootstrap/create",
        json=create_payload(account_id=str(uuid.uuid4())),
    )

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_the_shop_is_created_unnamed(client, session):
    """§4.2: created immediately so the ledger never waits on onboarding. Empty rather than
    an English placeholder — the client renders its own label (2026-07-27 decision)."""
    response = client.post("/v1/bootstrap/create", json=create_payload())

    assert response.json()["shop"]["name"] == ""
    shop = session.scalar(select(Shop))
    assert shop.name == ""


def test_only_the_token_hash_is_stored(client, session):
    """§3: the server stores sha256(token) and never the token. A database dump must not be
    a set of live credentials."""
    token = client.post("/v1/bootstrap/create", json=create_payload()).json()["device_token"]

    device = session.scalar(select(Device))
    assert device.token_hash == hash_token(token)
    assert token not in device.token_hash
    assert session.scalar(select(Device).where(Device.token_hash == token)) is None


def test_the_referral_code_avoids_ambiguous_characters(client):
    """§11's reconciled alphabet excludes 0/O, 1/I and 5/S."""
    code = client.post("/v1/bootstrap/create", json=create_payload()).json()["referral_code"]

    assert len(code) == 6
    assert all(character in REFERRAL_ALPHABET for character in code)
    assert not set(code) & set("01OI5S")


def test_referred_by_is_kept_when_the_code_exists(client, session):
    referrer_code = client.post("/v1/bootstrap/create", json=create_payload()).json()[
        "referral_code"
    ]

    body = client.post(
        "/v1/bootstrap/create",
        json=create_payload(referred_by=referrer_code.lower()),  # case-insensitive on input
    ).json()

    referred = session.get(Account, body["account_id"])
    assert referred.referred_by == referrer_code


def test_referred_by_is_dropped_when_the_code_is_unknown(client, session):
    """§4.2: set only if it is a valid, existing code. An unknown one is not an attribution."""
    body = client.post("/v1/bootstrap/create", json=create_payload(referred_by="ZZZZZZ")).json()

    assert session.get(Account, body["account_id"]).referred_by is None


def test_referred_by_is_read_out_of_the_install_referrer(client, session):
    """§11: if the referrer string contains a known code it is written to `referred_by`."""
    referrer_code = client.post("/v1/bootstrap/create", json=create_payload()).json()[
        "referral_code"
    ]

    body = client.post(
        "/v1/bootstrap/create",
        json=create_payload(install_referrer=f"utm_source=whatsapp&utm_content={referrer_code}"),
    ).json()

    assert session.get(Account, body["account_id"]).referred_by == referrer_code


def test_a_referrer_string_with_no_known_code_attributes_nothing(client, session):
    """The existence check is what stops a scan of free text inventing attributions."""
    body = client.post(
        "/v1/bootstrap/create",
        json=create_payload(install_referrer="utm_source=google-play&utm_medium=organic"),
    ).json()

    assert session.get(Account, body["account_id"]).referred_by is None


def test_attribution_is_written_with_an_opted_out_gaid_as_null(client, session):
    """§11: nulls and all-zeros are handled and stored as null."""
    body = client.post(
        "/v1/bootstrap/create",
        json=create_payload(gaid="00000000-0000-0000-0000-000000000000"),
    ).json()

    attribution = session.scalar(
        select(Attribution).where(Attribution.account_id == body["account_id"])
    )
    assert attribution is not None
    assert attribution.gaid is None


def test_the_stored_ip_is_coarse(client, session):
    """The column is `ip_coarse`. A full address in it would defeat the name."""
    client.post("/v1/bootstrap/create", json=create_payload())

    attribution = session.scalar(select(Attribution))
    assert attribution.ip_coarse is None or attribution.ip_coarse.endswith(".0")


def test_attribution_has_no_foreign_key_into_the_ledger(session):
    """Invariant 5 and D11 — enforced in review, and here.

    An `attribution` row must never become joinable to a borrower record by the database's
    own constraints.
    """
    assert Attribution.__table__.foreign_keys == set()


def test_create_is_capped_per_ip(client):
    """§3.2: 5 per IP per hour. Account minting is the one unauthenticated write in the API."""
    for _ in range(5):
        assert client.post("/v1/bootstrap/create", json=create_payload()).status_code == 201

    response = client.post("/v1/bootstrap/create", json=create_payload())

    assert response.status_code == 429
    assert response.json()["error"]["code"] == "rate_limited"
    assert response.json()["error"]["retry_after"] > 0
    assert response.headers["Retry-After"]


def test_a_bad_locale_is_rejected_as_validation_failed(client):
    response = client.post("/v1/bootstrap/create", json=create_payload(locale="not-a-locale"))

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_a_missing_fingerprint_key_is_rejected(client):
    """The keys are required even though the values may be null, so a client that has not
    wired a field up fails loudly in development rather than degrading every restore."""
    payload = create_payload()
    del payload["build_fp"]

    response = client.post("/v1/bootstrap/create", json=payload)

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_a_device_with_no_ssaid_can_still_create_an_account(client, session):
    """§4.1: SSAID is null on some devices and emulators. That blocks restore, never signup."""
    response = client.post("/v1/bootstrap/create", json=create_payload(ssaid=None))

    assert response.status_code == 201
    assert session.scalar(select(Device)).ssaid is None
