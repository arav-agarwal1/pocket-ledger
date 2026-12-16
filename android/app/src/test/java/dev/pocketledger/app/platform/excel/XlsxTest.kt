package dev.pocketledger.app.platform.excel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipFile

/**
 * The hand-written `.xlsx`.
 *
 * A spreadsheet nobody can open is worse than no spreadsheet, and the failure is silent on this side
 * of it: the file writes, shares and lands in WhatsApp, and the merchant finds out when he taps it.
 * So the assertions are on the bytes — the parts OOXML requires, the cell types, and the three
 * things that would corrupt the file rather than merely look wrong: an unescaped `&` in a note, a
 * control character, and a duplicate sheet name.
 *
 * Pure JVM. Nothing in `Xlsx.kt` touches Android, which is the point of it being one file.
 */
@DisplayName("xlsx export")
class XlsxTest {
    @TempDir
    lateinit var directory: File

    private fun write(build: Workbook.() -> Unit): ZipFile {
        val file = File(directory, "ledger.xlsx")
        Workbook().apply(build).writeTo(file)
        return ZipFile(file)
    }

    private fun ZipFile.text(name: String): String =
        getEntry(name)?.let { getInputStream(it).reader(Charsets.UTF_8).readText() }
            ?: error("missing part: $name")

    @Test
    fun `carries every part OOXML requires`() {
        val zip = write { sheet("Sharma Kirana", listOf(20)).header(listOf("Customer")) }

        val names =
            zip
                .entries()
                .toList()
                .map { it.name }
                .toSet()
        assertTrue(names.containsAll(REQUIRED_PARTS), "missing parts: ${REQUIRED_PARTS - names}")
        // Excel opens the package through this relationship; without it the file is a plain ZIP.
        assertTrue(zip.text("_rels/.rels").contains("Target=\"xl/workbook.xml\""))
        // Every part must be declared, or the reader rejects the whole package.
        val contentTypes = zip.text("[Content_Types].xml")
        assertTrue(contentTypes.contains("/xl/worksheets/sheet1.xml"))
        assertTrue(contentTypes.contains("/xl/sharedStrings.xml"))
        assertTrue(contentTypes.contains("/xl/styles.xml"))
    }

    @Test
    fun `writes money as an exact numeric cell, never text and never a float`() {
        val zip =
            write {
                sheet("S", listOf(12)).row(listOf(Cell.rupees(25_000), Cell.rupees(1), Cell.rupees(999_999_999_99)))
            }

        val sheet = zip.text("xl/worksheets/sheet1.xml")
        // No `t="s"`: a text cell would not sum. D6's paise, scaled by integer arithmetic — the
        // largest value here is the one a Double would start rounding.
        assertTrue(sheet.contains("<v>250.00</v>"), sheet)
        assertTrue(sheet.contains("<v>0.01</v>"), sheet)
        assertTrue(sheet.contains("<v>999999999.99</v>"), sheet)
        assertFalse(sheet.contains("t=\"s\"><v>250.00"), "money became a shared string")
    }

    @Test
    fun `writes dates as Excel day numbers so the merchant's own sort works`() {
        val zip =
            write {
                sheet("S", listOf(12)).row(
                    listOf(Cell.Date(LocalDate.of(1900, 1, 1)), Cell.Date(LocalDate.of(2026, 7, 31))),
                )
            }

        val sheet = zip.text("xl/worksheets/sheet1.xml")
        // 1900-01-01 is serial 2, not 1 — the Lotus leap-year bug every reader still expects.
        assertTrue(sheet.contains("<v>2</v>"), sheet)
        assertTrue(sheet.contains("<v>46234</v>"), sheet)
    }

    @Test
    fun `escapes the five XML entities and drops what XML cannot carry`() {
        val zip =
            write {
                sheet("S", listOf(12)).row(listOf(Cell.Text("Ram & Co <\"best\"> 'shop' आटा")))
            }

        val strings = zip.text("xl/sharedStrings.xml")
        assertTrue(strings.contains("Ram &amp; Co &lt;&quot;best&quot;&gt; &apos;shop&apos; आटा"), strings)
        // The BEL character has no XML 1.0 representation at all — kept, the file is unopenable.
        assertFalse(strings.contains(""))
        // A note ending in a space comes back trimmed without this.
        assertTrue(strings.contains("xml:space=\"preserve\""))
    }

    @Test
    fun `keeps identical shop names apart, because a duplicate sheet name will not open`() {
        val zip =
            write {
                sheet("Sharma Kirana", listOf(12))
                sheet("Sharma Kirana", listOf(12))
            }

        val workbook = zip.text("xl/workbook.xml")
        assertTrue(workbook.contains("name=\"Sharma Kirana\""), workbook)
        assertTrue(workbook.contains("name=\"Sharma Kirana 2\""), workbook)
    }

    @Test
    fun `trims and cleans a shop name Excel would refuse`() {
        val zip =
            write {
                sheet("Sharma / Kirana [Kanpur]", listOf(12))
                sheet("a".repeat(60), listOf(12))
                sheet("   ", listOf(12))
            }

        // The names themselves, not the whole part — `workbook.xml` is full of slashes from its
        // namespace URLs, and asserting over those would pass for the wrong reason.
        val names = SHEET_NAME.findAll(zip.text("xl/workbook.xml")).map { it.groupValues[1] }.toList()
        assertEquals(3, names.size)
        assertTrue(names.none { name -> FORBIDDEN.any { it in name } }, names.toString())
        assertTrue(names.all { it.isNotBlank() && it.length <= MAX_SHEET_NAME }, names.toString())
    }

    @Test
    fun `pools repeated strings rather than writing them once per row`() {
        val zip =
            write {
                val sheet = sheet("S", listOf(12))
                repeat(50) { sheet.row(listOf(Cell.Text("Ramesh"))) }
            }

        // A khata repeats one customer's name down every row of his ledger. One entry, referenced
        // fifty times.
        assertTrue(zip.text("xl/sharedStrings.xml").contains("uniqueCount=\"1\""))
        assertEquals(50, "<c ".toRegex().findAll(zip.text("xl/worksheets/sheet1.xml")).count())
    }

    @Test
    fun `leaves a blank cell out entirely rather than writing an empty one`() {
        val zip = write { sheet("S", listOf(12)).row(listOf(Cell.Blank, Cell.Text("x"))) }

        val sheet = zip.text("xl/worksheets/sheet1.xml")
        // The amount column the entry's direction did not name has to stay genuinely empty: a 0.00
        // there breaks the merchant's own SUM in the one way he would not notice.
        assertFalse(sheet.contains("r=\"A1\""), sheet)
        assertTrue(sheet.contains("r=\"B1\""), sheet)
    }

    private companion object {
        val REQUIRED_PARTS =
            setOf(
                "[Content_Types].xml",
                "_rels/.rels",
                "xl/workbook.xml",
                "xl/_rels/workbook.xml.rels",
                "xl/styles.xml",
                "xl/sharedStrings.xml",
                "xl/worksheets/sheet1.xml",
            )
        val SHEET_NAME = Regex("""<sheet name="([^"]*)"""")
        const val MAX_SHEET_NAME = 31

        /** Excel's own list. A name carrying any of these opens as a repair prompt, not a workbook. */
        val FORBIDDEN = listOf(":", "\\", "/", "?", "*", "[", "]")
    }
}
