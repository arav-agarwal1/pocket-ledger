package dev.pocketledger.app.data.remote

import dev.pocketledger.app.data.remote.dto.CreateRequestDto
import dev.pocketledger.app.data.remote.dto.ProbeRequestDto
import dev.pocketledger.app.data.remote.dto.ProbeResponseDto
import dev.pocketledger.app.data.remote.dto.ValidateResponseDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The exact key set on the wire, asserted rather than assumed.
 *
 * The server declares `extra="forbid"` on the fingerprint and marks its six core keys
 * required-but-nullable on purpose, so that "a client that has not wired a field up fails loudly
 * in development instead of silently degrading every restore". Both halves are a contract this
 * client has to hold up, and both are invisible until a device is in front of a real server —
 * which is late.
 */
class WireFormatTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

    private fun probeRequest(firstInstallAt: String? = "2026-07-14T03:33:20Z") =
        ProbeRequestDto(
            ssaid = null,
            buildFp = "Xiaomi/redwood:15",
            model = "Redmi 13C",
            manufacturer = "Xiaomi",
            osVersion = "15+35",
            appVersion = "0.1.0+1",
            firstInstallAt = firstInstallAt,
        )

    @Test
    fun `probe always sends the six fingerprint keys, even when the value is null`() {
        val keys = json.encodeToJsonElement(ProbeRequestDto.serializer(), probeRequest()).jsonObject.keys

        assertTrue(keys.containsAll(listOf("ssaid", "build_fp", "model", "manufacturer", "os_version", "app_version")))
    }

    @Test
    fun `a null ssaid is written as null, not dropped`() {
        val body = json.encodeToString(ProbeRequestDto.serializer(), probeRequest())

        assertTrue(body.contains("\"ssaid\":null"), body)
    }

    /** `extra="forbid"`: a key the server does not know about is a 400, not a warning. */
    @Test
    fun `probe drops the optional keys it has no value for`() {
        val keys = json.encodeToJsonElement(ProbeRequestDto.serializer(), probeRequest(firstInstallAt = null)).jsonObject.keys

        assertFalse(keys.contains("first_install_at"))
        assertFalse(keys.contains("integrity_token"))
        assertFalse(keys.contains("install_referrer"))
    }

    @Test
    fun `probe sends first_install_at when it has one`() {
        val keys = json.encodeToJsonElement(ProbeRequestDto.serializer(), probeRequest()).jsonObject.keys

        assertTrue(keys.contains("first_install_at"))
    }

    @Test
    fun `create sends locale and nothing it has no value for`() {
        val element =
            json.encodeToJsonElement(
                CreateRequestDto.serializer(),
                CreateRequestDto(
                    ssaid = "a1b2c3d4e5f60718",
                    buildFp = "Xiaomi/redwood:15",
                    model = "Redmi 13C",
                    manufacturer = "Xiaomi",
                    osVersion = "15+35",
                    appVersion = "0.1.0+1",
                    locale = "en",
                ),
            )

        assertTrue(element.jsonObject.keys.contains("locale"))
        assertFalse(element.jsonObject.keys.contains("gaid"))
        assertFalse(element.jsonObject.keys.contains("referred_by"))
    }

    /** A server that adds a field must not break an app already in the field. */
    @Test
    fun `an unknown response key is ignored`() {
        val body = """{"match_found": false, "something_added_in_v2": 7}"""

        val decoded = json.decodeFromString(ProbeResponseDto.serializer(), body)

        assertFalse(decoded.matchFound)
    }

    @Test
    fun `a probe match decodes the masked block`() {
        val body =
            """
            {"match_found": true, "confidence": "weak", "requires_otp": true, "phone_masked": "4821",
             "masked": {"customer_count": 12, "last_used_date": "2026-07-19", "shop_name_masked": "Sharma •••"}}
            """.trimIndent()

        val decoded = json.decodeFromString(ProbeResponseDto.serializer(), body)

        assertEquals("4821", decoded.phoneMasked)
        assertEquals(12, decoded.masked?.customerCount)
        assertEquals("Sharma •••", decoded.masked?.shopNameMasked)
    }

    /** §4.3's masking rules, read off the response the client actually accepts. */
    @Test
    fun `the masked block has no field for a customer name, an amount or a full phone number`() {
        val fields = ProbeResponseDto.serializer().descriptor.let { d -> (0 until d.elementsCount).map(d::getElementName) }
        val maskedFields =
            dev.pocketledger.app.data.remote.dto.ProbeMaskedDto
                .serializer()
                .descriptor
                .let { d -> (0 until d.elementsCount).map(d::getElementName) }

        assertEquals(listOf("customer_count", "last_used_date", "shop_name_masked"), maskedFields)
        assertFalse(fields.any { it.contains("phone_e164") }, "probe must never carry a full number")
    }

    @Test
    fun `validate decodes an account with an empty shop, which is what bootstrap creates`() {
        val body =
            """
            {"account": {"id": "acc-1", "referral_code": "K7M2QP", "referred_by": null, "phone_e164": null,
                         "phone_verified_at": null, "owner_name": null, "locale": "en", "status": "active",
                         "created_at": "2026-07-14T03:33:20Z"},
             "shops": [{"id": "shop-1", "name": "", "city": null, "status": "active", "version": 0,
                        "created_at": "2026-07-14T03:33:20Z", "updated_at": "2026-07-14T03:33:20Z"}]}
            """.trimIndent()

        val decoded = json.decodeFromString(ValidateResponseDto.serializer(), body)

        assertEquals("acc-1", decoded.account.id)
        assertEquals(1, decoded.shops.size)
        assertEquals("", decoded.shops.first().name)
        assertNull(decoded.account.phoneVerifiedAt)
    }
}
