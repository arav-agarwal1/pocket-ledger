"""Photo storage — `docs/SPEC.md` §9, D13.

Binary in a `MEDIUMBLOB`, never base64 in the column: base64 wastes a third of the space,
and `storage_kind` exists so that moving to S3 later is a per-row migration rather than a
schema change. Base64 is the transport and stops at this module's boundary.

Nothing here hard-deletes. A removed photo becomes `status='deleted'` and stays, which is
invariant 3 applied to the one table where a row is expensive — §15's purge is the only
thing in v1 that removes bytes.
"""

import base64
import binascii
import logging

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from core.deps import AuthContext
from core.errors import ApiError, ErrorCode
from models.enums import PhotoSlot, RowStatus, StorageKind
from models.photo import Photo
from models.shop import Shop
from schemas.photo import (
    ACCOUNT_SCOPED_SLOTS,
    MAX_ENCODED_CHARS,
    MAX_PHOTO_BYTES,
    SLOT_LIMITS,
    PhotoManifest,
    PhotoOut,
    PhotoUploadRequest,
)

logger = logging.getLogger(__name__)


def manifest(session: Session, auth: AuthContext) -> PhotoManifest:
    """§9's restore path: what this account has, so the device knows what to fetch."""
    photos = session.scalars(
        select(Photo)
        .where(Photo.account_id == auth.account.id, Photo.status == RowStatus.ACTIVE)
        .order_by(Photo.created_at, Photo.id)
    ).all()
    return PhotoManifest(photos=[PhotoOut.model_validate(photo) for photo in photos])


def load(session: Session, auth: AuthContext, photo_id: str) -> Photo:
    """One photo's row, this account's only.

    Ownership is in the query rather than checked after it, for the same reason
    `services.sync._load_shop` puts it there: a lookup that can return another account's row
    is one forgotten `if` away from serving it.
    """
    photo = session.scalar(
        select(Photo).where(
            Photo.id == photo_id,
            Photo.account_id == auth.account.id,
            Photo.status == RowStatus.ACTIVE,
        )
    )
    if photo is None:
        raise ApiError(ErrorCode.NOT_FOUND, f"photo {photo_id} not found for this account")
    return photo


def upload(session: Session, auth: AuthContext, request: PhotoUploadRequest) -> PhotoOut:
    """§9's upload, idempotent on the client-generated `id` (invariant 4).

    The idempotency is what makes the outbox safe here. `POST /photos` has no batch and no
    per-op rejection list to reconcile against, so a response lost on a flaky connection is
    retried blind — and without dedupe on `id` that retry is a second copy of the same
    photograph, which is D4's defect with 200 KB attached to it.
    """
    existing = session.get(Photo, request.id)
    if existing is not None:
        if existing.account_id != auth.account.id:
            # A client UUID colliding with another account's row. Not retryable, and telling
            # the caller what it collided with would confirm the other account's row exists.
            raise ApiError(ErrorCode.VALIDATION_FAILED, "photo id belongs to another account")
        # The first write wins. A photograph is immutable once uploaded — §9 has no edit,
        # only add and remove — so a second POST on a known id is always a redelivery.
        logger.info("photo %s already stored; returning it unchanged", request.id)
        return PhotoOut.model_validate(existing)

    if not request.content_type.startswith("image/"):
        raise ApiError(ErrorCode.VALIDATION_FAILED, "content_type: not an image")

    data = _decode(request.data_b64)
    shop_id = _resolve_parent(session, auth, request)
    _enforce_slot_limit(session, auth, request.slot, shop_id)

    photo = Photo(
        id=request.id,
        account_id=auth.account.id,
        shop_id=shop_id,
        slot=request.slot,
        storage_kind=StorageKind.INLINE,
        content_type=request.content_type,
        data=data,
        byte_size=len(data),
        status=RowStatus.ACTIVE,
    )
    session.add(photo)
    session.commit()
    logger.info("photo %s stored for account %s (%d bytes)", photo.id, auth.account.id, len(data))
    return PhotoOut.model_validate(photo)


def _decode(data_b64: str) -> bytes:
    """Base64 in, bytes out, with §9's cap applied to what actually lands in the column."""
    if len(data_b64) > MAX_ENCODED_CHARS:
        # Checked on the encoded string first so a caller cannot spend the server's memory to be
        # told the answer — and raised as `photo_too_large` rather than left to a schema constraint,
        # which would surface as `validation_failed` and put the wrong string on the merchant's
        # screen.
        raise ApiError(
            ErrorCode.PHOTO_TOO_LARGE,
            f"{len(data_b64)} base64 characters exceeds the {MAX_PHOTO_BYTES} byte cap",
        )

    try:
        data = base64.b64decode(data_b64, validate=True)
    except (binascii.Error, ValueError) as error:
        raise ApiError(
            ErrorCode.VALIDATION_FAILED, f"data_b64: not valid base64 ({error})"
        ) from error

    if not data:
        raise ApiError(ErrorCode.VALIDATION_FAILED, "data_b64: empty")
    if len(data) > MAX_PHOTO_BYTES:
        # §3.1's 413. The app maps it to `photo_too_large`; §9 has the client resize to
        # 1280 px and quality 75 first, so reaching this is a client that did not.
        raise ApiError(
            ErrorCode.PHOTO_TOO_LARGE,
            f"{len(data)} bytes exceeds the {MAX_PHOTO_BYTES} byte cap",
        )
    return data


def _resolve_parent(session: Session, auth: AuthContext, request: PhotoUploadRequest) -> str | None:
    """Which row this photo hangs off, and whether it exists yet.

    A `404` here is the photo transport's version of §6's `missing_parent`: the client gates
    each upload on its parent having synced, so reaching this means the gate raced or the
    shop's `upsert_shop` has not landed. The op is retryable and the client keeps it — which
    is why this is `not_found` and not `validation_failed`.
    """
    if request.slot in ACCOUNT_SCOPED_SLOTS:
        # §2 makes `shop_id` nullable for exactly this. A shop id on an owner photo is a
        # client that has confused the two scopes, and silently dropping it would put the
        # row outside the per-account limit that governs it.
        if request.shop_id is not None:
            raise ApiError(ErrorCode.VALIDATION_FAILED, f"{request.slot.value}: takes no shop_id")
        return None

    if request.shop_id is None:
        raise ApiError(ErrorCode.VALIDATION_FAILED, f"{request.slot.value}: needs a shop_id")

    shop = session.scalar(
        select(Shop).where(Shop.id == request.shop_id, Shop.account_id == auth.account.id)
    )
    if shop is None:
        raise ApiError(ErrorCode.NOT_FOUND, f"shop {request.shop_id} not found for this account")
    return shop.id


def _enforce_slot_limit(
    session: Session, auth: AuthContext, slot: PhotoSlot, shop_id: str | None
) -> None:
    """§9: `owner` max 1 per account; `nameboard`, `inside`, `inventory` max 2 each per shop.

    Counts active rows only — a removed photo is retained (invariant 3) but it is not
    occupying a slot the merchant can see, and counting it would make "remove one, add
    another" impossible.

    `validation_failed` because §3.1 has no code for a limit and this is a refusal on the
    request's contents. The app holds `photo_limit_reached` and stops the merchant before
    the call; this is the server refusing to be the second place that rule lives.
    """
    condition = Photo.shop_id == shop_id if shop_id is not None else Photo.shop_id.is_(None)
    used = (
        session.scalar(
            select(func.count(Photo.id)).where(
                Photo.account_id == auth.account.id,
                Photo.slot == slot,
                Photo.status == RowStatus.ACTIVE,
                condition,
            )
        )
        or 0
    )
    limit = SLOT_LIMITS[slot]
    if used >= limit:
        raise ApiError(
            ErrorCode.VALIDATION_FAILED,
            f"{slot.value}: {used} of {limit} slots already used",
        )


def remove(session: Session, auth: AuthContext, photo_id: str) -> None:
    """§9's delete, and invariant 3's version of it: a status change, never a row removal.

    Idempotent on `(id, status)`, exactly as §3.4 requires of every `delete_*` op — an
    already-removed photo is already done, and the client's retry must not become a 404 that
    it would then dead-letter.

    **The bytes stay.** Nothing in §9 or §2 says to clear them, the row is retained either
    way, and clearing them is the one direction that cannot be undone if that turns out to
    be wrong. §15's purge is what removes them.
    """
    photo = session.scalar(
        select(Photo).where(Photo.id == photo_id, Photo.account_id == auth.account.id)
    )
    if photo is None:
        raise ApiError(ErrorCode.NOT_FOUND, f"photo {photo_id} not found for this account")

    if photo.status is RowStatus.DELETED:
        return

    photo.status = RowStatus.DELETED
    session.commit()
    logger.info("photo %s removed for account %s", photo_id, auth.account.id)
