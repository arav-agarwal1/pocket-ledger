package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.identity.FakeLedgerApi
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.outbox.DeletePhotoPayload
import dev.pocketledger.app.data.local.outbox.OutboxCodec
import dev.pocketledger.app.data.local.outbox.UploadPhotoPayload
import dev.pocketledger.app.data.local.outbox.UpsertShopPayload
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.PhotoDto
import dev.pocketledger.app.data.remote.dto.PhotoManifestDto
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import retrofit2.Response
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * `docs/SPEC.md` §9's photo transport, and the ordering rule that came with taking it out of the
 * `/sync/push` batch.
 *
 * The gate is the part worth testing hardest. Leaving the batch left §6's insertion-order guarantee
 * behind, and `POST /photos` has no `missing_parent` to be rejected with — so a photo whose shop has
 * not synced has to be held by the client, and a photo whose shop op is dead-lettered has to stop
 * waiting rather than block the queue forever.
 */
@DisplayName("§9 photo outbox ops")
class PhotoOutboxOpsTest {
    @TempDir
    lateinit var storage: File

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    private val clock = Clock.fixed(Instant.parse("2026-07-28T10:00:00Z"), ZoneOffset.UTC)
    private val outboxDao = FakeOutboxDao()
    private val photoDao = FakePhotoDao()
    private val accountDao = FakeAccountDao(accountId = "a1")
    private val api = FakeLedgerApi()

    private val files =
        object : dev.pocketledger.app.platform.photo.PhotoFiles {
            override fun pending(photoId: String) = File(storage, "pending_$photoId")

            override fun cached(photoId: String) = File(storage, "cached_$photoId")

            override fun deleteAll() = Unit
        }

    private val ops =
        PhotoOutboxOps(
            outboxDao = outboxDao,
            photoDao = photoDao,
            accountDao = accountDao,
            files = files,
            codec = OutboxCodec(json),
            api = api,
            calls = ApiCaller(json),
            clock = clock,
        )

    private fun stagePhoto(photoId: String = PHOTO): File =
        files.pending(photoId).apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)) }

    private fun uploadRow(
        photoId: String = PHOTO,
        shopId: String? = SHOP,
        localPath: String = files.pending(photoId).absolutePath,
    ) = outboxDao.seed(
        "upload_photo",
        json.encodeToString(
            UploadPhotoPayload(
                id = photoId,
                clientTs = "2026-07-28T10:00:00Z",
                slot = "nameboard",
                shopId = shopId,
                localPath = localPath,
                contentType = "image/jpeg",
            ),
        ),
    )

    private fun shopOp(
        shopId: String = SHOP,
        attempts: Int = 0,
    ) = outboxDao.seed(
        "upsert_shop",
        json.encodeToString(
            UpsertShopPayload(
                id = shopId,
                clientTs = "2026-07-28T09:00:00Z",
                name = "Sharma Kirana",
                city = null,
                status = "active",
            ),
        ),
        attempts = attempts,
    )

    private fun accepted(photoId: String = PHOTO) =
        Response.success(
            201,
            PhotoDto(id = photoId, slot = "nameboard", shopId = SHOP, byteSize = 5, createdAt = "2026-07-28T10:00:00Z"),
        )

    private fun <T> envelope(
        status: Int,
        code: String,
    ): Response<T> =
        Response.error(
            status,
            """{"error":{"code":"$code","message":"x"}}""".toResponseBody("application/json".toMediaType()),
        )

    // --- the parent gate -------------------------------------------------------------------

    @Test
    @DisplayName("a photo whose shop is still queued is held, not sent")
    fun heldWhileTheShopIsPending() =
        runTest {
            shopOp()
            val row = uploadRow()
            stagePhoto()

            assertEquals(PhotoDispatch.HELD, ops.dispatch(row))
            assertTrue(api.uploadedPhotos.isEmpty())
            // Held, not dropped: the op is still eligible to send on the next cycle.
            assertEquals(0, outboxDao.rows.single { it.id == row.id }.attempts)
        }

    @Test
    @DisplayName("a photo whose shop op is dead-lettered stops waiting — otherwise it waits forever")
    fun droppedWhenTheShopOpWillNeverGo() =
        runTest {
            shopOp(attempts = OutboxDao.MAX_ATTEMPTS)
            val row = uploadRow()
            stagePhoto()

            assertEquals(PhotoDispatch.MOVED, ops.dispatch(row))
            assertTrue(api.uploadedPhotos.isEmpty())
            // The op is dead-lettered. The `photo` row and the file are untouched — the drop is of the
            // op, never of the row (2026-07-27).
            assertEquals(OutboxDao.MAX_ATTEMPTS, outboxDao.rows.single { it.id == row.id }.attempts)
            assertTrue(files.pending(PHOTO).exists())
        }

    @Test
    @DisplayName("a shop the server already has needs no gate")
    fun sentWhenNoShopOpIsQueued() =
        runTest {
            val row = uploadRow()
            stagePhoto()
            api.onUploadPhoto = { accepted() }

            assertEquals(PhotoDispatch.MOVED, ops.dispatch(row))
            assertEquals(1, api.uploadedPhotos.size)
        }

    @Test
    @DisplayName("the owner slot hangs off the account and waits for nothing")
    fun ownerSlotIsNeverGated() =
        runTest {
            // A queued shop op that has nothing to do with an owner photo must not hold it up.
            shopOp()
            val row = uploadRow(shopId = null)
            stagePhoto()
            api.onUploadPhoto = { accepted() }

            assertEquals(PhotoDispatch.MOVED, ops.dispatch(row))
            assertEquals(1, api.uploadedPhotos.size)
        }

    // --- upload ----------------------------------------------------------------------------

    @Test
    @DisplayName("the bytes go up as base64 and the staged file leaves staging on confirmation")
    fun uploadMovesTheStagedFile() =
        runTest {
            val row = uploadRow()
            stagePhoto()
            api.onUploadPhoto = { accepted() }

            ops.dispatch(row)

            assertEquals("/9gBAgM=", api.uploadedPhotos.single().dataB64)
            // §9: deleted from `pending_photos` once the server confirms — and kept in the local cache,
            // because re-downloading a photograph the device just uploaded costs the merchant data.
            assertFalse(files.pending(PHOTO).exists())
            assertTrue(files.cached(PHOTO).exists())
            assertEquals(files.cached(PHOTO).absolutePath, photoDao.localPaths[PHOTO])
            // The op is done and leaves the queue.
            assertTrue(outboxDao.rows.none { it.id == row.id })
        }

    @Test
    @DisplayName("a missing staged file ends the op rather than retrying something unrecreatable")
    fun missingStagedFileDropsTheOp() =
        runTest {
            val row = uploadRow(localPath = File(storage, "gone").absolutePath)

            assertEquals(PhotoDispatch.MOVED, ops.dispatch(row))
            assertTrue(api.uploadedPhotos.isEmpty())
            assertEquals(OutboxDao.MAX_ATTEMPTS, outboxDao.rows.single { it.id == row.id }.attempts)
        }

    @Test
    @DisplayName("a 404 is this transport's missing_parent: counted, then dropped at five")
    fun notFoundCountsTowardsTheDrop() =
        runTest {
            val row = uploadRow()
            stagePhoto()
            api.onUploadPhoto = { envelope(404, "not_found") }

            repeat(OutboxDao.MAX_ATTEMPTS - 1) {
                assertEquals(PhotoDispatch.HELD, ops.dispatch(outboxDao.rows.single { r -> r.id == row.id }))
            }
            assertEquals(
                PhotoDispatch.MOVED,
                ops.dispatch(outboxDao.rows.single { it.id == row.id }),
            )
            assertEquals(OutboxDao.MAX_ATTEMPTS, outboxDao.rows.single { it.id == row.id }.attempts)
            // Invariant 3: the merchant keeps his photograph either way.
            assertTrue(files.pending(PHOTO).exists())
        }

    @Test
    @DisplayName("photo_too_large is dropped at once — no retry improves it")
    fun tooLargeIsDroppedImmediately() =
        runTest {
            val row = uploadRow()
            stagePhoto()
            api.onUploadPhoto = { envelope(413, "photo_too_large") }

            assertEquals(PhotoDispatch.MOVED, ops.dispatch(row))
            assertEquals(OutboxDao.MAX_ATTEMPTS, outboxDao.rows.single { it.id == row.id }.attempts)
        }

    @Test
    @DisplayName("a 500 backs the cycle off and keeps the op eligible")
    fun serverErrorFailsTheCycle() =
        runTest {
            val row = uploadRow()
            stagePhoto()
            api.onUploadPhoto = { envelope(500, "server_error") }

            assertEquals(PhotoDispatch.FAILED, ops.dispatch(row))
            assertEquals(0, outboxDao.rows.single { it.id == row.id }.attempts)
        }

    // --- delete ----------------------------------------------------------------------------

    @Test
    @DisplayName("a delete the server has never heard of is complete, not a failure")
    fun deleteOfAnUnknownPhotoIsDone() =
        runTest {
            val row =
                outboxDao.seed(
                    "delete_photo",
                    json.encodeToString(DeletePhotoPayload(id = PHOTO, clientTs = "2026-07-28T10:00:00Z")),
                )
            api.onDeletePhoto = { envelope(404, "not_found") }

            assertEquals(PhotoDispatch.MOVED, ops.dispatch(row))
            assertTrue(outboxDao.rows.none { it.id == row.id })
        }

    @Test
    @DisplayName("a 204 leaves the queue")
    fun deleteSucceeds() =
        runTest {
            val row =
                outboxDao.seed(
                    "delete_photo",
                    json.encodeToString(DeletePhotoPayload(id = PHOTO, clientTs = "2026-07-28T10:00:00Z")),
                )
            api.onDeletePhoto = { Response.success(204, Unit) }

            assertEquals(PhotoDispatch.MOVED, ops.dispatch(row))
            assertEquals(listOf(PHOTO), api.deletedPhotoIds)
            assertTrue(outboxDao.rows.none { it.id == row.id })
        }

    // --- manifest --------------------------------------------------------------------------

    @Test
    @DisplayName("the manifest merges and leaves an un-uploaded local photo alone")
    fun manifestMerges() =
        runTest {
            photoDao.rows["local-only"] =
                dev.pocketledger.app.data.local.entity.PhotoEntity(
                    id = "local-only",
                    accountId = "a1",
                    shopId = SHOP,
                    slot = "inside",
                    byteSize = 10,
                    status = RecordStatus.ACTIVE,
                    localPath = "/tmp/local-only",
                )
            api.onPhotoManifest = {
                Response.success(
                    PhotoManifestDto(
                        photos =
                            listOf(
                                PhotoDto(
                                    id = "server-1",
                                    slot = "nameboard",
                                    shopId = SHOP,
                                    byteSize = 5,
                                    createdAt = "2026-07-28T10:00:00Z",
                                ),
                            ),
                    ),
                )
            }

            ops.refresh()

            // The 2026-07-27 rule, applied to photos: a merge never deletes a row the server does not
            // list — that row is precisely the one the merchant would lose.
            assertTrue(photoDao.rows.containsKey("local-only"))
            assertTrue(photoDao.rows.containsKey("server-1"))
            // A restored handset holds no bytes yet; §9 fetches them on first display.
            assertNull(photoDao.rows["server-1"]?.localPath)
        }

    @Test
    @DisplayName("a manifest for a device with no account does nothing")
    fun manifestNeedsAnAccount() =
        runTest {
            accountDao.accountId = null

            ops.refresh()

            assertTrue(photoDao.rows.isEmpty())
        }

    private companion object {
        const val PHOTO = "p1"
        const val SHOP = "s1"
    }
}
