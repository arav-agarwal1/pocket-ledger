package dev.pocketledger.app.data

import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.entity.SyncStateEntity
import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.domain.model.Direction
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `MirrorDao.clearForNewIdentity` against real SQLite — `docs/SPEC.md` §4.4.
 *
 * Instrumented rather than JVM because the thing worth checking is the SQL: eight `DELETE`s in one
 * transaction, and — the half a fake would never catch — the three things that must **survive**.
 * Wrong in either direction is a defect. Too wide throws away settings the merchant chose; too
 * narrow leaves one account's rows rendering inside another's khata, which is the whole reason this
 * method exists.
 */
class MirrorWipeTest : LedgerTestBase() {
    @Test
    fun clearing_removes_every_mirrored_row() =
        runTest {
            seedFullKhata()

            database.mirrorDao().clearForNewIdentity()

            assertNull("account", database.accountDao().find())
            assertEquals("shop", 0, countOf("shop"))
            assertEquals("customer", 0, countOf("customer"))
            assertEquals("entry", 0, countOf("entry"))
            assertEquals("photo", 0, countOf("photo"))
        }

    @Test
    fun clearing_removes_the_queue_and_the_pull_cursors() =
        runTest {
            seedFullKhata()

            database.mirrorDao().clearForNewIdentity()

            assertEquals("outbox", 0, database.outboxDao().countAll())
            assertNull("sync cursor", database.syncStateDao().lastVersion(SHOP_ID))
        }

    /**
     * `active_shop_id` points at a shop that no longer exists, so it goes with it. `locale`,
     * `clock_warning_shown_at` and `nudge_state` say nothing about *whose* khata this is — invariant
     * 12 calls them device mechanics, and a merchant who switched accounts has not changed his
     * language or fixed his clock.
     */
    @Test
    fun clearing_keeps_device_settings_and_drops_the_active_shop() =
        runTest {
            seedFullKhata()
            database.appStateDao().upsert(AppStateEntity(AppState.LOCALE, "hi"))
            database.appStateDao().upsert(AppStateEntity(AppState.CLOCK_WARNING_SHOWN_AT, "1753600000000"))

            database.mirrorDao().clearForNewIdentity()

            assertEquals("hi", database.appStateDao().find(AppState.LOCALE))
            assertNotNull(database.appStateDao().find(AppState.CLOCK_WARNING_SHOWN_AT))
            assertNull("the old khata's shop", database.appStateDao().find(AppState.ACTIVE_SHOP_ID))
            assertEquals("nudge_state", 1, countOf("nudge_state"))
        }

    /**
     * The number that decides whether "Start a new khata" may proceed at all. A customer and an
     * entry are two ops, and while they are on disk unsent they are the only copy of them anywhere.
     */
    @Test
    fun the_queued_op_count_is_what_gates_the_clear() =
        runTest {
            val shopId = seedShop()
            val customerId = customers.create(shopId, "Ramesh", phoneE164 = null)
            entries.create(customerId, Direction.GIVEN, rupees(300), today, null, null)

            assertEquals(2, database.mirrorDao().queuedOpCount())
        }

    /** Dead-lettered ops count too: they are unsent rows that nothing will ever retry. */
    @Test
    fun a_dropped_op_still_counts_as_unsent() =
        runTest {
            val shopId = seedShop()
            customers.create(shopId, "Ramesh", phoneE164 = null)
            database.openHelper.writableDatabase.execSQL("UPDATE outbox SET attempts = 5")

            assertEquals(1, database.mirrorDao().queuedOpCount())
        }

    private fun countOf(table: String): Int =
        database.query("SELECT COUNT(*) FROM $table", null).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private suspend fun seedFullKhata() {
        val shopId = seedShop()
        database.accountDao().upsert(AccountEntity(id = ACCOUNT_ID, referralCode = "K7M2QP", locale = "en"))
        database.appStateDao().upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, shopId))
        database.appStateDao().upsert(AppStateEntity(AppState.OWNING_ACCOUNT_ID, ACCOUNT_ID))
        database.syncStateDao().upsert(SyncStateEntity(shopId = shopId, lastVersion = 42))

        val customerId = customers.create(shopId, "Ramesh", phoneE164 = null, openingBalancePaise = rupees(500))
        entries.create(customerId, Direction.GIVEN, rupees(300), today, null, null)

        // `photo` and `nudge_state` have no DAO yet — phase 3 built readers only for what it used,
        // and phases 8 and 9 own these. The wipe still has to cover one and spare the other.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO photo (id, account_id, shop_id, slot, storage_kind, content_type, byte_size, status) " +
                "VALUES ('photo-1', '$ACCOUNT_ID', '$shopId', 'nameboard', 'inline', 'image/jpeg', 1024, 'active')",
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO nudge_state (key, last_shown_at, shown_count) VALUES ('after_10_entries', 1, 1)",
        )
    }
}
