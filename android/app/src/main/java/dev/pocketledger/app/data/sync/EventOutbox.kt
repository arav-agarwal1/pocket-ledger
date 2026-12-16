package dev.pocketledger.app.data.sync

import android.util.Log
import dev.pocketledger.app.data.local.dao.AppEventDao
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.EventDto
import dev.pocketledger.app.data.remote.dto.EventsRequestDto
import dev.pocketledger.app.data.repo.AnalyticsConsent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

fun interface EventDrain {
    suspend fun drain()
}

object NoOpEventDrain : EventDrain {
    override suspend fun drain() = Unit
}

/** §10's best-effort queue: 50 per request, dropped after three failed attempts. */
@Singleton
class EventOutbox
    @Inject
    constructor(
        private val dao: AppEventDao,
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val json: Json,
        private val consent: AnalyticsConsent,
    ) : EventDrain {
        override suspend fun drain() {
            repeat(MAX_BATCHES) {
                var stop = false
                val enabled =
                    consent.runIfEnabled {
                        val rows = dao.take(BATCH_SIZE)
                        if (rows.isEmpty()) {
                            stop = true
                            return@runIfEnabled
                        }
                        val wire =
                            rows.mapNotNull { row ->
                                runCatching {
                                    EventDto(
                                        name = row.name,
                                        props =
                                            row.props?.let {
                                                json.decodeFromString(JsonObject.serializer(), it)
                                            },
                                        shopId = row.shopId,
                                        appVersion = row.appVersion,
                                        clientTs = row.clientTs.toString(),
                                    )
                                }.getOrNull()
                            }
                        if (wire.size != rows.size) {
                            failed(rows.map { it.id })
                            stop = true
                            return@runIfEnabled
                        }
                        when (calls.callEmpty { api.events(EventsRequestDto(wire)) }) {
                            is ApiResult.Success -> dao.deleteByIds(rows.map { it.id })
                            is ApiResult.Failure, is ApiResult.NoNetwork -> {
                                failed(rows.map { it.id })
                                stop = true
                            }
                        }
                    }
                if (!enabled || stop) {
                    if (!enabled) Log.i(TAG, "analytics disabled; event upload skipped")
                    return
                }
            }
        }

        private suspend fun failed(ids: List<Long>) {
            dao.incrementAttempts(ids)
            dao.deleteExhausted()
            Log.i(TAG, "event batch failed; retained below the three-attempt ceiling")
        }

        private companion object {
            const val TAG = "Events"
            const val BATCH_SIZE = 50
            const val MAX_BATCHES = 10
        }
    }
