package dev.pocketledger.app.data.local.outbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `upsert_account_profile` on the wire — `docs/SPEC.md` §3.4.
 *
 * The server distinguishes an **absent** key ("leave this alone") from an **explicit null** ("clear
 * it"), because `owner_name` is nullable in §2 and both are real intentions. kotlinx-serialization
 * cannot express that distinction with `encodeDefaults = false` — a property whose value equals its
 * default is dropped — so this client writes both fields every time and never relies on absence.
 *
 * That is a narrowing of a contract the server still supports, which is why it is asserted here: if
 * a default is ever added to either property, a cleared owner name silently becomes "leave alone"
 * and the merchant's edit vanishes with no error anywhere.
 */
@DisplayName("The account profile op")
class AccountProfilePayloadTest {
    /** The app's own configuration — `NetworkModule` builds the shared `Json` this way. */
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

    private fun payload(
        ownerName: String? = "Ramesh",
        locale: String? = "hi",
    ) = UpsertAccountProfilePayload(
        id = "8b1f4b6e-0000-4000-8000-000000000001",
        clientTs = "2026-07-28T09:15:00Z",
        ownerName = ownerName,
        locale = locale,
    )

    @Test
    fun `carries the four keys the op is defined by`() {
        val keys = json.encodeToJsonElement(UpsertAccountProfilePayload.serializer(), payload()).jsonObject.keys

        assertEquals(setOf("id", "client_ts", "owner_name", "locale"), keys)
    }

    /** §3.4: *"Every op payload carries the entity `id` and a `client_ts`."* Here `id` is the account. */
    @Test
    fun `client_ts is snake case on the wire`() {
        val body = json.encodeToString(UpsertAccountProfilePayload.serializer(), payload())

        assertTrue(body.contains("\"client_ts\":\"2026-07-28T09:15:00Z\""), body)
    }

    /**
     * The one that matters: clearing the owner name has to reach the server as `null`, not as a
     * missing key. A missing key means "leave alone", and the merchant's field would stay filled.
     */
    @Test
    fun `a cleared owner name is written as an explicit null`() {
        val body = json.encodeToString(UpsertAccountProfilePayload.serializer(), payload(ownerName = null))

        assertTrue(body.contains("\"owner_name\":null"), body)
    }

    @Test
    fun `the op name is derived from the payload type and cannot disagree with it`() {
        assertEquals("upsert_account_profile", SyncOp.UPSERT_ACCOUNT_PROFILE.wire)
        assertEquals(SyncOp.UPSERT_ACCOUNT_PROFILE, SyncOp.fromWire("upsert_account_profile"))
    }

    /** §3.4 declares nine op names and calls the list complete. All nine are known to this build. */
    @Test
    fun `all nine section 3-4 op names are known`() {
        val expected =
            setOf(
                "upsert_shop",
                "upsert_customer",
                "upsert_entry",
                "delete_customer",
                "delete_entry",
                "supersede_entry",
                "upsert_account_profile",
                "upload_photo",
                "delete_photo",
            )

        assertEquals(expected, SyncOp.entries.map { it.wire }.toSet())
    }
}
