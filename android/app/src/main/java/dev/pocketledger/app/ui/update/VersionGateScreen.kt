package dev.pocketledger.app.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.BuildConfig
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.platform.update.VersionGate
import dev.pocketledger.app.platform.update.VersionGateResult
import dev.pocketledger.app.ui.bootstrap.BootstrapScreen
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.TertiaryAction
import dev.pocketledger.app.ui.theme.TextBody
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class VersionGateState {
    CHECKING,
    PROCEED,
    REQUIRED,
    AVAILABLE,
}

@HiltViewModel
class VersionGateViewModel
    @Inject
    constructor(
        private val gate: VersionGate,
        private val events: EventSink,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(VersionGateState.CHECKING)
        val state: StateFlow<VersionGateState> = mutableState.asStateFlow()

        init {
            viewModelScope.launch {
                mutableState.value =
                    when (gate.check()) {
                        VersionGateResult.Proceed -> VersionGateState.PROCEED
                        VersionGateResult.Available -> VersionGateState.AVAILABLE
                        VersionGateResult.Required -> {
                            events.emit(
                                "update_blocked",
                                mapOf("app_version" to BuildConfig.VERSION_NAME.take(16)),
                            )
                            VersionGateState.REQUIRED
                        }
                    }
            }
        }

        fun later() {
            mutableState.value = VersionGateState.PROCEED
        }
    }

/**
 * @param onReady fired once this host has something real on screen — an update screen, or a
 * `BootstrapScreen` that has left §4.4's RESOLVING. `MainActivity` holds the splash until then, so
 * the checking frame below is normally never seen; it is drawn blank rather than as a spinner
 * because the only thing that would see it is a cold start slow enough to outlast the splash cap,
 * and a spinner there is a second loading screen by another name.
 */
@Composable
fun VersionGateHost(
    onRequiredUpdate: () -> Unit,
    onFlexibleUpdate: () -> Unit,
    viewModel: VersionGateViewModel = hiltViewModel(),
    onReady: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // PROCEED is not ready on its own — §4.4 still has to decide which screen the merchant lands
    // on, and `BootstrapScreen` reports that itself.
    LaunchedEffect(state) {
        if (state != VersionGateState.CHECKING && state != VersionGateState.PROCEED) onReady()
    }
    when (state) {
        VersionGateState.CHECKING -> Surface(Modifier.fillMaxSize()) {}

        VersionGateState.PROCEED -> BootstrapScreen(onReady = onReady)
        VersionGateState.REQUIRED ->
            UpdateScreen(
                title = stringResource(R.string.update_required_title),
                body = stringResource(R.string.update_required_body),
                action = stringResource(R.string.update_required_cta),
                onAction = onRequiredUpdate,
            )

        VersionGateState.AVAILABLE ->
            UpdateScreen(
                title = stringResource(R.string.update_available_title),
                body = stringResource(R.string.update_available_body),
                action = stringResource(R.string.update_required_cta),
                onAction = onFlexibleUpdate,
                later = viewModel::later,
            )
    }
}

@Composable
private fun UpdateScreen(
    title: String,
    body: String,
    action: String,
    onAction: () -> Unit,
    later: (() -> Unit)? = null,
) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = TextBody,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            PrimaryCta(text = action, onClick = onAction)
            later?.let {
                TertiaryAction(text = stringResource(R.string.update_later), onClick = it)
            }
        }
    }
}
