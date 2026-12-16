package dev.pocketledger.app.platform.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * A PDF open for reading, one page at a time.
 *
 * `android.graphics.pdf.PdfRenderer` has been on the platform since API 21 and this app's `minSdk`
 * is 24, so the in-app viewer costs no dependency and asks the merchant for nothing. That matters
 * more here than it looks: invariant 6 targets zero runtime permissions, and every third-party PDF
 * view is a dependency that wants storage access to justify itself.
 *
 * **`PdfRenderer` allows exactly one open page at a time and is not thread-safe.** Both are enforced
 * by the platform with an `IllegalStateException`, and a `LazyColumn` scrolling fast will absolutely
 * ask for three pages at once, so every access goes through one [Mutex].
 */
class PdfPages private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    /** Page sizes in PostScript points, read once at open so a page need not be opened to measure it. */
    val pageSizes: List<PageSize>,
) : Closeable {
    private val lock = Mutex()

    @Volatile
    private var closed = false

    val pageCount: Int get() = pageSizes.size

    /**
     * Renders one page into a bitmap [widthPx] wide, at the page's own aspect ratio.
     *
     * White is painted first. A PDF page has no background of its own — the areas this app never
     * drew on are transparent, and a statement rendered onto a dark surface without this is white
     * text on white paper.
     */
    suspend fun render(
        index: Int,
        widthPx: Int,
    ): Bitmap? {
        if (index !in pageSizes.indices || widthPx <= 0) return null
        val size = pageSizes[index]
        // Integer throughout: the operands are a capped viewport width and A4 in points, nowhere
        // near overflow, and a bitmap height is whole pixels anyway.
        val heightPx = (widthPx * size.height / size.width).coerceAtLeast(1)

        return lock.withLock {
            if (closed) return@withLock null
            try {
                val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                renderer.openPage(index).use { page ->
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
                bitmap
            } catch (tooLarge: OutOfMemoryError) {
                // A merchant with two hundred customers exports a long document onto a handset with
                // very little heap. Losing one page's image is recoverable; taking the process down
                // while he is looking at his own khata is not.
                android.util.Log.w(TAG, "no room to render page $index", tooLarge)
                null
            } catch (broken: IllegalStateException) {
                android.util.Log.w(TAG, "page $index could not be opened", broken)
                null
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        // Not under the mutex: close() is called from onCleared, which cannot suspend. `closed` is
        // volatile and checked inside the lock, so a render already in flight finishes on the
        // renderer it entered with and every later one returns null.
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }

    data class PageSize(
        val width: Int,
        val height: Int,
    )

    companion object {
        private const val TAG = "PdfPages"

        /**
         * Opens [file], or returns null where it cannot be read as a PDF.
         *
         * Null rather than an exception because every caller's answer is the same and it is a
         * message on screen: the file is in `cacheDir`, which is emptied on app start and may be
         * trimmed by the system at any time, so "it is not there any more" is an ordinary outcome
         * and not a failure worth crashing over.
         */
        fun open(file: File): PdfPages? {
            if (!file.isFile) return null
            var descriptor: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            return try {
                descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(descriptor)
                val sizes =
                    (0 until renderer.pageCount).map { index ->
                        renderer.openPage(index).use { PageSize(it.width, it.height) }
                    }
                PdfPages(descriptor, renderer, sizes)
            } catch (unreadable: IOException) {
                android.util.Log.w(TAG, "cannot open ${file.name}", unreadable)
                renderer?.let { runCatching { it.close() } }
                descriptor?.let { runCatching { it.close() } }
                null
            } catch (notAPdf: SecurityException) {
                // What `PdfRenderer` throws for a password-protected document. Nothing this app
                // writes is encrypted, but the viewer is reachable with whatever is in the cache.
                android.util.Log.w(TAG, "${file.name} is protected", notAPdf)
                renderer?.let { runCatching { it.close() } }
                descriptor?.let { runCatching { it.close() } }
                null
            }
        }
    }
}
