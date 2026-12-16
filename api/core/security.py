"""Device tokens and referral codes.

`docs/SPEC.md` §3: tokens are 32 random bytes, base64url. The server stores only
`sha256(token)` and never the token itself — a database dump is not a set of live
credentials.
"""

import hashlib
import secrets

# §11. No 0/O, no 1/I, no 5/S — a merchant reads this code aloud over a phone line.
# Spec §11: visually ambiguous 0/O, 1/I and 5/S are all excluded.
REFERRAL_ALPHABET = "ABCDEFGHJKLMNPQRTUVWXYZ2346789"
REFERRAL_CODE_LENGTH = 6
DEVICE_TOKEN_BYTES = 32

# §5. Six numeric digits, and leading zeros are real digits — a code is a string here and
# never an int, because `int("012345")` is 12345 and that is a code the merchant cannot type.
OTP_CODE_LENGTH = 6


def new_device_token() -> str:
    """32 random bytes, base64url, unpadded. Returned to the client once and never again."""
    return secrets.token_urlsafe(DEVICE_TOKEN_BYTES)


def hash_token(token: str) -> str:
    """sha256 hex — 64 characters, which is what `device.token_hash` is sized for."""
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def new_otp_code() -> str:
    """§5: 6 digits, numeric. `secrets`, not `random` — this one guards a khata."""
    return "".join(secrets.choice("0123456789") for _ in range(OTP_CODE_LENGTH))


def hash_otp_code(code: str, challenge_id: str) -> str:
    """§5: `sha256(code + challenge_id)`, never the plaintext.

    The challenge id is in the digest deliberately. Six digits is a space of a million, so a
    bare `sha256(code)` has exactly a million possible values and a precomputed table of all
    of them fits in a few megabytes — every live challenge in the table would be readable at
    a glance. Mixing in the id makes each digest specific to one challenge, which is what
    stops a database dump from being a list of codes.
    """
    return hashlib.sha256(f"{code}{challenge_id}".encode()).hexdigest()


def codes_match(candidate: str, stored_hash: str, challenge_id: str) -> bool:
    """Constant-time comparison. A timing signal on six digits is worth having closed."""
    return secrets.compare_digest(hash_otp_code(candidate, challenge_id), stored_hash)


def new_referral_code() -> str:
    return "".join(secrets.choice(REFERRAL_ALPHABET) for _ in range(REFERRAL_CODE_LENGTH))


def normalise_referral_code(raw: str | None) -> str | None:
    """Case-insensitive on input, uppercase on storage and display (§11).

    Returns None for anything that could not be a code, so a caller cannot smuggle a
    lookup for arbitrary text through `referred_by`.
    """
    if raw is None:
        return None
    candidate = raw.strip().upper()
    if len(candidate) != REFERRAL_CODE_LENGTH:
        return None
    if any(character not in REFERRAL_ALPHABET for character in candidate):
        return None
    return candidate
