package dev.pocketledger.app.platform.share

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What the in-app viewer will open, and what it refuses.
 *
 * The preview is a destination in the navigation graph, so its arguments are reachable by a restored
 * back stack and by anything that can construct a route. A resolver that accepted a path rather than
 * a name would let that route read any file this app can, which is its database and its token store.
 * These are the assertions that keep it to one directory.
 */
@RunWith(AndroidJUnit4::class)
class SharedCacheFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = SharedCacheFiles(context)

    private lateinit var statements: File

    @Before
    fun seedOneFileInEachDirectory() {
        statements = File(context.cacheDir, "statements").apply { mkdirs() }
        File(statements, "Ramesh-2026-07-31.pdf").writeText("%PDF-1.4")
        File(context.cacheDir, "exports").apply { mkdirs() }
        File(File(context.cacheDir, "exports"), "ledger-2026-07-31.pdf").writeText("%PDF-1.4")
        // The file every one of these must fail to reach.
        File(context.cacheDir, "secret.txt").writeText("token")
    }

    @Test
    fun resolvesAFileSittingDirectlyInTheDirectoryItNames() {
        val file = files.resolve(SharedCacheDirectory.STATEMENTS, "Ramesh-2026-07-31.pdf")

        assertNotNull(file)
        assertEquals("statements", file!!.parentFile?.name)
    }

    @Test
    fun refusesEveryWayOutOfTheDirectory() {
        // Each of these resolves to something real on disk if the name is treated as a path.
        val escapes =
            listOf(
                "../secret.txt",
                "../../secret.txt",
                "..%2Fsecret.txt",
                "subdir/../../secret.txt",
                "/data/data/dev.pocketledger.app.debug/cache/secret.txt",
                "..",
                ".",
                "",
                "   ",
            )

        for (name in escapes) {
            assertNull("resolved an escape: $name", files.resolve(SharedCacheDirectory.STATEMENTS, name))
        }
    }

    @Test
    fun refusesAFileThatIsNotThere() {
        // `cacheDir` is emptied on app start, so this is the ordinary case after process death, not
        // an attack. The viewer turns it into `preview_unavailable` rather than a crash.
        assertNull(files.resolve(SharedCacheDirectory.EXPORTS, "ledger-1999-01-01.pdf"))
    }

    @Test
    fun keepsTheTwoDirectoriesApart() {
        // A statement is not reachable through the exports key, so one grant cannot borrow another's
        // contents by guessing a file name.
        assertNull(files.resolve(SharedCacheDirectory.EXPORTS, "Ramesh-2026-07-31.pdf"))
        assertNotNull(files.resolve(SharedCacheDirectory.STATEMENTS, "Ramesh-2026-07-31.pdf"))
    }

    @Test
    fun mapsOnlyTheKeysTheRouteIsAllowedToCarry() {
        assertEquals(SharedCacheDirectory.STATEMENTS, SharedCacheDirectory.fromKey("statements"))
        assertEquals(SharedCacheDirectory.EXPORTS, SharedCacheDirectory.fromKey("exports"))
        assertNull(SharedCacheDirectory.fromKey("databases"))
        assertNull(SharedCacheDirectory.fromKey(null))
    }
}
