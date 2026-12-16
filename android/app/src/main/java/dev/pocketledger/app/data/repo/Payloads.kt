package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.local.outbox.UpsertCustomerPayload
import dev.pocketledger.app.data.local.outbox.UpsertEntryPayload
import dev.pocketledger.app.data.local.outbox.UpsertShopPayload
import java.time.Instant

/*
 * The one place a local row becomes an `upsert_*` op.
 *
 * More than one caller builds each of these. Entries come from [CustomerRepository] for the opening
 * balance that arrives with a new customer and from [EntryRepository] for everything else; and from
 * phase 4, §6's orphan repair rebuilds any of the three from the local row when the server says it
 * never saw the parent. All of them must produce the identical payload.
 *
 * A second copy of one of these mappings is how a field starts being sent by one path and not the
 * other, which the server has no way to detect: `upsert_*` is idempotent on `id`, so a payload
 * missing a `note` looks exactly like a merchant who never wrote one.
 */

internal fun EntryEntity.toUpsertPayload(clientTs: Instant) =
    UpsertEntryPayload(
        id = id,
        clientTs = clientTs.toString(),
        customerId = customerId,
        // Denormalised for §2's indexes, and asserted by the server against the customer's shop (§6).
        shopId = shopId,
        direction = direction.wire,
        amountPaise = amountPaise,
        // `yyyy-MM-dd`, never an instant (§14).
        entryDate = entryDate.toString(),
        note = note,
        noteSource = noteSource?.wire,
        kind = kind.wire,
        supersedesId = supersedesId,
    )

internal fun CustomerEntity.toUpsertPayload(clientTs: Instant) =
    UpsertCustomerPayload(
        id = id,
        clientTs = clientTs.toString(),
        shopId = shopId,
        name = name,
        phoneE164 = phoneE164,
        status = status.wire,
    )

internal fun ShopEntity.toUpsertPayload(clientTs: Instant) =
    UpsertShopPayload(
        id = id,
        clientTs = clientTs.toString(),
        name = name,
        city = city,
        status = status.wire,
    )
