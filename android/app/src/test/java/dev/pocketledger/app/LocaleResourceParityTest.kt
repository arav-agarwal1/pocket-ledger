package dev.pocketledger.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Complete-resource and placeholder checks for the shipped English and Hindi locales. */
@DisplayName("English and Hindi resources")
class LocaleResourceParityTest {
    private val english by lazy { readResources(resourceFile("values")) }
    private val hindi by lazy { readResources(resourceFile("values-hi")) }

    @Test
    fun `Hindi has exactly the canonical English keys and resource types`() {
        assertEquals(english.keys, hindi.keys)
        english.forEach { (key, value) ->
            assertEquals(value.type, hindi.getValue(key).type, "$key changed resource type")
        }
    }

    @Test
    fun `every format placeholder and plural quantity matches English`() {
        english.forEach { (key, value) ->
            val translated = hindi.getValue(key)
            assertEquals(value.placeholders, translated.placeholders, "$key changed placeholders")
            assertEquals(value.quantities, translated.quantities, "$key changed plural quantities")
        }
    }

    @Test
    fun `Hindi contains no blank value or accidental English fallback`() {
        hindi.forEach { (key, value) ->
            assertFalse(value.texts.any(String::isBlank), "$key is blank")
            if (key !in INTENTIONALLY_IDENTICAL) {
                assertTrue(value.texts != english.getValue(key).texts, "$key still falls back to English")
            }
        }
    }

    @Test
    fun `Hindi uses Western Arabic rather than Devanagari digits`() {
        hindi.values.flatMap(ResourceValue::texts).forEach { text ->
            assertFalse(DEVANAGARI_DIGIT.containsMatchIn(text), text)
        }
    }

    private fun readResources(file: File): Map<String, ResourceValue> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = document.documentElement
        val values = linkedMapOf<String, ResourceValue>()

        root.getElementsByTagName("string").let { nodes ->
            repeat(nodes.length) { index ->
                val element = nodes.item(index) as Element
                val text = element.textContent
                values[element.getAttribute("name")] =
                    ResourceValue(
                        type = "string",
                        texts = listOf(text),
                        placeholders = placeholders(text),
                        quantities = emptySet(),
                    )
            }
        }

        root.getElementsByTagName("plurals").let { nodes ->
            repeat(nodes.length) { index ->
                val element = nodes.item(index) as Element
                val items = element.getElementsByTagName("item")
                val texts = mutableListOf<String>()
                val quantities = linkedSetOf<String>()
                repeat(items.length) { itemIndex ->
                    val item = items.item(itemIndex) as Element
                    quantities += item.getAttribute("quantity")
                    texts += item.textContent
                }
                values[element.getAttribute("name")] =
                    ResourceValue(
                        type = "plurals",
                        texts = texts,
                        placeholders = texts.flatMap(::placeholders).sorted(),
                        quantities = quantities,
                    )
            }
        }
        return values.toSortedMap()
    }

    private fun placeholders(text: String): List<String> =
        PLACEHOLDER
            .findAll(text)
            .map { it.value }
            .sorted()
            .toList()

    private fun resourceFile(qualifier: String): File =
        sequenceOf(
            File("src/main/res/$qualifier/strings.xml"),
            File("app/src/main/res/$qualifier/strings.xml"),
        ).first(File::isFile)

    private data class ResourceValue(
        val type: String,
        val texts: List<String>,
        val placeholders: List<String>,
        val quantities: Set<String>,
    )

    private companion object {
        val PLACEHOLDER = Regex("""%\d+\$[sd]""")
        val DEVANAGARI_DIGIT = Regex("""[०-९]""")

        val INTENTIONALLY_IDENTICAL =
            setOf(
                "app_name",
                "language_english",
                "language_hindi",
                "add_phone_country_code",
                // Written in Latin in a Hindi UI because it names something outside this app — a
                // company's brand. Transliterating it would be this app renaming a thing the
                // merchant already knows by sight.
                "refer_via_whatsapp",
                "add_phone_hint",
                "entry_amount_hint",
                "settings_help_url",
                "settings_privacy_policy_url",
                "settings_terms_url",
            )
    }
}
