package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.outbox.UpsertAccountProfilePayload
import dev.pocketledger.app.domain.AppLocale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `account.owner_name` and `account.locale` — the merchant's own two settings.
 *
 * Separate from [AccountRepository] on purpose, and the split is the same one phase 3 drew between
 * mirroring and writing. [AccountRepository] carries the server's state back onto the device and
 * **enqueues nothing**; this class carries the merchant's edits the other way and enqueues every
 * one of them. Putting both in one class would put a method that must never write to the outbox
 * next to one that must always write to it.
 *
 * **The write goes through the outbox, never through `PATCH /v1/account`.** That endpoint is
 * documented in §3.4 and deliberately not implemented —
 * Invariant 1 is what decides it: the app never blocks on network, so a merchant who picks his
 * language on a train has to have that choice kept and sent later. A direct call either blocks or
 * drops the edit; the outbox is durable, ordered and idempotent, and it already exists.
 *
 * Invariant 9's *"Persist the choice locally and to `account.locale`"* is satisfied in three places
 * at once, and each answers a different question:
 *
 * - **`app_state.locale`** — what this device shows. §2 names the key, and invariant 12 calls
 *   `app_state` device mechanics that are correctly lost on a device change.
 * - **`account.locale`** — what the khata is set to, mirrored and synced, so it comes back on a new
 *   phone with everything else (invariant 12).
 * - **the outbox op** — how the second of those reaches the server at all.
 */
@Singleton
class ProfileRepository
    @Inject
    constructor(
        private val accountDao: AccountDao,
        private val appStateDao: AppStateDao,
        private val ledger: LedgerWriter,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
    ) {
        /**
         * The language this khata is set to.
         *
         * Read off the mirrored `account` row rather than off `app_state`, so a khata restored onto
         * a new handset opens in the language the merchant chose on the old one. `app_state.locale`
         * is written too and is what the device applies at startup; the two agree except in the
         * moment between a pull landing and the next launch.
         */
        fun observeLocale(): Flow<AppLocale> = accountDao.observe().map { AppLocale.fromTag(it?.locale) }

        fun observeOwnerName(): Flow<String?> = accountDao.observe().map { it?.ownerName }

        suspend fun currentLocale(): AppLocale = AppLocale.fromTag(appStateDao.find(AppState.LOCALE) ?: accountDao.find()?.locale)

        /** Invariant 9's choice, persisted in all three places and queued for the server. */
        suspend fun setLocale(locale: AppLocale) {
            val account = accountDao.find() ?: return
            if (account.locale == locale.tag && appStateDao.find(AppState.LOCALE) == locale.tag) return
            write(accountId = account.id, ownerName = account.ownerName, locale = locale.tag)
            events.emitBestEffort(
                "language_changed",
                mapOf("from" to account.locale, "to" to locale.tag),
            )
        }

        /**
         * P11's `settings_owner_name`.
         *
         * A blank name is stored as null rather than as an empty string: §2 makes the column
         * nullable, and "not set" and "set to nothing" are the same intention from a form. The op
         * carries an explicit null for it, which the server reads as "clear it".
         */
        suspend fun setOwnerName(name: String) {
            val account = accountDao.find() ?: return
            val cleaned = name.trim().take(OWNER_NAME_MAX_LENGTH).ifBlank { null }
            if (account.ownerName == cleaned) return
            write(accountId = account.id, ownerName = cleaned, locale = account.locale)
            // §10's `owner_name_changed`, added 2026-08-04. `had_previous` separates the merchant
            // filling his name in for the first time — which is onboarding finally completing, and
            // the interesting number — from him correcting it later. The name itself never travels:
            // §10's props are for counting, and a merchant's own name is not a measurement.
            events.emitBestEffort(
                "owner_name_changed",
                mapOf("had_previous" to (account.ownerName != null)),
            )
        }

        /**
         * One transaction: the local row, the device's copy, and the op that sends it.
         *
         * The rule phase 3 established and the reason [LedgerWriter] exists — a crash between the
         * row write and the outbox insert would leave a setting the merchant can see on screen and
         * nothing that will ever send it, with no way to tell it apart from one already pushed.
         */
        private suspend fun write(
            accountId: String,
            ownerName: String?,
            locale: String,
        ) {
            ledger.transaction {
                accountDao.updateProfile(accountId = accountId, ownerName = ownerName, locale = locale)
                appStateDao.upsert(AppStateEntity(AppState.LOCALE, locale))
                enqueue(
                    UpsertAccountProfilePayload(
                        // §3.4: the op names the row it writes, and for this op that row is the
                        // account. The server checks it against the bearer rather than trusting it.
                        id = accountId,
                        clientTs = Instant.now(clock).toString(),
                        ownerName = ownerName,
                        locale = locale,
                    ),
                )
            }
        }

        private companion object {
            /** §2's `account.owner_name VARCHAR(120)`. */
            const val OWNER_NAME_MAX_LENGTH = 120
        }
    }
