"""`POST /v1/events` — the complete catalogue in `docs/SPEC.md` §10."""

from datetime import datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator

EventName = Literal[
    "app_open",
    "onboarding_screen_view",
    "onboarding_complete",
    "language_changed",
    "shop_created",
    "shop_switched",
    "customer_created",
    "customer_phone_added",
    "customer_deleted",
    "entry_created",
    "entry_edited",
    "entry_deleted",
    "entry_reversed",
    "search_used",
    "summary_viewed",
    "statement_shared",
    "nudge_shown",
    "nudge_dismissed",
    "nudge_accepted",
    "otp_requested",
    "otp_verified",
    "otp_failed",
    "restore_prompt_shown",
    "restore_accepted",
    "restore_declined",
    "conflict_shown",
    "conflict_resolved",
    "photo_added",
    "referral_shared",
    "export_generated",
    "update_blocked",
    "sync_failed",
    "account_delete_requested",
]

EVENT_PROPS: dict[str, frozenset[str]] = {
    "app_open": frozenset({"cold", "locale"}),
    "onboarding_screen_view": frozenset({"index"}),
    "onboarding_complete": frozenset(),
    "language_changed": frozenset({"from", "to"}),
    "shop_created": frozenset({"has_city"}),
    "shop_switched": frozenset(),
    "customer_created": frozenset({"has_phone", "has_opening_balance"}),
    "customer_phone_added": frozenset({"source"}),
    "customer_deleted": frozenset({"had_balance"}),
    "entry_created": frozenset({"direction", "has_note", "note_source", "backdated_days"}),
    "entry_edited": frozenset(),
    "entry_deleted": frozenset(),
    "entry_reversed": frozenset(),
    "search_used": frozenset({"result_count"}),
    "summary_viewed": frozenset({"period"}),
    "statement_shared": frozenset({"scope", "channel"}),
    "nudge_shown": frozenset({"trigger"}),
    "nudge_dismissed": frozenset({"trigger"}),
    "nudge_accepted": frozenset({"trigger"}),
    "otp_requested": frozenset({"purpose"}),
    "otp_verified": frozenset({"mode"}),
    "otp_failed": frozenset({"reason"}),
    "restore_prompt_shown": frozenset(
        {
            "requires_otp",
            "confidence",
            "probe_build_fp",
            "probe_model",
            "probe_first_install_at",
            "matched_device_id",
        }
    ),
    "restore_accepted": frozenset(),
    "restore_declined": frozenset(),
    "conflict_shown": frozenset(),
    "conflict_resolved": frozenset({"choice"}),
    "photo_added": frozenset({"slot"}),
    "referral_shared": frozenset(),
    "export_generated": frozenset(),
    "update_blocked": frozenset({"app_version"}),
    "sync_failed": frozenset({"attempts", "reason"}),
    "account_delete_requested": frozenset(),
}


# §10's props are labels and counters — `locale`, `direction`, `trigger`, `result_count`. The
# catalogue fixes the *keys* exactly, so the only thing a caller controls is how large each
# value is, and `app_event.props` is a JSON column that stores whatever arrives. 200
# characters is longer than every value the app actually emits by an order of magnitude.
MAX_PROP_CHARS = 200


class EventIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: EventName
    props: dict[str, Any] | None = None
    shop_id: str | None = Field(default=None, min_length=1, max_length=36)
    app_version: str | None = Field(default=None, max_length=16)
    client_ts: datetime

    @model_validator(mode="after")
    def _validate_catalogue_props(self) -> "EventIn":
        if self.name == "restore_prompt_shown":
            raise ValueError("restore_prompt_shown is emitted only by bootstrap/probe")
        props = self.props or {}
        expected = EVENT_PROPS[self.name]
        if set(props) != expected:
            raise ValueError(
                f"{self.name} props must be exactly {sorted(expected)}, got {sorted(props)}"
            )
        if any(isinstance(value, (dict, list)) for value in props.values()):
            raise ValueError("event props must be a flat JSON object")
        # The keys are already pinned to the catalogue, so this is the one dimension left
        # open: 50 events a batch, 30 batches a minute, and a value with no length is a
        # write-amplified path into a JSON column.
        for key, value in props.items():
            if isinstance(value, str) and len(value) > MAX_PROP_CHARS:
                raise ValueError(f"props.{key} exceeds {MAX_PROP_CHARS} characters")
        return self


class EventsRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    events: list[EventIn] = Field(min_length=1, max_length=50)
