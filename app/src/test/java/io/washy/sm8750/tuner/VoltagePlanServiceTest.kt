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
        val hex = b.array().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        return VoltagePlanService.parseReport(model + "SMEM473 boot $hex")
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
