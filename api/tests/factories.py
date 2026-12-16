"""Row builders for tests that need a khata already in existence.

Deliberately not going through the API: probe and validate have to be tested against states
the phase-1 endpoints cannot yet produce — a rotated device, a verified phone, an account
last seen eight months ago.
"""

import uuid
from datetime import date, datetime

from sqlalchemy.orm import Session

from core.clock import utc_now
from core.security import hash_token, new_device_token, new_referral_code
from models.account import Account
from models.customer import Customer
from models.device import Device
from models.entry import Entry
from models.enums import (
    AccountStatus,
    DeactivatedReason,
    EntryDirection,
    EntryKind,
    EntryStatus,
    RowStatus,
)
from models.shop import Shop

DEFAULT_BUILD_FP = "google/sunfish/sunfish:14/UQ1A.240105.004/11089009:user/release-keys"
DEFAULT_MODEL = "Pixel 4a"


def make_account(
    session: Session,
    *,
    phone_e164: str | None = None,
    phone_verified_at: datetime | None = None,
    status: AccountStatus = AccountStatus.ACTIVE,
) -> Account:
    account = Account(
        id=str(uuid.uuid4()),
        referral_code=new_referral_code(),
        phone_e164=phone_e164,
        phone_verified_at=phone_verified_at,
        locale="en",
        status=status,
    )
    session.add(account)
    session.commit()
    return account


def make_device(
    session: Session,
    account: Account,
    *,
    ssaid: str | None = "a1b2c3d4e5f60718",
    build_fp: str | None = DEFAULT_BUILD_FP,
    model: str | None = DEFAULT_MODEL,
    last_seen_at: datetime | None = None,
    first_install_at: datetime | None = None,
    is_active: bool = True,
    deactivated_reason: DeactivatedReason | None = None,
    deactivated_at: datetime | None = None,
) -> tuple[Device, str]:
    """Returns the row and the raw token, which exists only here and in the response body.

    `deactivated_at` is settable because §4.5's flap cap counts rotations inside a rolling
    hour, and a test for it has to place them in the past — the alternative is a test that
    sleeps.
    """
    token = new_device_token()
    device = Device(
        id=str(uuid.uuid4()),
        account_id=account.id,
        token_hash=hash_token(token),
        is_active=is_active,
        ssaid=ssaid,
        build_fp=build_fp,
        model=model,
        manufacturer="Google",
        os_version="14/34",
        app_version="1.0.0",
        first_install_at=first_install_at,
        last_seen_at=last_seen_at if last_seen_at is not None else utc_now(),
        deactivated_at=deactivated_at or (None if is_active else utc_now()),
        deactivated_reason=deactivated_reason,
    )
    session.add(device)
    session.commit()
    return device, token


def make_shop(
    session: Session,
    account: Account,
    *,
    name: str = "Sharma Kirana Store",
    city: str | None = "Kanpur",
    status: RowStatus = RowStatus.ACTIVE,
) -> Shop:
    shop = Shop(id=str(uuid.uuid4()), account_id=account.id, name=name, city=city, status=status)
    session.add(shop)
    session.commit()
    return shop


def make_entry(
    session: Session,
    shop: Shop,
    customer: Customer,
    *,
    direction: EntryDirection = EntryDirection.GIVEN,
    amount_paise: int = 50_000,
    status: EntryStatus = EntryStatus.ACTIVE,
) -> Entry:
    """One ledger row, for the tests that need an account to *have* something in it.

    §5's collision turns on whether the local khata has data, and §5's summaries turn on what
    it is owed, so both need real entries rather than a customer with an empty ledger.
    """
    entry = Entry(
        id=str(uuid.uuid4()),
        customer_id=customer.id,
        shop_id=shop.id,
        direction=direction,
        amount_paise=amount_paise,
        entry_date=date(2026, 7, 20),
        kind=EntryKind.NORMAL,
        status=status,
        client_created_at=utc_now(),
    )
    session.add(entry)
    session.commit()
    return entry


def make_customers(session: Session, shop: Shop, count: int) -> list[Customer]:
    customers = [
        Customer(id=str(uuid.uuid4()), shop_id=shop.id, name=f"Customer {index}")
        for index in range(count)
    ]
    session.add_all(customers)
    session.commit()
    return customers
