package dev.pocketledger.app.platform.photo

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a photo's bytes live on this device — `docs/SPEC.md` §9.
 *
 * Two directories, and the difference between them is the whole of §9's upload lifecycle:
 *
 * - [pending] is §9's `filesDir/pending_photos/`, holding bytes that have not reached the server.
 *   A file here is the **only** copy of that photograph, which is why the upload deletes it only
 *   once the server confirms.
 * - [cached] holds photographs the server already has — either uploaded from here or fetched by
 *   §9's lazy restore. A file here is disposable; losing it costs one download.
 *
 * A class of its own rather than two private helpers on `PhotoRepository`, because the identity
 * change has to be able to empty both without depending on the repository — `PhotoRepository` reads
 * the account, and the account's own repository is what clears the mirror.
 *
 * Both sit under `filesDir`, never `cacheDir`: the platform empties `cacheDir` under storage
 * pressure without asking, and a pending photo is a merchant's write that has not synced yet.
 */
interface PhotoFiles {
    fun pending(photoId: String): File

    fun cached(photoId: String): File

    fun deleteAll()
}

/**
 * The real thing, under `filesDir`.
 *
 * An interface above it for the same reason `TokenStore` has one (phase 2): everything that reads or
 * writes a photo's bytes is otherwise untestable off a device, and what is worth testing — which
 * file the upload reads, whether the staged copy survives a failure — has nothing to do with Android.
 */
@Singleton
class AndroidPhotoFiles
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : PhotoFiles {
        override fun pending(photoId: String): File = File(pendingDirectory(), photoId)

        override fun cached(photoId: String): File = File(cacheDirectory(), photoId)

        fun pendingDirectory(): File = File(context.filesDir, PENDING_DIRECTORY).apply { mkdirs() }

        fun cacheDirectory(): File = File(context.filesDir, PHOTOS_DIRECTORY).apply { mkdirs() }

        /**
         * Empties both, for §4.4's identity change.
         *
         * Clearing a mirror is not a hard delete (the 2026-07-27 entry) and this is the same
         * reasoning applied to bytes: every photograph here belongs to the account that has just
         * left this handset, the server still holds it, and leaving it behind would put one
         * merchant's shop inside another's khata — the exact condition the mirror clear exists to
         * prevent, with pictures.
         */
        override fun deleteAll() {
            pendingDirectory().deleteRecursively()
            cacheDirectory().deleteRecursively()
        }

        private companion object {
            /** §9, verbatim. */
            const val PENDING_DIRECTORY = "pending_photos"
            const val PHOTOS_DIRECTORY = "photos"
        }
    }
