package dev.pocketledger.app.data.sync

import android.util.Log
import androidx.room.withTransaction
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.data.local.dao.SyncStateDao
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.local.entity.SyncStateEntity
import dev.pocketledger.app.data.remote.dto.CustomerDto
import dev.pocketledger.app.data.remote.dto.EntryDto
import dev.pocketledger.app.data.remote.dto.PullResponseDto
import dev.pocketledger.app.data.remote.dto.ShopDto
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.NoteSource
import dev.pocketledger.app.domain.model.RecordStatus
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Writes one page of `GET /v1/sync/pull` onto the device.
 *
 * ### It merges. It never replaces.
 *
 * Every write here is an upsert, and **nothing in this class deletes a local row**. That is
 * deliberate, and it is load-bearing rather than incidental:
 *
 * > §6's remedy for a stuck op is to "re-pull the shop in full", and a full pull implemented as a
 * > replace deletes exactly the rows the server has never heard of — which is the state of every
 * > row still waiting in the outbox, and of the one row the remedy is supposed to protect.
 *
 * A row leaving the merchant's khata is always a `status` change arriving from the server
 * (invariant 3), never a row that stopped being mentioned.
 *
 * ### The page and its cursor commit together
 *
 * `sync_state.last_version` is written inside the same transaction as the rows it accounts for. A
 * crash between them would either replay a page — harmless, upserts are idempotent — or skip one,
 * which is a silently missing row. One transaction removes the second case.
 */
@Singleton
class RoomPullApplier
    @Inject
    constructor(
        private val database: LedgerDatabase,
        private val shopDao: ShopDao,
        private val customerDao: CustomerDao,
        private val entryDao: EntryDao,
        private val accountDao: AccountDao,
        private val syncStateDao: SyncStateDao,
    ) : PullApplier {
        override suspend fun apply(page: PullResponseDto) {
            // §2 has no `account_id` on the pull payload — the shop is fetched under an
            // authenticated token, so the account is already known. Prefer the local row's value so
            // a re-pull cannot rewrite ownership.
            val accountId = shopDao.find(page.shop.id)?.accountId ?: accountDao.find()?.id
            if (accountId == null) {
                Log.w(TAG, "pull for ${page.shop.id} arrived before the account was mirrored")
                return
            }

            database.withTransaction {
                shopDao.upsert(page.shop.toEntity(accountId))
                customerDao.upsertAll(page.customers.map { it.toEntity() })
                entryDao.upsertAll(page.entries.map { it.toEntity() })
                syncStateDao.upsert(SyncStateEntity(page.shop.id, page.version))
            }
        }

        private fun ShopDto.toEntity(accountId: String) =
            ShopEntity(
                id = id,
                accountId = accountId,
                name = name,
                city = city,
                status = RecordStatus.fromWire(status),
                version = version,
                createdAt = createdAt?.toInstantOrNull(),
                updatedAt = updatedAt?.toInstantOrNull(),
            )

        private fun CustomerDto.toEntity() =
            CustomerEntity(
                id = id,
                shopId = shopId,
                name = name,
                phoneE164 = phoneE164,
                status = RecordStatus.fromWire(status),
                version = version,
                createdAt = createdAt?.toInstantOrNull(),
                updatedAt = updatedAt?.toInstantOrNull(),
            )

        private fun EntryDto.toEntity() =
            EntryEntity(
                id = id,
                customerId = customerId,
                shopId = shopId,
                direction = Direction.fromWire(direction),
                amountPaise = amountPaise,
                entryDate = LocalDate.parse(entryDate),
                note = note,
                noteSource = noteSource?.let(NoteSource::fromWire),
                kind = EntryKind.fromWire(kind),
                status = RecordStatus.fromWire(status),
                supersedesId = supersedesId,
                version = version,
                clientCreatedAt = Instant.parse(clientCreatedAt),
                createdAt = createdAt?.toInstantOrNull(),
                updatedAt = updatedAt?.toInstantOrNull(),
            )

        /** A timestamp this client cannot parse is dropped, not fatal — these columns are nullable
         * for every row written offline anyway, so an unrecognised format degrades to a state the
         * app already handles rather than failing a whole page. */
        private fun String.toInstantOrNull(): Instant? = runCatching { Instant.parse(this) }.getOrNull()

        private companion object {
            const val TAG = "Sync"
        }
    }
