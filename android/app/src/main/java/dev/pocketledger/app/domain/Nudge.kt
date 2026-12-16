package dev.pocketledger.app.domain

import java.time.Duration

/** The three automatic phone-verification asks approved for v1. */
enum class NudgeTrigger(
    val wire: String,
) {
    DAY_2("day_2"),
    AFTER_10TH_ENTRY("after_10th_entry"),
    DAY_7("day_7"),
    ;

    companion object {
        fun fromWire(value: String): NudgeTrigger? = entries.firstOrNull { it.wire == value }
    }
}

/** The persisted part of one trigger, detached from Room so every boundary is a JVM test. */
data class NudgeRecord(
    val key: String,
    val lastShownAt: Long?,
    val shownCount: Int,
)

data class NudgeFacts(
    val nowMillis: Long,
    val onboardingCompletedAt: Long?,
    val tenthEntryAt: Long?,
    val permanentlyDisabled: Boolean,
)

/**
 * Pure §13 scheduling policy.
 *
 * Due triggers are ordered by when they became due. That preserves the contextual tenth-entry ask
 * when it happened first while keeping day 2 ahead of day 7 for a merchant who simply returns
 * late. The enum order is the deterministic tie-break when two instants are identical.
 */
object NudgePolicy {
    const val DISABLED_KEY = "_disabled"
    const val MAX_TOTAL = 2
    val MIN_GAP: Duration = Duration.ofDays(3)

    fun next(
        facts: NudgeFacts,
        records: List<NudgeRecord>,
    ): NudgeTrigger? {
        if (facts.permanentlyDisabled || isDisabled(records)) return null
        if (!capsAllowAnother(facts.nowMillis, records)) return null

        val alreadyShown =
            records
                .filter { it.shownCount > 0 }
                .mapNotNull { NudgeTrigger.fromWire(it.key) }
                .toSet()

        return buildList {
            facts.onboardingCompletedAt?.let { completed ->
                add(DueNudge(NudgeTrigger.DAY_2, completed.saturatedPlus(Duration.ofDays(2).toMillis())))
                add(DueNudge(NudgeTrigger.DAY_7, completed.saturatedPlus(Duration.ofDays(7).toMillis())))
            }
            facts.tenthEntryAt?.let { add(DueNudge(NudgeTrigger.AFTER_10TH_ENTRY, it)) }
        }.asSequence()
            .filter { it.dueAt <= facts.nowMillis && it.trigger !in alreadyShown }
            .sortedWith(compareBy<DueNudge> { it.dueAt }.thenBy { it.trigger.ordinal })
            .map { it.trigger }
            .firstOrNull()
    }

    fun canClaim(
        trigger: NudgeTrigger,
        nowMillis: Long,
        records: List<NudgeRecord>,
    ): Boolean =
        !isDisabled(records) &&
            records.none { it.key == trigger.wire && it.shownCount > 0 } &&
            capsAllowAnother(nowMillis, records)

    private fun capsAllowAnother(
        nowMillis: Long,
        records: List<NudgeRecord>,
    ): Boolean {
        val shown =
            records.filter {
                it.shownCount > 0 && NudgeTrigger.fromWire(it.key) != null
            }
        if (shown.sumOf { it.shownCount } >= MAX_TOTAL) return false

        val lastShown = shown.mapNotNull { it.lastShownAt }.maxOrNull() ?: return true
        if (nowMillis < lastShown) return false
        return nowMillis - lastShown >= MIN_GAP.toMillis()
    }

    private fun isDisabled(records: List<NudgeRecord>): Boolean = records.any { it.key == DISABLED_KEY && it.shownCount > 0 }

    private fun Long.saturatedPlus(other: Long): Long = if (this > Long.MAX_VALUE - other) Long.MAX_VALUE else this + other

    private data class DueNudge(
        val trigger: NudgeTrigger,
        val dueAt: Long,
    )
}
