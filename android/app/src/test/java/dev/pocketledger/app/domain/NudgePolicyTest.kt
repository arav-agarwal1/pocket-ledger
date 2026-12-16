package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class NudgePolicyTest {
    private val start = Instant.parse("2026-07-01T00:00:00Z").toEpochMilli()

    @Test
    fun `day 2 is closed one millisecond before its boundary`() {
        assertNull(next(now = start + days(2) - 1))
    }

    @Test
    fun `day 2 opens exactly at its boundary`() {
        assertEquals(NudgeTrigger.DAY_2, next(now = start + days(2)))
    }

    @Test
    fun `the tenth entry opens exactly at its recorded instant`() {
        val tenth = start + Duration.ofHours(3).toMillis()

        assertNull(next(now = tenth - 1, onboarding = null, tenth = tenth))
        assertEquals(
            NudgeTrigger.AFTER_10TH_ENTRY,
            next(now = tenth, onboarding = null, tenth = tenth),
        )
    }

    @Test
    fun `day 7 opens at its boundary after day 2 was shown`() {
        val day2 = shown(NudgeTrigger.DAY_2, start + days(2))

        assertNull(next(now = start + days(7) - 1, tenth = null, records = listOf(day2)))
        assertEquals(
            NudgeTrigger.DAY_7,
            next(now = start + days(7), tenth = null, records = listOf(day2)),
        )
    }

    @Test
    fun `a trigger can never be claimed twice`() {
        val day2 = shown(NudgeTrigger.DAY_2, start + days(2))

        assertEquals(
            false,
            NudgePolicy.canClaim(
                NudgeTrigger.DAY_2,
                start + days(30),
                listOf(day2),
            ),
        )
    }

    @Test
    fun `three day gap is closed one millisecond before the boundary`() {
        val first = shown(NudgeTrigger.AFTER_10TH_ENTRY, start)

        assertNull(
            next(
                now = start + days(3) - 1,
                records = listOf(first),
            ),
        )
    }

    @Test
    fun `three day gap opens exactly at the boundary`() {
        val first = shown(NudgeTrigger.AFTER_10TH_ENTRY, start)

        assertEquals(
            NudgeTrigger.DAY_2,
            next(
                now = start + days(3),
                records = listOf(first),
            ),
        )
    }

    @Test
    fun `two total displays permanently cap the engine`() {
        val records =
            listOf(
                shown(NudgeTrigger.AFTER_10TH_ENTRY, start),
                shown(NudgeTrigger.DAY_2, start + days(3)),
            )

        assertNull(next(now = start + days(30), records = records))
    }

    @Test
    fun `legacy repeated count also consumes the total cap`() {
        val record =
            NudgeRecord(
                key = NudgeTrigger.DAY_2.wire,
                lastShownAt = start,
                shownCount = 2,
            )

        assertNull(next(now = start + days(30), records = listOf(record)))
    }

    @Test
    fun `verification disables before any trigger is considered`() {
        assertNull(next(now = start + days(30), disabled = true))
    }

    @Test
    fun `persisted disable survives a later unverified account row`() {
        val marker = NudgeRecord(NudgePolicy.DISABLED_KEY, null, 1)

        assertNull(next(now = start + days(30), records = listOf(marker)))
    }

    @Test
    fun `clock moving backwards cannot bypass the spacing cap`() {
        val future = shown(NudgeTrigger.AFTER_10TH_ENTRY, start + days(10))

        assertNull(next(now = start + days(5), records = listOf(future)))
    }

    @Test
    fun `oldest due trigger wins and enum order breaks equal instants`() {
        assertEquals(
            NudgeTrigger.AFTER_10TH_ENTRY,
            next(now = start + days(8), tenth = start + days(1)),
        )
        assertEquals(
            NudgeTrigger.DAY_2,
            next(now = start + days(8), tenth = start + days(2)),
        )
    }

    private fun next(
        now: Long,
        onboarding: Long? = start,
        tenth: Long? = start + days(4),
        disabled: Boolean = false,
        records: List<NudgeRecord> = emptyList(),
    ): NudgeTrigger? =
        NudgePolicy.next(
            NudgeFacts(
                nowMillis = now,
                onboardingCompletedAt = onboarding,
                tenthEntryAt = tenth,
                permanentlyDisabled = disabled,
            ),
            records,
        )

    private fun shown(
        trigger: NudgeTrigger,
        at: Long,
    ) = NudgeRecord(trigger.wire, at, 1)

    private fun days(value: Long): Long = Duration.ofDays(value).toMillis()
}
