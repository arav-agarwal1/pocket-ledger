package dev.pocketledger.app.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.R
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.repo.AccountRepository
import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.platform.share.ClipboardWriter
import dev.pocketledger.app.platform.share.FileProviderShare
import dev.pocketledger.app.platform.share.ShareOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * §11's referral, off the local mirror.
 *
 * Both figures ride `session/validate`'s account block and are mirrored, so P14 renders with no
 * network — invariant 1, and the same treatment every other settings row gets.
 *
 * The three channels below all send **the same message**. That is deliberate: `refer_share_message`
 * is one shipped string and composing per-channel variants in Kotlin would be building a sentence
 * outside `strings.xml` (invariant 11), which is forbidden — and there is nothing one channel needs
 * said differently from another anyway.
 */
@HiltViewModel
class ReferralViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        accountRepository: AccountRepository,
        appStateDao: AppStateDao,
        private val share: FileProviderShare,
        private val clipboard: ClipboardWriter,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        val state: StateFlow<ReferralState> =
            combine(
                accountRepository.observeAccount(),
                appStateDao.observe(AppState.REFERRED_COUNT),
            ) { account, count ->
                ReferralState(
                    referralCode = account?.referralCode,
                    referredCount = count?.toIntOrNull() ?: 0,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), ReferralState())

        private val copied = MutableStateFlow(false)

        /** True for as long as `refer_link_copied` should be on screen. See [ClipboardWriter.copy]. */
        val showCopiedNotice: StateFlow<Boolean> = copied.asStateFlow()

        /** §11's chooser — the universal path, and the one that reaches whatever else he uses. */
        fun share() = send { share.shareText(it) }

        /** Straight into WhatsApp, or into the chooser on the handsets that do not have it. */
        fun shareToWhatsApp() = send { share.shareTextToWhatsApp(it) }

        /**
         * The link on the clipboard.
         *
         * Counted as a share: the merchant has taken the link somewhere the app cannot see, which is
         * exactly what §10's `referral_shared` records everywhere else on this screen. The event
         * carries no props — §10's catalogue gives `referral_shared` none, and the catalogue is a
         * shipped contract rather than a place to add a `channel` field in passing.
         */
        fun copyLink() {
            val message = shareMessage() ?: return
            viewModelScope.launch {
                if (clipboard.copy(context.getString(R.string.refer_title), message)) {
                    copied.value = true
                }
                events.emit("referral_shared")
            }
        }

        fun dismissCopiedNotice() {
            copied.value = false
        }

        private fun send(deliver: (String) -> ShareOutcome) {
            val message = shareMessage() ?: return
            viewModelScope.launch {
                if (deliver(message) != ShareOutcome.NOTHING_HANDLES_IT) {
                    events.emit("referral_shared")
                }
            }
        }

        /**
         * `refer_share_message` with the Play link in its one placeholder.
         *
         * The link carries `referrer=<code>`, which is the whole mechanism: §11 attributes installs
         * through the Play Install Referrer, and a shared code with no link attributes nothing —
         * `bootstrap/create` never sees it. §4.2 resolves the code out of the referrer string and
         * writes `account.referred_by` only if it names a real one. That is also why the copy action
         * copies the **message**, link included, rather than the six characters on screen: a code on
         * its own is a thing the receiving app has nowhere to put.
         *
         * The package in the link is the **release** id rather than `BuildConfig.APPLICATION_ID`:
         * §16 gives debug and staging a suffix, and a link to `dev.pocketledger.app.debug` is a Play
         * page that does not exist.
         */
        private fun shareMessage(): String? {
            val code = state.value.referralCode ?: return null
            return context.getString(R.string.refer_share_message, "$PLAY_URL$code")
        }

        private companion object {
            const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
            const val PLAY_URL =
                "https://play.google.com/store/apps/details?id=dev.pocketledger.app&referrer="
        }
    }

data class ReferralState(
    val referralCode: String? = null,
    /** §11's count, from `session/validate`. Rendered only above zero. */
    val referredCount: Int = 0,
) {
    /** Nothing can be sent until `session/validate` has landed a code in the mirror. */
    val canShare: Boolean get() = referralCode != null
}
