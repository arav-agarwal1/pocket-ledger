package dev.pocketledger.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.repo.ExportFormat
import dev.pocketledger.app.data.repo.ExportRepository
import dev.pocketledger.app.data.repo.StatementRepository
import dev.pocketledger.app.domain.ExportBundle
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.platform.excel.ExportWorkbookWriter
import dev.pocketledger.app.platform.pdf.ExportRenderer
import dev.pocketledger.app.platform.pdf.PdfPages
import dev.pocketledger.app.platform.pdf.StatementRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.zip.ZipFile

/**
 * `docs/SPEC.md` §8 on a device — the one place `PdfDocument` and Android's resources are real.
 *
 * P13 puts the statement on the device precisely so no ledger data leaves the phone to be formatted,
 * which means the renderer can only be exercised where the platform is. The same run covers §8.3's
 * bundle: it is generated locally too, so its file, its shape
 * and its inclusion of `superseded` and `deleted` rows are all device-side facts.
 */
@RunWith(AndroidJUnit4::class)
class StatementAndExportTest : LedgerTestBase() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val statements
        get() =
            StatementRepository(
                shopDao = database.shopDao(),
                customerDao = database.customerDao(),
                entryDao = database.entryDao(),
                summaryRepository = summaries,
                shopRepository = shops,
                clock = clock,
            )

    private val exports
        get() =
            ExportRepository(
                context = context,
                accountDao = database.accountDao(),
                shopDao = database.shopDao(),
                customerDao = database.customerDao(),
                entryDao = database.entryDao(),
                pdf = ExportRenderer(context),
                workbook = ExportWorkbookWriter(context),
                clock = clock,
                io = Dispatchers.Unconfined,
            )

    /**
     * A khata with one of everything §19's full-restore line names: an opening balance, entries in
     * both directions, an edit (which supersedes) and a deletion.
     */
    private suspend fun seedKhata(): String {
        seedShop()
        database.accountDao().upsert(
            AccountEntity(
                id = ACCOUNT_ID,
                referralCode = "K7MPQ2",
                phoneE164 = "+919876504821",
                ownerName = "Suresh Sharma",
                createdAt = Instant.parse("2026-07-01T09:00:00Z"),
            ),
        )
        shops.rename(SHOP_ID, "Sharma Kirana Store", "Kanpur")
        // §8.1's shop summary is "the active shop"'s, and `seedShop` writes the row straight to the
        // DAO the way a mirror write does — so `app_state.active_shop_id` has to be set here.
        shops.setActiveShop(SHOP_ID)

        val customerId =
            customers.create(
                shopId = SHOP_ID,
                name = "Ramesh",
                phoneE164 = "+919812345678",
                openingBalancePaise = rupees(500),
                openingBalanceDate = today,
            )
        val given =
            entries.create(
                customerId = customerId,
                direction = Direction.GIVEN,
                amountPaise = rupees(300),
                entryDate = today,
                note = "5 kg atta",
                noteSource = null,
                kind = EntryKind.NORMAL,
            )!!
        val received =
            entries.create(
                customerId = customerId,
                direction = Direction.RECEIVED,
                amountPaise = rupees(200),
                entryDate = today,
                note = null,
                noteSource = null,
            )!!
        // §7.1's edit: supersedes `given` and inserts a replacement.
        entries.edit(
            entryId = given,
            direction = Direction.GIVEN,
            amountPaise = rupees(700),
            entryDate = today,
            note = "5 kg atta",
            noteSource = null,
        )
        entries.delete(received)
        return customerId
    }

    @Test
    fun a_customer_statement_renders_a_real_pdf() =
        runTest {
            val customerId = seedKhata()

            val statement = statements.customerStatement(customerId)!!
            val file = StatementRenderer(context).render(statement)

            assertTrue(file.exists())
            assertTrue(file.length() > 0)
            // The magic number, so this asserts a PDF rather than a file that happens to be named one.
            assertEquals(
                "%PDF",
                file
                    .readBytes()
                    .take(4)
                    .toByteArray()
                    .decodeToString(),
            )
            // §8.1: written to `cacheDir/statements/`, which is the directory `file_paths.xml`
            // grants and `PocketLedgerApplication` empties on start.
            assertTrue(file.parentFile?.name == "statements")
        }

    @Test
    fun the_statement_excludes_superseded_and_deleted_rows() =
        runTest {
            val customerId = seedKhata()

            val statement = statements.customerStatement(customerId)!!

            // Four rows on disk: opening balance, the superseded ₹300, its ₹700 replacement and
            // the deleted ₹200. §8.1 puts two of them on the page.
            assertEquals(rupees(500), statement.openingBalancePaise)
            assertEquals(1, statement.lines.size)
            assertEquals(rupees(700), statement.lines.single().amountPaise)
            // ₹500 + ₹700, with the superseded and deleted rows contributing nothing.
            assertEquals(rupees(1_200), statement.closingBalancePaise)
        }

    @Test
    fun a_shop_summary_renders_and_carries_the_customer_list() =
        runTest {
            seedKhata()

            val statement = statements.shopStatement(SummaryPeriod.MONTH)!!
            val file = StatementRenderer(context).render(statement)

            assertEquals("Sharma Kirana Store", statement.shopName)
            assertEquals(1, statement.customers.size)
            // §7.2: the two totals, never netted into one.
            assertEquals(rupees(1_200), statement.totals.receivablePaise)
            assertEquals(0L, statement.totals.payablePaise)
            assertTrue(file.length() > 0)
        }

    @Test
    fun the_export_bundle_is_written_and_holds_every_row() =
        runTest {
            seedKhata()

            val file = exports.writeExportFile()
            val bundle = Json.decodeFromString(ExportBundle.serializer(), file.readText())

            assertEquals(1, bundle.formatVersion)
            // The 2026-07-27 masking rule: the last four digits, never a composed mask.
            assertEquals("4821", bundle.account.phoneMasked)
            assertEquals("Suresh Sharma", bundle.account.ownerName)

            val customer =
                bundle.shops
                    .single()
                    .customers
                    .single()
            assertEquals("Ramesh", customer.name)
            // §8.3 is the merchant's *full record*: four rows — the opening balance, the ₹300 the
            // edit superseded, its ₹700 replacement, and the deleted ₹200 receipt. §8.1's statement
            // shares two of them; this is the opposite rule.
            assertEquals(4, customer.entries.size)
            assertTrue(customer.entries.any { it.status == "superseded" })
            assertTrue(customer.entries.any { it.status == "deleted" })
            assertTrue(customer.entries.any { it.kind == "opening_balance" })
            assertNotNull(bundle.exportedAt)
        }

    /**
     * The three formats are one export.
     *
     * §8.3 refused a second producer of this file because *"two producers of one format would
     * drift"*, and this is the assertion that holds the same line for the renderers: all three come
     * off one [ExportRepository.buildBundle], land in the one granted directory, and share a stem so
     * they sort together in the merchant's file manager.
     */
    @Test
    fun every_export_format_is_written_from_one_bundle_under_one_name() =
        runTest {
            seedKhata()

            val json = exports.writeExportFile(ExportFormat.JSON)
            val pdf = exports.writeExportFile(ExportFormat.PDF)
            val workbook = exports.writeExportFile(ExportFormat.EXCEL)

            for (file in listOf(json, pdf, workbook)) {
                assertTrue("${file.name} is empty", file.length() > 0)
                // `file_paths.xml` grants `exports/` and nothing above it.
                assertEquals("exports", file.parentFile?.name)
            }
            assertEquals(json.nameWithoutExtension, pdf.nameWithoutExtension)
            assertEquals(json.nameWithoutExtension, workbook.nameWithoutExtension)
            assertEquals(
                "%PDF",
                pdf
                    .readBytes()
                    .take(4)
                    .toByteArray()
                    .decodeToString(),
            )
        }

    /**
     * §8.3's *"full record, not a filtered view"*, held for the workbook too.
     *
     * The seeded khata has four rows against one customer and §8.1's statement shows two of them.
     * A spreadsheet that quietly dropped the corrected and removed rows would be a smaller record
     * than the JSON written beside it from the same bundle.
     */
    @Test
    fun the_workbook_carries_every_row_with_the_corrected_and_removed_ones_marked() =
        runTest {
            seedKhata()

            val file = exports.writeExportFile(ExportFormat.EXCEL)
            val parts = ZipFile(file).use { zip -> zip.entries().toList().map { it.name } }
            val sheet = ZipFile(file).use { it.readPart("xl/worksheets/sheet1.xml") }
            val strings = ZipFile(file).use { it.readPart("xl/sharedStrings.xml") }

            assertTrue("not an OOXML package: $parts", parts.contains("[Content_Types].xml"))
            // One header row plus the four rows §8.3 requires.
            assertEquals(5, "<row ".toRegex().findAll(sheet).count())
            assertTrue("the corrected row lost its remark", strings.contains("Corrected"))
            assertTrue("the removed row lost its remark", strings.contains("Removed"))
            // Money is a numeric cell in rupees, so the merchant's own SUM works: ₹700 and ₹500.
            assertTrue("amounts are not numeric cells: $sheet", sheet.contains("<v>700.00</v>"))
            assertTrue(sheet.contains("<v>500.00</v>"))
        }

    @Test
    fun the_export_pdf_opens_as_a_readable_document() =
        runTest {
            seedKhata()

            val file = exports.writeExportFile(ExportFormat.PDF)
            val pages = PdfPages.open(file)

            // The in-app viewer reads this file with the same platform renderer, so "it opens" is
            // the assertion that matters — a PDF this app cannot open is one WhatsApp cannot either.
            assertNotNull(pages)
            assertTrue(pages!!.pageCount >= 1)
            assertEquals(595, pages.pageSizes.first().width)
            assertEquals(842, pages.pageSizes.first().height)
            assertNotNull(pages.render(0, widthPx = 400))
            pages.close()
        }

    private fun ZipFile.readPart(name: String): String = getInputStream(getEntry(name)).reader(Charsets.UTF_8).readText()

    @Test
    fun the_export_survives_an_account_with_nothing_in_it() =
        runTest {
            seedShop()
            database.accountDao().upsert(AccountEntity(id = ACCOUNT_ID, referralCode = "K7MPQ2"))

            val bundle = exports.buildBundle()

            // A merchant who exports on his first day gets a file, not an error.
            assertEquals(1, bundle.shops.size)
            assertTrue(
                bundle.shops
                    .single()
                    .customers
                    .isEmpty(),
            )
            assertEquals(null, bundle.account.phoneMasked)
        }
}
