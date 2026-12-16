package dev.pocketledger.app.platform.pdf

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.domain.CustomerStatement
import dev.pocketledger.app.domain.PeriodSummary
import dev.pocketledger.app.domain.ShopStatement
import dev.pocketledger.app.domain.ShopStatementLine
import dev.pocketledger.app.domain.ShopTotals
import dev.pocketledger.app.domain.StatementLine
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.model.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.Locale

/** A4, Note-column, pagination and Devanagari rendering checks against real Android PDF output. */
@RunWith(AndroidJUnit4::class)
class StatementRendererLayoutTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val on = LocalDate.of(2026, 7, 29)

    /**
     * §8.1's header order: the shop leads, the customer follows.
     *
     * Pixels cannot read text, so the shop name is deliberately far longer than the customer line
     * and the assertion is on how far the ink reaches. Under the old order — customer name in the
     * heading, shop name in a muted line beneath it — the short line would be on top and the long
     * one below, and both halves of this test would fail.
     */
    @Test
    fun customerPdfLeadsWithTheShopNameAndPutsTheCustomerUnderIt() {
        val statement =
            CustomerStatement(
                // Long enough to be clipped at the content width, so "the heading is the wide line"
                // is a fact about the layout and not about how many glyphs this name happens to have.
                shopName = "शर्मा किराना जनरल स्टोर एंड प्रोविजन भंडार कानपुर शाखा नंबर दो",
                shopCity = "कानपुर",
                customerName = "रमेश",
                customerPhoneE164 = "+919812345678",
                openingBalancePaise = null,
                lines = listOf(StatementLine(date = on, note = "आटा", direction = Direction.GIVEN, amountPaise = 25_000)),
                closingBalancePaise = 25_000,
                generatedOn = on,
            )

        val file = StatementRenderer(context.forLanguage("hi")).render(statement)
        withPdf(file) { pdf ->
            pdf.openPage(0).use { page ->
                val bitmap = page.renderAtDoubleSize()
                // The heading, at the very top of the sheet, runs well past the width the customer
                // line ever reaches.
                assertTrue("shop name is not the heading", bitmap.hasInk(35, HEADING_TOP, 300, HEADING_BOTTOM))
                assertTrue("shop name is not the long line", bitmap.hasInk(300, HEADING_TOP, 500, HEADING_BOTTOM))
                // City on the left of the meta line, generation date right-aligned against the margin.
                assertTrue("city is missing", bitmap.hasInk(35, META_TOP, 200, META_BOTTOM))
                assertTrue("date stamp is missing", bitmap.hasInk(480, META_TOP, 560, META_BOTTOM))
                // The customer sits below both, and is the short line.
                assertTrue("customer name is missing", bitmap.hasInk(35, CUSTOMER_TOP, 200, CUSTOMER_BOTTOM))
                assertFalse(
                    "the customer line runs as wide as the shop heading",
                    bitmap.hasInk(300, CUSTOMER_TOP, 500, CUSTOMER_BOTTOM),
                )
            }
        }
    }

    @Test
    fun customerPdfDrawsDateNoteDirectionAndAmountAndRepeatsHeadersAcrossA4Pages() {
        val statement =
            CustomerStatement(
                shopName = "शर्मा किराना",
                shopCity = "कानपुर",
                customerName = "रमेश",
                customerPhoneE164 = null,
                openingBalancePaise = null,
                lines =
                    (1..90).map { index ->
                        StatementLine(
                            date = on,
                            note = "5 किलो आटा — पुराना हिसाब $index",
                            direction = if (index % 2 == 0) Direction.RECEIVED else Direction.GIVEN,
                            amountPaise = index * 10_000L,
                        )
                    },
                closingBalancePaise = 10_000,
                generatedOn = on,
            )

        val file = StatementRenderer(context.forLanguage("hi")).render(statement)
        withPdf(file) { pdf ->
            assertTrue(pdf.pageCount >= 3)
            pdf.openPage(0).use { page ->
                assertA4(page)
                val bitmap = page.renderAtDoubleSize()
                // First entry baseline is 178 pt, below the shop heading, the city/date line and the
                // customer subheading. Each required field owns a separate column.
                assertTrue("date column is blank", bitmap.hasInk(35, 166, 120, 188))
                assertTrue("Devanagari note value is blank", bitmap.hasInk(125, 166, 360, 188))
                assertTrue("given amount column is blank", bitmap.hasInk(370, 166, 445, 188))
                // Header baselines are above the first row and identify both direction columns.
                assertTrue("given header is blank", bitmap.hasInk(390, 148, 445, 164))
                assertTrue("got header is blank", bitmap.hasInk(500, 148, 560, 164))
            }

            for (index in 1 until pdf.pageCount) {
                pdf.openPage(index).use { page ->
                    assertA4(page)
                    val bitmap = page.renderAtDoubleSize()
                    // Continuation headers are drawn at 60 pt, including the Hindi Note heading.
                    assertTrue("page ${index + 1} lost the Note header", bitmap.hasInk(125, 45, 220, 65))
                }
            }
        }
    }

    @Test
    fun shopSummaryKeepsA4SizeWhenTheCustomerListPaginates() {
        val statement =
            ShopStatement(
                shopName = "Sharma Kirana",
                shopCity = "Kanpur",
                period = SummaryPeriod.MONTH,
                summary = PeriodSummary(givenPaise = 500_000, receivedPaise = 200_000, averageRepaymentDays = 6),
                totals = ShopTotals(receivablePaise = 500_000, payablePaise = 200_000),
                customers =
                    (1..100).map { index ->
                        ShopStatementLine(
                            customerName = "Customer $index",
                            balancePaise = if (index % 2 == 0) -10_000 else 20_000,
                        )
                    },
                generatedOn = on,
            )

        val file = StatementRenderer(context.forLanguage("en")).render(statement)
        withPdf(file) { pdf ->
            assertTrue(pdf.pageCount >= 3)
            repeat(pdf.pageCount) { index ->
                pdf.openPage(index).use(::assertA4)
            }
        }
    }

    private fun assertA4(page: PdfRenderer.Page) {
        assertEquals(595, page.width)
        assertEquals(842, page.height)
    }

    private fun PdfRenderer.Page.renderAtDoubleSize(): Bitmap {
        val bitmap = Bitmap.createBitmap(width * SCALE.toInt(), height * SCALE.toInt(), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        render(bitmap, null, Matrix().apply { setScale(SCALE, SCALE) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
    }

    private fun Bitmap.hasInk(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Boolean {
        var pixels = 0
        for (y in (top * SCALE).toInt() until (bottom * SCALE).toInt()) {
            for (x in (left * SCALE).toInt() until (right * SCALE).toInt()) {
                val color = getPixel(x, y)
                if (Color.red(color) < INK_THRESHOLD || Color.green(color) < INK_THRESHOLD || Color.blue(color) < INK_THRESHOLD) {
                    pixels++
                    if (pixels >= MINIMUM_INK_PIXELS) return true
                }
            }
        }
        return false
    }

    private fun withPdf(
        file: File,
        block: (PdfRenderer) -> Unit,
    ) {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use(block)
        }
    }

    private fun Context.forLanguage(tag: String): Context {
        val configuration = Configuration(resources.configuration)
        configuration.setLocales(LocaleList(Locale.forLanguageTag(tag)))
        return createConfigurationContext(configuration)
    }

    private companion object {
        const val SCALE = 2f
        const val INK_THRESHOLD = 245
        const val MINIMUM_INK_PIXELS = 12

        /*
         * The three header baselines, in PostScript points, as `Sheet` advances its cursor:
         * 60 for the heading, 90 for the city/date line, 124 for the customer subheading. Each band
         * is the text box around its baseline, comfortably clear of the lines either side of it.
         */
        const val HEADING_TOP = 44
        const val HEADING_BOTTOM = 63
        const val META_TOP = 78
        const val META_BOTTOM = 93
        const val CUSTOMER_TOP = 110
        const val CUSTOMER_BOTTOM = 127
    }
}
