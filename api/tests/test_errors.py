"""The error envelope — `docs/SPEC.md` §3.1.

"Every non-2xx returns this shape" is the phase-1 gate, so the shape is asserted as a shape,
not one code at a time.
"""

from core.errors import STATUS_BY_CODE, ErrorCode
from tests.conftest import create_payload, requires_database


def assert_is_envelope(response) -> dict:
    body = response.json()
    assert set(body) == {"error"}, f"expected only an `error` key, got {sorted(body)}"
    error = body["error"]
    assert set(error) <= {"code", "message", "retry_after"}
    assert error["code"] in {code.value for code in ErrorCode}
    assert isinstance(error["message"], str)
    return error


def test_every_code_is_paired_with_the_status_in_the_table():
    """§3.1's HTTP column. The app branches on both, so a drifting pair is a client bug."""
    assert STATUS_BY_CODE == {
        ErrorCode.VALIDATION_FAILED: 400,
        ErrorCode.TOKEN_INVALID: 401,
        ErrorCode.TOKEN_ROTATED: 401,
        ErrorCode.TOKEN_REVOKED: 401,
        ErrorCode.ACCOUNT_DELETED: 401,
        ErrorCode.NOT_FOUND: 404,
        ErrorCode.PHONE_NOT_FOUND: 404,
        ErrorCode.PHONE_IN_USE: 409,
        ErrorCode.SYNC_CONFLICT: 409,
        ErrorCode.PHOTO_TOO_LARGE: 413,
        ErrorCode.RATE_LIMITED: 429,
        ErrorCode.ROTATION_FLAP: 429,
        ErrorCode.SERVER_ERROR: 500,
    }


def test_an_unrouted_path_returns_the_envelope(client):
    """Starlette's own 404 would have its own shape. §3.1 admits no exceptions."""
    response = client.get("/v1/nothing-here")

    assert response.status_code == 404
    assert assert_is_envelope(response)["code"] == "not_found"


def test_a_malformed_body_returns_400_not_422(client):
    """FastAPI's default is a 422 with a body §3.1 does not describe."""
    response = client.post("/v1/bootstrap/probe", json={"ssaid": 12345})

    assert response.status_code == 400
    assert assert_is_envelope(response)["code"] == "validation_failed"


def test_an_unauthenticated_call_returns_the_envelope(client):
    response = client.post("/v1/session/validate")

    assert response.status_code == 401
    assert assert_is_envelope(response)["code"] == "token_invalid"


@requires_database
def test_retry_after_appears_in_the_body_and_the_header(client):
    """§3.1's app behaviour for 429 is "backoff using retry_after", which is read from the
    body — the header is there for anything else in the path."""
    for _ in range(5):
        client.post("/v1/bootstrap/create", json=create_payload())

    response = client.post("/v1/bootstrap/create", json=create_payload())

    error = assert_is_envelope(response)
    assert error["retry_after"] > 0
    assert int(response.headers["Retry-After"]) == error["retry_after"]


def test_retry_after_is_absent_when_it_does_not_apply(client):
    """The key is optional in §3.1's example, not always present and null."""
    response = client.post("/v1/session/validate")

    assert "retry_after" not in response.json()["error"]


def test_an_unexpected_failure_never_leaks_internals(monkeypatch):
    """§3.1 and docs/CONVENTIONS.md: no internal detail, no stack traces. The traceback goes to the
    log, and the merchant sees a code the app maps to `error_server`."""
    from fastapi.testclient import TestClient

    import services.identity
    from main import app

    def explode(*args, **kwargs):
        raise RuntimeError("secret internal detail: connection string mysql://user:pw@host")

    monkeypatch.setattr(services.identity, "probe", explode)

    # TestClient re-raises server exceptions by default. Turned off here so the assertion is
    # against what a real client would actually receive.
    with TestClient(app, raise_server_exceptions=False) as client:
        response = client.post(
            "/v1/bootstrap/probe",
            json={
                "ssaid": None,
                "build_fp": None,
                "model": None,
                "manufacturer": None,
                "os_version": None,
                "app_version": None,
            },
        )

    assert response.status_code == 500
    error = assert_is_envelope(response)
    assert error["code"] == "server_error"
    assert "user:pw" not in error["message"]
    assert "Traceback" not in response.text
