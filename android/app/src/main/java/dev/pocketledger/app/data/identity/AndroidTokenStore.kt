// androidx.security:security-crypto is deprecated as of 1.1.0 — Google shipped the stable release
// and the deprecation together, with no replacement in Jetpack. It still works and it is what
// decision I4 and SPEC.md §17 name, and decisions recorded as closed are not reopened mid-build.
// Suppressed at file scope because it is the file's whole subject. **Known open item:** this needs a decision before v1 ships, not after.
@file:Suppress("DEPRECATION")

package dev.pocketledger.app.data.identity

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.android.gms.auth.blockstore.BlockstoreClient
import com.google.android.gms.auth.blockstore.DeleteBytesRequest
import com.google.android.gms.auth.blockstore.RetrieveBytesRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TokenStore] over `EncryptedSharedPreferences` and Play Block Store.
 *
 * **Block Store writes are cloud-backed** — `setShouldBackupToCloud(true)`, deliberately. Device-local Block Store already survives an uninstall and reinstall, which
 * is this phase's completion test, but a factory reset wipes it and a new handset never had it,
 * and those two are the cases decision I4 picked Block Store to cover. The cloud copy is
 * end-to-end encrypted against the device's lock screen credential and readable only by an app
 * signing with the same key.
 *
 * **Every Block Store call is best-effort.** It needs Google Play services, which a cheap handset
 * or a bare emulator may not have, and the cloud copy needs a screen lock, which a merchant may
 * not have set. Neither is allowed to break bootstrap: a failure here degrades to
 * encrypted-prefs-only behaviour, which is a khata that does not survive the phone. It is never
 * an error the merchant sees.
 */
@Singleton
class AndroidTokenStore
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val blockStore: BlockstoreClient,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) : TokenStore {
        private val prefs: SharedPreferences by lazy { openPrefs() }

        override suspend fun resolve(): String? {
            local()?.let { return it }

            val backed = readFromBlockStore() ?: return null
            // §4.4 writes it back so the next cold start never leaves the handset.
            Log.i(TAG, "device token recovered from Block Store")
            writeLocal(backed)
            return backed
        }

        override fun local(): String? = prefs.getString(KEY_DEVICE_TOKEN, null)?.takeIf { it.isNotEmpty() }

        override suspend fun pendingOrCreate(): String =
            synchronized(pendingLock) {
                prefs.getString(KEY_PENDING_DEVICE_TOKEN, null)?.takeIf { it.isNotEmpty() }
                    ?: newPendingToken().also(::writePending)
            }

        override suspend fun promotePending(token: String): Boolean {
            val promoted =
                synchronized(pendingLock) {
                    if (prefs.getString(KEY_PENDING_DEVICE_TOKEN, null) != token) {
                        false
                    } else {
                        writePromoted(token)
                        true
                    }
                }
            if (promoted) writeToBlockStore(token)
            return promoted
        }

        override suspend fun save(token: String) {
            synchronized(pendingLock) {
                writePromoted(token)
            }
            writeToBlockStore(token)
        }

        override suspend fun backupIfMissing(token: String) {
            if (readFromBlockStore() != null) return
            writeToBlockStore(token)
        }

        // ApplySharedPref: commit, not apply, and deliberately. The value being written is a
        // credential that exists nowhere else on this device and cannot be reissued — the server
        // keeps only its sha256. A process death between apply() and the disk write costs the
        // merchant his account. Both call sites are already off the main thread.
        @SuppressLint("ApplySharedPref")
        override suspend fun clear() {
            prefs.edit(commit = true) {
                remove(KEY_DEVICE_TOKEN)
                remove(KEY_PENDING_DEVICE_TOKEN)
            }
            withContext(io) {
                runCatching {
                    val request = DeleteBytesRequest.Builder().setKeys(listOf(KEY_DEVICE_TOKEN)).build()
                    blockStore.deleteBytes(request).await()
                }.onFailure { Log.w(TAG, "Block Store delete failed; local copy is already gone", it) }
            }
        }

        @SuppressLint("ApplySharedPref")
        private fun writeLocal(token: String) {
            prefs.edit(commit = true) { putString(KEY_DEVICE_TOKEN, token) }
        }

        @SuppressLint("ApplySharedPref")
        private fun writePending(token: String) {
            prefs.edit(commit = true) { putString(KEY_PENDING_DEVICE_TOKEN, token) }
        }

        @SuppressLint("ApplySharedPref")
        private fun writePromoted(token: String) {
            prefs.edit(commit = true) {
                putString(KEY_DEVICE_TOKEN, token)
                remove(KEY_PENDING_DEVICE_TOKEN)
            }
        }

        private fun newPendingToken(): String {
            val bytes = ByteArray(DEVICE_TOKEN_BYTES)
            secureRandom.nextBytes(bytes)
            return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }

        private suspend fun readFromBlockStore(): String? =
            withContext(io) {
                runCatching {
                    val request = RetrieveBytesRequest.Builder().setKeys(listOf(KEY_DEVICE_TOKEN)).build()
                    blockStore
                        .retrieveBytes(request)
                        .await()
                        .blockstoreDataMap[KEY_DEVICE_TOKEN]
                        ?.bytes
                        ?.toString(Charsets.UTF_8)
                        ?.takeIf { it.isNotEmpty() }
                }.getOrElse {
                    Log.w(TAG, "Block Store unavailable on read", it)
                    null
                }
            }

        private suspend fun writeToBlockStore(token: String) {
            withContext(io) {
                logCloudBackupAvailability()
                runCatching {
                    // BlockStoreWrite is the only construction site, and it always sets
                    // shouldBackupToCloud. See that file for why it is not a parameter.
                    blockStore.storeBytes(BlockStoreWrite.request(KEY_DEVICE_TOKEN, token)).await()
                }.onFailure { Log.w(TAG, "Block Store unavailable on write; khata will not survive this phone", it) }
            }
        }

        /**
         * The docs recommend checking `isEndToEndEncryptionAvailable()` before relying on cloud
         * backup — it needs Android 9 or newer **and** a device screen lock.
         *
         * It is checked and logged, never branched on. Conditioning `shouldBackupToCloud` on it
         * would be the exact mistake [BlockStoreWrite] exists to prevent: a write with the flag off
         * deletes whatever cloud copy already exists, so a handset that temporarily loses its
         * screen lock would lose its off-device token permanently rather than just pausing backup.
         *
         * A `false` here is the signal that this merchant is outside the survival matrix — a known
         * open item.
         */
        private suspend fun logCloudBackupAvailability() {
            val available = runCatching { blockStore.isEndToEndEncryptionAvailable.await() }.getOrNull()
            when (available) {
                true -> Log.i(TAG, "cloud backup available; token will survive this device")
                false -> Log.w(TAG, "no end-to-end encryption (needs Android 9+ and a screen lock); token is device-local")
                null -> Log.w(TAG, "could not determine cloud backup availability")
            }
        }

        /**
         * A corrupt keystore entry makes `EncryptedSharedPreferences.create` throw, and it stays
         * thrown until the file and the master key are both gone. Wiping and retrying costs the token
         * on this device — which is already lost, since it cannot be decrypted — and recovers into the
         * §4.4 NO_TOKEN branch. A second failure is not survivable and is not caught: minting a fresh
         * account on every cold start would be worse than stopping.
         */
        private fun openPrefs(): SharedPreferences =
            runCatching { createEncryptedPrefs() }.getOrElse { first ->
                Log.e(TAG, "encrypted prefs unreadable; wiping and recreating", first)
                context.deleteSharedPreferences(PREFS_FILE)
                createEncryptedPrefs()
            }

        private fun createEncryptedPrefs(): SharedPreferences {
            val masterKey =
                MasterKey
                    .Builder(context, MasterKey.DEFAULT_MASTER_KEY_ALIAS)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
            return EncryptedSharedPreferences.create(
                context,
                PREFS_FILE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }

        private companion object {
            const val TAG = "TokenStore"
            const val PREFS_FILE = "ledger_identity"
            const val DEVICE_TOKEN_BYTES = 32

            /** §4.4 names this key. It is the same key in both stores, and it never changes. */
            const val KEY_DEVICE_TOKEN = "device_token"

            /** Local-first §4.2. Encrypted on-device only until the server confirms the link. */
            const val KEY_PENDING_DEVICE_TOKEN = "pending_device_token"

            val pendingLock = Any()
            val secureRandom = SecureRandom()
        }
    }
