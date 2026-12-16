"""`account.referred_count` — `docs/SPEC.md` §11.

Two things are worth testing and only one of them is the arithmetic. The other is the
isolation: invariant 5 and D11 keep `attribution` off every surface the ledger
side reads, and the install referrer sitting in that table beside the GAID is the most
natural-looking wrong place to count referrals from.
"""

import pytest
from sqlalchemy import select

from core.clock import utc_now
from models.account import Account
from models.attribution import Attribution
from tests.conftest import requires_database
from tests.factories import make_account, make_device

pytestmark = requires_database


@pytest.fixture
def khata(session):
    account = make_account(session)
    _, token = make_device(session, account)
    return {"account": account, "token": token}


def validate(client, token: str):
    return client.post("/v1/session/validate", headers={"Authorization": f"Bearer {token}"})


def refer(session, code: str, count: int) -> None:
    for _ in range(count):
        account = make_account(session)
        account.referred_by = code
    session.commit()


def test_a_merchant_who_has_referred_nobody_reads_zero(client, khata):
    response = validate(client, khata["token"])

    assert response.status_code == 200
    assert response.json()["account"]["referred_count"] == 0


def test_the_count_is_the_accounts_carrying_this_code(client, session, khata):
    refer(session, khata["account"].referral_code, 3)

    response = validate(client, khata["token"])

    assert response.json()["account"]["referred_count"] == 3


def test_another_merchants_referrals_are_not_counted(client, session, khata):
    other = make_account(session)
    refer(session, other.referral_code, 4)
    refer(session, khata["account"].referral_code, 1)

    response = validate(client, khata["token"])

    assert response.json()["account"]["referred_count"] == 1


def test_the_count_never_reads_the_attribution_table(client, session, khata):
    """Invariant 5, D11, and §11's *"enforce it in code review, not just intent"*.

    An `attribution` row carrying a referrer string that names this code is exactly what a
    count derived from the wrong table would pick up. `account.referred_by` is the resolved,
    validated answer, and it is the only thing that counts.
    """
    stranger = make_account(session)
    session.add(
        Attribution(
            account_id=stranger.id,
            gaid="6ba7b810-9dad-11d1-80b4-00c04fd430c8",
            install_referrer=f"utm_source=ledger&referrer={khata['account'].referral_code}",
        )
    )
    session.commit()

    response = validate(client, khata["token"])

    assert response.json()["account"]["referred_count"] == 0


def test_a_referral_made_through_bootstrap_create_is_counted(client, session, khata):
    """End to end through §4.2's own path, rather than by setting the column directly."""
    from tests.conftest import create_payload

    response = client.post(
        "/v1/bootstrap/create",
        json=create_payload(ssaid="9999888877776666", referred_by=khata["account"].referral_code),
    )
    assert response.status_code == 201

    assert validate(client, khata["token"]).json()["account"]["referred_count"] == 1


def test_a_referred_merchant_who_leaves_still_counted_until_purge(client, session, khata):
    """§11 measures distribution: a merchant who joined through a referral did join, whatever
    he did next. The count moves only when §15.4 removes the row."""
    refer(session, khata["account"].referral_code, 1)
    referred = session.scalar(
        select(Account).where(Account.referred_by == khata["account"].referral_code)
    )
    referred.status = "pending_delete"
    referred.delete_requested_at = utc_now()
    session.commit()

    assert validate(client, khata["token"]).json()["account"]["referred_count"] == 1


def test_the_count_survives_a_phone_change_response(client, session):
    """`/account/phone/change` returns the same account block, so it goes through the same
    builder — a second construction site is how a field starts reading zero on one screen."""
    account = make_account(session, phone_e164="+919876543210", phone_verified_at=utc_now())
    _, token = make_device(session, account)
    refer(session, account.referral_code, 2)
    headers = {"Authorization": f"Bearer {token}"}

    for purpose, phone in (
        ("change_number_old", "+919876543210"),
        ("change_number_new", "+919812345678"),
    ):
        send = client.post("/v1/otp/send", json={"phone_e164": phone, "purpose": purpose})
        client.post(
            "/v1/otp/verify",
            json={
                "challenge_id": send.json()["challenge_id"],
                "code": "123456",
                "device": {
                    "ssaid": "a1b2c3d4e5f60718",
                    "build_fp": None,
                    "model": None,
                    "manufacturer": None,
                    "os_version": None,
                    "app_version": None,
                },
            },
            headers=headers,
        )

    response = client.post(
        "/v1/account/phone/change", json={"new_phone": "+919812345678"}, headers=headers
    )

    assert response.status_code == 200
    assert response.json()["account"]["referred_count"] == 2
