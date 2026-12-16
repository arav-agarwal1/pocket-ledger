"""Fail-open Play Integrity Standard API decoding.

`docs/SPEC.md` §4.1 and I13. This service has one
output: a nullable string suitable for `device.integrity_verdict`. It has deliberately no
policy output. A decoder outage, missing project setup or an unexpected Google response may
cost a fraud signal; none may cost a merchant access to his khata.
"""

import json
import logging
from collections.abc import Mapping
from typing import Any

import httpx2

from core.config import get_settings

logger = logging.getLogger(__name__)

_SCOPE = "https://www.googleapis.com/auth/playintegrity"
_VERDICT_PRIORITY = (
    "MEETS_STRONG_INTEGRITY",
    "MEETS_DEVICE_INTEGRITY",
    "MEETS_BASIC_INTEGRITY",
)


def decode_integrity_token(token: str | None) -> str | None:
    """Decode one encrypted token and return its strongest device verdict.

    The schema has one `VARCHAR(40)`, while Google's `deviceRecognitionVerdict` is a list.
    Storing the strongest member preserves the useful ordering without serialising a list
    into a column that cannot hold it. Unknown/empty verdicts stay null rather than becoming
    a plausible-looking value.
    """
    if not token:
        return None

    settings = get_settings()
    if not settings.play_integrity_credentials_json:
        logger.info("Play Integrity skipped: decoder credentials are not configured")
        return None

    try:
        access_token = _access_token(settings.play_integrity_credentials_json)
        response = httpx2.post(
            (
                "https://playintegrity.googleapis.com/v1/"
                f"{settings.play_integrity_package_name}:decodeIntegrityToken"
            ),
            headers={"Authorization": f"Bearer {access_token}"},
            json={"integrity_token": token},
            timeout=10.0,
        )
        response.raise_for_status()
        return _device_verdict(response.json())
    except Exception:
        # I13: never block. The exception is useful to operations, but neither its text nor a
        # fabricated verdict belongs in the database or in a response to the merchant.
        logger.warning("Play Integrity decode failed; continuing without a verdict", exc_info=True)
        return None


def _access_token(credentials_json: str) -> str:
    # Imported only on the configured path. Local debug is a true stub and does not need to
    # initialise Google auth or touch a live environment.
    from google.auth.transport.requests import Request
    from google.oauth2.service_account import Credentials

    info = json.loads(credentials_json)
    credentials = Credentials.from_service_account_info(info, scopes=[_SCOPE])
    credentials.refresh(Request())
    if not credentials.token:
        raise RuntimeError("Play Integrity credentials produced no access token")
    return credentials.token


def _device_verdict(payload: Mapping[str, Any]) -> str | None:
    token_payload = payload.get("tokenPayloadExternal")
    if not isinstance(token_payload, Mapping):
        return None
    device_integrity = token_payload.get("deviceIntegrity")
    if not isinstance(device_integrity, Mapping):
        return None
    raw = device_integrity.get("deviceRecognitionVerdict")
    if not isinstance(raw, list):
        return None
    verdicts = {value for value in raw if isinstance(value, str)}
    return next((candidate for candidate in _VERDICT_PRIORITY if candidate in verdicts), None)
