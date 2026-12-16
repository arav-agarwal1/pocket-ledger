package dev.pocketledger.app.platform.share

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §8.2 — WhatsApp and the system chooser, with no permission and no server.
 *
 * Every share goes out through a `FileProvider` `content://` URI with a one-shot read grant. A
 * `file://` URI has been illegal to hand another app since API 24, which is this app's `minSdk`, and
 * the grant is what keeps the merchant's statements unreadable by anything he did not share them
 * with.
 */
@Singleton
class FileProviderShare
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        fun uriFor(file: File): Uri = FileProvider.getUriForFile(context, authority(), file)

        /**
         * §8.1: *"Written to `cacheDir/statements/`, shared through `FileProvider`, cleared on app
         * start."*
         *
         * The clearing is the privacy half of that sentence and it covers the export bundle and the
         * camera staging directory too, for the same reason: everything under these three paths has
         * been handed to another app at least once, and a statement naming a customer and what he
         * owes should not sit on disk until the next time the cache is under pressure. Nothing is
         * lost — every one of them is regenerated from local SQLite in under a second.
         */
        fun clearSharedCache() {
            for (directory in SHARED_DIRECTORIES) {
                File(context.cacheDir, directory).deleteRecursively()
            }
        }

        /**
         * §8.2's `ACTION_SEND`, aimed at WhatsApp when it is installed and at the chooser when it is
         * not.
         *
         * Returns false where nothing at all can handle it, which is what puts `statement_no_whatsapp`
         * on screen. The caller shows the string; this returns a fact.
         */
        fun shareFile(
            file: File,
            mimeType: String,
            message: String?,
            preferWhatsApp: Boolean,
        ): ShareOutcome {
            val intent =
                Intent(Intent.ACTION_SEND).apply {
                    type = mimeType
                    putExtra(Intent.EXTRA_STREAM, uriFor(file))
                    message?.let { putExtra(Intent.EXTRA_TEXT, it) }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

            val whatsAppInstalled = isInstalled(WHATSAPP_PACKAGE)
            if (preferWhatsApp && whatsAppInstalled) {
                intent.setPackage(WHATSAPP_PACKAGE)
                if (start(intent)) return ShareOutcome.SHARED
                // Fall through to the chooser: an installed WhatsApp that refuses the intent is
                // still a phone that can share a PDF somewhere.
                intent.setPackage(null)
            }

            val shared = start(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return when {
                !shared -> ShareOutcome.NOTHING_HANDLES_IT
                preferWhatsApp && !whatsAppInstalled -> ShareOutcome.SHARED_WITHOUT_WHATSAPP
                else -> ShareOutcome.SHARED
            }
        }

        /*
         * §8.2's other snippet — `https://wa.me/<number>?text=…` — is deliberately not here.
         *
         * It addresses one number directly, which is exactly what the customer's phone is captured
         * for (§6.4), and it cannot carry an attachment. The only control that exists is
         * `customer_send_statement`, whose whole purpose is to deliver §8.1's PDF, so wiring it to a
         * text-only link would send less than the button promises. A second control saying "remind
         * him" needs copy that is not in the deck, and the spec puts WhatsApp payment reminders in
         * v1.5. Left out rather than shipped unused.
         */

        /** Plain text, no attachment, through the system chooser — §11's referral share. */
        fun shareText(message: String): ShareOutcome {
            val shared = start(Intent.createChooser(textIntent(message), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return if (shared) ShareOutcome.SHARED else ShareOutcome.NOTHING_HANDLES_IT
        }

        /**
         * The same text, straight into WhatsApp, with no chooser in between.
         *
         * §11's referral is a distribution experiment and WhatsApp is where this segment actually
         * forwards things, so it is worth one tap rather than two. P14's tile is drawn
         * unconditionally, which makes the fallback below load-bearing rather than a corner case: a
         * handset without WhatsApp — or with one that refuses the intent — gets the chooser, and
         * the merchant's tap still ends somewhere he can send from.
         */
        fun shareTextToWhatsApp(message: String): ShareOutcome {
            val direct = textIntent(message).apply { setPackage(WHATSAPP_PACKAGE) }
            if (start(direct)) return ShareOutcome.SHARED
            return shareText(message)
        }

        private fun textIntent(message: String): Intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        private fun start(intent: Intent): Boolean =
            try {
                context.startActivity(intent)
                true
            } catch (missing: ActivityNotFoundException) {
                // Not exceptional: a handset with no browser, no mail client and no WhatsApp is
                // unusual and entirely possible, and §8.2 has a string for it.
                android.util.Log.i(TAG, "nothing handles ${intent.action}", missing)
                false
            }

        /**
         * Whether WhatsApp is installed.
         *
         * Android 11 hid the package list behind `<queries>`, which the manifest declares for this
         * one package. A `queries` element is not a permission and asks nothing of the merchant —
         * invariant 6 is untouched.
         */
        private fun isInstalled(packageName: String): Boolean =
            try {
                context.packageManager.getPackageInfo(packageName, 0)
                true
            } catch (absent: PackageManager.NameNotFoundException) {
                android.util.Log.i(TAG, "$packageName is not installed", absent)
                false
            }

        /**
         * The authority is derived from the running package rather than written as a literal.
         *
         * §16 gives debug and staging an `applicationIdSuffix`, so a hardcoded authority would be
         * wrong on two of the three build types — and wrong in the way that throws at the moment the
         * merchant taps share.
         */
        private fun authority(): String = "${context.packageName}$FILE_PROVIDER_SUFFIX"

        private companion object {
            const val TAG = "Share"
            const val WHATSAPP_PACKAGE = "com.whatsapp"
            const val FILE_PROVIDER_SUFFIX = ".fileprovider"

            /** Exactly the three `res/xml/file_paths.xml` grants, and nothing outside them. */
            val SHARED_DIRECTORIES = listOf("statements", "exports", "camera")
        }
    }

/** What happened, so the caller knows whether `statement_no_whatsapp` belongs on screen. */
enum class ShareOutcome {
    SHARED,

    /** §8.2: *"If WhatsApp is absent, fall back to the system chooser and show `statement_no_whatsapp`."* */
    SHARED_WITHOUT_WHATSAPP,

    NOTHING_HANDLES_IT,
}
