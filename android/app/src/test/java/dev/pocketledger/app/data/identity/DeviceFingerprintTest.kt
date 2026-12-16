package dev.pocketledger.app.data.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `docs/SPEC.md` §4.1's caveats, which §4.1 says must be "handled, not assumed away".
 *
 * §19 puts the SSAID case first in its testing focus: null and empty must return
 * `match_found: false`, never a match. The server enforces that too, but a client that sends `""`
 * where it means "unknown" has already lost — every emulator and every affected handset would
 * carry the same value.
 */
class DeviceFingerprintTest {
    private fun fingerprint(
        ssaid: String? = "a1b2c3d4e5f60718",
        buildFp: String? = "Xiaomi/redwood:15/AP3A:user/release-keys",
        osRelease: String? = "15",
        sdkInt: Int = 35,
        versionName: String? = "0.1.0",
        versionCode: Long = 1,
        firstInstallAtMillis: Long? = 1_784_000_000_000,
    ) = DeviceFingerprint.of(
        ssaid = ssaid,
        buildFp = buildFp,
        model = "Redmi 13C",
        manufacturer = "Xiaomi",
        osRelease = osRelease,
        sdkInt = sdkInt,
        versionName = versionName,
        versionCode = versionCode,
        firstInstallAtMillis = firstInstallAtMillis,
    )

    @Test
    fun `a null ssaid stays null`() {
        assertNull(fingerprint(ssaid = null).ssaid)
    }

    @Test
    fun `an empty ssaid becomes null, never an empty string`() {
        assertNull(fingerprint(ssaid = "").ssaid)
    }

    @Test
    fun `a blank ssaid becomes null`() {
        assertNull(fingerprint(ssaid = "   ").ssaid)
    }

    /**
     * The §2 columns are `VARCHAR(32)`, `VARCHAR(255)` and `VARCHAR(80)`, and the server declares a
     * matching `max_length`. An over-long value comes back as `400 validation_failed`, which would
     * strand that handset at bootstrap on every launch — it can never get past probe.
     */
    @Test
    fun `an over-long build_fp is truncated to the column width`() {
        val subject = fingerprint(buildFp = "x".repeat(400))
        assertEquals(255, subject.buildFp?.length)
    }

    @Test
    fun `an over-long ssaid is truncated to the column width`() {
        val subject = fingerprint(ssaid = "f".repeat(64))
        assertEquals(32, subject.ssaid?.length)
    }

    /** §4.1: `os_version` is `RELEASE` + `SDK_INT`, `app_version` is `versionName` + `versionCode`. */
    @Test
    fun `os_version and app_version compose both halves`() {
        val subject = fingerprint(osRelease = "15", sdkInt = 35, versionName = "0.1.0", versionCode = 1)
        assertEquals("15+35", subject.osVersion)
        assertEquals("0.1.0+1", subject.appVersion)
    }

    /**
     * Both columns are `VARCHAR(16)` and `0.1.0-staging` already spends thirteen of them. The
     * version code is the half that must survive: two builds that differ only by code must not
     * arrive looking identical.
     */
    @Test
    fun `a long versionName is trimmed to make room for the versionCode, not the other way round`() {
        val subject = fingerprint(versionName = "0.11.0-staging-rc", versionCode = 214)
        assertEquals(16, subject.appVersion?.length)
        assertTrue(subject.appVersion!!.endsWith("+214"), "got ${subject.appVersion}")
    }

    @Test
    fun `a missing versionName still reports the versionCode`() {
        assertEquals("7", fingerprint(versionName = null, versionCode = 7).appVersion)
    }

    /** §14: UTC instants are ISO-8601 with `Z`, whole seconds — the server's `DATETIME` has no fraction. */
    @Test
    fun `first_install_at is ISO-8601 UTC with a Z and no fractional seconds`() {
        val subject = fingerprint(firstInstallAtMillis = 1_784_000_000_789)
        assertEquals("2026-07-14T03:33:20Z", subject.firstInstallAt)
    }

    @Test
    fun `a missing first_install_at stays null rather than becoming an epoch`() {
        assertNull(fingerprint(firstInstallAtMillis = null).firstInstallAt)
    }
}
