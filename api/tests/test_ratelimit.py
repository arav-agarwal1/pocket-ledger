"""`core/ratelimit` — the counter behind §3.2. No database needed.

The in-process store is a deliberate, documented limitation.
These tests cover the window behaviour; they cannot cover multi-worker behaviour, because
there is none to cover — that is exactly the trigger for replacing it.
"""

import pytest

from core.errors import ApiError, ErrorCode
from core.ratelimit import InProcessRateLimiter


def test_hits_up_to_the_limit_are_allowed():
    limiter = InProcessRateLimiter()

    for _ in range(5):
        limiter.check("create:1.2.3.4", limit=5, window_seconds=3600)


def test_the_next_hit_is_refused():
    limiter = InProcessRateLimiter()
    for _ in range(5):
        limiter.check("create:1.2.3.4", limit=5, window_seconds=3600)

    with pytest.raises(ApiError) as raised:
        limiter.check("create:1.2.3.4", limit=5, window_seconds=3600)

    assert raised.value.code is ErrorCode.RATE_LIMITED
    assert raised.value.status_code == 429
    assert 0 < raised.value.retry_after <= 3601


def test_keys_are_counted_independently():
    """One merchant's IP hitting the cap must not lock out the next."""
    limiter = InProcessRateLimiter()
    for _ in range(5):
        limiter.check("create:1.2.3.4", limit=5, window_seconds=3600)

    limiter.check("create:5.6.7.8", limit=5, window_seconds=3600)


def test_the_window_slides(monkeypatch):
    import core.ratelimit

    now = [1000.0]
    monkeypatch.setattr(core.ratelimit.time, "monotonic", lambda: now[0])
    limiter = InProcessRateLimiter()

    for _ in range(3):
        limiter.check("create:1.2.3.4", limit=3, window_seconds=60)
    with pytest.raises(ApiError):
        limiter.check("create:1.2.3.4", limit=3, window_seconds=60)

    now[0] += 61
    limiter.check("create:1.2.3.4", limit=3, window_seconds=60)


def test_retry_after_points_at_when_a_retry_would_work(monkeypatch):
    import core.ratelimit

    now = [1000.0]
    monkeypatch.setattr(core.ratelimit.time, "monotonic", lambda: now[0])
    limiter = InProcessRateLimiter()

    limiter.check("create:1.2.3.4", limit=1, window_seconds=100)
    now[0] += 40

    with pytest.raises(ApiError) as raised:
        limiter.check("create:1.2.3.4", limit=1, window_seconds=100)

    # 60 seconds of the window are left; a second of slack keeps a client from retrying
    # exactly on the boundary and being refused again.
    assert raised.value.retry_after == 61


def test_idle_keys_are_swept(monkeypatch):
    """Otherwise the map grows by one entry per IP, forever."""
    import core.ratelimit

    now = [1000.0]
    monkeypatch.setattr(core.ratelimit.time, "monotonic", lambda: now[0])
    limiter = InProcessRateLimiter()

    limiter.check("create:1.2.3.4", limit=5, window_seconds=60)
    assert "create:1.2.3.4" in limiter._hits

    now[0] += 400  # past both the window and the sweep interval
    limiter.check("create:5.6.7.8", limit=5, window_seconds=60)

    assert "create:1.2.3.4" not in limiter._hits
