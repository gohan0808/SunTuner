package io.washy.sm8750.tuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CprRailPlanTest {
    @Test
    fun failedRefreshDiscardsPreviousOverviewAndExposesError() {
        val overview = parseCprRailOverview("""
            CPR_OK version=2 engine=v300 cpr_rev=2
            RAIL id=0x101 name=CX func=2 aging=0 step_uv=4000 modes=1
            MODE id=0x101 idx=0 corner=26 stock_hi=700 stock_lo=660 key7_hi=688 key7_lo=648
            CPR_END elapsed_us=10
        """.trimIndent())
        val loading = CprRailUiState(overview = overview, loading = true)
        assertEquals(CprRailUiState(error = "read failed"), loading.refreshFailed("read failed"))
    }

    @Test
    fun standaloneCdtUsesBootLogAndSameBootMarker() {
        fun state(disk: String, boot: String, pending: Boolean = false): RailKey7State {
            val output = """
                BOOT b1
                CDT_DISK=$disk
                CDT_BACKUP_STATUS=enabled_match
                CDT_STANDALONE=1
                BOOT_CDT=$boot
                CDT_PENDING_REBOOT=${if (pending) 1 else 0}
            """.trimIndent()
            val partition = CdtCommandTrace(output, 0, null).parsePartition()
            return resolveRailKey7State(null, partition)
        }

        assertEquals(RailKey7State.PENDING_REBOOT, state("slt_enabled", "not_found"))
        assertEquals(RailKey7State.PENDING_REBOOT, state("slt_enabled", "applied", pending = true))
        assertEquals(RailKey7State.LOADED, state("slt_enabled", "applied"))
        assertEquals(RailKey7State.UNCONFIRMED, state("slt_enabled", "unknown"))
        assertEquals(RailKey7State.STOCK, state("stock", "not_found"))
    }

    @Test
    fun parsesCprRailToolOutputAccurately() {
        val sample = """
            SLOT _b
            SOC_MODEL SM8750
            SOC_REV 2.0
            CPR_OK version=1 chip_ver=0x20000 cpr_rev=2 hash=9F4F9F7E5BF66E59768F104A991F1FD1 cpr_bin_entries=97 elapsed_us=2592
            RAIL id=0x104 name=VDDA func=1 aging=0 step_uv=4000 modes=5
            MODE id=0x104 idx=0 corner=1 stock_hi=352 stock_lo=352 key7_hi=352 key7_lo=352 slt_uv=0
            MODE id=0x104 idx=1 corner=7 stock_hi=612 stock_lo=612 key7_hi=588 key7_lo=588 slt_uv=-25000
            MODE id=0x104 idx=2 corner=11 stock_hi=704 stock_lo=704 key7_hi=680 key7_lo=680 slt_uv=-25000
            MODE id=0x104 idx=3 corner=15 stock_hi=740 stock_lo=740 key7_hi=716 key7_lo=716 slt_uv=-25000
            MODE id=0x104 idx=4 corner=19 stock_hi=824 stock_lo=824 key7_hi=824 key7_lo=824 slt_uv=-25000
            RAIL id=0x103 name=GFX func=4 aging=1 step_uv=4000 modes=2
            MODE id=0x103 idx=0 corner=3 stock_hi=476 stock_lo=452 key7_hi=460 key7_lo=452 slt_uv=-15000
            MODE id=0x103 idx=1 corner=24 stock_hi=936 stock_lo=904 key7_hi=924 key7_lo=892 slt_uv=-10000
            CPR_END elapsed_us=3106
        """.trimIndent()

        val overview = parseCprRailOverview(sample)
        assertEquals("_b", overview.slot)
        assertEquals("SM8750", overview.socModel)
        assertEquals("2.0", overview.socRev)
        assertEquals(2, overview.cprRev)
        assertEquals(97, overview.cprBinEntries)
        assertEquals(3106L, overview.elapsedUs)
        assertEquals(2, overview.rails.size)
        assertEquals(2, overview.affectedRailCount)
        assertEquals(1, overview.exactRailCount)

        val ebi = overview.rails[0]
        assertEquals(0x104, ebi.id)
        assertFalse(ebi.hasAgingSensor)
        assertFalse(ebi.isClosedLoop)
        assertEquals(3, ebi.affectedLevels)
        assertEquals(-24, ebi.maxDropMv)
        assertEquals(-24, ebi.minDropMv)
        assertEquals(0, ebi.levels[0].deltaHiMv)
        assertEquals(0, ebi.levels[4].deltaHiMv)

        val gfx = overview.rails[1]
        assertEquals(0x103, gfx.id)
        assertTrue(gfx.hasAgingSensor)
        assertTrue(gfx.isClosedLoop)
        assertTrue(gfx.hasStockFloorDifference)
        assertTrue(gfx.hasFloorDifference)
        assertFalse(ebi.hasStockFloorDifference)
        assertEquals(352, ebi.minStockMv)
        assertEquals(824, ebi.maxStockMv)
        assertEquals(-16, gfx.maxDropMv)
        assertEquals(-12, gfx.minDropMv)
        assertEquals("RET", cornerTag(ebi.levels[0]))
        assertEquals("LowSVS", cornerTag(ebi.levels[1]))
        assertEquals("SVS", cornerTag(ebi.levels[2]))
        assertEquals("NOM", cornerTag(ebi.levels[3]))
        assertEquals("Turbo", cornerTag(ebi.levels[4]))
    }

    @Test
    fun parsesSm8850AndSm8845V2OutputWithShiftedCorners() {
        val sample = """
            SLOT _a
            SOC_MODEL SM8845
            SOC_REV 1.0
            CPR_OK version=2 engine=v253 chip_ver=0x10000 cpr_rev=1 hash=348F3CE0BEA1FF2507F8D33300F32F74 cpr_bin_entries=115 qfprom_regions=1 elapsed_us=2598
            RAIL id=0x104 name=VDDA func=1 aging=0 step_uv=4000 modes=5
            MODE id=0x104 idx=0 corner=1 vlvl=16 stock_hi=352 stock_lo=352 key7_hi=352 key7_lo=352 slt_uv=0
            MODE id=0x104 idx=1 corner=9 vlvl=64 stock_hi=576 stock_lo=576 key7_hi=576 key7_lo=576 slt_uv=-25000
            MODE id=0x104 idx=2 corner=14 vlvl=128 stock_hi=632 stock_lo=632 key7_hi=608 key7_lo=608 slt_uv=-25000
            MODE id=0x104 idx=3 corner=18 vlvl=256 stock_hi=656 stock_lo=656 key7_hi=656 key7_lo=656 slt_uv=-25000
            MODE id=0x104 idx=4 corner=22 vlvl=384 stock_hi=768 stock_lo=768 key7_hi=768 key7_lo=768 slt_uv=-25000
            RAIL id=0x103 name=GFX func=4 aging=1 step_uv=4000 modes=3
            MODE id=0x103 idx=0 corner=4 vlvl=51 stock_hi=612 stock_lo=588 key7_hi=600 key7_lo=576 slt_uv=-10000
            MODE id=0x103 idx=1 corner=11 vlvl=76 stock_hi=696 stock_lo=672 key7_hi=684 key7_lo=660 slt_uv=-10000
            MODE id=0x103 idx=2 corner=30 vlvl=480 stock_hi=1052 stock_lo=1052 key7_hi=1052 key7_lo=1052 slt_uv=-10000
            CPR_END elapsed_us=2650
        """.trimIndent()

        val overview = parseCprRailOverview(sample)
        assertEquals("SM8845", overview.socModel)
        assertEquals(115, overview.cprBinEntries)
        assertEquals(2, overview.rails.size)

        val ebi = overview.rails[0]
        assertEquals("RET", cornerTag(ebi.levels[0]))
        assertEquals("LowSVS", cornerTag(ebi.levels[1]))
        assertEquals("SVS", cornerTag(ebi.levels[2]))
        assertEquals("NOM", cornerTag(ebi.levels[3]))
        assertEquals("Turbo", cornerTag(ebi.levels[4]))
        assertEquals(-24, ebi.maxDropMv)

        val gfx = overview.rails[1]
        assertEquals("MinSVS D1.5", cornerTag(gfx.levels[0]))
        assertEquals("LowSVS L0.5", cornerTag(gfx.levels[1]))
        assertEquals("SuperTurbo", cornerTag(gfx.levels[2]))
        assertEquals(R.string.corner_peak, cornerMeaningRes(gfx.levels[2]))
    }

    @Test
    fun parsesSm8975AndSm8950V300OutputWithDispBxMxgAndExtendedCorners() {
        val sample = """
            SLOT _a
            SOC_MODEL SM8975
            SOC_REV 1.0
            CPR_OK version=3 engine=v300 chip_ver=0x10000 cpr_rev=1 hash=00000000000000000000000000000000 cpr_bin_entries=142 qfprom_regions=1 elapsed_us=1420
            RAIL id=0x112 name=BX func=2 aging=0 step_uv=4000 modes=2
            MODE id=0x112 idx=0 corner=3 vlvl=49 stock_hi=520 stock_lo=496 key7_hi=512 key7_lo=488 slt_uv=-10000
            MODE id=0x112 idx=1 corner=36 vlvl=418 stock_hi=900 stock_lo=868 key7_hi=888 key7_lo=856 slt_uv=-10000
            RAIL id=0x10a name=MXG func=2 aging=0 step_uv=4000 modes=2
            MODE id=0x10a idx=0 corner=9 vlvl=55 stock_hi=560 stock_lo=560 key7_hi=548 key7_lo=548 slt_uv=-10000
            MODE id=0x10a idx=1 corner=41 vlvl=450 stock_hi=980 stock_lo=980 key7_hi=968 key7_lo=968 slt_uv=-10000
            RAIL id=0x10b name=DISP_CX func=1 aging=0 step_uv=4000 modes=2
            MODE id=0x10b idx=0 corner=25 vlvl=225 stock_hi=700 stock_lo=700 key7_hi=688 key7_lo=688 slt_uv=-10000
            MODE id=0x10b idx=1 corner=46 vlvl=458 stock_hi=940 stock_lo=940 key7_hi=928 key7_lo=928 slt_uv=-10000
            CPR_END elapsed_us=1510
        """.trimIndent()

        val overview = parseCprRailOverview(sample)
        assertEquals("SM8975", overview.socModel)
        assertEquals(3, overview.rails.size)

        val bxDesc = descriptorForRail(0x112, "BX")
        assertEquals("BX", bxDesc.code)
        assertEquals(RailCategory.MEMORY_BUS, bxDesc.category)
        assertEquals(R.string.rail_bx_title, bxDesc.titleRes)

        val mxgDesc = descriptorForRail(0x10a, "MXG")
        assertEquals("MXG", mxgDesc.code)
        assertEquals(RailCategory.GPU, mxgDesc.category)

        val dispDesc = descriptorForRail(0x10b, "DISP_CX")
        assertEquals("DISP", dispDesc.code)
        assertEquals(RailCategory.MEDIA_AI, dispDesc.category)
        assertEquals(R.string.rail_disp_title, dispDesc.titleRes)

        assertEquals("MinSVS D3", cornerTag(overview.rails[0].levels[0]))
        assertEquals("Turbo L1.5", cornerTag(overview.rails[0].levels[1]))
        assertEquals("LowSVS D2.5", cornerTag(overview.rails[1].levels[0]))
        assertEquals("Turbo L3.5", cornerTag(overview.rails[1].levels[1]))
        assertEquals("SVS L2.5", cornerTag(overview.rails[2].levels[0]))
        assertEquals("Turbo L5.5", cornerTag(overview.rails[2].levels[1]))
        assertEquals(R.string.corner_peak, cornerMeaningRes(overview.rails[2].levels[1]))
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsEmptyOrMissingHeaderOutput() {
        parseCprRailOverview("SLOT _b\n")
    }

    @Test
    fun resolvesKey7StateAccurately() {
        fun plan(disk: String, bootCdt: String, pending: Boolean = false) = DevicePlan(
            bootId = "b1",
            state = if (disk == "slt_enabled") PlanState.CDT_WRITTEN else PlanState.STOCK_UNMODIFIED,
            cdtDisk = disk,
            cdtKey7 = if (disk == "slt_enabled") "1" else "absent",
            hasCdtBackup = true,
            cdtPlatform = "",
            bootCdt = bootCdt,
            bootPlatformInfo = "",
            apnsSlot = "stock",
            baselineSource = BaselineSource.CURRENT_STOCK,
            online = (0..7).toSet(),
            baseline = null,
            current = emptyList(),
            cdtPendingReboot = pending,
        )

        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(null, null))
        assertEquals(RailKey7State.STOCK, resolveRailKey7State(plan("stock", "not_found"), null))
        // Stock SM8850 / non-empty factory CDT can emit BOOT_CDT=applied while still stock
        assertEquals(RailKey7State.STOCK, resolveRailKey7State(plan("stock", "applied"), null))
        assertEquals(RailKey7State.PENDING_REBOOT, resolveRailKey7State(plan("slt_enabled", "not_found"), null))
        assertEquals(RailKey7State.PENDING_REBOOT, resolveRailKey7State(plan("slt_enabled", "applied", pending = true), null))
        assertEquals(RailKey7State.PENDING_REBOOT, resolveRailKey7State(plan("slt_enabled", "unknown", pending = true), null))
        assertEquals(RailKey7State.LOADED, resolveRailKey7State(plan("slt_enabled", "applied"), null))
        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(plan("slt_enabled", "unknown"), null))

        // Standalone partition fallback (SM8845)
        val pendingPartition = CdtPartition("b1", "slt_enabled", "enabled_match", standalone = true, pendingReboot = true)
        val activePartition = pendingPartition.copy(pendingReboot = false, bootCdt = "applied")
        assertEquals(RailKey7State.PENDING_REBOOT, resolveRailKey7State(null, pendingPartition))
        assertEquals(RailKey7State.LOADED, resolveRailKey7State(null, activePartition))
        val applied = plan("slt_enabled", "applied")
        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(null, pendingPartition.copy(pendingReboot = false)))
        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(applied, activePartition.copy(bootId = "b2")))
        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(applied, activePartition.copy(disk = "stock")))
        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(applied, activePartition.copy(bootCdt = "not_found")))
        assertEquals(RailKey7State.LOADED, resolveRailKey7State(applied, activePartition.copy(bootCdt = "unknown")))
        assertEquals(RailKey7State.STOCK, resolveRailKey7State(plan("empty", "unknown"), null))
    }

    @Test
    fun sm8750InfersOnlyFromMatchingLowerVoltageAfterReboot() {
        fun levels(first: Int, second: Int) = listOf(first, second).mapIndexed { domain, mv ->
            val coeff = if (domain == 0) 100L else 136L
            Level(domain, 0, 1000000, (coeff * mv * mv / 1000).toInt(), coeff)
        }
        val partition = CdtPartition("b2", "slt_enabled", "enabled_match")
        val plan = DevicePlan(
            "b2", PlanState.CDT_WRITTEN, "slt_enabled", "1", true, "5,8,1,0,0,0", "unknown", "5,8,1,0,0,0", "unknown",
            BaselineSource.PERSISTED, setOf(0, 6), levels(800, 900), levels(780, 900),
            baselinePreviousBoot = true,
        )
        fun state(candidate: DevicePlan) = resolveRailKey7State(candidate, partition)
        assertEquals(RailKey7State.INFERRED, state(plan))
        assertTrue(state(plan).showComparison)
        assertFalse(RailKey7State.UNCONFIRMED.showComparison)
        assertEquals(RailKey7State.ACTIVE, state(plan.copy(bootCdt = "applied")))
        assertEquals(RailKey7State.PENDING_REBOOT, state(plan.copy(cdtPendingReboot = true)))
        val conflicting = plan.copy(bootCdt = "applied", bootPlatformInfo = "6,8,1,0,0,0")
        assertEquals(RailKey7State.UNCONFIRMED, state(conflicting))
        val matched = plan.copy(xblCdt = "matched")
        assertEquals(RailKey7State.ACTIVE, state(matched))
        assertEquals(RailKey7State.LOADED, state(matched.copy(current = levels(800, 900))))
        assertEquals(RailKey7State.LOADED, state(matched.copy(baseline = null)))
        assertFalse(RailKey7State.LOADED.showComparison)
        assertEquals(RailKey7State.UNCONFIRMED, state(matched.copy(bootCdt = "not_found")))
        assertEquals(RailKey7State.UNCONFIRMED, state(matched.copy(cdtKey7 = "0")))
        assertEquals(RailKey7State.PENDING_REBOOT, state(matched.copy(cdtPendingReboot = true)))
        val trace = "BOOT b2\nCDT_DISK=slt_enabled\nCDT_BACKUP_STATUS=enabled_match\nXBL_CDT=matched"
        val fromPartition = CdtCommandTrace(trace, 0, null).parsePartition()
        assertEquals(RailKey7State.ACTIVE, resolveRailKey7State(plan, fromPartition))
        assertEquals(RailKey7State.LOADED, resolveRailKey7State(null, fromPartition))
        assertEquals(RailKey7State.UNCONFIRMED, state(plan.copy(xblCdt = "not_found")))
        assertEquals(RailKey7State.UNCONFIRMED, state(plan.copy(xblCdt = "conflict", bootCdt = "applied")))
        for (invalid in listOf(
            plan.copy(baselinePreviousBoot = false),
            plan.copy(baselineSource = BaselineSource.CURRENT_STOCK),
            plan.copy(baseline = null),
            plan.copy(current = levels(800, 900)),
            plan.copy(current = levels(780, 920)),
            plan.copy(current = plan.current.reversed()),
            plan.copy(current = plan.current.map { it.copy(coefficient = null) }),
            plan.copy(bootCdt = "not_found"),
            plan.copy(bootId = "b3"),
            plan.copy(state = PlanState.CDT_RECOVERY_REQUIRED),
        )) assertEquals(RailKey7State.UNCONFIRMED, state(invalid))
        assertEquals(RailKey7State.UNCONFIRMED, resolveRailKey7State(plan, partition.copy(backupStatus = "mismatch")))
    }

    @Test
    fun formatsNegativePositiveAndMixedDeltaSummariesAccurately() {
        val positiveOnly = CprRailTable(
            id = 0x101,
            rawName = "CX",
            funcId = 1,
            hasAgingSensor = false,
            stepUv = 4000,
            levels = listOf(
                CprCornerLevel(0, 1, 16, 500, 500, 500, 500, 0),
                CprCornerLevel(1, 7, 64, 600, 600, 612, 612, 12000),
            ),
        )
        assertTrue(positiveOnly.hasVoltageIncrease)
        assertEquals(0, positiveOnly.maxDropMv)
        assertEquals("+12 mV", formatRailDeltaSummary(positiveOnly, includeUnit = true))
        assertEquals("+12 mV", formatRailDeltaSummary(positiveOnly, includeUnit = false))

        val mixed = positiveOnly.copy(
            levels = listOf(
                CprCornerLevel(0, 7, 64, 600, 600, 584, 584, -16000),
                CprCornerLevel(1, 11, 128, 700, 700, 708, 708, 8000),
            ),
        )
        assertTrue(mixed.hasVoltageIncrease)
        assertEquals(-16, mixed.maxDropMv)
        assertEquals("-16 ~ +8 mV", formatRailDeltaSummary(mixed, includeUnit = true))
        assertEquals("-16 ~ +8", formatRailDeltaSummary(mixed, includeUnit = false))
    }
}
