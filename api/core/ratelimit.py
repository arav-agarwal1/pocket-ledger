"""IP-keyed rate limiting for the §3.2 table.

**In-process counters, deliberately** — There is no
Redis in the stack and a counter table would amend the frozen §2 schema; deployment is
manual and single-instance, so a process-local window is correct today.

**This is replaced the moment the API runs more than one worker or more than one instance.**
Per-process counters multiply the effective limit by the worker count. That is the trigger
to revisit, not a calendar date.

Phase 1 wires `bootstrap/create` only. `otp/send` plugs in at phase 6; `otp/verify`'s five
attempts is the `otp_challenge.attempts` column, not this module, and `session/claim`'s flap
cap derives from the `device` table at phase 5.
"""

import threading
import time
from collections import deque

from fastapi import Request

from core.errors import ApiError, ErrorCode

# §3.2's longest window is an hour. Keys idle for longer than their own window are dropped
# by the sweep, so memory tracks active callers rather than every IP ever seen.
_SWEEP_INTERVAL_SECONDS = 300.0


class InProcessRateLimiter:
    def __init__(self) -> None:
        self._hits: dict[str, deque[float]] = {}
        self._windows: dict[str, float] = {}
        self._lock = threading.Lock()
        self._last_sweep = time.monotonic()

    def check(
        self,
        key: str,
        limit: int,
        window_seconds: float,
        code: ErrorCode = ErrorCode.RATE_LIMITED,
    ) -> None:
        """Record a hit against `key`, or raise once the window is full.

        The clock is monotonic: a limiter that could be widened by an NTP step backwards is
        not a limiter.
        """
        now = time.monotonic()
        with self._lock:
            self._sweep(now)

            hits = self._hits.setdefault(key, deque())
            self._windows[key] = window_seconds

            cutoff = now - window_seconds
            while hits and hits[0] <= cutoff:
                hits.popleft()

            if len(hits) >= limit:
                # Time until the oldest hit ages out — when a retry would actually succeed.
                retry_after = max(1, int(hits[0] + window_seconds - now) + 1)
                raise ApiError(
                    code,
                    f"rate limit reached for {key}: {limit} per {int(window_seconds)}s",
                    retry_after=retry_after,
                )

            hits.append(now)

    def _sweep(self, now: float) -> None:
        """Drop keys that have gone quiet for longer than their own window. Caller holds
        the lock."""
        if now - self._last_sweep < _SWEEP_INTERVAL_SECONDS:
            return
        self._last_sweep = now
        for key in [
            key
            for key, hits in self._hits.items()
            if not hits or now - hits[-1] > self._windows.get(key, 0.0)
        ]:
            del self._hits[key]
            self._windows.pop(key, None)

    def reset(self) -> None:
        """Tests only. Nothing in the application clears a limiter."""
        with self._lock:
            self._hits.clear()
            self._windows.clear()
            self._last_sweep = time.monotonic()


limiter = InProcessRateLimiter()


def client_ip(request: Request) -> str:
    """The peer address, never `X-Forwarded-For`.

    A spoofable header is not an identity: trusting it unconditionally lets one caller
    present a fresh IP per request and walk straight past the limit. When this sits behind
    a proxy, the proxy's trusted forwarding is what must be read — a change to make then,
    with the proxy in front of it, not now on speculation.
    """
    return request.client.host if request.client else "unknown"


def enforce_ip_limit(request: Request, bucket: str, limit: int, window_seconds: float) -> None:
    limiter.check(f"{bucket}:{client_ip(request)}", limit, window_seconds)


def enforce_account_limit(account_id: str, bucket: str, limit: int, window_seconds: float) -> None:
    """§3.2: *"Keyed by IP and, where available, `account_id`."*

    Where an authenticated account exists it is the better key by a distance: an IP is
    shared by a whole market street on one mobile carrier, and one busy merchant must not
    throttle his neighbours.
    """
    limiter.check(f"{bucket}:{account_id}", limit, window_seconds)
