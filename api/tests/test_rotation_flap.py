"""§4.5's flap control, and §3.2's "3 per account per hour, then `rotation_flap`".

Every rotation contributes to one history. Claim and SSAID-changing validate consult it before
rotating; a verified OTP is the documented recovery and is not refused by this cap, but its
rotation still contributes to the next claim/validate decision. See the 2026-07-29 decision.
"""

from datetime import timedelta

from core.clock import utc_now
from models.enums import DeactivatedReason
from tests.conftest import device_fields, requires_database
from tests.factories import make_account, make_device

pytestmark = requires_database

SECOND_SSAID = "ffffffffffffffff"


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def claim_payload(**overrides: object) -> dict[str, object]:
    return {"device": device_fields(**overrides)}


def past_rotations(session, account, count: int, *, minutes_ago: int = 5) -> None:
    """Rotations already on the clock, placed in the past so the test does not have to sleep.

    Distinct timestamps, because the cap counts rotation *events* — one rotation deactivates
    every active row, so identical stamps are one event however many rows carry them.
    """
    for index in range(count):
        make_device(
            session,
            account,
            is_active=False,
            deactivated_reason=DeactivatedReason.ROTATED,
            deactivated_at=utc_now() - timedelta(minutes=minutes_ago + index),
        )


def test_a_fourth_claim_in_an_hour_is_rotation_flap(client, session):
    """§19: *"Flap cap: four claims in an hour, expect `429 rotation_flap`"*."""
    account = make_account(session)
    _, token = make_device(session, account)

    for _ in range(3):
        response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))
        assert response.status_code == 200
        token = response.json()["device_token"]

    fourth = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert fourth.status_code == 429
    assert fourth.json()["error"]["code"] == "rotation_flap"


def test_the_flap_response_carries_a_retry_after(client, session):
    """§3.1: the app backs off using `retry_after`, so a 429 without one is unactionable."""
    account = make_account(session)
    _, token = make_device(session, account)
    past_rotations(session, account, 3, minutes_ago=1)

    response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert response.status_code == 429
    assert response.json()["error"]["retry_after"] > 0
    assert response.headers["Retry-After"]


def test_three_rotations_are_allowed(client, session):
    """The cap is *more than* 3, not 3."""
    account = make_account(session)
    _, token = make_device(session, account)
    past_rotations(session, account, 2)

    response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert response.status_code == 200


def test_rotations_outside_the_hour_do_not_count(client, session):
    """A rolling hour, not a lifetime total. A merchant who legitimately moved phones three
    times last year is not locked out today."""
    account = make_account(session)
    _, token = make_device(session, account)
    past_rotations(session, account, 5, minutes_ago=90)

    assert (
        client.post("/v1/session/claim", json=claim_payload(), headers=auth(token)).status_code
        == 200
    )


def test_the_cooldown_releases_an_account_with_no_phone(client, session):
    """§4.5: *"otherwise a 10-minute cooldown"*. Three rotations, the most recent 11 minutes
    ago, so the cooldown has passed even though the hour has not."""
    account = make_account(session)
    _, token = make_device(session, account)
    past_rotations(session, account, 3, minutes_ago=11)

    assert (
        client.post("/v1/session/claim", json=claim_payload(), headers=auth(token)).status_code
        == 200
    )


def test_a_verified_phone_waits_for_the_window_not_the_cooldown(client, session):
    """§4.5: *"Recovery requires OTP if a phone exists"*. `otp/verify` is phase 6, so until
    it exists these accounts wait out the hour — deliberately the stricter reading, since
    handing them the cooldown would give the weaker recovery to the accounts that have
    something worth stealing."""
    account = make_account(session, phone_e164="+919876543210", phone_verified_at=utc_now())
    _, token = make_device(session, account)
    past_rotations(session, account, 3, minutes_ago=11)

    response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert response.status_code == 429
    assert response.json()["error"]["code"] == "rotation_flap"


# --- the shared counter --------------------------------------------------------------------


def test_the_cap_is_shared_between_claim_and_validate(client, session):
    """The load-bearing test of the amendment. Two rotations through claim and one through
    validate fill the same counter, and the fourth — whichever endpoint asks — is refused."""
    account = make_account(session)
    _, token = make_device(session, account)

    for _ in range(2):
        token = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token)).json()[
            "device_token"
        ]

    # Third rotation, this time by presenting the same token from a different handset.
    third = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid=SECOND_SSAID)},
        headers=auth(token),
    )
    assert third.status_code == 200
    token = third.json()["device_token"]

    fourth = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))

    assert fourth.status_code == 429
    assert fourth.json()["error"]["code"] == "rotation_flap"


def test_validate_refuses_to_rotate_over_the_cap(client, session):
    """The other half: a capped account cannot rotate at validate either. §3.1 maps
    `rotation_flap` to the `restore_too_many_*` screen, which is where both ends of a
    ping-pong belong."""
    account = make_account(session)
    _, token = make_device(session, account)
    past_rotations(session, account, 3, minutes_ago=1)

    response = client.post(
        "/v1/session/validate",
        json={"device": device_fields(ssaid=SECOND_SSAID)},
        headers=auth(token),
    )

    assert response.status_code == 429
    assert response.json()["error"]["code"] == "rotation_flap"


def test_a_capped_account_still_validates_without_a_body(client, session):
    """A cap on *rotation* is not a cap on working. An old client, or the same handset
    re-presenting its own fingerprint, is doing nothing the cap is about."""
    account = make_account(session)
    _, token = make_device(session, account)
    past_rotations(session, account, 3, minutes_ago=1)

    assert client.post("/v1/session/validate", headers=auth(token)).status_code == 200


def test_rapid_claims_inside_one_second_still_hit_the_cap(client, session):
    """The counter is over rows, not distinct timestamps, and this is why.

    `utc_now()` is whole-second, so a burst of claims lands on one `deactivated_at`.
    Deduplicating by timestamp would collapse the burst to a single rotation and the cap
    would never fire — against a cloned app hammering the endpoint, which is the only thing
    §4.5 is defending against.
    """
    account = make_account(session)
    _, token = make_device(session, account)

    codes = []
    for _ in range(4):
        response = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))
        codes.append(response.status_code)
        if response.status_code == 200:
            token = response.json()["device_token"]

    assert codes == [200, 200, 200, 429]


def test_an_extra_live_device_is_charged_a_rotation(client, session):
    """The accepted cost of counting rows. Two active devices is an invariant-2 violation
    that this phase closes; on an account that somehow holds one, the merchant reaches the
    cap one rotation early rather than the cap silently not firing. Documented, not
    incidental."""
    account = make_account(session)
    make_device(session, account, ssaid="1111111111111111")
    _, token = make_device(session, account, ssaid="2222222222222222")

    first = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))
    assert first.status_code == 200
    token = first.json()["device_token"]

    second = client.post("/v1/session/claim", json=claim_payload(), headers=auth(token))
    assert second.status_code == 200

    third = client.post(
        "/v1/session/claim",
        json=claim_payload(),
        headers=auth(second.json()["device_token"]),
    )
    assert third.status_code == 429
