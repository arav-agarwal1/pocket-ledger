package dev.pocketledger.app.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dev.pocketledger.app.data.identity.TokenStore
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.outbox.OutboxCodec
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.local.outbox.isLedgerOp
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.AuthInterceptor
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.CreateRequestDto
import dev.pocketledger.app.data.remote.dto.DeviceFieldsDto
import dev.pocketledger.app.data.remote.dto.PushRequestDto
import dev.pocketledger.app.data.remote.dto.ValidateRequestDto
import dev.pocketledger.app.data.repo.AccountRepository
import dev.pocketledger.app.data.repo.CustomerRepository
import dev.pocketledger.app.data.repo.EntryRepository
import dev.pocketledger.app.data.repo.LedgerWriter
import dev.pocketledger.app.data.repo.PhotoRepository
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.sync.PhotoOutboxOps
import dev.pocketledger.app.data.sync.RoomOrphanRepair
import dev.pocketledger.app.data.sync.RoomPullApplier
import dev.pocketledger.app.data.sync.SyncTrigger
import dev.pocketledger.app.domain.PhotoSlot
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.platform.photo.PhotoCompressor
import dev.pocketledger.app.platform.photo.PhotoFiles
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Phase 8's completion test on the client side — `docs/SPEC.md` §19's full-restore line.
 *
 * > **Full-restore completeness:** build a shop with customers, entries, edits, deletions,
 * > reversals, an opening balance and photos; wipe the device; sign in by OTP; assert every row and
 * > every photo returns, including `superseded` and `deleted` ones.
 *
 * Phase 8 is the first phase where the "and photos" half of that sentence can be run at all, which
 * is why it is this phase's gate. Everything below goes through the app's own classes — the real
 * repositories, the real outbox, the real Retrofit stack — against a **running API and MySQL**.
 * Nothing is faked but the token store and the sync trigger, and the second only to keep the write
 * path from firing background cycles under the assertions.
 *
 * The device is "wiped" by clearing the mirror the way §4.4's identity change does and then pulling
 * with a fresh database, which is exactly what a new handset holds after an OTP restore: a token, no
 * rows, and a server that has everything.
 */
@RunWith(AndroidJUnit4::class)
class FullRestoreEndToEndTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    private val clock: Clock = Clock.fixed(Instant.parse("2026-07-28T09:30:00Z"), ZoneId.of("Asia/Kolkata"))
    private val today: LocalDate = LocalDate.of(2026, 7, 28)

    private lateinit var database: LedgerDatabase
    private lateinit var api: LedgerApi
    private var token: String? = null
    private var pendingToken: String? = null

    /** The emulator reaches the host's loopback at `10.2.2.2`'s well-known alias — §16. */
    private val baseUrl = "http://10.0.2.2:8000/v1/"

    private val tokenStore =
        object : TokenStore {
            override suspend fun resolve(): String? = token

            override fun local(): String? = token

            override suspend fun pendingOrCreate(): String =
                pendingToken
                    ?: (
                        UUID.randomUUID().toString().replace("-", "") +
                            UUID.randomUUID().toString().replace("-", "")
                    ).take(43).also {
                        pendingToken = it
                    }

            override suspend fun promotePending(token: String): Boolean {
                if (pendingToken != token) return false
                this@FullRestoreEndToEndTest.token = token
                pendingToken = null
                return true
            }

            override suspend fun save(token: String) {
                this@FullRestoreEndToEndTest.token = token
                pendingToken = null
            }

            override suspend fun backupIfMissing(token: String) = Unit

            override suspend fun clear() {
                token = null
                pendingToken = null
            }
        }

    private val photoFiles =
        object : PhotoFiles {
            private val root = File(context.cacheDir, "e2e-photos").apply { mkdirs() }

            override fun pending(photoId: String) = File(root, "pending-$photoId")

            override fun cached(photoId: String) = File(root, "cached-$photoId")

            override fun deleteAll() {
                root.deleteRecursively()
                root.mkdirs()
            }
        }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        api =
            Retrofit
                .Builder()
                .baseUrl(baseUrl)
                .client(OkHttpClient.Builder().addInterceptor(AuthInterceptor(tokenStore)).build())
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(LedgerApi::class.java)

        // §18's rule for every phase: the gate needs the backend. A run with no API is skipped
        // loudly rather than passing quietly on a suite that never reached the server.
        assumeTrue("start uvicorn on :8000 — this is the phase-8 gate", apiIsUp())
    }

    @After
    fun tearDown() {
        database.close()
        photoFiles.deleteAll()
    }

    private fun apiIsUp(): Boolean =
        runCatching {
            runBlocking { api.photoManifest() }
            true
        }.getOrElse { it !is java.io.IOException }

    // --- the app's own object graph, wired by hand ------------------------------------------

    private object NoOpTrigger : SyncTrigger {
        override fun requestSync(fullPull: Boolean) = Unit
    }

    private val calls = ApiCaller(json)
    private val ledger by lazy {
        LedgerWriter(database, OutboxWriter(database.outboxDao(), json, clock), NoOpTrigger)
    }
    private val accounts by lazy {
        AccountRepository(
            database.accountDao(),
            database.shopDao(),
            database.appStateDao(),
            database.mirrorDao(),
            photoFiles,
            database,
        )
    }
    private val shops by lazy {
        ShopRepository(database.shopDao(), database.accountDao(), database.appStateDao(), ledger, clock)
    }
    private val customers by lazy {
        CustomerRepository(database.customerDao(), database.entryDao(), ledger, clock)
    }
    private val entries by lazy {
        EntryRepository(database.entryDao(), database.customerDao(), ledger, clock)
    }
    private val photos by lazy {
        PhotoRepository(
            database.photoDao(),
            accounts,
            PhotoCompressor(context),
            photoFiles,
            ledger,
            api,
            calls,
            clock,
            kotlinx.coroutines.Dispatchers.IO,
        )
    }
    private val photoOps by lazy {
        PhotoOutboxOps(
            database.outboxDao(),
            database.photoDao(),
            database.accountDao(),
            photoFiles,
            OutboxCodec(json),
            api,
            calls,
            clock,
        )
    }

    /** A real JPEG on disk, and a `file://` URI the content resolver can open. */
    private fun jpegUri(name: String): Uri {
        val bitmap = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.rgb(200, 160, 40))
        val file = File(context.cacheDir, "$name.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    @Test
    fun a_khata_with_photos_comes_back_whole_after_the_device_is_wiped() =
        runBlocking {
            // --- build the khata -------------------------------------------------------------
            val ssaid =
                UUID
                    .randomUUID()
                    .toString()
                    .replace("-", "")
                    .take(16)
            val localIdentity = accounts.ensureLocalIdentity()
            val pending = tokenStore.pendingOrCreate()
            val created =
                api
                    .create(
                        CreateRequestDto(
                            ssaid = ssaid,
                            buildFp = "google/e2e:14/UQ1A/1:user/release-keys",
                            model = "Pixel 10 Pro",
                            manufacturer = "Google",
                            osVersion = "17+37",
                            appVersion = "0.1.0-debug+1",
                            firstInstallAt = "2026-07-28T09:00:00Z",
                            locale = "en",
                            accountId = localIdentity.accountId,
                            shopId = localIdentity.shopId,
                            deviceToken = pending,
                        ),
                    ).let { response ->
                        // §3.2 caps `bootstrap/create` at 5 per IP per hour and the limiter is
                        // in-process (2026-07-27), so a repeated gate run on one machine exhausts
                        // it. Saying so beats an NPE on a null body — phase 5 lost time to exactly
                        // this and wrote it up.
                        checkNotNull(response.body()) {
                            "bootstrap/create returned ${response.code()}; " +
                                "restart uvicorn to reset §3.2's in-process limiter"
                        }
                    }
            assertTrue(tokenStore.promotePending(created.deviceToken))
            accounts.linkCreated(created)
            val shopId = created.shop.id

            shops.rename(shopId, "Sharma Kirana Store", "Kanpur")
            shops.setActiveShop(shopId)

            val customerId =
                customers.create(
                    shopId = shopId,
                    name = "Ramesh",
                    phoneE164 = "+919812345678",
                    // §19: an opening balance.
                    openingBalancePaise = 50_000,
                    openingBalanceDate = today,
                )
            val given =
                entries.create(customerId, Direction.GIVEN, 30_000, today, "5 kg atta", null, EntryKind.NORMAL)!!
            val received = entries.create(customerId, Direction.RECEIVED, 20_000, today, null, null)!!
            // §19: an edit (which supersedes), a deletion and a reversal.
            entries.edit(given, Direction.GIVEN, 70_000, today, "5 kg atta", null)
            entries.delete(received)
            entries.reverse(customerId.let { entries.create(it, Direction.GIVEN, 10_000, today, null, null)!! })

            // §19: and photos. One per scope, so both §9 slot rules are exercised.
            val nameboard = photos.addPhoto(jpegUri("nameboard"), PhotoSlot.NAMEBOARD, shopId)
            val owner = photos.addPhoto(jpegUri("owner"), PhotoSlot.OWNER, null)
            assertNotNull("the nameboard photo was compressed under §9's cap", nameboard)
            assertNotNull("the owner photo was compressed under §9's cap", owner)

            // --- push everything -------------------------------------------------------------
            drainOutbox()

            val localRows = database.entryDao().allForShop(shopId)
            assertTrue("the khata has an edit chain and a deletion in it", localRows.size >= 6)
            assertTrue(localRows.any { it.status == RecordStatus.SUPERSEDED })
            assertTrue(localRows.any { it.status == RecordStatus.DELETED })

            // --- wipe the device -------------------------------------------------------------
            // What a new handset holds after an OTP restore: the token, and nothing else.
            accounts.clearForNewIdentity()
            assertEquals(0, database.entryDao().allForShop(shopId).size)
            assertEquals(0, database.photoDao().allActive().size)

            // --- restore ---------------------------------------------------------------------
            val validated =
                api
                    .validate(
                        ValidateRequestDto(
                            // The same handset, so §4.5's third trigger does not fire and no token
                            // rotates under the restore.
                            DeviceFieldsDto(
                                ssaid = ssaid,
                                buildFp = "google/e2e:14/UQ1A/1:user/release-keys",
                                model = "Pixel 10 Pro",
                                manufacturer = "Google",
                                osVersion = "17+37",
                                appVersion = "0.1.0-debug+1",
                                firstInstallAt = "2026-07-28T09:00:00Z",
                            ),
                        ),
                    ).body()!!
            accounts.cacheSession(validated.account, validated.shops)
            val applier =
                RoomPullApplier(
                    database,
                    database.shopDao(),
                    database.customerDao(),
                    database.entryDao(),
                    database.accountDao(),
                    database.syncStateDao(),
                )
            var page = api.pull(shopId, 0, 500).body()!!
            applier.apply(page)
            while (page.hasMore) {
                page = api.pull(shopId, page.version, 500).body()!!
                applier.apply(page)
            }
            // §9: photos are not in the pull. The manifest is how a restored device learns of them.
            photoOps.refresh()

            // --- assert every row and every photo returned -----------------------------------
            val restored = database.entryDao().allForShop(shopId)
            assertEquals(
                "every entry returns, superseded and deleted included (invariant 12)",
                localRows.map { it.id }.toSet(),
                restored.map { it.id }.toSet(),
            )
            assertTrue(restored.any { it.status == RecordStatus.SUPERSEDED })
            assertTrue(restored.any { it.status == RecordStatus.DELETED })
            assertTrue(restored.any { it.kind == EntryKind.OPENING_BALANCE })
            assertEquals(1, database.customerDao().allForShop(shopId).size)

            val manifest = database.photoDao().allActive()
            assertEquals("both photos are in the manifest", setOf(nameboard, owner), manifest.map { it.id }.toSet())
            // §9's lazy fetch: the rows arrive with no bytes, and the bytes follow on first display.
            assertTrue("a restored device holds no photo bytes yet", manifest.all { it.localPath == null })

            val bytes = photos.bytesFor(nameboard!!)
            assertNotNull("the photo bytes fetch on first display", bytes)
            assertTrue("and they are a JPEG", bytes!!.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
            assertNotNull("and are cached locally afterwards", database.photoDao().find(nameboard)?.localPath)
        }

    /**
     * One push cycle by hand: ledger ops in a batch, photo ops to their endpoints, in queue order.
     *
     * The same split `SyncEngine` makes — written out here rather than driving the engine, because
     * the engine owns a scope and a retry ladder that a test would have to wait on.
     */
    private suspend fun drainOutbox() {
        val codec = OutboxCodec(json)
        var guard = 0
        while (guard++ < 50) {
            val queued = database.outboxDao().take(100)
            if (queued.isEmpty()) return

            val ledgerRows = queued.takeWhile { it.isLedgerOp() }
            if (ledgerRows.isEmpty()) {
                photoOps.dispatch(queued.first())
                continue
            }

            val response =
                api.push(PushRequestDto(ledgerRows.mapNotNull(codec::toWireOp))).body()!!
            assertTrue("nothing was rejected: ${response.rejected}", response.rejected.isEmpty())
            database.outboxDao().deleteByIds(ledgerRows.map { it.id })
        }
    }
}
