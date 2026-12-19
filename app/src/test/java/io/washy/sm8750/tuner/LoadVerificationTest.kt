package io.washy.sm8750.tuner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadVerificationTest {
    private val plan = DevicePlan(
        "boot", PlanState.STOCK_UNMODIFIED, "stock", "", false, "", "", "", "",
        BaselineSource.NONE, setOf(0), null, listOf(Level(0, 0, 1000000, 48000, 75L)),
    )
    private val stats = LoadStats(5000000000L, 0, 0, emptyList(), emptyMap(), PvcCaptureStatus.SKIPPED, emptyList())
    private val config = LoadConfig(setOf(0), 1, 5, FrequencyMode.SYSTEM, emptyMap())

    @Test
    fun trialFailureBeforeOrAfterLoadKeepsCpuStatsAndDropsVoltage() = runBlocking {
        for (mode in listOf(FrequencyMode.SYSTEM, FrequencyMode.MAX)) {
            for (failAt in 1..2) {
                val checks = mutableListOf<DevicePlan?>()
                var warnings = 0
                val run = runVerifiedLoad(config.copy(mode = mode), plan, { expected ->
                    checks.add(expected)
                    if (checks.size == failAt) throw CandidateScmiUnavailable("trial failed")
                }, { warnings++ }, { null }) { stats }
                assertEquals(listOf(plan, if (failAt == 1) null else plan), checks)
                assertEquals(1, warnings)
                assertSame(stats, requireNotNull(run).stats)
                assertTrue(run.plan.isEmpty())
            }
        }
    }

    @Test
    fun verifiedPlanRemainsAvailable() = runBlocking {
        val run = runVerifiedLoad(config, plan, { assertSame(plan, it) }, { throw it }, { 1 }) { stats }
        assertEquals(plan.current, run?.plan)
    }

    @Test
    fun otherFailuresAndCancellationStillAbort() = runBlocking {
        for (failure in listOf(IllegalStateException("state changed"), CancellationException())) {
            for (failAt in 1..2) {
                var checks = 0
                var measured = false
                val result = runCatching {
                    runVerifiedLoad(config, plan, {
                        if (++checks == failAt) throw failure
                        throw CandidateScmiUnavailable("trial failed")
                    }, {}, { null }) { measured = true; stats }
                }
                assertSame(failure, result.exceptionOrNull())
                assertEquals(failAt == 2, measured)
            }
        }
    }
}
