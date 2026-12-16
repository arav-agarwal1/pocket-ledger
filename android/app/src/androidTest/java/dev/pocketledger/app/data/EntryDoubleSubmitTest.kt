package dev.pocketledger.app.data

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.data.local.outbox.OutboxCodec
import dev.pocketledger.app.data.repo.EntryRepository
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.domain.KeypadKey
import dev.pocketledger.app.ui.entry.EntryFormViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryDoubleSubmitTest : LedgerTestBase() {
    @Test
    fun rapidConcurrentTapsCreateOneLocalRowAndOneRemoteMutation() =
        runBlocking {
            val customerId = customers.create(seedShop(), "C", null)
            database.outboxDao().take(100).also { rows ->
                database.outboxDao().deleteByIds(rows.map { it.id })
            }
            val repository =
                EntryRepository(
                    database.entryDao(),
                    database.customerDao(),
                    LedgerWriterForTest.create(database, clock),
                    clock,
                    ThrowingEvents,
                )
            val viewModel =
                EntryFormViewModel(
                    SavedStateHandle(mapOf(EntryFormViewModel.ARG_CUSTOMER_ID to customerId)),
                    repository,
                    database.entryDao(),
                    database.customerDao(),
                    clock,
                )
            viewModel.onKey(KeypadKey.Digit('5'))
            viewModel.onKey(KeypadKey.Digit('0'))
            viewModel.onKey(KeypadKey.Digit('0'))

            val saved = CompletableDeferred<Unit>()
            val callbacks =
                java.util.concurrent.atomic
                    .AtomicInteger()
            viewModel.save {
                if (callbacks.incrementAndGet() == 1) saved.complete(Unit)
            }
            assertTrue("the accepted tap exposes progress immediately", viewModel.state.value.isSaving)
            val taps =
                List(19) {
                    async(Dispatchers.Default) {
                        viewModel.save {
                            if (callbacks.incrementAndGet() == 1) saved.complete(Unit)
                        }
                    }
                }
            taps.awaitAll()
            withTimeout(5_000) { saved.await() }

            assertEquals(1, callbacks.get())
            assertEquals(1, entryRows(customerId).size)
            val remoteMutations =
                database
                    .outboxDao()
                    .take(100)
                    .mapNotNull(OutboxCodec(Json)::toWireOp)
                    .filter { it["op"].toString() == "\"upsert_entry\"" }
            assertEquals("one mutation is available to the remote sync path", 1, remoteMutations.size)
            withTimeout(5_000) { viewModel.state.first { !it.isSaving } }
            assertFalse(viewModel.state.value.isSaving)
        }

    private object ThrowingEvents : EventSink {
        override suspend fun emit(
            name: String,
            props: Map<String, Any?>,
            shopId: String?,
        ) {
            error("analytics unavailable")
        }
    }
}
