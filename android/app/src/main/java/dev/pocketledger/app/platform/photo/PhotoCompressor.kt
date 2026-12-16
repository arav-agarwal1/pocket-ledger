package dev.pocketledger.app.platform.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * `docs/SPEC.md` §9's client-side rules, applied before a photo ever reaches the outbox.
 *
 * > Client resizes to max 1280 px on the long edge, JPEG quality 75, hard cap **200 KB**. Server
 * > rejects above the cap with `413 photo_too_large`.
 *
 * The server's cap is the backstop, not the mechanism: a merchant on a 2G connection who has to
 * upload a 4 MB camera capture to be told it was too big has paid for it twice. Compression happens
 * on the device, and if quality 75 still will not fit, the quality steps down before the resolution
 * does — a slightly softer nameboard is more use than a smaller one.
 *
 * A modern phone camera produces images this will not fit at 1280 px and quality 75 fairly often,
 * so the ladder below is the ordinary path rather than an edge case.
 */
@Singleton
class PhotoCompressor
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        /**
         * Reads [uri] and returns JPEG bytes inside §9's cap, or null if it cannot be decoded or
         * cannot be squeezed under it.
         *
         * Null is a real outcome and the caller shows `photo_too_large` for it. A picker can hand
         * back a file that is not an image at all, and a panorama can defeat every quality step.
         */
        fun compress(uri: Uri): ByteArray? {
            val bitmap = decodeScaled(uri) ?: return null
            try {
                for (quality in QUALITY_LADDER) {
                    val bytes =
                        ByteArrayOutputStream().use { stream ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
                            stream.toByteArray()
                        }
                    if (bytes.size <= MAX_BYTES) {
                        Log.i(TAG, "photo compressed to ${bytes.size} bytes at quality $quality")
                        return bytes
                    }
                }
            } finally {
                bitmap.recycle()
            }
            Log.w(TAG, "photo would not fit under $MAX_BYTES bytes at any quality")
            return null
        }

        /**
         * Decodes at no more than [MAX_EDGE] on the long edge.
         *
         * Two passes: the first reads the bounds only (`inJustDecodeBounds`), the second decodes with
         * an `inSampleSize`. That matters on the handsets this app is for — decoding a 12 megapixel
         * capture at full size to shrink it afterwards is ~48 MB of heap, which is an
         * `OutOfMemoryError` on a cheap phone and a photo the merchant simply cannot add.
         *
         * `inSampleSize` only halves, so the result is the first power-of-two step at or under the
         * limit rather than exactly 1280 px. §9 says *"max 1280"*, and under is under.
         */
        private fun decodeScaled(uri: Uri): Bitmap? {
            val bounds =
                BitmapFactory.Options().apply { inJustDecodeBounds = true }
            try {
                // The null check is on the *stream*, never on the decode. Under
                // `inJustDecodeBounds` `decodeStream` returns null by design — it fills
                // `outWidth`/`outHeight` and produces no bitmap — so treating that null as
                // "unreadable" rejects every photo the merchant picks. Caught by phase 8's gate,
                // which is the first thing that ever put a real image through this.
                val stream = context.contentResolver.openInputStream(uri) ?: return null
                stream.use { BitmapFactory.decodeStream(it, null, bounds) }
            } catch (unreadable: Exception) {
                // A picker URI can be revoked between the pick and the read, and a file can be
                // anything. Neither is exceptional and neither should take the screen down.
                Log.w(TAG, "could not read $uri", unreadable)
                return null
            }

            val longEdge = max(bounds.outWidth, bounds.outHeight)
            if (longEdge <= 0) return null

            var sample = 1
            while (longEdge / (sample * 2) >= MAX_EDGE) sample *= 2

            return try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(
                        stream,
                        null,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                }
            } catch (unreadable: Exception) {
                Log.w(TAG, "could not decode $uri", unreadable)
                null
            }
        }

        private companion object {
            const val TAG = "Photo"

            /** §9: *"max 1280 px on the long edge"*. */
            const val MAX_EDGE = 1280

            /** §9: *"hard cap 200 KB"*, in the same units the server measures. */
            const val MAX_BYTES = 200 * 1024

            /**
             * §9 names quality 75, which is the first rung. The rest exist because a 1280 px
             * photograph of a stocked shelf does not always fit in 200 KB at 75, and the merchant
             * would otherwise be told to try another photo of the same shelf.
             */
            val QUALITY_LADDER = intArrayOf(75, 60, 45, 30)
        }
    }
