package dev.pocketledger.app.platform.pickers

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContract

/**
 * `docs/SPEC.md` §9's two sources in **one** system sheet — gallery and camera together.
 *
 * The app used to draw its own "Take photo / Choose photo" dialog in front of two separate
 * contracts. That dialog was this app reimplementing, worse, a sheet Android already draws: the
 * merchant tapped twice for what is one decision, the choices were the app's words rather than the
 * handset's, and the gallery half never showed him the app he actually keeps his photos in until a
 * second screen had opened. §9 was amended to name the chooser instead.
 *
 * **Still zero runtime permissions** (invariant 6, P1). Both halves are the same bargain every
 * picker in this file makes: the *system* owns the UI, the merchant chooses inside it, and what
 * comes back is only what he chose.
 *
 * - `ACTION_GET_CONTENT` at [IMAGE_MIME_TYPE] returns one image with a read grant attached. (Written
 *   as a constant rather than inline: Kotlin nests block comments, so an image wildcard in KDoc
 *   opens one.) From Android
 *   13 the platform routes it to the photo picker, so on a modern handset this is the same UI
 *   `PickVisualMedia` would have opened — and on an older one it is the gallery app the merchant
 *   already uses, which is better than a picker that is not there.
 * - `ACTION_IMAGE_CAPTURE`, one intent per installed camera app, each aimed at [target] so the
 *   image lands where this app can read it. The app never opens the camera; the camera app does.
 *
 * [target] is nullable and a null one is not an error — it means `CameraCapture.newTarget` could
 * not create a staging file, and a chooser with only the gallery in it is a working chooser. The
 * camera is what disappears, not the screen.
 */
class PickOrCaptureImage : ActivityResultContract<Uri?, PickedImage?>() {
    override fun createIntent(
        context: Context,
        input: Uri?,
    ): Intent {
        val gallery =
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = IMAGE_MIME_TYPE
                // Openable only. A provider that hands back a URI this app cannot open is a
                // "photo added" that fails silently in `PhotoCompressor` a moment later.
                addCategory(Intent.CATEGORY_OPENABLE)
            }

        // The chooser's own title, supplied by the system from this action. Passing null keeps the
        // handset's wording rather than putting an English string in a sheet this app does not own
        // — and invariant 11 keeps app copy in `strings.xml`, which a chooser title is not.
        val chooser = Intent.createChooser(gallery, null)

        val captures = input?.let { cameraIntents(context, it) }.orEmpty()
        if (captures.isNotEmpty()) {
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, captures.toTypedArray())
        }
        return chooser
    }

    /**
     * Which half of the sheet the merchant used.
     *
     * The camera returns no data — it wrote to the URI it was given — so an OK result with an
     * empty intent is a capture and not a cancellation. Distinguishing them is the whole reason
     * this returns [PickedImage] rather than a bare `Uri?`: a cancelled chooser and a successful
     * capture would otherwise both be null, and one of them would silently add a photo.
     */
    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): PickedImage? {
        if (resultCode != Activity.RESULT_OK) return null
        return intent?.data?.let(PickedImage::FromGallery) ?: PickedImage.FromCamera
    }

    private companion object {
        const val IMAGE_MIME_TYPE = "image/*"

        /**
         * One capture intent per installed camera app, each granted write access to [target].
         *
         * The grant is made explicitly as well as flagged. `FLAG_GRANT_WRITE_URI_PERMISSION` is
         * applied by the system to the intent *this app* starts, and inside `EXTRA_INITIAL_INTENTS`
         * the chooser is what starts it — so the flag alone leaves the camera app writing to a URI
         * it may not hold a grant for, which is a capture that returns OK with an empty file. The
         * grant costs nothing to give away: each target is a fresh UUID under `cacheDir/camera/`,
         * which `FileProviderShare.clearSharedCache` empties on every app start.
         *
         * The manifest declares both `IMAGE_CAPTURE` and `GET_CONTENT` in `<queries>` — Android 11
         * hid the installed-package list, and an unqueried `queryIntentActivities` returns nothing
         * at all rather than failing, which would have removed the camera from this sheet quietly.
         */
        fun cameraIntents(
            context: Context,
            target: Uri,
        ): List<Intent> {
            val capture = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            return context.packageManager
                .queryIntentActivities(capture, 0)
                .map { resolved -> resolved.activityInfo.packageName }
                .distinct()
                .map { packageName ->
                    context.grantUriPermission(
                        packageName,
                        target,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    Intent(capture).apply {
                        setPackage(packageName)
                        putExtra(MediaStore.EXTRA_OUTPUT, target)
                        addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    }
                }
        }
    }
}

/** Which source produced the image, so the caller knows which URI holds it. */
sealed interface PickedImage {
    /** The merchant picked an existing image; this URI carries a read grant for it. */
    data class FromGallery(
        val uri: Uri,
    ) : PickedImage

    /** The camera app wrote to the target the caller supplied. There is no URI to return. */
    data object FromCamera : PickedImage
}
