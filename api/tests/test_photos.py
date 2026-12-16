"""`docs/SPEC.md` §3.4's photo endpoints and §9's rules.

What matters here is not that bytes round-trip. It is the four rules that keep a retrying
outbox from doing damage: the same `id` twice is one photo, an oversized photo is refused by
the server and not merely by the client, a photo whose parent has not synced is a retryable
404 rather than a silent orphan, and a removal keeps the row.
"""

import base64
import uuid

import pytest
from sqlalchemy import select

from models.enums import PhotoSlot, RowStatus, StorageKind
from models.photo import Photo
from schemas.photo import MAX_PHOTO_BYTES
from tests.conftest import requires_database, reread
from tests.factories import make_account, make_device, make_shop

pytestmark = requires_database

# A JPEG's first two bytes, then filler. Nothing decodes it — the server stores bytes and
# never inspects them (§9 puts resizing and re-encoding on the client).
JPEG = b"\xff\xd8" + b"ledger" * 64


def b64(data: bytes) -> str:
    return base64.b64encode(data).decode()


@pytest.fixture
def khata(session):
    account = make_account(session)
    _, token = make_device(session, account)
    shop = make_shop(session, account)
    return {"account": account, "token": token, "shop": shop}


def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def upload(client, token: str, **overrides):
    body = {
        "id": str(uuid.uuid4()),
        "slot": "nameboard",
        "data_b64": b64(JPEG),
        "content_type": "image/jpeg",
        **overrides,
    }
    return client.post("/v1/photos", json=body, headers=auth(token))


# --- upload ------------------------------------------------------------------------------


def test_a_photo_is_stored_as_binary_not_base64(client, session, khata):
    """D13: base64 is the transport and stops at the API boundary."""
    photo_id = str(uuid.uuid4())

    response = upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)

    assert response.status_code == 201, response.json()
    assert response.json()["byte_size"] == len(JPEG)

    stored = reread(session, Photo, photo_id)
    assert stored.data == JPEG
    assert stored.byte_size == len(JPEG)
    assert stored.storage_kind is StorageKind.INLINE
    assert stored.account_id == khata["account"].id


def test_the_same_id_twice_is_one_photo(client, session, khata):
    """Invariant 4 and D4, in the transport that needs it most.

    `POST /photos` has no batch and no rejection list, so a response lost on a flaky
    connection is retried blind. Without dedupe that retry is a second 200 KB copy.
    """
    photo_id = str(uuid.uuid4())

    first = upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)
    second = upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)

    assert first.status_code == 201
    assert second.status_code == 201
    assert second.json()["id"] == photo_id

    rows = session.scalars(select(Photo).where(Photo.account_id == khata["account"].id)).all()
    assert len(rows) == 1


def test_a_photo_over_the_cap_is_refused_with_photo_too_large(client, khata):
    """§9's hard 200 KB cap, and §3.1's 413. The app maps the code to `photo_too_large`."""
    oversized = b"\xff\xd8" + b"x" * MAX_PHOTO_BYTES

    response = upload(client, khata["token"], shop_id=khata["shop"].id, data_b64=b64(oversized))

    assert response.status_code == 413
    assert response.json()["error"]["code"] == "photo_too_large"


def test_a_wildly_oversized_body_is_still_photo_too_large_and_not_validation_failed(client, khata):
    """The length is checked before the decode, and it raises §3.1's *documented* code.

    A `max_length` on the schema would be the obvious way to guard the memory and it is the wrong
    one: pydantic answers `400 validation_failed`, the app maps that to a field error, and the
    merchant is shown the wrong string for a photo that is simply too big. Found by phase 8's
    end-to-end run, not by review.
    """
    response = upload(
        client, khata["token"], shop_id=khata["shop"].id, data_b64="A" * (MAX_PHOTO_BYTES * 3)
    )

    assert response.status_code == 413
    assert response.json()["error"]["code"] == "photo_too_large"


def test_a_photo_at_exactly_the_cap_is_accepted(client, khata):
    """The cap is a maximum, not a limit one byte below it."""
    exact = b"\xff\xd8" + b"x" * (MAX_PHOTO_BYTES - 2)

    response = upload(client, khata["token"], shop_id=khata["shop"].id, data_b64=b64(exact))

    assert response.status_code == 201
    assert response.json()["byte_size"] == MAX_PHOTO_BYTES


def test_a_shop_photo_needs_a_shop_that_exists_for_this_account(client, khata):
    """The photo transport's `missing_parent`.

    §6's ordering guarantee covers the push batch, and photos left it — so an upload whose
    shop has not synced has to be *retryable*, which is what makes this a 404 rather than a
    `validation_failed` the client would dead-letter.
    """
    response = upload(client, khata["token"], shop_id=str(uuid.uuid4()))

    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


def test_another_accounts_shop_is_not_a_parent(client, session, khata):
    other = make_account(session)
    other_shop = make_shop(session, other)

    response = upload(client, khata["token"], shop_id=other_shop.id)

    assert response.status_code == 404


def test_the_owner_slot_takes_no_shop(client, khata):
    """§2 makes `photo.shop_id` nullable for the owner slot; a shop id on one is a client
    that has confused the two scopes, and it would land outside the per-account limit."""
    response = upload(client, khata["token"], slot="owner", shop_id=khata["shop"].id)

    assert response.status_code == 400
    assert response.json()["error"]["code"] == "validation_failed"


def test_a_shop_slot_needs_a_shop(client, khata):
    response = upload(client, khata["token"], slot="inside", shop_id=None)

    assert response.status_code == 400


def test_a_non_image_content_type_is_refused(client, khata):
    response = upload(
        client, khata["token"], shop_id=khata["shop"].id, content_type="application/pdf"
    )

    assert response.status_code == 400


def test_malformed_base64_is_refused(client, khata):
    response = upload(client, khata["token"], shop_id=khata["shop"].id, data_b64="not base64!!")

    assert response.status_code == 400


# --- slot limits -------------------------------------------------------------------------


def test_shop_slots_hold_two_each(client, khata):
    """§9: `nameboard`, `inside`, `inventory` max 2 each per shop."""
    for _ in range(2):
        assert upload(client, khata["token"], shop_id=khata["shop"].id).status_code == 201

    third = upload(client, khata["token"], shop_id=khata["shop"].id)

    assert third.status_code == 400
    assert third.json()["error"]["code"] == "validation_failed"


def test_the_slots_are_counted_separately(client, khata):
    for slot in ("nameboard", "inside", "inventory"):
        for _ in range(2):
            assert (
                upload(client, khata["token"], slot=slot, shop_id=khata["shop"].id).status_code
                == 201
            )


def test_shop_slots_are_per_shop_not_per_account(client, session, khata):
    second_shop = make_shop(session, khata["account"], name="Sharma Cloth House")
    for _ in range(2):
        upload(client, khata["token"], shop_id=khata["shop"].id)

    response = upload(client, khata["token"], shop_id=second_shop.id)

    assert response.status_code == 201


def test_the_owner_slot_holds_one(client, khata):
    """§9: `owner` max 1 per account."""
    assert upload(client, khata["token"], slot="owner", shop_id=None).status_code == 201

    second = upload(client, khata["token"], slot="owner", shop_id=None)

    assert second.status_code == 400


def test_removing_a_photo_frees_its_slot(client, khata):
    """Active rows only. Counting removed ones would make "remove one, add another"
    impossible, on a screen whose whole job is swapping a photo out."""
    photo_id = str(uuid.uuid4())
    upload(client, khata["token"], id=photo_id, slot="owner", shop_id=None)

    client.delete(f"/v1/photos/{photo_id}", headers=auth(khata["token"]))

    assert upload(client, khata["token"], slot="owner", shop_id=None).status_code == 201


# --- manifest and fetch ------------------------------------------------------------------


def test_the_manifest_lists_what_a_restored_device_must_fetch(client, khata):
    """§9's restore path. The manifest carries no bytes — each photo is fetched lazily on
    first display and cached."""
    ids = {str(uuid.uuid4()) for _ in range(2)}
    for photo_id in ids:
        upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)

    response = client.get("/v1/photos", headers=auth(khata["token"]))

    assert response.status_code == 200
    photos = response.json()["photos"]
    assert {photo["id"] for photo in photos} == ids
    manifest_fields = {"id", "slot", "shop_id", "byte_size", "created_at"}
    assert all(set(photo) == manifest_fields for photo in photos)


def test_the_manifest_is_scoped_to_the_account(client, session, khata):
    other = make_account(session)
    _, other_token = make_device(session, other)
    upload(client, khata["token"], shop_id=khata["shop"].id)

    response = client.get("/v1/photos", headers=auth(other_token))

    assert response.json()["photos"] == []


def test_fetching_a_photo_returns_the_bytes(client, khata):
    photo_id = str(uuid.uuid4())
    upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)

    response = client.get(f"/v1/photos/{photo_id}", headers=auth(khata["token"]))

    assert response.status_code == 200
    assert response.content == JPEG
    assert response.headers["content-type"] == "image/jpeg"


def test_another_accounts_photo_is_not_fetchable(client, session, khata):
    photo_id = str(uuid.uuid4())
    upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)
    other = make_account(session)
    _, other_token = make_device(session, other)

    response = client.get(f"/v1/photos/{photo_id}", headers=auth(other_token))

    assert response.status_code == 404


def test_photos_need_a_token(client, khata):
    assert client.get("/v1/photos").status_code == 401
    assert client.post("/v1/photos", json={}).status_code == 401


# --- removal -----------------------------------------------------------------------------


def test_removal_keeps_the_row_and_the_bytes(client, session, khata):
    """Invariant 3, in the one table where a retained row is expensive.

    Nothing in §9 or §2 says to clear the bytes, the row is retained either way, and clearing
    them is the one direction that cannot be undone. §15.4's purge is what removes them.
    """
    photo_id = str(uuid.uuid4())
    upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)

    response = client.delete(f"/v1/photos/{photo_id}", headers=auth(khata["token"]))

    assert response.status_code == 204
    stored = reread(session, Photo, photo_id)
    assert stored is not None
    assert stored.status is RowStatus.DELETED
    assert stored.data == JPEG


def test_removing_twice_is_not_an_error(client, khata):
    """§3.4: idempotent on `(id, status)`. A retry that 404'd would be dead-lettered by the
    client for having succeeded."""
    photo_id = str(uuid.uuid4())
    upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)

    first = client.delete(f"/v1/photos/{photo_id}", headers=auth(khata["token"]))
    second = client.delete(f"/v1/photos/{photo_id}", headers=auth(khata["token"]))

    assert first.status_code == 204
    assert second.status_code == 204


def test_a_removed_photo_leaves_the_manifest(client, khata):
    photo_id = str(uuid.uuid4())
    upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)
    client.delete(f"/v1/photos/{photo_id}", headers=auth(khata["token"]))

    response = client.get("/v1/photos", headers=auth(khata["token"]))

    assert response.json()["photos"] == []


def test_removing_another_accounts_photo_is_a_404(client, session, khata):
    photo_id = str(uuid.uuid4())
    upload(client, khata["token"], id=photo_id, shop_id=khata["shop"].id)
    other = make_account(session)
    _, other_token = make_device(session, other)

    response = client.delete(f"/v1/photos/{photo_id}", headers=auth(other_token))

    assert response.status_code == 404
    assert reread(session, Photo, photo_id).status is RowStatus.ACTIVE


# --- rate limit --------------------------------------------------------------------------


def test_uploads_are_capped_per_account_per_hour(client, session, khata):
    """§3.2: 20 per account per hour. §9's slots hold far fewer, so this is aimed at a client
    retrying in a loop rather than at a merchant taking photographs."""
    shops = [khata["shop"]] + [
        make_shop(session, khata["account"], name=f"Shop {index}") for index in range(1, 11)
    ]
    accepted = 0
    for shop in shops:
        for _ in range(2):
            response = upload(client, khata["token"], shop_id=shop.id)
            if response.status_code == 429:
                assert response.json()["error"]["code"] == "rate_limited"
                assert response.json()["error"]["retry_after"] > 0
                assert accepted == 20
                return
            accepted += 1

    pytest.fail(f"the cap never fired after {accepted} uploads")


def test_the_slot_enum_matches_the_schema(client, khata):
    """§2's four slots, and no fifth. An unknown slot is a 400 before any code runs."""
    assert {slot.value for slot in PhotoSlot} == {"owner", "nameboard", "inside", "inventory"}
    assert upload(client, khata["token"], slot="storefront").status_code == 400
