"""`docs/SPEC.md` §3.4's photo endpoints — the transport behind `upload_photo` and
`delete_photo`.

§9 puts photo writes on the same durable outbox as ledger writes; the outbox row is a
pointer to bytes staged in `filesDir/pending_photos/`, and it is dispatched here rather than
into a `/sync/push` batch. §9 has the reasoning and the ordering rule that comes
with it.
"""

from typing import Annotated

from fastapi import APIRouter, Depends, Response
from sqlalchemy.orm import Session

from core.db import get_session
from core.deps import AuthenticatedDevice
from core.ratelimit import enforce_account_limit
from schemas.photo import PhotoManifest, PhotoOut, PhotoUploadRequest
from services import photos

router = APIRouter(tags=["photos"])

# §3.2: 20 per account per hour. §9 caps the slots at seven photos per shop plus one per
# account, so a merchant working through them normally never comes near this — it is here
# for the client that retries in a loop.
UPLOAD_LIMIT_PER_ACCOUNT = 20
UPLOAD_WINDOW_SECONDS = 3600


@router.get("/photos", response_model=PhotoManifest)
def list_photos(
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> PhotoManifest:
    """§9's restore manifest. Not rate limited — it is how a wiped device finds out what it
    is missing, and refusing it would strand exactly the merchant who just lost his phone."""
    return photos.manifest(session, auth)


@router.get(
    "/photos/{photo_id}",
    response_class=Response,
    responses={200: {"content": {"image/jpeg": {}}, "description": "The photo bytes"}},
)
def get_photo(
    photo_id: str,
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> Response:
    """§3.4 offers *"image bytes, or `{ data_b64, content_type }`"*. Bytes, for D13's reason:
    base64 wastes a third of the transfer, and the type belongs on the header."""
    photo = photos.load(session, auth, photo_id)
    return Response(
        content=photo.data or b"",
        media_type=photo.content_type,
        # Immutable once written — §9 has add and remove, and no edit — so a device that
        # fetched it once never needs to ask again.
        headers={"Cache-Control": "private, max-age=31536000, immutable"},
    )


@router.post("/photos", response_model=PhotoOut, status_code=201)
def upload_photo(
    payload: PhotoUploadRequest,
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> PhotoOut:
    """§9's upload. Idempotent on the client-generated `id`, and capped at 200 KB."""
    enforce_account_limit(
        auth.account.id, "photo_upload", UPLOAD_LIMIT_PER_ACCOUNT, UPLOAD_WINDOW_SECONDS
    )
    return photos.upload(session, auth, payload)


@router.delete("/photos/{photo_id}", status_code=204)
def delete_photo(
    photo_id: str,
    auth: AuthenticatedDevice,
    session: Annotated[Session, Depends(get_session)],
) -> Response:
    """Invariant 3: the row is marked deleted and retained, never removed."""
    photos.remove(session, auth, photo_id)
    return Response(status_code=204)
