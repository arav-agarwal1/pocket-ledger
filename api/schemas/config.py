"""`GET /v1/config` — `docs/SPEC.md` §12 and §12a."""

from pydantic import BaseModel, Field

from schemas.common import UtcDateTime


class ConfigResponse(BaseModel):
    min_supported_version: str
    latest_version: str
    # The app compares its own versionName against these two. The server reports; it does
    # not decide (§12).
    server_time: UtcDateTime
    feature_flags: dict[str, bool]
    # §12a: the non-boolean knobs. Values are strings whatever they mean — the app parses each
    # key with a typed accessor that falls back to a compile-time default on anything it cannot
    # honour, so a list, a number and a duration all travel the same way and fail the same way.
    #
    # Additive by contract (§3.3): an old install ignores keys it has never heard of, which is
    # what lets this map grow without touching the permanent long tail of old app versions.
    settings: dict[str, str] = Field(default_factory=dict)
