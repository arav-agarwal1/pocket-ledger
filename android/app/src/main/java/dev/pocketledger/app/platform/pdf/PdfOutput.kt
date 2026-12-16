package dev.pocketledger.app.platform.pdf

import android.content.Context
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.graphics.toArgb
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/*
 * What both PDF renderers need and neither owns — where the file lands, what it is called, and the
 * two data-to-ink rules (§14's date format, P6's direction colours) that have to agree between
 * `docs/SPEC.md` §8.1's statement and §8.3's export.
 *
 * These were private to `StatementRenderer` until the export needed the same answers. Copying them
 * would be two places for "green is receivable" to drift apart.
 */

/** Writes a finished document under `cacheDir/<directory>/`, which is emptied on every app start. */
internal fun writePdf(
    context: Context,
    document: PdfDocument,
    directory: String,
    name: String,
): File {
    val target = File(context.cacheDir, directory).apply { mkdirs() }
    val file = File(target, name)
    file.outputStream().use { document.writeTo(it) }
    document.close()
    return file
}

/**
 * The file name a merchant sees in the share sheet.
 *
 * His own shop or customer name plus the date, and no English word — a file name is not a
 * `strings.xml` key, but a literal here would still be untranslated text on his screen. Characters a
 * filesystem or a share target could choke on are replaced rather than dropped, so two customers
 * never collapse onto one name.
 */
internal fun exportFileName(
    context: Context,
    subject: String,
    on: LocalDate,
    extension: String,
): String {
    val safe =
        subject
            .ifBlank { context.getString(R.string.app_name) }
            .replace(UNSAFE_FILE_CHARACTERS, "-")
            .take(MAX_NAME_LENGTH)
    return "$safe-${on.format(DateTimeFormatter.ISO_LOCAL_DATE)}.$extension"
}

/** §14's `d MMM`, with the year only when it is not the current one. */
internal fun dateText(date: LocalDate): String {
    val pattern = if (date.year == LocalDate.now().year) DAY_MONTH else DAY_MONTH_YEAR
    return date.format(pattern)
}

/** P6, in one place: green is receivable, red is payable, and settled is neither. */
internal fun balanceArgb(balancePaise: Long): Int =
    when {
        balancePaise > 0 -> ValueIncome.toArgb()
        balancePaise < 0 -> ValueLoss.toArgb()
        else -> TextMuted.toArgb()
    }

private const val MAX_NAME_LENGTH = 40
private val UNSAFE_FILE_CHARACTERS = Regex("""[^\p{L}\p{N} _-]""")

/**
 * §14's `d MMM`. Written as a pattern rather than taken from `DateUtils` because this runs off the
 * main thread with no `Context` locale switching, and because a PDF has no `TextView` to hand the
 * platform. The month name still localises: `DateTimeFormatter` resolves `MMM` against the JVM
 * default locale, which `LocaleApplier` sets.
 */
private val DAY_MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM")
private val DAY_MONTH_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")
