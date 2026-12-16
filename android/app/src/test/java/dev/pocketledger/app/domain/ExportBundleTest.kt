package dev.pocketledger.app.domain

import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

/**
 * §8.3's export bundle, generated on the device.
 *
 * The shape is the contract here, not an implementation detail: this file is what a merchant is left
 * holding if he deletes his khata, and §11.2's *"right to a copy"* is met by it or by nothing. So the
 * assertions are on the JSON keys §8.3 prints, not on the Kotlin properties behind them.
 */
@DisplayName("§8.3 export bundle")
class ExportBundleTest {
    private val exportedAt = Instant.parse("2026-07-28T12:30:00Z")

    private val account =
        AccountEntity(
            id = "a1",
            referralCode = "K7MPQ2",
            phoneE164 = "+919876504821",
            ownerName = "Suresh Sharma",
            createdAt = Instant.parse("2026-07-01T09:00:00Z"),
        )
    private val shop = ShopEntity(id = "s1", accountId = "a1", name = "Sharma Kirana", city = "Kanpur")
    private val customer = CustomerEntity(id = "c1", shopId = "s1", name = "Ramesh", phoneE164 = "+919812345678")

    private fun entry(
        id: String,
        status: RecordStatus = RecordStatus.ACTIVE,
        kind: EntryKind = EntryKind.NORMAL,
    ) = EntryEntity(
        id = id,
        customerId = "c1",
        shopId = "s1",
        direction = Direction.GIVEN,
        amountPaise = 25_000,
        entryDate = LocalDate.of(2026, 7, 22),
        note = "5 kg atta",
        kind = kind,
        status = status,
        clientCreatedAt = exportedAt,
    )

    private fun bundle(entries: List<EntryEntity> = listOf(entry("e1"))) =
        buildExportBundle(
            account = account,
            shops = listOf(shop),
            customersByShop = mapOf("s1" to listOf(customer)),
            entriesByCustomer = mapOf("c1" to entries),
            exportedAt = exportedAt,
        )

    private val json =
        Json {
            prettyPrint = false
            encodeDefaults = true
        }

    private fun encoded(entries: List<EntryEntity> = listOf(entry("e1"))) =
        json.parseToJsonElement(json.encodeToString(ExportBundle.serializer(), bundle(entries))).jsonObject

    @Test
    @DisplayName("format_version is always written — a file nobody can date is a file nobody can read")
    fun formatVersionIsAlwaysPresent() {
        // The property carries no Kotlin default on purpose: `encodeDefaults = false`, which is how
        // the wire `Json` is configured, would drop exactly this field.
        assertEquals(1, encoded()["format_version"]?.jsonPrimitive?.content?.toInt())
    }

    @Test
    @DisplayName("§8.3's top-level keys, spelled as §8.3 spells them")
    fun topLevelShape() {
        assertEquals(
            setOf("exported_at", "format_version", "account", "shops"),
            encoded().keys,
        )
    }

    @Test
    @DisplayName("exported_at is an ISO-8601 instant with a Z — §14")
    fun exportedAtIsUtc() {
        assertEquals("2026-07-28T12:30:00Z", encoded()["exported_at"]?.jsonPrimitive?.content)
    }

    @Test
    @DisplayName("the phone is the last four digits and nothing else — the 2026-07-27 entry")
    fun phoneIsMaskedToFourDigits() {
        val block = encoded()["account"]!!.jsonObject

        assertEquals("4821", block["phone_masked"]?.jsonPrimitive?.content)
        assertEquals(setOf("owner_name", "phone_masked", "created_at"), block.keys)
    }

    @Test
    @DisplayName("an account with no number exports a null rather than an empty string")
    fun noPhoneIsNull() {
        val result =
            buildExportBundle(
                account = account.copy(phoneE164 = null),
                shops = listOf(shop),
                customersByShop = emptyMap(),
                entriesByCustomer = emptyMap(),
                exportedAt = exportedAt,
            )

        assertNull(result.account.phoneMasked)
    }

    @Test
    @DisplayName("deleted and superseded rows are included — this is the record, not a view")
    fun everyStatusIsExported() {
        val entries =
            listOf(
                entry("e1"),
                entry("e2", status = RecordStatus.SUPERSEDED),
                entry("e3", status = RecordStatus.DELETED),
            )

        val statuses =
            encoded(entries)["shops"]!!
                .jsonArray[0]
                .jsonObject["customers"]!!
                .jsonArray[0]
                .jsonObject["entries"]!!
                .jsonArray
                .map { it.jsonObject["status"]!!.jsonPrimitive.content }

        assertEquals(listOf("active", "superseded", "deleted"), statuses)
    }

    @Test
    @DisplayName("an entry carries §8.3's seven keys, with the customer's number under `phone`")
    fun entryAndCustomerShape() {
        val customerBlock =
            encoded()["shops"]!!
                .jsonArray[0]
                .jsonObject["customers"]!!
                .jsonArray[0]
                .jsonObject

        assertEquals(setOf("id", "name", "phone", "entries"), customerBlock.keys)
        assertEquals("+919812345678", customerBlock["phone"]?.jsonPrimitive?.content)

        val entryBlock = customerBlock["entries"]!!.jsonArray[0].jsonObject
        assertEquals(
            setOf("id", "direction", "amount_paise", "entry_date", "note", "kind", "status"),
            entryBlock.keys,
        )
        // §14: a bare calendar date, never an instant.
        assertEquals("2026-07-22", entryBlock["entry_date"]?.jsonPrimitive?.content)
        // Invariant 10: integer paise on the wire, no decimals anywhere.
        assertEquals("25000", entryBlock["amount_paise"]?.jsonPrimitive?.content)
    }

    @Test
    @DisplayName("no photos in the JSON — §8.3 attaches them separately if at all")
    fun photosAreNotInTheBundle() {
        assertTrue(encoded().keys.none { it.contains("photo") })
    }

    @Test
    @DisplayName("a shop with no customers still appears — a khata is not hidden by being empty")
    fun emptyShopIsStillExported() {
        val result =
            buildExportBundle(
                account = account,
                shops = listOf(shop),
                customersByShop = emptyMap(),
                entriesByCustomer = emptyMap(),
                exportedAt = exportedAt,
            )

        assertEquals(1, result.shops.size)
        assertTrue(
            result.shops
                .single()
                .customers
                .isEmpty(),
        )
    }
}
