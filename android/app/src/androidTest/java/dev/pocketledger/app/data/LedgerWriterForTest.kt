package dev.pocketledger.app.data

import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.repo.LedgerWriter
import kotlinx.serialization.json.Json
import java.time.Clock

internal object LedgerWriterForTest {
    fun create(
        database: LedgerDatabase,
        clock: Clock,
    ): LedgerWriter =
        LedgerWriter(
            database,
            OutboxWriter(database.outboxDao(), Json, clock),
            LedgerTestBase.NoOpSyncTrigger,
        )
}
