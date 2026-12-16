"""SQLAlchemy models for every table in `docs/SPEC.md` §2.

Imported for their side effect of registering on `Base.metadata`, which is what Alembic
autogenerate compares against. Adding a model here without a migration is a bug.
"""

from models.account import Account
from models.account_closure_request import AccountClosureRequest
from models.app_event import AppEvent
from models.attribution import Attribution
from models.customer import Customer
from models.device import Device
from models.entry import Entry
from models.otp_challenge import OtpChallenge
from models.photo import Photo
from models.shop import Shop

__all__ = [
    "Account",
    "AccountClosureRequest",
    "AppEvent",
    "Attribution",
    "Customer",
    "Device",
    "Entry",
    "OtpChallenge",
    "Photo",
    "Shop",
]
