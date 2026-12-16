package dev.pocketledger.app.platform.pdf

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.icu.text.BreakIterator
import androidx.compose.ui.graphics.toArgb
import dev.pocketledger.app.ui.theme.Neutral300
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** The date a sheet was produced. §14: a bare calendar date, never an instant. */
internal fun isoDate(on: LocalDate): String = on.format(DateTimeFormatter.ISO_LOCAL_DATE)

/**
 * One A4 sheet at a time, with a cursor that starts a new page when it runs out of room.
 *
 * A4 at 72 dpi — `PdfDocument`'s unit is the PostScript point, so 595 × 842 is the page every
 * printer and every PDF viewer in India will treat as A4 without scaling.
 *
 * Shared by both documents this app draws: `docs/SPEC.md` §8.1's statements and §8.3's khata export.
 * They are the same object on paper — a ledger with a date, a note and two money columns — and the
 * one thing that differs between them is whether a row can carry a status, which is what
 * [LedgerColumns] holds. Two copies of the pagination and the Devanagari clipping would be two
 * places for the same bug.
 *
 * **Nothing here holds a word of copy.** Every string reaching these methods was resolved from
 * `strings.xml` by the renderer above (invariant 11).
 */
internal class Sheet(
    private val document: PdfDocument,
    private val columns: LedgerColumns = LedgerColumns.STATEMENT,
) {
    private var pageNumber = 0
    private var page: PdfDocument.Page = newPage()
    private var canvas: Canvas = page.canvas
    private var y = MARGIN + LINE_HEIGHT

    private val body =
        Paint().apply {
            isAntiAlias = true
            textSize = BODY_SIZE
            color = TextPrimary.toArgb()
        }
    private val bold =
        Paint(body).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val muted = Paint(body).apply { color = TextMuted.toArgb() }
    private val small = Paint(muted).apply { textSize = SMALL_SIZE }
    private val rulePaint =
        Paint().apply {
            color = Neutral300.toArgb()
            strokeWidth = 1f
        }

    /**
     * The page's own title.
     *
     * Blank is skipped rather than drawn: a shop with no name yet would otherwise reserve a line of
     * whitespace where the merchant expects to see himself.
     */
    fun heading(text: String) {
        if (text.isBlank()) return
        ensureRoom()
        val paint = Paint(bold).apply { textSize = HEADING_SIZE }
        canvas.drawText(clip(text, paint, columns.contentWidth), MARGIN, y, paint)
        y += LINE_HEIGHT * 1.5f
    }

    /** A section title — one shop inside the export, or the customer inside his statement. */
    fun subheading(text: String) {
        if (text.isBlank()) return
        ensureRoom()
        val paint = Paint(bold).apply { textSize = SUBHEADING_SIZE }
        canvas.drawText(clip(text, paint, columns.contentWidth), MARGIN, y, paint)
        y += LINE_HEIGHT * 1.2f
    }

    /**
     * Two independent muted facts on one line, the second one right-aligned.
     *
     * Two draws rather than one joined string: `docs/CONVENTIONS.md` forbids composing a sentence by
     * concatenation, and a shop's city and the date a sheet was produced have nothing to do with
     * each other beyond sharing a line.
     */
    fun metaLine(
        left: String?,
        right: String? = null,
    ) {
        if (left.isNullOrBlank() && right.isNullOrBlank()) return
        ensureRoom()
        left?.takeIf { it.isNotBlank() }?.let {
            canvas.drawText(clip(it, muted, columns.contentWidth * META_LEFT_SHARE), MARGIN, y, muted)
        }
        right?.takeIf { it.isNotBlank() }?.let {
            canvas.drawText(it, PAGE_WIDTH - MARGIN - muted.measureText(it), y, muted)
        }
        y += LINE_HEIGHT
    }

    fun subtle(text: String) {
        ensureRoom()
        canvas.drawText(clip(text, muted, columns.contentWidth), MARGIN, y, muted)
        y += LINE_HEIGHT
    }

    /** One customer's name with his number beside it — the export's per-customer band. */
    fun customerHeading(
        name: String,
        trailing: String?,
    ) {
        ensureRoom()
        canvas.drawText(clip(name, bold, columns.nameWidth), MARGIN, y, bold)
        trailing?.takeIf { it.isNotBlank() }?.let {
            canvas.drawText(it, PAGE_WIDTH - MARGIN - muted.measureText(it), y, muted)
        }
        y += LINE_HEIGHT
    }

    private var entryHeaders: EntryHeaders? = null

    /** The table's header row, repeated whenever an entry continues on a new A4 page. */
    fun columnHeaders(
        date: String,
        note: String,
        gave: String,
        got: String,
        status: String? = null,
    ) {
        ensureRoom()
        entryHeaders = EntryHeaders(date = date, note = note, gave = gave, got = got, status = status)
        drawEntryHeaders(entryHeaders!!)
    }

    /**
     * One ledger row.
     *
     * [status] is the export's column and is null for a statement — §8.1 excludes the rows it would
     * label, and §8.3 requires them. The marker is drawn muted and small because it qualifies the
     * row rather than competing with the amount on it.
     */
    fun entryRow(
        date: String,
        note: String?,
        amount: String,
        given: Boolean,
        status: String? = null,
    ) {
        ensureRoom(repeatEntryHeaders = true)
        canvas.drawText(date, MARGIN, y, body)
        note?.let {
            canvas.drawText(clip(it, muted, columns.noteWidth), MARGIN + NOTE_OFFSET, y, muted)
        }
        // P6: the direction is the column the amount sits in *and* its colour, so the page reads
        // the same way the app does without a label per row.
        val paint = Paint(body).apply { color = if (given) ValueIncome.toArgb() else ValueLoss.toArgb() }
        val x = if (given) columns.gave else columns.got
        canvas.drawText(amount, x - paint.measureText(amount), y, paint)
        status?.takeIf { columns.status != null }?.let {
            canvas.drawText(clip(it, small, columns.statusWidth), columns.status!!, y, small)
        }
        y += LINE_HEIGHT
    }

    fun customerRow(
        name: String,
        label: String,
        amount: String,
        color: Int,
    ) {
        ensureRoom()
        canvas.drawText(clip(name, body, columns.nameWidth), MARGIN, y, body)
        canvas.drawText(label, COLUMN_LABEL, y, muted)
        val paint = Paint(body).apply { this.color = color }
        canvas.drawText(amount, columns.got - paint.measureText(amount), y, paint)
        y += LINE_HEIGHT
    }

    fun row(
        left: String,
        right: String,
        rightColor: Int = TextPrimary.toArgb(),
        bold: Boolean = false,
        large: Boolean = false,
    ) {
        ensureRoom()
        val leftPaint = if (bold) this.bold else body
        val rightPaint =
            Paint(leftPaint).apply {
                color = rightColor
                if (large) textSize = HEADING_SIZE
            }
        canvas.drawText(left, MARGIN, y, leftPaint)
        canvas.drawText(right, columns.got - rightPaint.measureText(right), y, rightPaint)
        y += if (large) LINE_HEIGHT * 1.4f else LINE_HEIGHT
    }

    fun rule() {
        ensureRoom()
        canvas.drawLine(MARGIN, y - LINE_HEIGHT * 0.4f, PAGE_WIDTH - MARGIN, y - LINE_HEIGHT * 0.4f, rulePaint)
        y += LINE_HEIGHT * 0.4f
    }

    fun gap() {
        y += LINE_HEIGHT * 0.7f
    }

    fun finish() {
        document.finishPage(page)
    }

    private fun ensureRoom(repeatEntryHeaders: Boolean = false) {
        if (y <= PAGE_HEIGHT - MARGIN) return
        document.finishPage(page)
        page = newPage()
        canvas = page.canvas
        y = MARGIN + LINE_HEIGHT
        if (repeatEntryHeaders) entryHeaders?.let(::drawEntryHeaders)
    }

    private fun drawEntryHeaders(headers: EntryHeaders) {
        canvas.drawText(headers.date, MARGIN, y, muted)
        canvas.drawText(headers.note, MARGIN + NOTE_OFFSET, y, muted)
        canvas.drawText(headers.gave, columns.gave - muted.measureText(headers.gave), y, muted)
        canvas.drawText(headers.got, columns.got - muted.measureText(headers.got), y, muted)
        headers.status?.takeIf { columns.status != null }?.let {
            canvas.drawText(clip(it, small, columns.statusWidth), columns.status!!, y, small)
        }
        y += LINE_HEIGHT * 0.4f
        canvas.drawLine(MARGIN, y - LINE_HEIGHT * 0.4f, PAGE_WIDTH - MARGIN, y - LINE_HEIGHT * 0.4f, rulePaint)
        y += LINE_HEIGHT * 0.4f
    }

    private fun newPage(): PdfDocument.Page {
        pageNumber += 1
        return document.startPage(
            PdfDocument.PageInfo.Builder(PAGE_WIDTH.toInt(), PAGE_HEIGHT.toInt(), pageNumber).create(),
        )
    }

    /**
     * Truncates to fit rather than overlapping the column to its right.
     *
     * ICU character boundaries keep a Devanagari consonant/matra cluster together. Removing one
     * UTF-16 code unit at a time can leave a detached vowel sign or half-consonant in a Hindi note.
     */
    private fun clip(
        text: String,
        paint: Paint,
        width: Float,
    ): String {
        if (paint.measureText(text) <= width) return text
        val boundaries =
            BreakIterator.getCharacterInstance().apply {
                setText(text)
            }
        var end = boundaries.last()
        do {
            end = boundaries.preceding(end)
        } while (end != BreakIterator.DONE && paint.measureText(text.substring(0, end) + ELLIPSIS) > width)
        return if (end == BreakIterator.DONE) ELLIPSIS else text.substring(0, end) + ELLIPSIS
    }

    private data class EntryHeaders(
        val date: String,
        val note: String,
        val gave: String,
        val got: String,
        val status: String?,
    )

    internal companion object {
        /** A4 in PostScript points, which is `PdfDocument`'s unit. */
        const val PAGE_WIDTH = 595f
        const val PAGE_HEIGHT = 842f
        const val MARGIN = 40f
        const val LINE_HEIGHT = 20f
        const val BODY_SIZE = 11f
        const val SMALL_SIZE = 8.5f
        const val HEADING_SIZE = 16f
        const val SUBHEADING_SIZE = 13f
        const val NOTE_OFFSET = 90f
        const val COLUMN_LABEL = 330f
        const val ELLIPSIS = "…"
        const val META_LEFT_SHARE = 0.6f
    }
}

/**
 * Where the money columns sit, and whether there is a status column to the right of them.
 *
 * The statement and the export are the same table with one difference: §8.1 excludes `superseded`
 * and `deleted` rows, so a statement has nothing to label and gives the full width to the amounts;
 * §8.3 requires those rows, so the export borrows 75pt from the right for a marker. Holding the
 * geometry in a value rather than branching inside [Sheet] keeps the statement's numbers exactly
 * what they were before the export existed.
 */
internal data class LedgerColumns(
    /** Right edge of the "gave" column. */
    val gave: Float,
    /** Right edge of the "got" column, and of every total on the sheet. */
    val got: Float,
    /** Left edge of the status column, or null where the document has none. */
    val status: Float?,
    val noteWidth: Float,
    val nameWidth: Float,
) {
    val contentWidth: Float get() = Sheet.PAGE_WIDTH - Sheet.MARGIN * 2

    val statusWidth: Float get() = status?.let { Sheet.PAGE_WIDTH - Sheet.MARGIN - it } ?: 0f

    internal companion object {
        /** §8.1's layout, unchanged — no status column, because no row on the page can have one. */
        val STATEMENT =
            LedgerColumns(gave = 440f, got = 555f, status = null, noteWidth = 230f, nameWidth = 260f)

        /** §8.3's layout: the two money columns pulled left to make room for the marker. */
        val EXPORT =
            LedgerColumns(gave = 380f, got = 480f, status = 490f, noteWidth = 180f, nameWidth = 260f)
    }
}
