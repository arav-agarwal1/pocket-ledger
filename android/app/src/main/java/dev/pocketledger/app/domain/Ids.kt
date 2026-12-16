package dev.pocketledger.app.domain

import java.util.UUID

/**
 * Invariant 4 and D4: *"Client generates all primary UUIDs. Server dedupes on them. Retries must
 * never duplicate."*
 *
 * Every `shop`, `customer`, `entry` and `photo` id in the app comes from here. It is generated on
 * the device, at the moment the merchant taps save, with no network involved — which is what lets
 * the whole ledger work offline and what makes `/sync/push` idempotent: the server keys dedupe on
 * this value, so pushing the same op three times leaves one row.
 *
 * D4 is blunt about why this matters more than it looks: duplicate entries destroy trust faster
 * than any other defect. A merchant who sees the same ₹500 twice stops believing the number at the
 * top of the screen, and that number is the product.
 */
fun newId(): String = UUID.randomUUID().toString()
