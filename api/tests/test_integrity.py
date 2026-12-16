"""Play Integrity stays nullable and fail-open — I13."""

from services.integrity import _device_verdict, decode_integrity_token


def test_strongest_device_verdict_is_stored():
    payload = {
        "tokenPayloadExternal": {
            "deviceIntegrity": {
                "deviceRecognitionVerdict": [
                    "MEETS_BASIC_INTEGRITY",
                    "MEETS_DEVICE_INTEGRITY",
                    "MEETS_STRONG_INTEGRITY",
                ]
            }
        }
    }

    assert _device_verdict(payload) == "MEETS_STRONG_INTEGRITY"


def test_missing_or_unknown_verdict_stays_null():
    assert _device_verdict({}) is None
    assert (
        _device_verdict(
            {
                "tokenPayloadExternal": {
                    "deviceIntegrity": {"deviceRecognitionVerdict": ["UNEVALUATED"]}
                }
            }
        )
        is None
    )


def test_local_unconfigured_decoder_never_fabricates_a_verdict(monkeypatch):
    class LocalSettings:
        play_integrity_credentials_json = None
        play_integrity_package_name = "dev.pocketledger.app"

    monkeypatch.setattr("services.integrity.get_settings", lambda: LocalSettings())

    assert decode_integrity_token("opaque-google-token") is None
