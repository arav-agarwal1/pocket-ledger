package dev.pocketledger.app.ui.otp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Binds [OtpViewModel] to [OtpFlowScreen] and starts the flow.
 *
 * Separate from the screens so they stay previewable and testable against a plain state object,
 * which is the pattern phase 3 and phase 5 both used.
 */
@Composable
fun OtpHostScreen(
    flow: OtpFlow,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    expectedLastFour: String? = null,
    /**
     * Null where there is nowhere to go.
     *
     * §4.4's `SIGN_IN_TO_RESTORE` at cold start is the case: the ledger is behind an identity that
     * has not been settled, and a back button there would go to a screen that does not exist yet.
     * Opened from settings, on the other hand, this is a detour the merchant can abandon.
     */
    onBack: (() -> Unit)? = null,
    viewModel: OtpViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // Keyed on the flow so a rotation does not restart it and a different flow does.
    LaunchedEffect(flow, expectedLastFour) { viewModel.begin(flow, expectedLastFour) }

    OtpFlowScreen(
        state = state,
        onPhoneChanged = viewModel::onPhoneChanged,
        onCodeChanged = viewModel::onCodeChanged,
        onSend = viewModel::sendCode,
        onVerify = viewModel::verify,
        onResend = viewModel::resend,
        onEditNumber = viewModel::editNumber,
        onResolve = viewModel::resolveConflict,
        onDone = onDone,
        modifier = modifier,
        onBack = onBack,
    )
}
