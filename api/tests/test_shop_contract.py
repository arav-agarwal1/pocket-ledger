"""Authoritative v1 shop mutation surface.

Shops are local-first rows carried by `upsert_shop` in `/sync/push`. A dedicated endpoint would be
a second, network-only write path with different retry and idempotency behavior, so the absence is
part of the contract and is asserted against generated OpenAPI.
"""

from main import app


def test_openapi_exposes_sync_shop_mutations_and_no_dedicated_shop_routes():
    paths = app.openapi()["paths"]

    assert "/v1/sync/push" in paths
    assert "post" in paths["/v1/sync/push"]
    assert "/v1/shops" not in paths
    assert "/v1/shops/{id}" not in paths
