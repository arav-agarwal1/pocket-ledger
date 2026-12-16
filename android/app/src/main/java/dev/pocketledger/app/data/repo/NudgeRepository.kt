package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.dao.NudgeDao
import dev.pocketledger.app.data.local.dao.record
import dev.pocketledger.app.domain.NudgeFacts
import dev.pocketledger.app.domain.NudgePolicy
import dev.pocketledger.app.domain.NudgeTrigger
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/** Locally persisted, deterministic and deliberately independent of the analytics queue. */
@Singleton
class NudgeRepository
    @Inject
    constructor(
        private val accountDao: AccountDao,
        private val appStateDao: AppStateDao,
        private val entryDao: EntryDao,
        private val nudgeDao: NudgeDao,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
    ) {
        suspend fun claimNextEligible(): NudgeTrigger? {
            val account = accountDao.find()
            if (account?.phoneVerifiedAt != null) {
                nudgeDao.disablePermanently()
                return null
            }

            val nowMillis = clock.millis()
            val records = nudgeDao.all().map { it.record() }
            val trigger =
                NudgePolicy.next(
                    facts =
                        NudgeFacts(
                            nowMillis = nowMillis,
                            onboardingCompletedAt =
                                appStateDao
                                    .find(AppState.ONBOARDING_COMPLETE)
                                    ?.toLongOrNull(),
                            tenthEntryAt = entryDao.tenthEntryAt()?.toEpochMilli(),
                            permanentlyDisabled = false,
                        ),
                    records = records,
                ) ?: return null

            if (!nudgeDao.claim(trigger, nowMillis)) return null
            events.emitBestEffort("nudge_shown", mapOf("trigger" to trigger.wire))
            return trigger
        }

        suspend fun dismissed(trigger: NudgeTrigger) {
            events.emitBestEffort("nudge_dismissed", mapOf("trigger" to trigger.wire))
        }

        suspend fun accepted(trigger: NudgeTrigger) {
            events.emitBestEffort("nudge_accepted", mapOf("trigger" to trigger.wire))
        }
    }
