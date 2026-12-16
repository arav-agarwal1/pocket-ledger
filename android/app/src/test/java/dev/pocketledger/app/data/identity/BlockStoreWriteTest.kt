package dev.pocketledger.app.data.identity

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Guards the one Block Store rule whose violation is silent and permanent.
 *
 * Per the Block Store documentation, a `storeBytes` call that leaves `shouldBackupToCloud` unset or
 * false **deletes this device's previously cloud-backed bytes on the next periodic sync**. So it is
 * not enough for the flag to be set on the write that matters — it has to be set on *every* write,
 * or an unrelated later one quietly revokes portability. Nothing fails, no exception is thrown, and
 * the merchant finds out when he sets up a new phone.
 *
 * [BlockStoreWrite] is the only construction site in the app precisely so this test covers all of
 * them. If a second one ever appears, this test keeps passing and is worthless — which is why the
 * flag is not a parameter anywhere.
 */
class BlockStoreWriteTest {
    @Test
    fun `a write is always cloud-backed`() {
        val request = BlockStoreWrite.request("device_token", "kQ8vJ3nR7pL2xW9z")

        assertTrue(request.shouldBackupToCloud(), "shouldBackupToCloud must never be false: a false write deletes the cloud copy")
    }

    @Test
    fun `the key and value round-trip`() {
        val request = BlockStoreWrite.request("device_token", "kQ8vJ3nR7pL2xW9z")

        assertEquals("device_token", request.key)
        assertArrayEquals("kQ8vJ3nR7pL2xW9z".toByteArray(Charsets.UTF_8), request.bytes)
    }
}
