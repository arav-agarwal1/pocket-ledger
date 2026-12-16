package dev.pocketledger.app.ui.share

import dev.pocketledger.app.platform.share.ShareOutcome
import dev.pocketledger.app.platform.share.SharedCacheDirectory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The state a share button has while it is working, shared by every screen that has one.
 *
 * Four screens share something — a customer's statement, the shop summary, the export bundle, and
 * the preview that now sits between the first three and WhatsApp — and all of them need the same two
 * facts on screen: that a file is being prepared (`statement_preparing` / `backup_export_preparing`),
 * and what happened when it was handed over. One holder rather than four copies, because the second
 * fact is the one with a rule attached: §8.2 says a missing WhatsApp falls back to the chooser **and**
 * shows `statement_no_whatsapp`, and a screen that forgot the second half would look like it worked.
 */
class SharePresenter {
    private val _state = MutableStateFlow(ShareUiState())
    val state: StateFlow<ShareUiState> = _state.asStateFlow()

    /**
     * Runs one share and records what came of it.
     *
     * A null [block] result means there was nothing to share — a customer who no longer exists, a
     * shop that has not been created yet — which is not a failure and gets no message: the button
     * that produced it is on a screen the merchant is looking at, and it would be telling him
     * something he can see.
     */
    suspend fun share(block: suspend () -> ShareOutcome?) {
        _state.value = ShareUiState(preparing = true)
        val outcome =
            try {
                block()
            } finally {
                _state.value = _state.value.copy(preparing = false)
            }
        _state.value = ShareUiState(preparing = false, outcome = outcome)
    }

    /**
     * Generates a file and asks the screen to open it in the preview — the same contract as [share],
     * one step earlier.
     *
     * The same null rule applies and for the same reason. [directory] rather than a path because
     * that is all the preview route is allowed to carry.
     */
    suspend fun prepare(
        directory: SharedCacheDirectory,
        block: suspend () -> File?,
    ) {
        _state.value = ShareUiState(preparing = true)
        val file =
            try {
                block()
            } finally {
                _state.value = _state.value.copy(preparing = false)
            }
        _state.value =
            ShareUiState(
                preparing = false,
                preview = file?.let { PreviewTarget(directory, it.name) },
            )
    }

    /** Consumes the navigation, so returning from the preview does not open it a second time. */
    fun previewOpened() {
        _state.value = _state.value.copy(preview = null)
    }

    fun dismiss() {
        _state.value = _state.value.copy(outcome = null)
    }
}

data class ShareUiState(
    val preparing: Boolean = false,
    val outcome: ShareOutcome? = null,
    /** Set for exactly as long as it takes the screen to navigate. */
    val preview: PreviewTarget? = null,
)

/** Where a generated file is, in the only two terms the preview route accepts. */
data class PreviewTarget(
    val directory: SharedCacheDirectory,
    val fileName: String,
)
