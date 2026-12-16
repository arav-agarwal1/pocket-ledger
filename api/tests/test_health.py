"""`GET /v1/health` — a real round trip to MySQL, the scaffold's proof of wiring.

The liveness check moved to the shared `requires_database` marker in phase 1. The old
module-level probe ran at collection time, before the session fixture had created the test
database, so this test skipped itself on every run that had MySQL up.
"""

from tests.conftest import requires_database

pytestmark = requires_database


def test_health_reports_a_live_database(client):
    response = client.get("/v1/health")

    assert response.status_code == 200
    assert response.json() == {"status": "ok", "database": "up"}
