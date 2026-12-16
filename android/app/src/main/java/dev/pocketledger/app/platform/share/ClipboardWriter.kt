package dev.pocketledger.app.platform.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The clipboard, for §11's referral link.
 *
 * A separate class from [FileProviderShare] because copying is not sharing: nothing leaves the app,
 * no other app is started, and there is no `ShareOutcome` to report. What it has in common is that
 * it is a platform call a view model must not make directly.
 */
@Singleton
class ClipboardWriter
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        /**
         * Copies [text], and says whether the app should confirm it in its own words.
         *
         * **From Android 13 the system shows its own copy confirmation**, and an app that shows one
         * too gives the merchant the same news twice, in two visual languages, one of which he will
         * read as an error because it arrived second. So the app's `refer_link_copied` is for API 32
         * and below, where nothing else says anything at all — returning false is *"the platform has
         * this covered"*, not a failure.
         */
        fun copy(
            label: String,
            text: String,
        ): Boolean {
            val clipboard = context.getSystemService<ClipboardManager>() ?: return false
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        }
    }
