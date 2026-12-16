package dev.pocketledger.app.data.identity

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The platform reads behind [DeviceFingerprint]. An interface so the decision tree can be tested. */
interface DeviceInfo {
    fun fingerprint(): DeviceFingerprint
}

/**
 * `docs/SPEC.md` §4.1, and only §4.1.
 *
 * Nothing here needs a runtime permission, which is invariant 6 and decision P1. `Settings.Secure`
 * is a content-provider read, `Build` is static, and `firstInstallTime` is the app's own package.
 * IMEI and serial are unavailable from Android 10 and §4.1 forbids requesting them; neither is
 * read here.
 */
@Singleton
class AndroidDeviceInfo
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : DeviceInfo {
        override fun fingerprint(): DeviceFingerprint {
            val packageInfo = packageInfo()
            return DeviceFingerprint.of(
                // Scoped to (app signing key, user, device) since Android 8, so this differs between
                // debug, staging and release. §4.1: restore can only be tested within one build type.
                ssaid = readSsaid(),
                buildFp = Build.FINGERPRINT,
                model = Build.MODEL,
                manufacturer = Build.MANUFACTURER,
                osRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                versionName = packageInfo?.versionName,
                versionCode = packageInfo?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L,
                // Resets on a true uninstall, which is what makes it useful for spotting a phone that
                // changed hands — §4.3's 30-day rule reads it.
                firstInstallAtMillis = packageInfo?.firstInstallTime,
            )
        }

        /**
         * §4.1: null or empty on a small number of devices and on some emulators. Both reach
         * [DeviceFingerprint] as-is and are normalised to null there, so this only has to survive the
         * read itself — a locked-down or heavily modified ROM can throw here.
         *
         * HardwareIds: lint is right that this is a device identifier, and §4.1 answers it — SSAID
         * is scoped to the signing key and resets on a factory reset, it is corroborating evidence
         * for a restore prompt and never an identity, and it never reaches the `attribution` table
         * (invariant 5). The identifiers lint is really guarding against — IMEI and serial — are
         * unavailable from Android 10 and are never requested.
         */
        @SuppressLint("HardwareIds")
        private fun readSsaid(): String? =
            runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull()

        private fun packageInfo(): PackageInfo? =
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0)
            }.getOrNull()
    }
