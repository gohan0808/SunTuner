package io.washy.sm8750.tuner

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoltagePlanServiceTest {
    private val enabled = CdtPartition("boot", "slt_enabled", "enabled_match")
    private val model = buildString {
        appendLine("SOC_MODEL SM8750")
        appendLine("CPR_OK version=2 engine=v251 cpr_rev=2")
        appendLine("RAIL id=0x104 name=VDDA func=1 aging=0 step_uv=4000 modes=5")
        repeat(5) {
            appendLine("MODE id=0x104 idx=$it corner=$it stock_hi=700 stock_lo=700 key7_hi=676 key7_lo=676")
        }
    }

    private fun report(change: ByteBuffer.() -> Unit = {}): CprRailOverview {
        val b = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN)
        b.put(2).put(15).putShort(696).putShort(16384)
        b.putShort(270).putInt(0x104)
        b.position(35)
        b.put(5)
        repeat(5) {
            b.putInt(it).putInt(0).putShort(0).putShort(0).putShort(1).putShort(0)
            b.putInt(0)
            repeat(4) { b.putInt(676000) }
            repeat(3) { b.putInt(0) }
        }
        repeat(14) {
            b.putShort(30).putInt(0x108)
            b.position(b.position() + 24)
        }
        b.change()
        return parseSnapshot(model, b)
    }

    private fun parseSnapshot(firmware: String, b: ByteBuffer): CprRailOverview {
        val hex = b.array().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        return VoltagePlanService.parseReport(firmware + "SMEM473 boot $hex")
    }

    @Test
    fun supportedPlatformsUseLocalRailIdsAndCornerCounts() {
        val firmware = buildString {
            appendLine("CPR_OK version=2 engine=v300 cpr_rev=2")
            for (id in listOf("0x112", "0x107")) {
                appendLine("RAIL id=$id name=TEST func=1 aging=0 step_uv=4000 modes=2")
                for (index in 0..1) {
                    appendLine("MODE id=$id idx=$index corner=${26 + index} stock_hi=700 stock_lo=700 key7_hi=676 key7_lo=676")
                }
            }
        }
        val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        b.put(2).put(2).putShort(258).putShort(512)
        for (id in listOf(0x112, 0x107)) {
            val start = b.position()
            b.putShort(126).putInt(id)
            b.position(start + 29)
            b.put(2)
            repeat(2) {
                b.putInt(26 + it).putInt(0).putShort(0).putShort(0).putShort(1).putShort(0)
                b.putInt(0)
                repeat(4) { b.putInt(676000) }
                repeat(3) { b.putInt(0) }
            }
        }
        fun read(soc: String = "SM8975") = parseSnapshot("SOC_MODEL $soc\n$firmware", b)
        val platforms = listOf("SM8750", "sm8750p", "SM8845", "SM8850", "SM8850P", "SM8950", "SM8950P", "SM8975", "SM8975P")
        for (soc in platforms) {
            val actual = VoltagePlanService.resolve(read(soc), null, enabled, false)
            assertEquals(soc, RailKey7State.ACTIVE, actual.state)
            assertTrue(soc, actual.overview!!.rails.all { it.fromSmem })
        }
        assertEquals(null, read("SM9999").snapshot)

        // A bad corner, a configuration record or a duplicate invalidates only its rail.
        b.putInt(36, 99)
        assertEquals(setOf(0x107), read().snapshot!!.rails.keys)
        b.putInt(36, 26).put(30, 1)
        assertEquals(setOf(0x107), read().snapshot!!.rails.keys)
        b.put(30, 0).put(1, 3).putShort(2, 384)
        b.put(b.array(), 6, 126)
        assertEquals(setOf(0x107), read().snapshot!!.rails.keys)
        b.putShort(2, 385)
        assertEquals(null, read().snapshot)
    }

    @Test
    fun bootPlanRequiresSameBootAndConsistentState() {
        val m = report()
        fun resolve(p: CdtPartition) = VoltagePlanService.resolve(m, null, p, false)
        assertEquals(RailKey7State.ACTIVE, resolve(enabled).state)
        assertTrue(resolve(enabled).overview!!.rails.single().fromSmem)
        assertFalse(m.rails.single().fromSmem)
        assertEquals(RailKey7State.PENDING_REBOOT, resolve(enabled.copy(pendingReboot = true)).state)
        assertEquals(RailKey7State.LOADED, resolve(enabled.copy(bootId = "older", xblCdt = "matched")).state)
        assertEquals(RailKey7State.UNCONFIRMED, VoltagePlanService.resolve(m, null, enabled, true).state)
        for (p in listOf(enabled.copy(backupStatus = "invalid"), enabled.copy(disk = "empty"),
            enabled.copy(xblCdt = "conflict"), enabled.copy(bootCdt = "not_found"))) {
            assertEquals(RailKey7State.UNCONFIRMED, resolve(p).state)
            assertFalse(resolve(p).overview!!.rails.single().fromSmem)
        }
    }

    @Test
    fun stockAndMixedEvidenceCannotConfirmKey7() {
        fun ByteBuffer.stock(i: Int) {
            repeat(4) { putInt(56 + i * 48 + it * 4, 700000) }
        }
        val stock = report { repeat(5) { stock(it) } }
        val mixed = report { stock(0) }
        for (m in listOf(stock, mixed)) {
            val p = enabled.copy(xblCdt = "matched")
            assertEquals(RailKey7State.UNCONFIRMED, VoltagePlanService.resolve(m, null, p, false).state)
        }
        val v = VoltagePlanService.resolve(stock, null, enabled.copy(disk = "empty"), false)
        assertEquals(RailKey7State.STOCK, v.state)
        assertTrue(v.overview!!.rails.single().fromSmem)
    }

    @Test
    fun agingAndUnverifiedRailsDoNotVoteOrReplaceFirmwareBaseline() {
        val m = report()
        val ebi = m.rails.single()
        val cx = ebi.copy(id = 0x101, hasAgingSensor = true)
        val gfx = ebi.copy(id = 0x103)
        val actual = List(5) { BootVoltage(704, 700) }
        val snapshot = BootRailSnapshot("boot", mapOf(cx.id to actual))
        val partial = m.copy(rails = listOf(cx, gfx), snapshot = snapshot)
        assertEquals(RailKey7State.LOADED,
            VoltagePlanService.resolve(partial, null, enabled.copy(xblCdt = "matched"), false).state)
        val stock = VoltagePlanService.resolve(partial, null, enabled.copy(disk = "stock"), false)
        val rails = stock.overview!!.rails
        assertEquals(704, rails.first().levels.first().stockHiMv)
        assertEquals(700, cx.levels.first().stockHiMv)
        assertEquals(gfx, rails.last())
    }

    @Test
    fun invalidLayoutsFallBackToFirmware() {
        val original = parseCprRailOverview(model)
        assertEquals(original, VoltagePlanService.parseReport(model + "SMEM473 boot 00"))
        for (m in listOf(report { put(0, 3) }, report { putShort(2, -1) },
            report { putShort(6, 29) }, report { put(30, 1) }, report { putInt(36, 42) },
            report { putShort(46, -1) }, report { putShort(48, 2) }, report { putInt(60, 780000) },
            report { putInt(278, 0x104) })) {
            assertEquals(original, m)
        }
    }
}
