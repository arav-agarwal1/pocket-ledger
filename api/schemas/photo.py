"""`docs/SPEC.md` §3.4's four photo endpoints, and §9's rules about what may reach them.

**Photos do not travel in a `/sync/push` batch.** The client queues `upload_photo` and
`delete_photo` in the same durable outbox as every ledger write — §9's retry discipline —
and dispatches them here, because a 100-op batch at the 200 KB cap is a multi-megabyte
request on a 2G connection and §3.2 rate-limits this endpoint separately for exactly that
reason.

`id` is client-generated, like every other primary key in the protocol (invariant 4). §3.3's
sketch of the upload body omits it; without it a retry after a dropped response would create
a second row holding the same photograph, which is D4's "duplicates destroy trust" in a
table where each duplicate also costs 200 KB.
"""

from pydantic import BaseModel, ConfigDict, Field

from models.enums import PhotoSlot
from schemas.common import UtcDateTime

# §9: *"hard cap 200 KB. Server rejects above the cap with `413 photo_too_large`."* Measured
# on the decoded bytes — base64 is a transport encoding, and a cap on the encoded string
# would be a cap of about 150 KB on the actual photograph.
MAX_PHOTO_BYTES = 200 * 1024

# Base64 is 4 bytes out for every 3 in, plus padding. Checked against the encoded string
# before decoding so a caller cannot spend the server's memory to be told the answer.
MAX_ENCODED_CHARS = (MAX_PHOTO_BYTES * 4) // 3 + 8

# §9's slots and limits: `owner` max 1 per account, the other three max 2 each per shop.
SLOT_LIMITS: dict[PhotoSlot, int] = {
    PhotoSlot.OWNER: 1,
    PhotoSlot.NAMEBOARD: 2,
    PhotoSlot.INSIDE: 2,
    PhotoSlot.INVENTORY: 2,
}

# `owner` is a photo of the merchant, not of a shop, and §2 makes `photo.shop_id` nullable
# for it. The other three are shop photos and are meaningless without one.
ACCOUNT_SCOPED_SLOTS = frozenset({PhotoSlot.OWNER})


class PhotoUploadRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(min_length=1, max_length=36)
    slot: PhotoSlot
    shop_id: str | None = Field(default=None, min_length=1, max_length=36)
    # **No `max_length` here, deliberately.** A pydantic constraint would reject an oversized photo
    # as `400 validation_failed`, and §9 and §3.1 both say an over-cap photo is `413
    # photo_too_large` — which is the code the app maps to the `photo_too_large` string. The same
    # cheap length check happens in `services.photos._decode`, before anything is decoded, where it
    # can raise the documented code.
    data_b64: str
    # `services.photos.upload` already refuses anything that is not `image/*`; the pattern
    # narrows it to a well-formed type so the value stored in `photo.content_type` — which
    # `GET /v1/photos/{id}` puts straight onto a `Content-Type` header — cannot carry
    # parameters, control characters or a header separator.
    content_type: str = Field(
        default="image/jpeg",
        max_length=32,
        pattern=r"^[a-zA-Z0-9!#$&^_.+-]+/[a-zA-Z0-9!#$&^_.+-]+$",
    )


class PhotoOut(BaseModel):
    """§3.4's manifest entry — `{ id, slot, shop_id, byte_size, created_at }`, and no more.

    Deliberately no bytes and no `content_type`: §9 fetches each photo lazily on first
    display, and `GET /v1/photos/{id}` carries the type on its own `Content-Type` header
    where an image response belongs.
    """

    model_config = ConfigDict(from_attributes=True)

    id: str
    slot: PhotoSlot
    shop_id: str | None
    byte_size: int
    created_at: UtcDateTime


class PhotoManifest(BaseModel):
    """What this account has, so a restored device knows what to fetch (§9).

    Active rows only. A removed photo is retained (invariant 3) and is not something the
    merchant asked to see again on his new handset.
    """

    photos: list[PhotoOut]
