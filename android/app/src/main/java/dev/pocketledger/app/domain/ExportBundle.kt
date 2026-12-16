package dev.pocketledger.app.domain

import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/*
 * `docs/SPEC.md` §8.3's export bundle, field for field.
 *
 * **Generated on the device.** `GET /v1/account/export` is documented in §3.4 and deliberately not
 * implemented in v1 — §8.1 already made this call for the
 * statement PDF and every clause of it applies here: no server cost, works offline, and no ledger
 * data leaves the phone to be formatted. Invariant 12 is what makes it possible at all — the device
 * holds every row the server does, `superseded` and `deleted` ones included, so the local file is
 * the whole record rather than a filtered copy of it.
 *
 * §8.3: *"Includes `deleted` and `superseded` rows — this is the merchant's full record, not a
 * filtered view."* That is the opposite of §8.1's rule for the statement PDF, and deliberately so: a
 * statement is handed to a customer to settle an argument, and an export is the merchant's own copy
 * of everything.
 *
 * The property names are the wire contract from §8.3 and are pinned with `@SerialName` rather than
 * left to Kotlin's camelCase. `phone` on a customer is `phone`, not `phone_e164`, because that is
 * what §8.3 prints — a shape a merchant may hand to an accountant is not a shape to improve.
 */

@Serializable
data class ExportBundle(
    @SerialName("exported_at") val exportedAt: String,
    /**
     * §8.3's `"format_version": 1`. Bumped only when the shape changes, never per release.
     *
     * **Deliberately not a Kotlin default.** A property whose value equals its default is dropped
     * under `encodeDefaults = false`, which is how the rest of this app's serialisation is
     * configured — and a bundle missing the one field that says how to read it would be a file
     * nobody can safely parse in three years' time.
     */
    @SerialName("format_version") val formatVersion: Int,
    val account: ExportAccount,
    val shops: List<ExportShop>,
) {
    companion object {
        const val FORMAT_VERSION = 1
    }
}

@Serializable
data class ExportAccount(
    @SerialName("owner_name") val ownerName: String?,
    /**
     * The last four digits, and nothing else, which fixed the
     * same rule for the probe response and named this payload as the other site it governs.
     *
     * A composed mask like `+91 XXXXX X4821` would be server- or app-authored user-visible text
     * outside `strings.xml`; four digits are data, and whoever reads the file can format them.
     */
    @SerialName("phone_masked") val phoneMasked: String?,
    @SerialName("created_at") val createdAt: String?,
)

@Serializable
data class ExportShop(
    val id: String,
    val name: String,
    val city: String?,
    val customers: List<ExportCustomer>,
)

@Serializable
data class ExportCustomer(
    val id: String,
    val name: String,
    val phone: String?,
    val entries: List<ExportEntry>,
)

@Serializable
data class ExportEntry(
    val id: String,
    val direction: String,
    @SerialName("amount_paise") val amountPaise: Long,
    /** `yyyy-MM-dd`, never an instant — §14. */
    @SerialName("entry_date") val entryDate: String,
    val note: String?,
    val kind: String,
    val status: String,
)

/**
 * Builds §8.3's bundle from the rows on this device.
 *
 * Pure, so the shape is testable without a device — and the shape is the whole point of the file: it
 * is what a merchant is left holding if he deletes his khata, and §11.2's *"right to a copy"* is met
 * by it or by nothing.
 */
fun buildExportBundle(
    account: AccountEntity?,
    shops: List<ShopEntity>,
    customersByShop: Map<String, List<CustomerEntity>>,
    entriesByCustomer: Map<String, List<EntryEntity>>,
    exportedAt: Instant,
): ExportBundle =
    ExportBundle(
        // §14: a UTC instant, ISO-8601 with `Z`. `Instant.toString()` is exactly that.
        exportedAt = exportedAt.toString(),
        formatVersion = ExportBundle.FORMAT_VERSION,
        account =
            ExportAccount(
                ownerName = account?.ownerName,
                phoneMasked = account?.phoneE164?.takeLast(PHONE_MASK_DIGITS),
                createdAt = account?.createdAt?.toString(),
            ),
        shops =
            shops.map { shop ->
                ExportShop(
                    id = shop.id,
                    name = shop.name,
                    city = shop.city,
                    customers =
                        customersByShop[shop.id].orEmpty().map { customer ->
                            ExportCustomer(
                                id = customer.id,
                                name = customer.name,
                                phone = customer.phoneE164,
                                entries =
                                    entriesByCustomer[customer.id].orEmpty().map { entry ->
                                        ExportEntry(
                                            id = entry.id,
                                            direction = entry.direction.wire,
                                            amountPaise = entry.amountPaise,
                                            entryDate = entry.entryDate.toString(),
                                            note = entry.note,
                                            kind = entry.kind.wire,
                                            // Every status, unfiltered. This is the line that makes
                                            // the bundle a record rather than a view.
                                            status = entry.status.wire,
                                        )
                                    },
                            )
                        },
                )
            },
    )

/**
 * The stem every export file shares, whatever its format.
 *
 * One name for the JSON, the PDF and the workbook, because they are one export. A merchant who exports twice in a day overwrites his own earlier copy rather than
 * collecting `ledger (3).pdf` in his downloads, and the three formats sort together in a file
 * manager. The stem is not a `strings.xml` key on purpose: one fixed stem in every locale keeps
 * exports from different language settings named alike.
 */
fun exportFileStem(on: LocalDate): String = "ledger-${on.format(DateTimeFormatter.ISO_LOCAL_DATE)}"

/**
 * §8.3's rows for one customer, split the way both rendered formats need them.
 *
 * The split is here rather than in a renderer because it is a rule, not a layout: §7.5 allows at
 * most one *active* opening balance, so a superseded one is an ordinary corrected row and has to
 * stay in the table with its marker. Getting that wrong would present a figure the merchant replaced
 * as though it were still his starting position.
 */
data class ExportLedger(
    /** The one `active` opening balance, if the merchant set one. */
    val openingBalancePaise: Long?,
    /**
     * Every row, oldest first, nothing filtered — the opening balance included.
     *
     * This is what a flat table renders. Dropping a row here would make the spreadsheet a smaller
     * record than the JSON beside it, which is the drift the single-bundle design exists to prevent.
     */
    val allRows: List<ExportEntry>,
    /** [allRows] without the one lifted into [openingBalancePaise], for a table that shows it apart. */
    val rows: List<ExportEntry>,
    /** §7.2 over `active` rows only — the opening balance included. Positive is receivable. */
    val balancePaise: Long,
)

fun ExportCustomer.ledger(): ExportLedger {
    val opening =
        entries.firstOrNull {
            it.kind == EntryKind.OPENING_BALANCE.wire && it.status == RecordStatus.ACTIVE.wire
        }
    // The bundle carries no `client_created_at`, so the id breaks a same-day tie. It is arbitrary
    // but stable, which is what stops two exports of an unchanged khata from differing.
    val ordered = entries.sortedWith(compareBy({ it.entryDate }, { it.id }))
    return ExportLedger(
        openingBalancePaise = opening?.amountPaise,
        allRows = ordered,
        rows = ordered.filter { it !== opening },
        balancePaise =
            entries
                .filter { it.status == RecordStatus.ACTIVE.wire }
                .sumOf {
                    if (it.direction == Direction.GIVEN.wire) it.amountPaise else -it.amountPaise
                },
    )
}

/**
 * Whether this row is an opening balance — §7.5's `kind`, decoded from the wire value §8.3 prints.
 *
 * The bundle is the serialised shape, so its `kind` is a string; going back through [EntryKind]
 * rather than comparing a literal is what keeps a rename in the enum from silently un-marking every
 * opening balance in the export.
 */
fun ExportEntry.isOpeningBalance(): Boolean = kind == EntryKind.OPENING_BALANCE.wire

private const val PHONE_MASK_DIGITS = 4
