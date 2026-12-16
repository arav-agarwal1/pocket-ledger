package dev.pocketledger.app.platform.pickers

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.ui.photos.CameraCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `docs/SPEC.md` §9's sources, as one chooser.
 *
 * The intent is what this asserts on rather than the sheet, for the reason every picker in this app
 * is built the way it is: the UI belongs to the system, so the only thing under test here is what
 * the system is handed. What matters is that both halves are in it — a chooser that quietly lost
 * its camera intents would look completely normal and would simply never offer the camera again.
 */
@RunWith(AndroidJUnit4::class)
class PickOrCaptureImageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val contract = PickOrCaptureImage()

    @Test
    fun theChooserWrapsAnImageOnlyGetContent() {
        val chooser = contract.createIntent(context, target())

        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val inner = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertNotNull(inner)
        assertEquals(Intent.ACTION_GET_CONTENT, inner!!.action)
        assertEquals("image/*", inner.type)
        // Openable only: a provider handing back a URI the app cannot open is a photo that fails
        // silently in `PhotoCompressor` a moment after the merchant thinks he added it.
        assertTrue(inner.categories.orEmpty().contains(Intent.CATEGORY_OPENABLE))
    }

    @Test
    fun everyCameraIntentIsAimedAtTheTargetItWasGiven() {
        val target = target()

        val chooser = contract.createIntent(context, target)

        val captures =
            chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS, Intent::class.java)
        // An emulator image with no camera app is a real configuration and not a failure — the
        // sheet is then the gallery alone, which is what a null target produces too. What must
        // never happen is a capture intent with nowhere to write.
        captures.orEmpty().forEach { capture ->
            assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, capture.action)
            assertNotNull("a capture intent must name the app it goes to", capture.`package`)
            assertEquals(
                target,
                capture.getParcelableExtra(MediaStore.EXTRA_OUTPUT, Uri::class.java),
            )
            assertTrue(
                "the camera app cannot write to a URI it holds no grant for",
                capture.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0,
            )
        }
    }

    @Test
    fun withNoStagingFileTheSheetIsTheGalleryAlone() {
        // `CameraCapture.newTarget` returns null where the cache directory cannot be made. The
        // camera is what disappears; the screen still works.
        val chooser = contract.createIntent(context, null)

        assertNull(chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS, Intent::class.java))
    }

    @Test
    fun aGalleryPickComesBackAsItsOwnUri() {
        val picked = "content://media/external/images/media/42".let(Uri::parse)

        val result = contract.parseResult(Activity.RESULT_OK, Intent().setData(picked))

        assertEquals(PickedImage.FromGallery(picked), result)
    }

    @Test
    fun anEmptyOkResultIsACaptureRatherThanACancellation() {
        // The camera returns no data — it wrote to the URI it was given. Reading this as null would
        // make a successful capture indistinguishable from a dismissed sheet, and the photo the
        // merchant just took would silently not be added.
        assertEquals(PickedImage.FromCamera, contract.parseResult(Activity.RESULT_OK, Intent()))
        assertEquals(PickedImage.FromCamera, contract.parseResult(Activity.RESULT_OK, null))
    }

    @Test
    fun aDismissedSheetAddsNothing() {
        assertNull(contract.parseResult(Activity.RESULT_CANCELED, null))
    }

    private fun target(): Uri = requireNotNull(CameraCapture.newTarget(context))
}
