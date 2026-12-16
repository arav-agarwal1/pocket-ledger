package dev.pocketledger.app.ui.splash

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppSplashScreenTest {
    @Test
    fun splashUsesRequestedOneToTwoSecondWindow() {
        assertTrue(SPLASH_DURATION_MILLIS in 1_000L..2_000L)
        assertEquals(1_500L, SPLASH_DURATION_MILLIS)
        assertEquals(1_100L, remainingSplashDuration(elapsedMillis = 400L))
        assertEquals(0L, remainingSplashDuration(elapsedMillis = 1_600L))
    }

    @Test
    fun splashIsClaimedOnlyOnceByAnActivityTask() {
        val state = LaunchSplashState()

        assertTrue(state.takeIfPending())
        assertEquals(false, state.takeIfPending())
    }
}
