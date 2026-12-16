"""`GET /v1/config` — `docs/SPEC.md` §12 and §12a."""

from typing import Annotated

from fastapi import APIRouter, Query

from core.clock import utc_now
from core.config import get_settings
from schemas.config import ConfigResponse

router = APIRouter(tags=["config"])


@router.get("/config", response_model=ConfigResponse)
def config(
    app_version: Annotated[str | None, Query(max_length=16)] = None,
) -> ConfigResponse:
    """Report the version gate. The app compares and decides; the server does not block.

    Deliberately touches nothing — no database, no other service. Invariant 7 says a
    `/config` failure fails open and must never lock a merchant out of his own ledger, and
    the surest way to honour that is to give this endpoint nothing that can fail.

    `app_version` is accepted because §3.3 puts it in the contract. Nothing reads it in v1:
    the comparison is client-side (§12) and `update_blocked` is a client-emitted event at
    phase 9.

    `settings` (§12a) rides the same response for the same reason `feature_flags` does: one
    cold-start call is the whole budget §12 gets on a 2G connection, and a second endpoint
    would be a second thing that can fail on the path invariant 7 says must not.
    """
    config = get_settings()
    return ConfigResponse(
        min_supported_version=config.min_supported_version,
        latest_version=config.latest_version,
        server_time=utc_now(),
        feature_flags=config.feature_flags,
        settings=config.remote_settings,
    )
