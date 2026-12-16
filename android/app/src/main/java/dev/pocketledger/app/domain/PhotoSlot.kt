package dev.pocketledger.app.domain

/**
 * `docs/SPEC.md` §9's four slots and their limits.
 *
 * > Slots and limits: `owner` max 1 per account; `nameboard`, `inside`, `inventory` max 2 each per
 * > shop.
 *
 * The scope difference is not cosmetic. [OWNER] is a photograph of the merchant and hangs off the
 * account, which is why §2 makes `photo.shop_id` nullable; the other three are photographs of a shop
 * and are counted per shop, so a merchant with two shops gets two of each rather than two in total.
 * The server enforces both and so does the app — the app so the merchant is told before he spends
 * data on an upload that will be refused, the server because a limit only the client enforces is not
 * a limit.
 */
enum class PhotoSlot(
    val wire: String,
    val limit: Int,
    val scope: PhotoScope,
) {
    OWNER("owner", limit = 1, scope = PhotoScope.ACCOUNT),
    NAMEBOARD("nameboard", limit = 2, scope = PhotoScope.SHOP),
    INSIDE("inside", limit = 2, scope = PhotoScope.SHOP),
    INVENTORY("inventory", limit = 2, scope = PhotoScope.SHOP),
    ;

    companion object {
        /** The three §9 puts on a shop, in the order `settings_shop_photos` lists them. */
        val SHOP_SLOTS = listOf(NAMEBOARD, INSIDE, INVENTORY)

        fun fromWire(wire: String): PhotoSlot? = entries.firstOrNull { it.wire == wire }
    }
}

enum class PhotoScope {
    /** One per account, no shop. */
    ACCOUNT,

    /** Per shop, so two shops hold two sets. */
    SHOP,
}
