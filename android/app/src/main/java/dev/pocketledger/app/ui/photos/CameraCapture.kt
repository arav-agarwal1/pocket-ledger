package dev.pocketledger.app.ui.photos

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/**
 * Somewhere for the camera app to write — `docs/SPEC.md` §9's `ActivityResultContracts.TakePicture`.
 *
 * `TakePicture` takes a URI the *other* app writes into, which is why this exists at all: the target
 * has to be a `content://` URI the camera can be granted access to, and a `file://` one has been
 * illegal to hand across an app boundary since API 24.
 *
 * **No `CAMERA` permission, and none declared** (invariant 6, P1). The app never opens the camera;
 * the camera app does, in its own process, with its own permissions. What comes back is one image at
 * a path this app chose.
 *
 * The file lands in `cacheDir/camera/`, which `res/xml/file_paths.xml` grants and
 * `FileProviderShare.clearSharedCache` empties on every app start. It is a staging post: the moment
 * the capture returns, `PhotoRepository` compresses it to §9's cap and writes the result into
 * `filesDir/pending_photos/`, and this copy stops mattering.
 */
object CameraCapture {
    /** A fresh target for one capture, or null where the directory cannot be created. */
    fun newTarget(context: Context): Uri? =
        runCatching {
            val directory = File(context.cacheDir, CAMERA_DIRECTORY).apply { mkdirs() }
            val file = File(directory, UUID.randomUUID().toString())
            file.createNewFile()
            FileProvider.getUriForFile(context, "${context.packageName}$FILE_PROVIDER_SUFFIX", file)
        }.getOrNull()

    private const val CAMERA_DIRECTORY = "camera"
    private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
}
