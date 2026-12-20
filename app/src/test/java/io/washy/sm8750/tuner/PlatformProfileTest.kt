package io.washy.sm8750.tuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformProfileTest {
    private fun scmiPower(coeff: Long, khz: Int, mv: Int): Int =
        (coeff * khz.toLong() * mv.toLong() * mv.toLong() / 1_000_000_000L).toInt()

    @Test
    fun sm89xxTrialUsesThreeDomainsAndKeepsStandaloneCdtOnFailure() {
        for (soc in listOf("SM8950", "SM8950P", "SM8975", "SM8975P")) {
            val device = parseBenchmarkDevice("""
                BOOT test-boot
                PLAN_MODEL $soc
                TOPOLOGY 1:0:0-2 2:3:3-5 0:6:6-7
                FIXED candidate
                VOLTAGE candidate
                ONLINE 0-7
                POLICY 0 1000000
                POLICY 3 2000000
                POLICY 6 3000000
            """.trimIndent())
            assertFalse(device.voltagePlanSupported)
            assertTrue(device.afterVoltageRead(true).voltagePlanSupported)
            val state = ScreenState(
                benchmarkDevice = device.afterVoltageRead(false),
                frequencyMode = FrequencyMode.FIXED,
                cdtPartition = CdtPartition("test-boot", "stock", "match", standalone = true, layoutCanEnable = true),
            )
            assertEquals(mapOf(0 to 3_000_000, 1 to 1_000_000, 2 to 2_000_000), state.config?.targets)
            val fallback = state.rejectFixedCandidate()
            assertFalse(fallback.benchmarkDevice!!.voltagePlanSupported)
            assertFalse(fallback.benchmarkDevice.canAttemptFixed)
            assertEquals(FrequencyMode.SYSTEM, fallback.config?.mode)
            assertEquals("test-boot", fallback.cdtEnableBootId)
        }
    }

    @Test
    fun sm8850CandidatesAreIndependentAndRequireVerification() {
        val device = parseBenchmarkDevice("""
            BOOT 11111111-2222-3333-4444-555555555555
            PLAN_MODEL SM8850
            FIXED candidate
            VOLTAGE candidate
            ONLINE 0-7
            POLICY 0 1000000
            POLICY 6 2000000
        """.trimIndent())
        assertFalse(device.voltagePlanSupported)
        assertEquals(ModuleAvailability.CANDIDATE, device.fixedModule)
        val failed = device.afterVoltageRead(success = false)
        assertEquals(ModuleAvailability.UNAVAILABLE, failed.voltageModule)
        assertTrue(failed.canAttemptFixed)
        assertEquals(device.frequencies, failed.frequencies)

        val verified = device.afterVoltageRead(success = true)
        assertTrue(verified.voltagePlanSupported)
        assertTrue(device.sameCpuConfiguration(verified))
        assertTrue(device.sameCpuConfiguration(failed))
        assertFalse(device.sameCpuConfiguration(verified.copy(bootId = "new-boot")))
        assertFalse(device.sameCpuConfiguration(verified.copy(online = setOf(0))))
        assertFalse(device.sameCpuConfiguration(verified.copy(frequencies = emptyMap())))
        assertFalse(device.sameCpuConfiguration(verified.copy(topology = CpuTopology.TRI_3_3_2)))
        val state = ScreenState(benchmarkDevice = verified, frequencyMode = FrequencyMode.FIXED)
        assertEquals(mapOf(0 to 1_000_000, 1 to 2_000_000), state.config?.targets)
        val fallback = state.rejectFixedCandidate()
        assertEquals(FrequencyMode.SYSTEM, fallback.frequencyMode)
        assertFalse(fallback.benchmarkDevice!!.canAttemptFixed)
        assertTrue(fallback.benchmarkDevice.voltagePlanSupported)
        assertNotNull(fallback.config)
        assertEquals(null, fallback.copy(frequencyMode = FrequencyMode.FIXED).config)
        val exact = state.copy(benchmarkDevice = verified.copy(fixedModule = ModuleAvailability.AVAILABLE))
        assertEquals(exact, exact.rejectFixedCandidate())
    }

    @Test
    fun resolvesAllSupportedSocProfiles() {
        for (model in listOf("SM8750", "SM8750P", "SM8845", "SM8850", "SM8850P", "SM8950", "SM8950P", "SM8975", "SM8975P")) {
            val profile = PlatformProfile.forSocModel(model)
            assertTrue("Expected $model supported", profile.supported)
            assertTrue("Expected $model CPR rails supported", profile.supportsCprRails)
        }
        for (model in listOf(null, "", "  ", "unknown", "SM9999")) {
            assertFalse(PlatformProfile.forSocModel(model).supported)
            assertFalse(PlatformProfile.forSocModel(model).supportsCprRails)
        }

        assertFalse(PlatformProfile.SM8750P.skipPreLoadPlanReRead)
        assertTrue(PlatformProfile.SM8845.skipPreLoadPlanReRead)
        assertEquals("SM8845", PlatformProfile.SM8845.family)

        val sm8950 = PlatformProfile.forSocModel("SM8950P")
        assertEquals("SM8950", sm8950.family)
        assertEquals(CpuTopology.TRI_3_3_2, sm8950.defaultTopology)
        assertTrue(sm8950.usesSysfsFrequencies)
        assertTrue(sm8950.strictVoltageModel)

        val sm8975 = PlatformProfile.forSocModel("SM8975")
        assertEquals("SM8975", sm8975.family)
        assertEquals(CpuTopology.TRI_3_3_2, sm8975.defaultTopology)
    }

    @Test
    fun parsesTriClusterNonMonotonicTopologyAndPresets() {
        val topology = CpuTopology.parse("1:0:0-2 2:3:3-5 0:6:6-7")
        assertEquals(3, topology.clusters.size)
        assertEquals(ClusterRole.LITTLE, topology.clusters[0].role)
        assertEquals(ClusterRole.MID, topology.clusters[1].role)
        assertEquals(ClusterRole.PRIME, topology.clusters[2].role)

        assertEquals(1, topology.domainForCore(0))
        assertEquals(1, topology.domainForCore(2))
        assertEquals(2, topology.domainForCore(3))
        assertEquals(2, topology.domainForCore(5))
        assertEquals(0, topology.domainForCore(6))
        assertEquals(0, topology.domainForCore(7))

        assertEquals(1, topology.domainForPolicy(0))
        assertEquals(2, topology.domainForPolicy(3))
        assertEquals(0, topology.domainForPolicy(6))

        // Physical order is Little (dom 1) < Mid (dom 2) < Prime (dom 0)
        assertTrue(topology.orderIndexForDomain(1) < topology.orderIndexForDomain(2))
        assertTrue(topology.orderIndexForDomain(2) < topology.orderIndexForDomain(0))

        val presets = topology.corePresets()
        assertEquals(5, presets.size)
        assertEquals((0..7).toSet(), presets[0].cores)
        assertEquals(setOf(6, 7), presets[1].cores)
        assertEquals(setOf(3, 4, 5), presets[2].cores)
        assertEquals(setOf(0, 1, 2), presets[3].cores)
        assertEquals(setOf(6), presets[4].cores)
    }

    @Test
    fun parsesSm8975TriClusterPlanWithBaselineAndVoltageReversal() {
        fun row(domain: Int, idx: Int, khz: Int, mv: Int, coeff: Long): String =
            "$domain,$idx,0,${scmiPower(coeff, khz, mv)},0,$khz,$idx"

        val report = """
            BOOT 11111111-2222-3333-4444-555555555555
            STATE CDT_WRITTEN
            CDT_DISK slt_enabled
            CDT_KEY7 1
            CDT_HAS_BACKUP 1
            CDT_PLATFORM v6
            BOOT_CDT applied
            BOOT_PLATFORM_INFO v6
            APNS_SLOT unknown
            ONLINE 0-7
            BASELINE_SOURCE persisted
            TOPOLOGY 1:0:0-2 2:3:3-5 0:6:6-7
            PLAN_MODEL SM8975
            CDT_FLASH_SUPPORTED 0
            BEGIN baseline
            # boot_id=00000000-0000-0000-0000-000000000000
            ${row(0, 0, 2_000_000, 740, 150)}
            ${row(0, 1, 5_000_000, 1120, 150)}
            ${row(1, 0, 1_000_000, 580, 75)}
            ${row(1, 1, 3_400_000, 880, 75)}
            ${row(2, 0, 1_500_000, 620, 100)}
            ${row(2, 1, 4_000_000, 960, 100)}
            BEGIN current
            ${row(0, 0, 2_000_000, 728, 150)}
            ${row(0, 1, 5_000_000, 1108, 150)}
            ${row(1, 0, 1_000_000, 568, 75)}
            ${row(1, 1, 3_400_000, 868, 75)}
            ${row(2, 0, 1_500_000, 608, 100)}
            ${row(2, 1, 4_000_000, 948, 100)}
            END
        """.trimIndent()

        val plan = parsePlan(report)
        assertEquals("SM8975", plan.planModel)
        assertEquals(CpuTopology.TRI_3_3_2, plan.topology)
        assertEquals(BaselineSource.PERSISTED, plan.baselineSource)
        assertNotNull(plan.baseline)
        assertEquals(6, plan.current.size)

        val primeMax = plan.current.single { it.domain == 0 && it.khz == 5_000_000 }
        val littleMax = plan.current.single { it.domain == 1 && it.khz == 3_400_000 }
        val midMax = plan.current.single { it.domain == 2 && it.khz == 4_000_000 }
        assertEquals(1108, primeMax.millivolts)
        assertEquals(868, littleMax.millivolts)
        assertEquals(948, midMax.millivolts)

        val basePrimeMax = plan.baseline!!.single { it.domain == 0 && it.khz == 5_000_000 }
        assertEquals(1120, basePrimeMax.millivolts)
        val unknown = report.replace("BOOT_CDT applied", "BOOT_CDT unknown")
        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(parsePlan(unknown), null))
        val rebooted = unknown.replace("BEGIN baseline", "BASELINE_PREVIOUS_BOOT 1\nBEGIN baseline")
        val xbl = rebooted.replace("BOOT_CDT unknown", "BOOT_CDT unknown\nXBL_CDT matched")
        assertEquals(RailKey7State.ACTIVE, resolveRailKey7State(parsePlan(xbl), null))
        assertEquals(RailKey7State.INFERRED, resolveRailKey7State(parsePlan(rebooted), null))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSm8950PlanWithMismatchedScmiPower() {
        val badReport = """
            BOOT 11111111-2222-3333-4444-555555555555
            STATE STOCK_UNMODIFIED
            CDT_DISK stock
            CDT_KEY7 absent
            CDT_HAS_BACKUP 0
            CDT_PLATFORM v5
            BOOT_CDT not_found
            BOOT_PLATFORM_INFO v5
            APNS_SLOT unknown
            ONLINE 0-7
            BASELINE_SOURCE current_stock
            TOPOLOGY 1:0:0-2 2:3:3-5 0:6:6-7
            PLAN_MODEL SM8950
            CDT_FLASH_SUPPORTED 1
            BEGIN current
            0,0,0,123456,0,5000000,0
            1,0,0,${scmiPower(75, 2_400_000, 700)},0,2400000,0
            2,0,0,${scmiPower(100, 3_600_000, 860)},0,3600000,0
            END
        """.trimIndent()
        parsePlan(badReport)
    }

    @Test
    fun parsesTriClusterBenchmarkDeviceAndLoadStats() {
        val freqOutput = """
            BOOT 11111111-2222-3333-4444-555555555555
            PLAN_MODEL SM8975
            TOPOLOGY 1:0:0-2 2:3:3-5 0:6:6-7
            FIXED 1
            VOLTAGE 1
            ONLINE 0-7
            POLICY 0 1000000 3400000
            POLICY 3 1500000 4000000
            POLICY 6 2000000 5000000
        """.trimIndent()

        val device = parseBenchmarkDevice(freqOutput)
        assertEquals(CpuTopology.TRI_3_3_2, device.topology)
        assertEquals(listOf(1_000_000, 3_400_000), device.frequencies[1])
        assertEquals(listOf(1_500_000, 4_000_000), device.frequencies[2])
        assertEquals(listOf(2_000_000, 5_000_000), device.frequencies[0])

        val config = LoadConfig(
            cores = (0..7).toSet(),
            threads = 8,
            seconds = 15,
            mode = FrequencyMode.FIXED,
            targets = mapOf(0 to 5_000_000, 1 to 3_400_000, 2 to 4_000_000),
            workload = WorkloadKind.FP,
            topology = device.topology,
        )
        assertTrue(config.valid)

        val loadOutput = buildString {
            appendLine("TIME 15000000000 0 15000000000")
            for (core in 0..7) {
                val cycles = when (core) {
                    in 0..2 -> 51_000_000_000L // 3400 MHz
                    in 3..5 -> 60_000_000_000L // 4000 MHz
                    else -> 75_000_000_000L    // 5000 MHz
                }
                appendLine("CPU $core 1 15000000000 1000 $cycles 0 0 0 0 0 300000000000 0")
            }
            appendLine("FREQ 0 1000000 0")
            appendLine("FREQ 0 3400000 1500")
            appendLine("FREQ 3 1500000 0")
            appendLine("FREQ 3 4000000 1500")
            appendLine("FREQ 6 2000000 0")
            appendLine("FREQ 6 5000000 1500")
            appendLine("LIMIT 0 3400000 3400000 3400000 3400000 3400000")
            appendLine("LIMIT 3 4000000 4000000 4000000 4000000 4000000")
            appendLine("LIMIT 6 5000000 5000000 5000000 5000000 5000000")
            appendLine("PVC_STATUS skipped")
            appendLine("DONE")
            appendLine("FINISH")
        }

        val stats = parseLoadStats(loadOutput, config, device.frequencies, allowExtraFrequencies = true)
        assertNotNull(stats)
        assertEquals(setOf(0, 1, 2), stats!!.policies.keys)
        assertEquals(3400.0, stats.policies.getValue(1).weightedAvgMhz, 0.01)
        assertEquals(4000.0, stats.policies.getValue(2).weightedAvgMhz, 0.01)
        assertEquals(5000.0, stats.policies.getValue(0).weightedAvgMhz, 0.01)

        val plan = listOf(
            Level(0, 0, 2_000_000, scmiPower(150, 2_000_000, 728), 150),
            Level(0, 1, 5_000_000, scmiPower(150, 5_000_000, 1108), 150),
            Level(1, 0, 1_000_000, scmiPower(75, 1_000_000, 568), 75),
            Level(1, 1, 3_400_000, scmiPower(75, 3_400_000, 868), 75),
            Level(2, 0, 1_500_000, scmiPower(100, 1_500_000, 608), 100),
            Level(2, 1, 4_000_000, scmiPower(100, 4_000_000, 948), 100),
        )
        val run = LoadRun(config, plan, stats, 0, 0)
        val summary = run.summary
        assertTrue(summary === run.summary)
        assertEquals(VoltageSourceKind.SCMI_MODEL, summary.overallSource)
        assertFalse(summary.anyClockStretch)
        assertEquals(1108.0, summary.clusters.getValue(0).rmsVoltageMv!!, 0.01)
        assertEquals(868.0, summary.clusters.getValue(1).rmsVoltageMv!!, 0.01)
        assertEquals(948.0, summary.clusters.getValue(2).rmsVoltageMv!!, 0.01)
    }
}
