package dev.pocketledger.app.platform.excel

import java.io.File
import java.io.OutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/*
 * A spreadsheet a merchant can open, written by hand.
 *
 * An `.xlsx` is a ZIP of OOXML parts and `java.util.zip` is already on the platform, so the whole
 * format costs one file and no dependency. Apache POI is roughly 12 MB on an APK aimed at handsets
 * where storage is the constraint, and a `.csv` was rejected for two reasons that are exactly this
 * product's data: Excel silently eats the leading `+` off `+919812345678`, and it renders a Hindi
 * note as mojibake unless the file opens with a UTF-8 BOM.
 *
 * **Only what a khata export needs.** No formulas, no merged cells, no charts, no formatting beyond
 * a bold header, a money format and a date format. That is the point — every feature not written is
 * a feature that cannot be wrong, and the file this produces opens in Excel, Google Sheets and WPS
 * Office, which is what merchants in this segment actually have.
 *
 * Nothing here is user-visible copy: every string reaching it — sheet names, headers, cell text —
 * was resolved from `strings.xml` or is the merchant's own data (invariant 11).
 */

/** One cell. Numbers and dates are written as real cell types so the merchant's own SUM works. */
internal sealed interface Cell {
    data object Blank : Cell

    @JvmInline
    value class Text(
        val value: String,
    ) : Cell

    /**
     * A money amount, held as the exact decimal it prints as.
     *
     * D6 is *"money is integer paise end to end"*, so this never becomes a `Double` on the way to
     * the file. [rupees] takes the paise and scales them with integer arithmetic, and the literal
     * that lands in the XML is the exact value — no float, no drift, at any magnitude.
     */
    @JvmInline
    value class Number(
        val plain: String,
    ) : Cell

    @JvmInline
    value class Date(
        val value: LocalDate,
    ) : Cell

    companion object {
        /** §7's paise as the rupee figure a spreadsheet should hold. */
        fun rupees(paise: Long): Number = Number(BigDecimal.valueOf(paise, MONEY_SCALE).toPlainString())

        private const val MONEY_SCALE = 2
    }
}

/** A worksheet under construction. Rows are appended in order and held until the workbook is written. */
internal class Sheet(
    val name: String,
    val columnWidths: List<Int>,
) {
    val rows = mutableListOf<List<Cell>>()

    fun row(cells: List<Cell>) {
        rows += cells
    }

    /** A header row, which is the one thing in this file that is styled. */
    fun header(labels: List<String>) {
        headerRowIndices += rows.size
        rows += labels.map { Cell.Text(it) }
    }

    internal val headerRowIndices = mutableSetOf<Int>()
}

/**
 * The workbook, and the ZIP it becomes.
 *
 * Strings are pooled into `sharedStrings.xml` rather than written inline. A khata repeats the same
 * customer name on every row of his ledger and the same shop name on every sheet, so the pool is
 * both what the format expects and a real size difference on a merchant with two hundred customers.
 */
internal class Workbook {
    private val sheets = mutableListOf<Sheet>()
    private val sharedStrings = LinkedHashMap<String, Int>()

    fun sheet(
        name: String,
        columnWidths: List<Int>,
    ): Sheet = Sheet(safeSheetName(name, sheets.map { it.name }), columnWidths).also { sheets += it }

    fun writeTo(file: File) {
        // Every string is interned before any part is written: `sharedStrings.xml` has to exist
        // before a sheet can reference an index into it.
        for (sheet in sheets) {
            for (row in sheet.rows) {
                for (cell in row) {
                    if (cell is Cell.Text) intern(cell.value)
                }
            }
        }

        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.part("[Content_Types].xml") { it.write(contentTypes()) }
            zip.part("_rels/.rels") { it.write(rootRelationships()) }
            zip.part("xl/workbook.xml") { it.write(workbookPart()) }
            zip.part("xl/_rels/workbook.xml.rels") { it.write(workbookRelationships()) }
            zip.part("xl/styles.xml") { it.write(STYLES) }
            zip.part("xl/sharedStrings.xml") { it.write(sharedStringsPart()) }
            sheets.forEachIndexed { index, sheet ->
                zip.part("xl/worksheets/sheet${index + 1}.xml") { it.write(sheetPart(sheet)) }
            }
        }
    }

    private fun intern(value: String): Int = sharedStrings.getOrPut(value) { sharedStrings.size }

    private fun contentTypes(): String =
        buildString {
            append(XML_DECLARATION)
            append("<Types xmlns=\"$CONTENT_TYPES_NAMESPACE\">")
            append("<Default Extension=\"rels\" ContentType=\"$RELATIONSHIP_CONTENT_TYPE\"/>")
            append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
            append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"$WORKBOOK_CONTENT_TYPE\"/>")
            append("<Override PartName=\"/xl/styles.xml\" ContentType=\"$STYLES_CONTENT_TYPE\"/>")
            append("<Override PartName=\"/xl/sharedStrings.xml\" ContentType=\"$SHARED_STRINGS_CONTENT_TYPE\"/>")
            sheets.indices.forEach {
                append("<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"$SHEET_CONTENT_TYPE\"/>")
            }
            append("</Types>")
        }

    private fun rootRelationships(): String =
        XML_DECLARATION +
            "<Relationships xmlns=\"$PACKAGE_RELATIONSHIPS_NAMESPACE\">" +
            "<Relationship Id=\"rId1\" Type=\"$OFFICE_DOCUMENT_RELATIONSHIP\" Target=\"xl/workbook.xml\"/>" +
            "</Relationships>"

    private fun workbookPart(): String =
        buildString {
            append(XML_DECLARATION)
            append("<workbook xmlns=\"$SPREADSHEET_NAMESPACE\" xmlns:r=\"$OFFICE_RELATIONSHIPS_NAMESPACE\"><sheets>")
            sheets.forEachIndexed { index, sheet ->
                append("<sheet name=\"${escape(sheet.name)}\" sheetId=\"${index + 1}\" r:id=\"rId${index + 1}\"/>")
            }
            append("</sheets></workbook>")
        }

    private fun workbookRelationships(): String =
        buildString {
            append(XML_DECLARATION)
            append("<Relationships xmlns=\"$PACKAGE_RELATIONSHIPS_NAMESPACE\">")
            sheets.indices.forEach {
                append(
                    "<Relationship Id=\"rId${it + 1}\" Type=\"$WORKSHEET_RELATIONSHIP\" " +
                        "Target=\"worksheets/sheet${it + 1}.xml\"/>",
                )
            }
            // Styles and the string pool follow the sheets, so their ids depend on how many there are.
            append(
                "<Relationship Id=\"rId${sheets.size + 1}\" Type=\"$STYLES_RELATIONSHIP\" Target=\"styles.xml\"/>",
            )
            append(
                "<Relationship Id=\"rId${sheets.size + 2}\" Type=\"$SHARED_STRINGS_RELATIONSHIP\" " +
                    "Target=\"sharedStrings.xml\"/>",
            )
            append("</Relationships>")
        }

    private fun sharedStringsPart(): String =
        buildString {
            append(XML_DECLARATION)
            append(
                "<sst xmlns=\"$SPREADSHEET_NAMESPACE\" count=\"${sharedStrings.size}\" " +
                    "uniqueCount=\"${sharedStrings.size}\">",
            )
            // `xml:space="preserve"` or a note ending in a space comes back trimmed.
            sharedStrings.keys.forEach { append("<si><t xml:space=\"preserve\">${escape(it)}</t></si>") }
            append("</sst>")
        }

    private fun sheetPart(sheet: Sheet): String =
        buildString {
            append(XML_DECLARATION)
            append("<worksheet xmlns=\"$SPREADSHEET_NAMESPACE\">")
            if (sheet.columnWidths.isNotEmpty()) {
                append("<cols>")
                sheet.columnWidths.forEachIndexed { index, width ->
                    append("<col min=\"${index + 1}\" max=\"${index + 1}\" width=\"$width\" customWidth=\"1\"/>")
                }
                append("</cols>")
            }
            append("<sheetData>")
            sheet.rows.forEachIndexed { rowIndex, cells ->
                val rowNumber = rowIndex + 1
                append("<row r=\"$rowNumber\">")
                cells.forEachIndexed { columnIndex, cell ->
                    append(cellXml(columnLetter(columnIndex) + rowNumber, cell, rowIndex in sheet.headerRowIndices))
                }
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }

    private fun cellXml(
        reference: String,
        cell: Cell,
        header: Boolean,
    ): String =
        when (cell) {
            Cell.Blank -> ""
            is Cell.Text -> {
                val style = if (header) STYLE_HEADER else STYLE_DEFAULT
                "<c r=\"$reference\" s=\"$style\" t=\"s\"><v>${intern(cell.value)}</v></c>"
            }

            is Cell.Number -> "<c r=\"$reference\" s=\"$STYLE_MONEY\"><v>${cell.plain}</v></c>"
            is Cell.Date -> "<c r=\"$reference\" s=\"$STYLE_DATE\"><v>${serial(cell.value)}</v></c>"
        }

    private companion object {
        const val XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
        const val SPREADSHEET_NAMESPACE = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        const val CONTENT_TYPES_NAMESPACE = "http://schemas.openxmlformats.org/package/2006/content-types"
        const val PACKAGE_RELATIONSHIPS_NAMESPACE = "http://schemas.openxmlformats.org/package/2006/relationships"
        const val OFFICE_RELATIONSHIPS_NAMESPACE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val OFFICE_DOCUMENT_RELATIONSHIP = "$OFFICE_RELATIONSHIPS_NAMESPACE/officeDocument"
        const val WORKSHEET_RELATIONSHIP = "$OFFICE_RELATIONSHIPS_NAMESPACE/worksheet"
        const val STYLES_RELATIONSHIP = "$OFFICE_RELATIONSHIPS_NAMESPACE/styles"
        const val SHARED_STRINGS_RELATIONSHIP = "$OFFICE_RELATIONSHIPS_NAMESPACE/sharedStrings"
        const val RELATIONSHIP_CONTENT_TYPE = "application/vnd.openxmlformats-package.relationships+xml"
        const val SPREADSHEET_CONTENT_TYPE_PREFIX =
            "application/vnd.openxmlformats-officedocument.spreadsheetml"
        const val WORKBOOK_CONTENT_TYPE = "$SPREADSHEET_CONTENT_TYPE_PREFIX.sheet.main+xml"
        const val SHEET_CONTENT_TYPE = "$SPREADSHEET_CONTENT_TYPE_PREFIX.worksheet+xml"
        const val STYLES_CONTENT_TYPE = "$SPREADSHEET_CONTENT_TYPE_PREFIX.styles+xml"
        const val SHARED_STRINGS_CONTENT_TYPE = "$SPREADSHEET_CONTENT_TYPE_PREFIX.sharedStrings+xml"

        /** Indices into `cellXfs` in [STYLES], in the order they are declared there. */
        const val STYLE_DEFAULT = 0
        const val STYLE_HEADER = 1
        const val STYLE_MONEY = 2
        const val STYLE_DATE = 3

        /**
         * Four cell formats and nothing else: plain, bold, `#,##0.00` and `yyyy-mm-dd`.
         *
         * The empty `fonts`/`fills`/`borders` scaffolding is not optional — Excel refuses to open a
         * workbook whose `styleSheet` omits them, and it requires the second `gray125` fill even
         * though nothing in this file uses it.
         */
        val STYLES =
            XML_DECLARATION +
                "<styleSheet xmlns=\"$SPREADSHEET_NAMESPACE\">" +
                "<numFmts count=\"2\">" +
                "<numFmt numFmtId=\"164\" formatCode=\"#,##0.00\"/>" +
                "<numFmt numFmtId=\"165\" formatCode=\"yyyy\\-mm\\-dd\"/>" +
                "</numFmts>" +
                "<fonts count=\"2\">" +
                "<font><sz val=\"11\"/><name val=\"Calibri\"/></font>" +
                "<font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font>" +
                "</fonts>" +
                "<fills count=\"2\">" +
                "<fill><patternFill patternType=\"none\"/></fill>" +
                "<fill><patternFill patternType=\"gray125\"/></fill>" +
                "</fills>" +
                "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
                "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
                "<cellXfs count=\"4\">" +
                "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>" +
                "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/>" +
                "<xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/>" +
                "<xf numFmtId=\"165\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/>" +
                "</cellXfs>" +
                "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>" +
                "</styleSheet>"
    }
}

private fun ZipOutputStream.part(
    name: String,
    write: (OutputStream) -> Unit,
) {
    putNextEntry(ZipEntry(name))
    write(this)
    closeEntry()
}

private fun OutputStream.write(text: String) = write(text.toByteArray(Charsets.UTF_8))

/**
 * Excel's day number: days since 1899-12-30.
 *
 * Not 1900-01-01. The serial is offset by two because Lotus 1-2-3 treated 1900 as a leap year and
 * Excel kept the bug for compatibility; every spreadsheet reader in existence now expects it.
 */
private fun serial(date: LocalDate): Long = ChronoUnit.DAYS.between(EXCEL_EPOCH, date)

/**
 * XML text, with the five predefined entities escaped and anything XML cannot carry dropped.
 *
 * The dropping matters: XML 1.0 has no representation at all for most C0 control characters, not
 * even as a numeric reference, so a stray one in a merchant's note would produce a file no reader
 * can open. Tab, newline and carriage return are the three that are legal and they are kept.
 */
private fun escape(text: String): String =
    buildString(text.length) {
        for (character in text) {
            when {
                character == '&' -> append("&amp;")
                character == '<' -> append("&lt;")
                character == '>' -> append("&gt;")
                character == '"' -> append("&quot;")
                character == '\'' -> append("&apos;")
                character == '\t' || character == '\n' || character == '\r' -> append(character)
                character < ' ' -> Unit
                else -> append(character)
            }
        }
    }

/** `A`, `B`, … `Z`, `AA`. A khata export never reaches `AA`, but a wrong reference is unopenable. */
private fun columnLetter(index: Int): String {
    var remaining = index
    return buildString {
        do {
            insert(0, 'A' + remaining % ALPHABET)
            remaining = remaining / ALPHABET - 1
        } while (remaining >= 0)
    }
}

/**
 * A sheet name Excel will accept, and one that is unique in the workbook.
 *
 * Excel's rules, none of them negotiable: at most 31 characters, never blank, and none of
 * `: \ / ? * [ ]`. Two shops called the same thing get a numeric suffix rather than colliding —
 * a workbook with a duplicate sheet name does not open at all.
 */
private fun safeSheetName(
    name: String,
    taken: List<String>,
): String {
    val cleaned =
        name
            .replace(FORBIDDEN_SHEET_CHARACTERS, " ")
            .trim()
            .take(MAX_SHEET_NAME)
            .ifBlank { FALLBACK_SHEET_NAME }
    if (cleaned !in taken) return cleaned
    var suffix = 2
    while ("${cleaned.take(MAX_SHEET_NAME - SUFFIX_ROOM)} $suffix" in taken) suffix += 1
    return "${cleaned.take(MAX_SHEET_NAME - SUFFIX_ROOM)} $suffix"
}

private val EXCEL_EPOCH: LocalDate = LocalDate.of(1899, 12, 30)
private val FORBIDDEN_SHEET_CHARACTERS = Regex("""[:\\/?*\[\]]""")
private const val MAX_SHEET_NAME = 31
private const val SUFFIX_ROOM = 4
private const val FALLBACK_SHEET_NAME = "1"
private const val ALPHABET = 26
