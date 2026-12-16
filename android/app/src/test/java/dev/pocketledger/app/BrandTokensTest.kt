package dev.pocketledger.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.ui.theme.Amber500
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.SurfaceWhite
import dev.pocketledger.app.ui.theme.TextPrimary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/** Guards the brand tokens against drift from docs/ARCHITECTURE.md. */
class BrandTokensTest {
    @Test
    fun primaryAmberMatchesBrandToken() {
        assertEquals(Color(0xFFFFC107), Amber500)
    }

    @Test
    fun appShellIsPlainWhite() {
        assertEquals(Color(0xFFFFFFFF), SurfaceWhite)
    }

    @Test
    fun primaryTextIsNeverPureBlack() {
        assertNotEquals(Color(0xFF000000), TextPrimary)
    }

    @Test
    fun visualGeometryMatchesAnnotatedSystem() {
        assertEquals(6.dp, LedgerVisualTokens.BadgeRadius)
        assertEquals(16.dp, LedgerVisualTokens.FieldRadius)
        assertEquals(20.dp, LedgerVisualTokens.CardRadius)
        assertEquals(24.dp, LedgerVisualTokens.HeroRadius)
        assertEquals(24.dp, LedgerVisualTokens.SheetRadius)
        assertEquals(28.dp, LedgerVisualTokens.ActionRadius)
        assertEquals(20.dp, LedgerVisualTokens.ScreenHorizontalPadding)
        assertEquals(3.dp, LedgerVisualTokens.HeaderElevation)
        assertEquals(2.dp, LedgerVisualTokens.CardElevation)
        assertEquals(12.dp, LedgerVisualTokens.BottomActionElevation)
    }
}
