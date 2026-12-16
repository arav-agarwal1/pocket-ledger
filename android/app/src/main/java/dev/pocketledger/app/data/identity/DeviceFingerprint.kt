package dev.pocketledger.app.data.identity

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The `docs/SPEC.md` §4.1 fingerprint, as it goes on the wire at probe, create and claim.
 *
 * §4.1 is explicit that **no field here is an identity** — they are corroborating evidence for a
 * restore prompt and nothing more. Two consequences are built into this type:
 *
 *  - `ssaid` is nullable and a blank value becomes null. §4.1: null means "no match possible",
 *    never a match key. Some devices and most emulators report an empty string, and an empty
 *    string matching another empty string would restore a stranger's khata.
 *  - Every field is truncated to its §2 column width. The server declares `extra="forbid"` and a
 *    `max_length` on each, so an over-long `Build.FINGERPRINT` from an obscure ROM would come
 *    back as `400 validation_failed` and strand that handset at bootstrap forever.
 *
 * Kept free of Android imports so the whole of it is unit-testable — [DeviceInfo] does the
 * platform reads and hands the raw values to [of].
 */
data class DeviceFingerprint(
    val ssaid: String?,
    val buildFp: String?,
    val model: String?,
    val manufacturer: String?,
    val osVersion: String?,
    val appVersion: String?,
    val firstInstallAt: String?,
) {
    companion object {
        // §2 column widths: ssaid VARCHAR(32), build_fp VARCHAR(255), model and manufacturer
        // VARCHAR(80), os_version and app_version VARCHAR(16).
        private const val SSAID_MAX = 32
        private const val BUILD_FP_MAX = 255
        private const val NAME_MAX = 80
        private const val VERSION_MAX = 16

        /**
         * §14: UTC instants are ISO-8601 with `Z`. Whole seconds, matching the server's own
         * `_iso_z` — MySQL `DATETIME` has no fractional part and rounds, so sending millis would
         * let a `first_install_at` land a fraction of a second in the future.
         */
        private val ISO_INSTANT_SECONDS: DateTimeFormatter =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

        fun of(
            ssaid: String?,
            buildFp: String?,
            model: String?,
            manufacturer: String?,
            osRelease: String?,
            sdkInt: Int,
            versionName: String?,
            versionCode: Long,
            firstInstallAtMillis: Long?,
        ): DeviceFingerprint =
            DeviceFingerprint(
                ssaid = ssaid.normalise(SSAID_MAX),
                buildFp = buildFp.normalise(BUILD_FP_MAX),
                model = model.normalise(NAME_MAX),
                manufacturer = manufacturer.normalise(NAME_MAX),
                osVersion = compose(osRelease, sdkInt.toString()),
                appVersion = compose(versionName, versionCode.toString()),
                firstInstallAt = firstInstallAtMillis?.let { ISO_INSTANT_SECONDS.format(Instant.ofEpochMilli(it)) },
            )

        /**
         * §4.1 composes two of these fields from a pair: `os_version` is `RELEASE` + `SDK_INT`,
         * `app_version` is `versionName` + `versionCode`. Both share one 16-character column.
         *
         * The head is trimmed to make room for the tail rather than the composite being cut at
         * the end, because the tail is the half that stays short and stays comparable — losing
         * digits off a `versionCode` would make two different builds look like the same one.
         */
        private fun compose(
            head: String?,
            tail: String,
        ): String? {
            val suffix = "+$tail"
            val trimmed = head.normalise(VERSION_MAX) ?: return tail.take(VERSION_MAX)
            val room = (VERSION_MAX - suffix.length).coerceAtLeast(0)
            return (trimmed.take(room) + suffix).take(VERSION_MAX)
        }

        /** Blank becomes null, then truncate. Order matters: `"   "` is absence, not a value. */
        private fun String?.normalise(max: Int): String? = this?.trim()?.takeIf { it.isNotEmpty() }?.take(max)
    }
}
