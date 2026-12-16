"""One source of "now", and one conversion at the storage boundary.

`docs/SPEC.md` §14: every timestamp except `entry_date` is a UTC instant, ISO-8601 with `Z`.
MySQL `DATETIME` has no timezone, so instants are stored naive and are UTC by construction
— never by luck. Anything arriving with an offset is converted here, once.
"""

from datetime import UTC, datetime


def utc_now() -> datetime:
    """Naive UTC at whole-second precision, matching what the `DATETIME` columns hold.

    Microseconds are dropped here rather than at the database, for two reasons. MySQL
    `DATETIME` without a fractional-seconds spec **rounds** — `16:14:08.7` is stored as
    `16:14:09`, a timestamp a fraction of a second in the future, which is not a property a
    `created_at` should have. And a value that changes when it is written back is a value
    that makes every comparison against it subtly unreliable.
    """
    return datetime.now(UTC).replace(tzinfo=None, microsecond=0)


def to_naive_utc(value: datetime | None) -> datetime | None:
    """Normalise a client-supplied instant for storage.

    A naive value is trusted as UTC — that is the wire contract. An aware value is shifted
    to UTC first, so a client that sends `+05:30` is not recorded five and a half hours in
    the future.
    """
    if value is None:
        return None
    if value.tzinfo is None:
        return value
    return value.astimezone(UTC).replace(tzinfo=None)


def to_utc_aware(value: datetime | None) -> datetime | None:
    """The inverse, for serialising a stored instant back onto the wire."""
    if value is None:
        return None
    return value.replace(tzinfo=UTC)
