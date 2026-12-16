package dev.pocketledger.app.platform.share

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The three cache directories this app is allowed to hand to another app, named once.
 *
 * These are exactly `res/xml/file_paths.xml`'s grants. A directory that is not here cannot be shared
 * and cannot be opened by the in-app viewer, which is the point: a `FileProvider` path is a grant,
 * and the database, the token store and `filesDir` are deliberately outside every one of them.
 */
enum class SharedCacheDirectory(
    val path: String,
) {
    /** `docs/SPEC.md` §8.1's statement PDFs. */
    STATEMENTS("statements"),

    /** §8.3's export, in any of its three formats. */
    EXPORTS("exports"),

    /** §9's camera staging target. Never viewed or shared from here by name. */
    CAMERA("camera"),
    ;

    companion object {
        fun fromKey(key: String?): SharedCacheDirectory? = entries.firstOrNull { it.path == key }
    }
}

/**
 * Resolves a file inside one of the shared cache directories, by name and nothing else.
 *
 * **This exists because a navigation argument is untrusted input**. The in-app PDF viewer is a destination in the graph, so whatever it accepts is
 * reachable by a restored back stack and by anything that can construct a route. A viewer that took
 * an absolute path and opened it would be an arbitrary-file-read surface pointed straight at the
 * app's own private storage.
 *
 * So the route carries a directory *key* and a file *name*, and this rejects anything that is not
 * literally a file sitting directly in that directory: no separators, no `..`, and a canonical-path
 * check afterwards in case the platform disagrees with that reading.
 */
@Singleton
class SharedCacheFiles
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        fun resolve(
            directory: SharedCacheDirectory,
            fileName: String,
        ): File? {
            if (fileName.isBlank()) return null
            if (fileName.contains('/') || fileName.contains('\\') || fileName == ".." || fileName == ".") return null

            val parent = File(context.cacheDir, directory.path)
            val file = File(parent, fileName)
            // Belt and braces: the name checks above should make this unreachable, and a symlink or
            // a platform quirk in path handling is exactly the thing that makes "should" wrong.
            val within = file.canonicalPath.startsWith(parent.canonicalPath + File.separator)
            return file.takeIf { within && it.isFile }
        }
    }
