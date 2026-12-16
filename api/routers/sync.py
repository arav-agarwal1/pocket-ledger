"""`docs/SPEC.md` §3.4 — the two calls that move a ledger between the phone and the server."""

from typing import Annotated

from fastapi import APIRouter, Depends, Query
from sqlalchemy.orm import Session

from core.db import get_session
from core.deps import AuthenticatedDevice
from core.ratelimit import enforce_account_limit
from schemas.sync import MAX_PULL_LIMIT, PullResponse, PushRequest, PushResponse
from services import sync

router = APIRouter(tags=["sync"])

# §3.2: 60 per minute per account. Keyed on the account rather than the IP — a shop and its
# customers share one connection often enough that an IP key would throttle a street.
PUSH_LIMIT_PER_ACCOUNT = 60
PUSH_WINDOW_SECONDS = 60


@router.post("/sync/push", response_model=PushResponse)
def push(
    payload: PushRequest,
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> PushResponse:
    """Apply a batch of ops in the order received, in one transaction (§6).

    A rejected op takes only itself down; the rest of the batch applies.
    """
    enforce_account_limit(auth.account.id, "sync_push", PUSH_LIMIT_PER_ACCOUNT, PUSH_WINDOW_SECONDS)
    return sync.push(session, auth, payload)


@router.get("/sync/pull", response_model=PullResponse)
def pull(
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
    shop_id: Annotated[str, Query(max_length=36)],
    since_version: Annotated[int, Query(ge=0)] = 0,
    limit: Annotated[int, Query(ge=1, le=MAX_PULL_LIMIT)] = MAX_PULL_LIMIT,
) -> PullResponse:
    """Everything in this shop above `since_version`, ordered by version (§6).

    Not rate limited: §3.2 caps push, events and photos, and a read that a merchant's own
    device makes to recover his own ledger is the last call that should be refused.
    """
    return sync.pull(session, auth, shop_id, since_version, limit)
