package dev.pocketledger.app.data.repo

import android.net.Uri
import android.util.Log
import dev.pocketledger.app.data.local.dao.PhotoDao
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.data.local.outbox.DeletePhotoPayload
import dev.pocketledger.app.data.local.outbox.UploadPhotoPayload
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.di.IoDispatcher
import dev.pocketledger.app.domain.PhotoSlot
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.domain.newId
import dev.pocketledger.app.platform.photo.PhotoCompressor
import dev.pocketledger.app.platform.photo.PhotoFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §9 on the device: pick, compress, stage, queue.
 *
 * The write follows phase 3's rule exactly — **the row and its outbox op commit together** — and for
 * the same reason: a crash between them leaves a photo the merchant can see and nothing that will
 * ever send it, and the two states are indistinguishable afterwards.
 *
 * What is different from a ledger write is where the bytes live. §9 stages them in
 * `filesDir/pending_photos/` and the outbox row is a pointer, so the queue keeps its ordering and
 * its backoff without carrying 200 KB of base64 through a batch. Once the server confirms, the file moves out of staging into the local cache rather
 * than being deleted outright — it is the same photograph the device just uploaded, and re-fetching
 * it over 2G to draw a screen it was already on would be a cost with nothing bought.
 */
@Singleton
class PhotoRepository
    @Inject
    constructor(
        private val photoDao: PhotoDao,
        private val accountRepository: AccountRepository,
        private val compressor: PhotoCompressor,
        private val files: PhotoFiles,
        private val ledger: LedgerWriter,
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val clock: Clock,
        @param:IoDispatcher private val io: CoroutineDispatcher,
        private val events: EventSink = NoOpEventSink,
    ) {
        fun observeSlot(
            slot: PhotoSlot,
            shopId: String?,
        ): Flow<List<PhotoEntity>> = photoDao.observeSlot(slot.wire, shopId)

        /**
         * §9's add: compress, stage, write the row and queue the upload.
         *
         * Returns null where the image cannot be brought under the 200 KB cap, which is what puts
         * `photo_too_large` on screen — the merchant is told on his own handset rather than after a
         * round trip that spends his data to reach the server's `413`.
         */
        suspend fun addPhoto(
            uri: Uri,
            slot: PhotoSlot,
            shopId: String?,
        ): String? =
            withContext(io) {
                val accountId = accountRepository.localAccountId() ?: return@withContext null
                val bytes = compressor.compress(uri) ?: return@withContext null

                val photoId = newId()
                val staged = files.pending(photoId)
                staged.writeBytes(bytes)

                val now = Instant.now(clock)
                val photo =
                    PhotoEntity(
                        id = photoId,
                        accountId = accountId,
                        // Null for `owner`, which §2 makes an account-scoped slot.
                        shopId = shopId,
                        slot = slot.wire,
                        contentType = JPEG,
                        byteSize = bytes.size,
                        status = RecordStatus.ACTIVE,
                        localPath = staged.absolutePath,
                        // Invariant 8: `created_at` is the server's. The row shows on screen from
                        // the local ordering until the manifest brings the real one back.
                        createdAt = null,
                    )

                ledger.transaction {
                    photoDao.upsert(photo)
                    enqueue(
                        UploadPhotoPayload(
                            id = photoId,
                            clientTs = now.toString(),
                            slot = slot.wire,
                            shopId = shopId,
                            localPath = staged.absolutePath,
                            contentType = JPEG,
                        ),
                    )
                }
                events.emitBestEffort("photo_added", mapOf("slot" to slot.wire), shopId)
                // §2 makes `owner` the account-scoped slot — it is the merchant's own picture, the
                // one the khata header draws. `photo_added` counts photographs; this counts a
                // merchant changing his face in the app, which is a different question and the one
                // that was asked. Added 2026-08-04.
                if (slot == PhotoSlot.OWNER) {
                    events.emitBestEffort("owner_photo_changed", mapOf("action" to "added"))
                }
                photoId
            }

        /**
         * §9's remove. Invariant 3 holds here too: a status change locally, a status change on the
         * server, and the row stays on both sides.
         *
         * The **local file goes**, and that is not a contradiction. The row is the record; the bytes
         * are a cache of something the merchant asked to stop seeing, and §15.4's purge is what
         * removes the server's copy.
         */
        suspend fun removePhoto(photoId: String) {
            withContext(io) {
                val photo = photoDao.find(photoId) ?: return@withContext
                val now = Instant.now(clock)
                ledger.transaction {
                    photoDao.setStatus(photoId, RecordStatus.DELETED)
                    photoDao.setLocalPath(photoId, null)
                    enqueue(DeletePhotoPayload(id = photoId, clientTs = now.toString()))
                }
                photo.localPath?.let { File(it).delete() }
                events.emitBestEffort("photo_removed", mapOf("slot" to photo.slot), photo.shopId)
                if (photo.slot == PhotoSlot.OWNER.wire) {
                    events.emitBestEffort("owner_photo_changed", mapOf("action" to "removed"))
                }
            }
        }

        /**
         * The bytes for one photo, fetching and caching them on first display (§9).
         *
         * > A photo that fails to fetch shows a placeholder and retries — it never blocks a screen.
         *
         * So this returns null rather than throwing, and the caller draws a placeholder. Null here is
         * "not yet", never "gone".
         */
        suspend fun bytesFor(photoId: String): ByteArray? =
            withContext(io) {
                val photo = photoDao.find(photoId) ?: return@withContext null

                photo.localPath?.let { path ->
                    val file = File(path)
                    if (file.exists()) return@withContext file.readBytes()
                    // The row says the bytes are here and they are not — a cache cleared by the
                    // platform, or a staged file lost. Fall through and fetch.
                    photoDao.setLocalPath(photoId, null)
                }

                when (val result = calls.call { api.photoBytes(photoId) }) {
                    is ApiResult.Success -> {
                        val bytes = result.body.use { it.bytes() }
                        val cached = files.cached(photoId)
                        cached.writeBytes(bytes)
                        photoDao.setLocalPath(photoId, cached.absolutePath)
                        bytes
                    }

                    else -> {
                        Log.i(TAG, "photo $photoId not available yet")
                        null
                    }
                }
            }

        private companion object {
            const val TAG = "Photo"
            const val JPEG = "image/jpeg"
        }
    }
