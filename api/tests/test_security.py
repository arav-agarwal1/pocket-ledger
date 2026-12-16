"""Tokens and referral codes — `docs/SPEC.md` §3 and §11. No database needed."""

import base64

from core.security import (
    DEVICE_TOKEN_BYTES,
    REFERRAL_ALPHABET,
    hash_token,
    new_device_token,
    new_referral_code,
    normalise_referral_code,
)


def test_a_device_token_is_32_random_bytes_base64url():
    token = new_device_token()

    # base64url, unpadded — `-` and `_` rather than `+` and `/`, so it survives a URL or a
    # header untouched.
    decoded = base64.urlsafe_b64decode(token + "=" * (-len(token) % 4))
    assert len(decoded) == DEVICE_TOKEN_BYTES
    assert "+" not in token and "/" not in token


def test_tokens_do_not_repeat():
    assert len({new_device_token() for _ in range(200)}) == 200


def test_the_hash_is_sha256_hex():
    """`device.token_hash` is CHAR(64) — this is what has to fit in it."""
    digest = hash_token("a-token")

    assert len(digest) == 64
    assert int(digest, 16) >= 0
    assert digest == hash_token("a-token")
    assert digest != hash_token("a-token ")


def test_the_referral_alphabet_excludes_every_ambiguous_pair():
    """§11's literal alphabet and prose were reconciled on 2026-07-29."""
    assert REFERRAL_ALPHABET == "ABCDEFGHJKLMNPQRTUVWXYZ2346789"
    assert set("01OI5S") & set(REFERRAL_ALPHABET) == set()
    assert len(REFERRAL_ALPHABET) == 30


def test_generated_codes_are_six_characters_from_that_alphabet():
    for _ in range(50):
        code = new_referral_code()
        assert len(code) == 6
        assert all(character in REFERRAL_ALPHABET for character in code)


def test_input_is_case_insensitive_and_stored_uppercase():
    assert normalise_referral_code("abcd23") == "ABCD23"
    assert normalise_referral_code("  ABCD23  ") == "ABCD23"


def test_anything_that_could_not_be_a_code_is_rejected():
    """`referred_by` reaches a database lookup, so it does not accept arbitrary text."""
    assert normalise_referral_code(None) is None
    assert normalise_referral_code("") is None
    assert normalise_referral_code("ABCD2") is None  # too short
    assert normalise_referral_code("ABCD234") is None  # too long
    assert normalise_referral_code("ABCD2O") is None  # excluded character
    assert normalise_referral_code("ABCD25") is None  # 5/S pair is excluded too
    assert normalise_referral_code("ABCD2S") is None
    assert normalise_referral_code("ABC-23") is None
    assert normalise_referral_code("' OR 1=1 --") is None
