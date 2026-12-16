package dev.pocketledger.app.ui.tips

import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.FeatureFlagKeys
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.KhataPreferencesRepository
import dev.pocketledger.app.data.repo.RemoteSettingsKeys
import dev.pocketledger.app.data.repo.RemoteSettingsRepository
import dev.pocketledger.app.data.sync.FakeAppStateDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `docs/SPEC.md` §12b's coach marks.
 *
 * The rule worth protecting is *"once per device, whichever way it ends"*. A merchant who tapped
 * Skip has been shown the tips, and a build that forgets that shows a dimmed overlay over his
 * khata every time he opens the app — which is a far worse defect than never showing them at all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@DisplayName("§12b first-open tips")
class TipsTest {
    private val dispatcher = StandardTestDispatcher()
    private val appState = FakeAppStateDao()
    private val flagState = FakeAppStateDao()
    private val settingsState = FakeAppStateDao()
    private val events = RecordingEventSink()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private suspend fun viewModel(
        enabled: Boolean = true,
        maxSteps: Int? = null,
    ): TipsViewModel {
        val flags = FeatureFlagRepository(flagState, kotlinx.serialization.json.Json)
        flags.store(mapOf(FeatureFlagKeys.TIPS_ENABLED to enabled))
        val settings = RemoteSettingsRepository(settingsState, kotlinx.serialization.json.Json)
        settings.store(
            maxSteps?.let { mapOf(RemoteSettingsKeys.TIPS_MAX_STEPS to it.toString()) } ?: emptyMap(),
        )
        return TipsViewModel(KhataPreferencesRepository(appState), events, flags, settings)
    }

    @Test
    @DisplayName("first open shows five steps, starting at the first")
    fun firstOpenShowsTheSequence() =
        runTest(dispatcher) {
            val model = viewModel()

            model.start()
            runCurrent()

            assertTrue(model.state.value.visible)
            assertEquals(0, model.state.value.index)
            assertEquals(TipStep.entries.toList(), model.state.value.steps)
            assertEquals(TipStep.SHOP, model.state.value.current)
        }

    @Test
    @DisplayName("tapping through to the end finishes and writes the flag")
    fun tappingThroughFinishes() =
        runTest(dispatcher) {
            val model = viewModel()
            model.start()
            runCurrent()

            repeat(TipStep.entries.size) {
                model.next()
                runCurrent()
            }

            assertFalse(model.state.value.visible)
            assertEquals("true", appState.values[AppState.TIPS_COMPLETED])
            assertTrue("tips_completed" in events.names)
        }

    /** §12b: Skip is on every step and ends the sequence exactly as finishing does. */
    @Test
    @DisplayName("skipping mid-sequence ends it and writes the same flag")
    fun skippingEndsTheSequence() =
        runTest(dispatcher) {
            val model = viewModel()
            model.start()
            runCurrent()
            model.next()
            runCurrent()

            model.skip()
            runCurrent()

            assertFalse(model.state.value.visible)
            assertEquals("true", appState.values[AppState.TIPS_COMPLETED])
            // Where merchants give up is the only thing that says whether there are too many.
            assertEquals(1, events.props["tips_skipped"]?.get("index"))
        }

    /**
     * The defect this suite exists for. A merchant who skipped must not be shown the overlay again
     * on his next cold start — and "next cold start" is a fresh view model over the same storage.
     */
    @Test
    @DisplayName("a merchant who skipped is never shown them again")
    fun theSequenceNeverRunsTwice() =
        runTest(dispatcher) {
            val first = viewModel()
            first.start()
            runCurrent()
            first.skip()
            runCurrent()

            val afterRestart = viewModel()
            afterRestart.start()
            runCurrent()

            assertFalse(afterRestart.state.value.visible)
        }

    @Test
    @DisplayName("the flag off means the overlay never appears")
    fun theFlagWithholdsTheSequence() =
        runTest(dispatcher) {
            val model = viewModel(enabled = false)

            model.start()
            runCurrent()

            assertFalse(model.state.value.visible)
            // Nothing was shown, so nothing is recorded and nothing is marked done — switching the
            // flag back on later must still show them.
            assertTrue(events.names.isEmpty())
            assertEquals(null, appState.values[AppState.TIPS_COMPLETED])
        }

    /** §12a's cap trims from the end, so the last one dropped is always the least urgent. */
    @Test
    @DisplayName("the remote cap trims the sequence from the end")
    fun theRemoteCapTrimsFromTheEnd() =
        runTest(dispatcher) {
            val model = viewModel(maxSteps = 3)

            model.start()
            runCurrent()

            assertEquals(
                listOf(TipStep.SHOP, TipStep.SEARCH, TipStep.ADD_CUSTOMER),
                model.state.value.steps,
            )

            repeat(3) {
                model.next()
                runCurrent()
            }
            assertFalse(model.state.value.visible)
            assertTrue("tips_completed" in events.names)
        }

    @Test
    @DisplayName("every step is viewed exactly once, in order")
    fun everyStepIsRecordedInOrder() =
        runTest(dispatcher) {
            val model = viewModel()
            model.start()
            runCurrent()
            repeat(TipStep.entries.size - 1) {
                model.next()
                runCurrent()
            }

            assertEquals(
                List(TipStep.entries.size) { it },
                events.all.filter { it.first == "tips_step_view" }.map { it.second["index"] },
            )
        }
}

/** Records what §10 would have queued, without a database behind it. */
private class RecordingEventSink : EventSink {
    val all = mutableListOf<Pair<String, Map<String, Any?>>>()

    val names: List<String> get() = all.map { it.first }

    val props: Map<String, Map<String, Any?>> get() = all.toMap()

    override suspend fun emit(
        name: String,
        props: Map<String, Any?>,
        shopId: String?,
    ) {
        all += name to props
    }
}
