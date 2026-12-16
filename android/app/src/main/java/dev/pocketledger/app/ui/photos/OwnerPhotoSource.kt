package dev.pocketledger.app.ui.photos

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.pocketledger.app.data.repo.PhotoRepository
import dev.pocketledger.app.di.IoDispatcher
import dev.pocketledger.app.domain.PhotoSlot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §9's `owner` slot, decoded and ready to draw.
 *
 * §2 makes `owner` the one account-scoped slot — it is a photograph of the merchant rather than of
 * a shop, which is why it is stored with `shop_id IS NULL` and why it does not change when he
 * switches shops. [PhotoSlot.OWNER] has a limit of 1, so the list this reads is at most one row.
 *
 * It exists because two screens draw the same face — the khata header and the profile settings he
 * reaches by tapping it — and a merchant who uploads a photo and then watches the header keep his
 * initial has, as far as he can tell, uploaded nothing. Before this, nothing read the slot back:
 * `PhotosScreen` wrote it, and both avatars drew an initial regardless.
 *
 * **Null is "not yet", never "none".** §9 fetches bytes lazily on first display and says a photo
 * that fails to fetch *"shows a placeholder and retries — it never blocks a screen"*, so a decode
 * that comes back empty leaves the initial standing rather than an error. On a restored handset the
 * row arrives before its bytes do; `PhotoRepository.bytesFor` caches them and writes `local_path`,
 * which re-emits this flow, which is why the path is part of what makes an emission distinct.
 */
@Singleton
class OwnerPhotoSource
    @Inject
    constructor(
        private val photos: PhotoRepository,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) {
        fun observe(): Flow<ImageBitmap?> =
            photos
                .observeSlot(PhotoSlot.OWNER, shopId = null)
                .map { rows -> rows.lastOrNull() }
                // Room re-emits the whole table on any write to it. Without this the header
                // re-decodes a JPEG every time a shop photo is added or a sync lands.
                .distinctUntilChanged { old, new -> old?.id == new?.id && old?.localPath == new?.localPath }
                .map { row -> row?.let { decode(it.id) } }
                .flowOn(io)

        private suspend fun decode(photoId: String): ImageBitmap? {
            val bytes = photos.bytesFor(photoId) ?: return null
            // A corrupt or truncated staged file decodes to null rather than throwing, and either
            // way the caller draws the initial. This is a decorative circle; it does not get to
            // take a screen down.
            return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                .getOrNull()
                ?.asImageBitmap()
        }
    }
