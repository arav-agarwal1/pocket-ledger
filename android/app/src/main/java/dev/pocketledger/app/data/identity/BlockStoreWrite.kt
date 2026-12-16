package dev.pocketledger.app.data.identity

import com.google.android.gms.auth.blockstore.StoreBytesData

/**
 * The **only** place a Block Store write is constructed.
 *
 * This exists as a separate object rather than an inline builder call because of one rule in the
 * Block Store documentation that is easy to violate and silent when violated: if a `storeBytes`
 * call leaves `shouldBackupToCloud` unset or false, this device's previously cloud-backed bytes
 * are **deleted on the next periodic sync**. A single inconsistent write therefore destroys
 * portability for that handset — decision I4's entire reason for choosing Block Store — and
 * nothing surfaces until a merchant sets up a new phone and finds his khata gone.
 *
 * So the flag is not a parameter. There is no way to call this and get it wrong, and
 * [AndroidTokenStore] has no other route to `storeBytes`.
 */
internal object BlockStoreWrite {
    fun request(
        key: String,
        value: String,
    ): StoreBytesData =
        StoreBytesData
            .Builder()
            .setKey(key)
            .setBytes(value.toByteArray(Charsets.UTF_8))
            .setShouldBackupToCloud(true)
            .build()
}
