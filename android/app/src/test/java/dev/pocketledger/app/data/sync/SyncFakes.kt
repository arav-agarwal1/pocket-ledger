package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.dao.PhotoDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.data.local.dao.SyncStateDao
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.AppEventEntity
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.local.entity.SyncStateEntity
import dev.pocketledger.app.data.local.outbox.OutboxPayload
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.remote.dto.PullResponseDto
import dev.pocketledger.app.data.remote.dto.PushResponseDto
import dev.pocketledger.app.data.remote.dto.RejectionDto
import dev.pocketledger.app.data.remote.dto.ShopDto
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import retrofit2.Response
import java.time.Instant

/**
 * In-memory doubles for `docs/SPEC.md` §6's decision tree.
 *
 * The tree is what these exist for: which ops leave the outbox, which are repaired, which are
 * dropped, and what the merchant's row is worth afterwards. Room's own behaviour — the transaction
 * boundary, the `ORDER BY id`, the merge on a pull — is tested where it is real, on a device, in
 * `androidTest`.
 */
class FakeOutboxDao : OutboxDao {
    val rows = mutableListOf<OutboxEntity>()
    private var nextId = 1L
    private val count = MutableStateFlow(0)

    fun seed(
        op: String,
        payloadJson: String,
        attempts: Int = 0,
    ): OutboxEntity {
        val row = OutboxEntity(id = nextId++, op = op, payloadJson = payloadJson, attempts = attempts, createdAt = 0)
        rows += row
        count.value = rows.size
        return row
    }

    override suspend fun insert(op: OutboxEntity): Long {
        rows += op.copy(id = nextId++)
        count.value = rows.size
        return nextId - 1
    }

    override suspend fun take(
        limit: Int,
        maxAttempts: Int,
    ): List<OutboxEntity> = rows.filter { it.attempts < maxAttempts }.sortedBy { it.id }.take(limit)

    override suspend fun countSendable(maxAttempts: Int): Int = rows.count { it.attempts < maxAttempts }

    override fun observeCount(): Flow<Int> = count.asStateFlow()

    override suspend fun countAll(): Int = rows.size

    override suspend fun countDropped(maxAttempts: Int): Int = rows.count { it.attempts >= maxAttempts }

    /** Phase 8's photo gate: is this photo's shop still waiting in the queue? */
    override suspend fun rowsForOp(op: String): List<OutboxEntity> = rows.filter { it.op == op }.sortedBy { it.id }

    override suspend fun deleteByIds(ids: List<Long>) {
        rows.removeAll { it.id in ids }
        count.value = rows.size
    }

    override suspend fun setAttempts(
        id: Long,
        attempts: Int,
        nextRetryAt: Long,
    ) {
        val index = rows.indexOfFirst { it.id == id }
        if (index >= 0) rows[index] = rows[index].copy(attempts = attempts, nextRetryAt = nextRetryAt)
    }
}

class FakeSyncStateDao : SyncStateDao {
    val cursors = mutableMapOf<String, Long>()

    override suspend fun lastVersion(shopId: String): Long? = cursors[shopId]

    override suspend fun upsert(state: SyncStateEntity) {
        cursors[state.shopId] = state.lastVersion
    }

    override suspend fun resetCursor(shopId: String) {
        if (cursors.containsKey(shopId)) cursors[shopId] = 0
    }
}

class FakeShopDao(
    private val ids: List<String> = listOf(SHOP),
) : ShopDao {
    override fun observeActive(): Flow<List<ShopEntity>> = MutableStateFlow(emptyList())

    override fun observe(shopId: String): Flow<ShopEntity?> = MutableStateFlow(null)

    override suspend fun find(shopId: String): ShopEntity? = null

    override suspend fun firstActiveId(): String? = ids.firstOrNull()

    override suspend fun allIds(): List<String> = ids

    override suspend fun upsert(shop: ShopEntity) = Unit

    override suspend fun upsertAll(shops: List<ShopEntity>) = Unit
}

class FakeAppEventDao : EventSink {
    val events = mutableListOf<AppEventEntity>()

    override suspend fun emit(
        name: String,
        props: Map<String, Any?>,
        shopId: String?,
    ) {
        val propsJson =
            props.entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
                val encoded = if (value is Number || value is Boolean) "$value" else "\"$value\""
                "\"$key\":$encoded"
            }
        events +=
            AppEventEntity(
                name = name,
                props = propsJson,
                shopId = shopId,
                clientTs = Instant.EPOCH,
            )
    }
}

class FakeAppStateDao : AppStateDao {
    val values = mutableMapOf<String, String?>()

    override fun observe(key: String): Flow<String?> = MutableStateFlow(values[key])

    override suspend fun find(key: String): String? = values[key]

    override suspend fun upsert(state: AppStateEntity) {
        values[state.key] = state.value
    }
}

/** Records pages rather than writing them. The merge itself is an instrumented test. */
class FakePullApplier : PullApplier {
    val pages = mutableListOf<PullResponseDto>()
    var onApply: (PullResponseDto) -> Unit = {}

    override suspend fun apply(page: PullResponseDto) {
        pages += page
        onApply(page)
    }
}

/** Repairs, or refuses to — the two branches §6's drop rule turns on. */
class FakeOrphanRepair(
    private val outboxDao: FakeOutboxDao,
    private val outboxWriter: OutboxWriter,
    var parentFor: (OutboxPayload) -> OutboxPayload? = { null },
) : OrphanRepair {
    var repairs = 0

    override suspend fun enqueueParentAhead(
        row: OutboxEntity,
        payload: OutboxPayload,
        attempts: Int,
    ): Boolean {
        val parent = parentFor(payload) ?: return false
        repairs++
        outboxDao.deleteByIds(listOf(row.id))
        outboxDao.insert(outboxWriter.rowFor(parent))
        outboxDao.insert(outboxWriter.rowFor(payload, attempts = attempts))
        return true
    }
}

class RecordingScheduler : SyncRetryScheduler {
    val scheduled = mutableListOf<Int>()
    val scheduledAfterRun = mutableListOf<Int>()
    var cancels = 0

    override fun scheduleRetry(attempt: Int) {
        scheduled += attempt
    }

    override fun scheduleRetryAfterThisRun(attempt: Int) {
        scheduledAfterRun += attempt
    }

    override fun cancelRetry() {
        cancels++
    }
}

fun pushOk(
    accepted: List<String> = emptyList(),
    rejected: List<RejectionDto> = emptyList(),
    shopVersions: Map<String, Long> = emptyMap(),
    clockSkew: Boolean = false,
): Response<PushResponseDto> = Response.success(PushResponseDto(accepted, rejected, shopVersions, clockSkew))

fun pullOk(
    shopId: String = SHOP,
    version: Long = 0,
    hasMore: Boolean = false,
): Response<PullResponseDto> =
    Response.success(
        PullResponseDto(shop = ShopDto(id = shopId, name = ""), version = version, hasMore = hasMore),
    )

fun account() = AccountEntity(id = "account-1", referralCode = "K7M2QP")

const val SHOP = "1c4d2b3a-7e8f-4a5b-9c0d-1e2f3a4b5c6d"
const val CUSTOMER = "2d5e3c4b-8f9a-4b6c-ad1e-2f3a4b5c6d7e"
const val ENTRY = "3e6f4d5c-9a0b-4c7d-be2f-3a4b5c6d7e8f"
const val TOKEN = "kQ8vJ3nR7pL2xW9zT4mC6bY1hF5dG0sA8eN3uV7qK2M"

/**
 * §9's `photo` table, in memory.
 *
 * Only the four methods the sync side touches. The screen's queries are SQL and are tested where SQL
 * is real — on a device, in `androidTest`.
 */
class FakePhotoDao : PhotoDao {
    val rows = linkedMapOf<String, PhotoEntity>()
    val localPaths = mutableMapOf<String, String?>()

    override fun observeSlot(
        slot: String,
        shopId: String?,
    ): Flow<List<PhotoEntity>> = MutableStateFlow(rows.values.filter { it.slot == slot && it.shopId == shopId }).asStateFlow()

    override suspend fun find(photoId: String): PhotoEntity? = rows[photoId]

    override suspend fun allActive(): List<PhotoEntity> = rows.values.filter { it.status == RecordStatus.ACTIVE }

    override suspend fun allLocalPaths(): List<String> = rows.values.mapNotNull { it.localPath }

    override suspend fun upsert(photo: PhotoEntity) {
        rows[photo.id] = photo
    }

    override suspend fun upsertAll(photos: List<PhotoEntity>) {
        photos.forEach { rows[it.id] = it }
    }

    override suspend fun setLocalPath(
        photoId: String,
        localPath: String?,
    ) {
        localPaths[photoId] = localPath
        rows[photoId]?.let { rows[photoId] = it.copy(localPath = localPath) }
    }

    override suspend fun setStatus(
        photoId: String,
        status: RecordStatus,
    ) {
        rows[photoId]?.let { rows[photoId] = it.copy(status = status) }
    }
}

/** Just enough of `AccountDao` for the manifest, which needs one id and nothing else. */
class FakeAccountDao(
    var accountId: String?,
) : AccountDao {
    override fun observe(): Flow<AccountEntity?> = MutableStateFlow(entity()).asStateFlow()

    override suspend fun find(): AccountEntity? = entity()

    override suspend fun upsert(account: AccountEntity) = Unit

    override suspend fun setReferralCode(
        accountId: String,
        referralCode: String,
    ) = Unit

    override suspend fun updateProfile(
        accountId: String,
        ownerName: String?,
        locale: String,
    ) = Unit

    private fun entity(): AccountEntity? = accountId?.let { AccountEntity(id = it, referralCode = "K7MPQ2") }
}
