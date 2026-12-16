package dev.pocketledger.app.data.local.outbox

import android.util.Log
import dev.pocketledger.app.data.local.entity.OutboxEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `outbox` row ↔ wire boundary.
 *
 * §3.4 puts the op name and the payload in one object on the wire; `outbox` splits them across a
 * column and a blob of JSON. This is the only place that joins them back up, and it does it by
 * **adding a key to the stored object rather than re-encoding it**:
 *
 * > *"These are serialised into `outbox.payload_json` at write time and sent verbatim by phase 4.
 * > That is deliberate — an op is a record of what the merchant did, so it must not be rebuilt
 * > later from a row that has since been edited or deleted."* (`SyncOp.kt`, phase 3)
 *
 * Re-encoding through the typed payload would honour that in spirit and break it in practice: the
 * op would be rebuilt from whatever this build's classes look like, so a field added in a later
 * version would start appearing on ops written by an earlier one. Splicing in `op` leaves every
 * byte the merchant's write produced exactly where it was.
 */
@Singleton
class OutboxCodec
    @Inject
    constructor(
        private val json: Json,
    ) {
        /** The stored payload with §3.4's op name spliced in — one element of `{ ops: [...] }`. */
        fun toWireOp(row: OutboxEntity): JsonObject? {
            val payload = row.payloadObject() ?: return null
            return JsonObject(payload + (OP_KEY to JsonPrimitive(row.op)))
        }

        /**
         * The entity UUID this op is about.
         *
         * §3.4 puts an `id` on every payload and the push response keys `accepted[]` and
         * `rejected[]` on it, so this is what matches a response back to the row that produced it.
         */
        fun entityId(row: OutboxEntity): String? =
            row
                .payloadObject()
                ?.get(ID_KEY)
                ?.jsonPrimitive
                ?.contentOrNull

        /** The typed payload, for the repair path, which has to know what an op refers to. */
        fun decode(row: OutboxEntity): OutboxPayload? =
            runCatching {
                when (SyncOp.fromWire(row.op)) {
                    SyncOp.UPSERT_SHOP -> json.decodeFromString<UpsertShopPayload>(row.payloadJson)
                    SyncOp.UPSERT_CUSTOMER -> json.decodeFromString<UpsertCustomerPayload>(row.payloadJson)
                    SyncOp.UPSERT_ENTRY -> json.decodeFromString<UpsertEntryPayload>(row.payloadJson)
                    SyncOp.DELETE_CUSTOMER -> json.decodeFromString<DeleteCustomerPayload>(row.payloadJson)
                    SyncOp.DELETE_ENTRY -> json.decodeFromString<DeleteEntryPayload>(row.payloadJson)
                    SyncOp.SUPERSEDE_ENTRY -> json.decodeFromString<SupersedeEntryPayload>(row.payloadJson)
                    SyncOp.UPSERT_ACCOUNT_PROFILE ->
                        json.decodeFromString<UpsertAccountProfilePayload>(row.payloadJson)
                    SyncOp.UPLOAD_PHOTO -> json.decodeFromString<UploadPhotoPayload>(row.payloadJson)
                    SyncOp.DELETE_PHOTO -> json.decodeFromString<DeletePhotoPayload>(row.payloadJson)
                    // An op name this build does not know. Not a crash: the server is deployed ahead
                    // of the app, so an unknown name means a downgrade or a corrupted row, and the
                    // queue dead-letters it rather than blocking every op behind it.
                    null -> null
                }
            }.onFailure { Log.w(TAG, "undecodable outbox row ${row.id} (${row.op})", it) }
                .getOrNull()

        private fun OutboxEntity.payloadObject(): JsonObject? =
            runCatching { json.parseToJsonElement(payloadJson).jsonObject }
                .onFailure { Log.w(TAG, "unparseable payload on outbox row $id", it) }
                .getOrNull()

        private companion object {
            const val TAG = "Sync"
            const val OP_KEY = "op"
            const val ID_KEY = "id"
        }
    }
