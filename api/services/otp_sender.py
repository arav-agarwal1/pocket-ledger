"""Choosing a code and delivering it — `docs/SPEC.md` §5 and §16.

Two senders, chosen by environment and nothing else. §16's table is the whole contract:

| | Local | Staging | Production |
|---|---|---|---|
| OTP | fixed code `123456` | MSG91 test route | MSG91 live |

**The sender chooses the code, it does not merely deliver one.** "Which code" is an
environment question — locally it is a constant nobody has to read an SMS to learn — so
generation and delivery are one operation. Splitting them is what produces a local build that
generates a random code and then logs it helpfully, which is not what §16 asks for and is not
what `docs/CONVENTIONS.md`'s "debug builds use the fixed OTP 123456" describes.

The split exists so local development never reaches a paid external service, in the same
spirit as E6's database rule: a test run that sends real SMS costs money and reaches real
handsets, and it only takes one loop to do it a thousand times.
"""

import logging
from typing import Protocol

import httpx2

from core.config import Settings
from core.errors import ApiError, ErrorCode
from core.security import new_otp_code

logger = logging.getLogger(__name__)

MSG91_ENDPOINT = "https://control.msg91.com/api/v5/flow"
MSG91_TIMEOUT_SECONDS = 10.0


class OtpSender(Protocol):
    def issue(self, phone_e164: str) -> str:
        """Return the code the merchant will be asked for, having delivered it."""
        ...


class FixedCodeSender:
    """Local only. Returns §16's constant and sends nothing.

    Unreachable outside `environment == "local"` — see [build_sender] — which is what keeps a
    constant from ever being a live credential beside a real merchant's number.
    """

    def __init__(self, fixed_code: str) -> None:
        self._fixed_code = fixed_code

    def issue(self, phone_e164: str) -> str:
        logger.info("local OTP for %s is the fixed code (no SMS sent)", phone_e164)
        return self._fixed_code


class Msg91Sender:
    """§5: MSG91, transactional route, DLT-registered template.

    **Unexercised.** There are no credentials in the repo and none on this machine, so nothing
    has ever run this against MSG91 — it is written to the documented flow API and must be
    verified against the test route before staging is trusted. That is a deployment step, and
    no local test can stand in for it.
    """

    def __init__(self, auth_key: str, template_id: str, sender_id: str | None) -> None:
        self._auth_key = auth_key
        self._template_id = template_id
        self._sender_id = sender_id

    def issue(self, phone_e164: str) -> str:
        code = new_otp_code()
        payload: dict[str, object] = {
            "template_id": self._template_id,
            # MSG91 takes the number without the leading "+".
            "recipients": [{"mobiles": phone_e164.lstrip("+"), "otp": code}],
        }
        if self._sender_id:
            payload["sender"] = self._sender_id

        try:
            response = httpx2.post(
                MSG91_ENDPOINT,
                json=payload,
                headers={"authkey": self._auth_key, "Content-Type": "application/json"},
                timeout=MSG91_TIMEOUT_SECONDS,
            )
            response.raise_for_status()
        except httpx2.HTTPError as exc:
            # The provider's reason goes to the log only. §3.1 keeps internal detail out of
            # `message`, and an SMS gateway's error text is exactly the kind of thing that
            # must never reach a merchant's screen.
            logger.exception("MSG91 send failed for %s", phone_e164)
            raise ApiError(ErrorCode.SERVER_ERROR, "otp delivery failed") from exc

        return code


def build_sender(settings: Settings) -> OtpSender:
    """The one place §16's environment table is read.

    A misconfigured non-local environment fails loudly at the first send rather than falling
    back to the fixed code. Silently accepting `123456` in staging would be every khata
    unlocked by a constant, and the thing that revealed it would be a support ticket rather
    than a log line.
    """
    if settings.environment == "local":
        return FixedCodeSender(settings.otp_fixed_code)

    if not settings.msg91_auth_key or not settings.msg91_template_id:
        raise ApiError(ErrorCode.SERVER_ERROR, "MSG91 is not configured in this environment")

    return Msg91Sender(
        auth_key=settings.msg91_auth_key,
        template_id=settings.msg91_template_id,
        sender_id=settings.msg91_sender_id,
    )
