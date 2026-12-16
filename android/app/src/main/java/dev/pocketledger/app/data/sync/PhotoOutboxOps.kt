package dev.pocketledger.app.data.sync

import android.util.Log
import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.dao.PhotoDao
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.data.local.outbox.DeletePhotoPayload
import dev.pocketledger.app.data.local.outbox.OutboxCodec
import dev.pocketledger.app.data.local.outbox.SyncOp
import dev.pocketledger.app.data.local.outbox.UploadPhotoPayload
import dev.pocketledger.app.data.local.outbox.UpsertShopPayload
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiErrorCode
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.PhotoUploadRequestDto
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.platform.photo.PhotoFiles
import okio.ByteString.Companion.toByteString
import java.io.File
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The sync side of `docs/SPEC.md` §9: `upload_photo`, `delete_photo`, and the restore manifest.
 *
 * The outbox row is a pointer, never the bytes — §9 stages them in `filesDir/pending_photos/` and
 * the design settles that the transport is `POST /v1/photos` rather than a
 * `/sync/push` batch. What that buys is the merchant's connection: 100 ops at the 200 KB cap would
 * be a multi-megabyte request on 2G. What it costs is §6's ordering guarantee, which is a property
 * of the batch and not of the queue — and [parentState] is what pays that back.
 *
 * **This deliberately does not depend on `PhotoRepository`.** That class owns the *write* path and
 * therefore owns `LedgerWriter`, which asks for a sync — so a dependency from here to there is a
 * cycle through the whole sync graph, and Dagger says so. Nothing in this file writes a ledger row
 * or an op, so it works against the DAO and the filesystem directly and the two halves stay
 * separable.
 */
@Singleton
class PhotoOutboxOps
    @Inject
    constructor(
        private val outboxDao: OutboxDao,
        private val photoDao: PhotoDao,
        private val accountDao: AccountDao,
        private val files: PhotoFiles,
        private val codec: OutboxCodec,
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val clock: Clock,
    ) : PhotoOps,
        PhotoManifestRefresh {
        override suspend fun dispatch(row: OutboxEntity): PhotoDispatch =
            when (val payload = codec.decode(row)) {
                is UploadPhotoPayload -> upload(row, payload)
                is DeletePhotoPayload -> delete(row, payload)
                else -> {
                    // Not decodable as either. Dead-letter it rather than blocking every op behind
                    // it — the same answer `SyncEngine` gives an unparseable ledger payload.
                    Log.w(TAG, "undecodable photo op on outbox row ${row.id}")
                    deadLetter(row)
                    PhotoDispatch.MOVED
                }
            }

        private suspend fun upload(
            row: OutboxEntity,
            payload: UploadPhotoPayload,
        ): PhotoDispatch {
            when (parentState(payload.shopId)) {
                ParentState.READY -> Unit

                ParentState.PENDING -> {
                    // Its shop is still in the queue. Ordinarily it is *ahead* of this row and has
                    // just been pushed by this same cycle, so reaching here means the parent could
                    // not go — and neither can this.
                    Log.i(TAG, "holding photo ${payload.id}: shop ${payload.shopId} has not synced")
                    return PhotoDispatch.HELD
                }

                ParentState.UNSENDABLE -> {
                    // The shop's own op was dead-lettered, so waiting is waiting forever. Dropping
                    // the op keeps the queue moving; the photo row and its file stay on the device,
                    // exactly as the 2026-07-27 entry requires of a dropped ledger op.
                    Log.w(TAG, "dropping photo ${payload.id}: its shop op will never be sent")
                    deadLetter(row)
                    return PhotoDispatch.MOVED
                }
            }

            val staged = File(payload.localPath)
            if (!staged.exists()) {
                // The bytes are gone — a wiped cache, or a file the platform reclaimed. Nothing can
                // recreate them, so the op is finished rather than retryable.
                Log.w(TAG, "staged file missing for photo ${payload.id}; dropping the op")
                deadLetter(row)
                return PhotoDispatch.MOVED
            }

            val request =
                PhotoUploadRequestDto(
                    id = payload.id,
                    slot = payload.slot,
                    shopId = payload.shopId,
                    // Base64 at the API boundary only. D13 keeps the column binary.
                    //
                    // okio rather than `android.util.Base64`: the platform class is a stub on the
                    // JVM, so using it here would make every test of this path either a device test
                    // or a test asserting on a null. okio ships with OkHttp, is already on the
                    // classpath, and produces the same standard, unwrapped base64.
                    dataB64 = staged.readBytes().toByteString().base64(),
                    contentType = payload.contentType,
                )

            return when (val result = calls.call { api.uploadPhoto(request) }) {
                is ApiResult.Success -> {
                    onUploadConfirmed(payload.id, staged)
                    outboxDao.deleteByIds(listOf(row.id))
                    PhotoDispatch.MOVED
                }

                is ApiResult.NoNetwork -> PhotoDispatch.OFFLINE

                is ApiResult.Failure -> uploadFailure(row, payload, result.code)
            }
        }

        /**
         * §9: *"deleted once the server confirms"* — out of staging, and into the local cache.
         *
         * Keeping the bytes rather than dropping them honours the other half of §9, which caches a
         * fetched photo locally: this is the same photograph, already on the device, and deleting it
         * only to download it again on the next screen would spend the merchant's data to obey the
         * letter of a sentence about staging.
         */
        private suspend fun onUploadConfirmed(
            photoId: String,
            staged: File,
        ) {
            val cached = files.cached(photoId)
            val moved = staged.renameTo(cached) || copyThenDelete(staged, cached)
            photoDao.setLocalPath(photoId, if (moved) cached.absolutePath else null)
        }

        private fun copyThenDelete(
            from: File,
            to: File,
        ): Boolean =
            runCatching {
                from.copyTo(to, overwrite = true)
                from.delete()
                true
            }.getOrElse {
                Log.w(TAG, "could not move ${from.name} out of staging", it)
                false
            }

        /**
         * What a refused upload means, and which of the three answers it gets.
         *
         * `not_found` is this transport's `missing_parent`: the shop existed as far as the queue was
         * concerned and the server disagrees, which a later push may fix, so it is counted rather
         * than dropped. `photo_too_large` and `validation_failed` never come good — §9 compresses on
         * the device, so reaching either means the two sides disagree about what is valid, and four
         * more round trips would end the same way.
         */
        private suspend fun uploadFailure(
            row: OutboxEntity,
            payload: UploadPhotoPayload,
            code: ApiErrorCode,
        ): PhotoDispatch =
            when (code) {
                ApiErrorCode.NOT_FOUND -> {
                    val attempts = row.attempts + 1
                    if (attempts >= OutboxDao.MAX_ATTEMPTS) {
                        Log.w(TAG, "dropping photo ${payload.id} after $attempts missing-parent tries")
                        deadLetter(row)
                        PhotoDispatch.MOVED
                    } else {
                        outboxDao.setAttempts(row.id, attempts, clock.millis())
                        PhotoDispatch.HELD
                    }
                }

                ApiErrorCode.PHOTO_TOO_LARGE, ApiErrorCode.VALIDATION_FAILED -> {
                    Log.w(TAG, "photo ${payload.id} refused as ${code.wire}; dropping the op")
                    deadLetter(row)
                    PhotoDispatch.MOVED
                }

                // Rate limited, server error, or a token problem the cycle above will handle.
                else -> PhotoDispatch.FAILED
            }

        private suspend fun delete(
            row: OutboxEntity,
            payload: DeletePhotoPayload,
        ): PhotoDispatch =
            when (val result = calls.callEmpty { api.deletePhoto(payload.id) }) {
                is ApiResult.Success -> {
                    outboxDao.deleteByIds(listOf(row.id))
                    PhotoDispatch.MOVED
                }

                is ApiResult.NoNetwork -> PhotoDispatch.OFFLINE

                is ApiResult.Failure ->
                    if (result.code == ApiErrorCode.NOT_FOUND) {
                        // The server never had it — an upload that was dropped before it went. The
                        // local row is already `deleted`, so there is nothing left to reconcile and
                        // retrying would ask the same question forever.
                        Log.i(TAG, "photo ${payload.id} unknown to the server; op complete")
                        outboxDao.deleteByIds(listOf(row.id))
                        PhotoDispatch.MOVED
                    } else {
                        PhotoDispatch.FAILED
                    }
            }

        /**
         * §9's restore path: *"After a restore the app calls `GET /v1/photos` for the manifest, then
         * fetches each one lazily on first display."*
         *
         * Merges, exactly as `/sync/pull` does. A row the server does not list is **not** deleted —
         * it is a photo this device has queued and not yet uploaded, and the 2026-07-27 entry's rule
         * about a full re-pull applies here for the same reason.
         */
        override suspend fun refresh() {
            val accountId = accountDao.find()?.id ?: return
            val result = calls.call { api.photoManifest() }
            if (result !is ApiResult.Success) return

            val known = photoDao.allActive().associateBy { it.id }
            photoDao.upsertAll(
                result.body.photos.map { remote ->
                    PhotoEntity(
                        id = remote.id,
                        accountId = accountId,
                        shopId = remote.shopId,
                        slot = remote.slot,
                        byteSize = remote.byteSize,
                        status = RecordStatus.ACTIVE,
                        // Kept if this device already holds the bytes; null on a restored handset,
                        // which is what makes the fetch lazy rather than eager.
                        localPath = known[remote.id]?.localPath,
                        createdAt = runCatching { Instant.parse(remote.createdAt) }.getOrNull(),
                    )
                },
            )
        }

        /**
         * Whether this photo's parent has reached the server.
         *
         * The question is asked of the **queue**, not of the row: a shop with no `upsert_shop`
         * waiting has either been accepted already or came from the server in the first place, and
         * either way the upload can name it. `shop.version` cannot answer this — §4.2 inserts the
         * bootstrap shop at version 0 and never bumps it, so a zero there means "untouched", not
         * "unsent".
         */
        private suspend fun parentState(shopId: String?): ParentState {
            // §9's `owner` slot hangs off the account, which exists on the server before any device
            // token does (§4.2). There is nothing to wait for.
            if (shopId == null) return ParentState.READY

            val pending =
                outboxDao
                    .rowsForOp(SyncOp.UPSERT_SHOP.wire)
                    .filter { (codec.decode(it) as? UpsertShopPayload)?.id == shopId }

            return when {
                pending.isEmpty() -> ParentState.READY
                pending.all { it.attempts >= OutboxDao.MAX_ATTEMPTS } -> ParentState.UNSENDABLE
                else -> ParentState.PENDING
            }
        }

        /**
         * Stops sending an op and keeps everything it described.
         *
         * The same rule, applied to photos: the drop is of the op, never of the
         * row. The `photo` row stays `active`, the file stays on the device, the merchant keeps
         * seeing his photograph, and the chip keeps saying `backup_pending` because the queue is not
         * empty.
         */
        private suspend fun deadLetter(row: OutboxEntity) {
            outboxDao.setAttempts(row.id, OutboxDao.MAX_ATTEMPTS, clock.millis())
        }

        private enum class ParentState { READY, PENDING, UNSENDABLE }

        private companion object {
            const val TAG = "Sync"
        }
    }
