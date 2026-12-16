"""First-party event ingestion — `docs/SPEC.md` §10."""

from sqlalchemy import select
from sqlalchemy.orm import Session

from core.clock import to_naive_utc
from core.errors import ApiError, ErrorCode
from models.app_event import AppEvent
from models.shop import Shop
from schemas.event import EventsRequest


def record_events(session: Session, account_id: str, request: EventsRequest) -> None:
    """Store one authenticated batch.

    `account_id` always comes from the bearer, never the request. The sole unauthenticated
    exception (`restore_prompt_shown`) is written inside probe and never travels here.
    """
    shop_ids = {event.shop_id for event in request.events if event.shop_id is not None}
    if shop_ids:
        owned_ids = set(
            session.scalars(
                select(Shop.id).where(
                    Shop.account_id == account_id,
                    Shop.id.in_(shop_ids),
                )
            )
        )
        if owned_ids != shop_ids:
            raise ApiError(
                ErrorCode.VALIDATION_FAILED,
                "event shop_id must belong to the authenticated account",
            )

    session.add_all(
        [
            AppEvent(
                account_id=account_id,
                shop_id=event.shop_id,
                name=event.name,
                props=event.props,
                app_version=event.app_version,
                client_ts=to_naive_utc(event.client_ts),
            )
            for event in request.events
        ]
    )
    session.commit()
