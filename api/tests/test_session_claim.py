"""`POST /v1/session/claim` — `docs/SPEC.md` §3.4, §4.4, §4.5.

Two credentials, because §4.4 reaches this endpoint from two states: ACTIVE_ELSEWHERE with a
token that has already been rotated away, and RESTORE_PROMPT with no token at all. The
guard that keeps the second one from being a hole is I8 — an SSAID is not an identity, and
an account with a verified phone must never open without it.
"""

from core.clock import utc_now
from models.device import Device
from models.enums import AccountStatus, DeactivatedReason
from tests.conftest import create_payload, device_fields, requires_database
from tests.factories import make_account, make_device

pytestmark = requires_database

OTHER_SSAID = "ffffffffffffffff"


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def claim_payload(**overrides: object) -> dict[str, object]:
    return {"device": device_fields(**overrides)}


def active_devices(session, account_id: str) -> list[Device]:
    session.expire_all()
    return [
        device
        for device in session.query(Device).filter(Device.account_id == account_id).all()
        if device.is_active
    ]


# --- bearer mode: §4.4's ACTIVE_ELSEWHERE reclaim ------------------------------------------


def test_a_rotated_token_can_reclaim(client, session):
    """The whole point of the bearer path. The merchant's other handset took the token; this
    is him taking it back, and a rotated token is the only credential he still has."""
    account = make_account(session)
    _, rotated = make_device(
        session, account, is_active=False, deactivated_reason=DeactivatedReason.ROTATED
    )

    response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(rotated))

    assert response.status_code == 200
    body = response.json()
    assert body["account_id"] == account.id
    assert body["device_token"] and body["device_token"] != rotated


def test_a_live_token_can_claim(client, session):
    account = make_account(session)
    _, token = make_device(session, account)

    response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert response.status_code == 200
    assert response.json()["device_token"] != token


def test_the_old_token_stops_working_after_a_claim(client, session):
    """§4.5 and I9: rotation is what stops a sold or lost phone syncing forever."""
    account = make_account(session)
    _, first = make_device(session, account)

    second = client.post("/v1/session/claim", json=claim_payload(), headers=auth(first)).json()[
        "device_token"
    ]

    stale = client.post("/v1/session/validate", headers=auth(first))
    assert stale.status_code == 401
    assert stale.json()["error"]["code"] == "token_rotated"
    assert client.post("/v1/session/validate", headers=auth(second)).status_code == 200


def test_a_claim_leaves_exactly_one_active_device(client, session):
    """Invariant 2, enforced rather than assumed: every active row goes, not just the
    matched one."""
    account = make_account(session)
    make_device(session, account, ssaid="1111111111111111")
    _, token = make_device(session, account, ssaid="2222222222222222")

    client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert len(active_devices(session, account.id)) == 1


def test_a_claim_writes_the_presented_fingerprint(client, session):
    """§4.1: written at `bootstrap/create`, `session/claim` and daily sync."""
    account = make_account(session)
    _, token = make_device(session, account)

    client.post(
        "/v1/session/claim",
        json=claim_payload(ssaid=OTHER_SSAID, model="Redmi 9A"),
        headers=auth(token),
    )

    (device,) = active_devices(session, account.id)
    assert device.ssaid == OTHER_SSAID
    assert device.model == "Redmi 9A"


def test_a_revoked_token_cannot_reclaim(client, session):
    """Revocation was a deliberate end to that session. Letting the old token buy a new one
    would quietly undo it."""
    account = make_account(session)
    _, token = make_device(
        session, account, is_active=False, deactivated_reason=DeactivatedReason.REVOKED
    )

    response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_revoked"


def test_a_signed_out_token_cannot_reclaim(client, session):
    account = make_account(session)
    _, token = make_device(
        session, account, is_active=False, deactivated_reason=DeactivatedReason.USER_SIGNOUT
    )

    assert (
        client.post("/v1/session/claim", json=claim_payload(), headers=auth(token)).json()["error"][
            "code"
        ]
        == "token_revoked"
    )


def test_an_unknown_token_is_token_invalid(client):
    response = client.post(
        "/v1/session/claim", json=claim_payload(), headers=auth("not-a-real-token")
    )

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_a_deleted_account_cannot_be_claimed(client, session):
    account = make_account(session, status=AccountStatus.PENDING_DELETE)
    _, token = make_device(session, account)

    response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "account_deleted"


# --- ssaid mode: §4.4's RESTORE_PROMPT -----------------------------------------------------


def test_a_matching_ssaid_claims_with_no_bearer(client, session):
    """§4.4's restore branch, which is reached from NO_TOKEN and therefore has no bearer to
    send. This is the case §3.4's "Authenticated" heading could not express."""
    created = client.post("/v1/bootstrap/create", json=create_payload()).json()

    response = client.post("/v1/session/claim", json=claim_payload())

    assert response.status_code == 200
    body = response.json()
    assert body["account_id"] == created["account_id"]
    assert body["device_token"] != created["device_token"]


def test_the_ssaid_claim_rotates_the_matched_device(client, session):
    created = client.post("/v1/bootstrap/create", json=create_payload()).json()

    client.post("/v1/session/claim", json=claim_payload())

    stale = client.post("/v1/session/validate", headers=auth(created["device_token"]))
    assert stale.json()["error"]["code"] == "token_rotated"


def test_an_account_with_a_verified_phone_refuses_an_ssaid_claim(client, session):
    """**I8.** The load-bearing test of this endpoint: once an account has value, a device
    identifier alone must never unlock it, however well the fingerprint matched."""
    account = make_account(session, phone_e164="+919876543210", phone_verified_at=utc_now())
    make_device(session, account)

    response = client.post("/v1/session/claim", json=claim_payload())

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"
    assert len(active_devices(session, account.id)) == 1


def test_a_verified_phone_refusal_issues_no_token(client, session):
    account = make_account(session, phone_e164="+919876543210", phone_verified_at=utc_now())
    _, original = make_device(session, account)

    client.post("/v1/session/claim", json=claim_payload())

    # The original token is untouched: nothing was rotated and nothing was minted.
    assert client.post("/v1/session/validate", headers=auth(original)).status_code == 200


def test_a_null_ssaid_with_no_bearer_is_refused(client, session):
    """§4.1: null is never a match key. With no bearer either, there is no credential at
    all."""
    make_device(session, make_account(session), ssaid=None)

    response = client.post("/v1/session/claim", json=claim_payload(ssaid=None))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_an_empty_ssaid_with_no_bearer_is_refused(client, session):
    make_device(session, make_account(session), ssaid="")

    response = client.post("/v1/session/claim", json=claim_payload(ssaid=""))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_an_unmatched_ssaid_is_refused(client, session):
    make_device(session, make_account(session), ssaid="1111111111111111")

    response = client.post("/v1/session/claim", json=claim_payload(ssaid=OTHER_SSAID))

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "token_invalid"


def test_an_ssaid_matching_only_a_deactivated_device_is_refused(client, session):
    """`matched_device` requires `is_active`, exactly as probe does — so a handset whose
    khata has already moved elsewhere cannot pull it back without the token."""
    account = make_account(session)
    make_device(session, account, is_active=False, deactivated_reason=DeactivatedReason.ROTATED)

    response = client.post("/v1/session/claim", json=claim_payload())

    assert response.status_code == 401


def test_claim_and_probe_agree_on_which_account_matched(client, session):
    """They share one query for exactly this reason: claim must resolve to the account probe
    offered, or the merchant taps "Open this khata" and gets someone else's."""
    first = make_account(session)
    make_device(session, first, ssaid=OTHER_SSAID)

    probed = client.post("/v1/bootstrap/probe", json=device_fields(ssaid=OTHER_SSAID)).json()
    claimed = client.post("/v1/session/claim", json=claim_payload(ssaid=OTHER_SSAID)).json()

    assert probed["match_found"] is True
    assert claimed["account_id"] == first.id
