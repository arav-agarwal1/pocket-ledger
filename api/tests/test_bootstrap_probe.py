"""`POST /v1/bootstrap/probe` — `docs/SPEC.md` §4.1, §4.3, and §19's fingerprint tests."""

import json
from datetime import timedelta

from sqlalchemy import select

from core.clock import utc_now
from models.app_event import AppEvent
from models.device import Device
from models.enums import AccountStatus, DeactivatedReason
from tests.conftest import device_fields, requires_database
from tests.factories import (
    DEFAULT_BUILD_FP,
    make_account,
    make_customers,
    make_device,
    make_shop,
)

pytestmark = requires_database


def probe(client, **overrides):
    return client.post("/v1/bootstrap/probe", json=device_fields(**overrides))


# --- no match ----------------------------------------------------------------------------


def test_a_null_ssaid_never_matches(client, session):
    """§4.1: null means "no match possible" — never a match key. A device that reports no
    SSAID must not inherit the last khata that did."""
    account = make_account(session)
    make_device(session, account, ssaid=None)

    body = probe(client, ssaid=None).json()

    assert body["match_found"] is False
    assert body["masked"] is None
    assert body["phone_masked"] is None


def test_an_empty_ssaid_never_matches(client, session):
    account = make_account(session)
    make_device(session, account, ssaid="")

    assert probe(client, ssaid="").json()["match_found"] is False


def test_an_unknown_ssaid_returns_no_match(client, session):
    account = make_account(session)
    make_device(session, account, ssaid="1111111111111111")

    assert probe(client, ssaid="2222222222222222").json()["match_found"] is False


def test_a_deactivated_device_is_not_a_candidate(client, session):
    """§4.3 filters on `is_active = 1`. A rotated device is a record, not a live session."""
    account = make_account(session)
    make_device(session, account, is_active=False, deactivated_reason=DeactivatedReason.ROTATED)

    assert probe(client).json()["match_found"] is False


def test_a_deleted_account_is_not_a_candidate(client, session):
    account = make_account(session, status=AccountStatus.PENDING_DELETE)
    make_device(session, account)

    assert probe(client).json()["match_found"] is False


# --- confidence --------------------------------------------------------------------------


def test_a_matching_fingerprint_is_strong(client, session):
    account = make_account(session)
    make_device(session, account)
    make_shop(session, account)

    body = probe(client).json()

    assert body["match_found"] is True
    assert body["confidence"] == "strong"


def test_a_different_build_fp_is_weak(client, session):
    """§19. `weak` puts "Start a new khata" first — the safer default in front of someone who
    may be the phone's new owner."""
    account = make_account(session)
    make_device(session, account, build_fp="other/rom:13/ABC/1:user/release-keys")
    make_shop(session, account)

    assert probe(client).json()["confidence"] == "weak"


def test_confidence_stays_weak_on_every_probe(client, session):
    """The amendment of 2026-07-27, tested directly.

    Probe used to refresh the matched device's fingerprint, so the second probe compared the
    stored values against the ones it had just written and returned `strong` — the
    changed-hands signal erased itself after one unauthenticated call.
    """
    account = make_account(session)
    make_device(session, account, build_fp="other/rom:13/ABC/1:user/release-keys")
    make_shop(session, account)

    assert probe(client).json()["confidence"] == "weak"
    assert probe(client).json()["confidence"] == "weak"
    assert probe(client).json()["confidence"] == "weak"


def test_an_unknown_fingerprint_on_both_sides_is_not_strong(client, session):
    """Two nulls comparing equal is not corroboration. §4.1: no field here is an identity."""
    account = make_account(session)
    make_device(session, account, build_fp=None, model=None)
    make_shop(session, account)

    assert probe(client, build_fp=None, model=None).json()["confidence"] == "weak"


def test_a_fresh_install_long_after_the_last_use_is_weak(client, session):
    """§4.3's changed-hands rule: a phone that has been sold presents as the same SSAID with
    an install timeline that does not line up."""
    account = make_account(session)
    make_device(session, account, last_seen_at=utc_now() - timedelta(days=200))
    make_shop(session, account)

    body = probe(client, first_install_at=utc_now().isoformat() + "Z").json()

    assert body["confidence"] == "weak"


# --- what the prompt is allowed to see ---------------------------------------------------


def test_the_masked_block_shows_a_count_a_date_and_a_dotted_name(client, session):
    account = make_account(session)
    make_device(session, account)
    shop = make_shop(session, account, name="Sharma Kirana Store")
    make_customers(session, shop, 3)

    masked = probe(client).json()["masked"]

    assert masked["customer_count"] == 3
    assert masked["last_used_date"] is not None
    assert masked["shop_name_masked"].startswith("Sharma")
    assert "Kirana" not in masked["shop_name_masked"]
    assert "Store" not in masked["shop_name_masked"]


def test_the_probe_response_leaks_no_name_no_amount_and_no_full_phone(client, session):
    """§19's masking test, and I7. Enough for the owner to recognise his khata, not enough
    for a stranger to learn about someone's business."""
    account = make_account(session, phone_e164="+919876543210", phone_verified_at=utc_now())
    make_device(session, account)
    shop = make_shop(session, account, name="Sharma Kirana Store")
    make_customers(session, shop, 2)

    raw = probe(client).text

    assert "Customer 0" not in raw  # no customer name
    assert "Kirana" not in raw  # no shop name beyond the first word
    assert "+919876543210" not in raw  # no phone in full
    assert "9876543210" not in raw
    assert "amount" not in raw and "paise" not in raw


def test_phone_masked_is_the_last_four_digits(client, session):
    """The 2026-07-27 decision. `restore_signin_body` takes it directly as %1$s:
    "Enter the number ending 3210."""
    account = make_account(session, phone_e164="+919876543210", phone_verified_at=utc_now())
    make_device(session, account)
    make_shop(session, account)

    body = probe(client).json()

    assert body["phone_masked"] == "3210"
    assert body["requires_otp"] is True


def test_an_unverified_account_does_not_require_otp(client, session):
    """I8: OTP is required once an account has a verified phone, and only then."""
    account = make_account(session)
    make_device(session, account)
    make_shop(session, account)

    body = probe(client).json()

    assert body["requires_otp"] is False
    assert body["phone_masked"] is None


# --- probe writes nothing to `device` ----------------------------------------------------


def test_probe_never_writes_to_the_device_row(client, session):
    """The 2026-07-27 amendment: not a fingerprint column, not `last_seen_at`.

    The matched row belongs to whoever used the handset before. Refreshing it would destroy
    the divergence the row exists to record, and let an unauthenticated caller mutate another
    account's data.
    """
    account = make_account(session)
    last_seen = utc_now() - timedelta(days=90)
    device, _ = make_device(
        session,
        account,
        build_fp="other/rom:13/ABC/1:user/release-keys",
        model="Old Phone",
        last_seen_at=last_seen,
    )
    make_shop(session, account)
    watched = (
        "build_fp",
        "model",
        "manufacturer",
        "os_version",
        "app_version",
        "integrity_verdict",
        "first_install_at",
        "last_seen_at",
    )
    # Read back from MySQL rather than trusting the in-memory row: DATETIME drops
    # microseconds on write, so the object and the column differ before probe runs at all.
    session.expire_all()
    stored = session.get(Device, device.id)
    before = {column: getattr(stored, column) for column in watched}

    probe(client)
    probe(client)

    session.expire_all()
    refreshed = session.get(Device, device.id)
    for column, value in before.items():
        assert getattr(refreshed, column) == value, f"probe wrote to device.{column}"


# --- logging -----------------------------------------------------------------------------


def test_a_match_logs_the_presented_fingerprint(client, session):
    """`restore_prompt_shown` per §10 as amended. The divergence is recorded here instead of
    being overwritten into `device` — this is the clone-farm dataset."""
    account = make_account(session)
    device, _ = make_device(session, account, build_fp="other/rom:13/ABC/1:user/release-keys")
    make_shop(session, account)

    probe(client)

    event = session.scalar(select(AppEvent).where(AppEvent.name == "restore_prompt_shown"))
    assert event is not None
    # The matched account, deliberately: without it clone-farm analysis has no grouping key.
    assert event.account_id == account.id

    props = event.props if isinstance(event.props, dict) else json.loads(event.props)
    assert props["confidence"] == "weak"
    assert props["requires_otp"] is False
    assert props["matched_device_id"] == device.id
    assert props["probe_build_fp"] == DEFAULT_BUILD_FP  # what this caller presented
    assert props["probe_model"] == "Pixel 4a"
    assert props["probe_first_install_at"].endswith("Z")


def test_probes_accumulate_rather_than_overwrite(client, session):
    """History, not a single mutable row — the point of moving this out of `device`."""
    account = make_account(session)
    make_device(session, account)
    make_shop(session, account)

    probe(client)
    probe(client, model="A Different Handset")

    events = session.scalars(select(AppEvent).order_by(AppEvent.id)).all()
    assert len(events) == 2
    assert [event.props["probe_model"] for event in events] == ["Pixel 4a", "A Different Handset"]


def test_a_probe_with_no_match_logs_nothing(client, session):
    """No prompt is shown, there is no matched account to attribute it to, and
    `restore_prompt_shown` would be a lie."""
    probe(client, ssaid="ffffffffffffffff")

    assert session.scalar(select(AppEvent)) is None
