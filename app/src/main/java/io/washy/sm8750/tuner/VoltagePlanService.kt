package io.washy.sm8750.tuner

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class BootVoltage(val hiMv: Int, val loMv: Int)
internal data class BootRailSnapshot(val bootId: String, val rails: Map<Int, List<BootVoltage>>)
internal enum class BootEvidence { NONE, STOCK, KEY7, CONFLICT }
internal data class VoltagePlan(val overview: CprRailOverview?, val state: RailKey7State)

internal object VoltagePlanService {
    private const val MAX_SNAPSHOT_BYTES = 16 * 1024
    private const val HEADER_BYTES = 6
    private const val RECORD_HEADER_BYTES = 30
    private const val MODE_HEADER_BYTES = 16
    private const val ROW_BYTES = 32

    private val evidenceRails = setOf(0x104, 0x107) // EBI, MXC

    fun parseReport(raw: String): CprRailOverview {
        val model = parseCprRailOverview(raw.substringBefore("\nSMEM473 "))
        if (!PlatformProfile.forSocModel(model.socModel).supportsCprRails) return model
        val line = raw.lineSequence().singleOrNull { it.startsWith("SMEM473 ") } ?: return model
        val (_, boot, hex) = line.split(' ', limit = 3).takeIf { it.size == 3 } ?: return model
        if (boot.isBlank() || hex.length % 2 != 0 || hex.length / 2 !in HEADER_BYTES..MAX_SNAPSHOT_BYTES) return model
        val bytes = ByteArray(hex.length / 2)
        for (i in bytes.indices) {
            val hi = hex[i * 2].digitToIntOrNull(16) ?: return model
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return model
            bytes[i] = (hi * 16 + lo).toByte()
        }
        val rails = decode(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), model) ?: return model
        return model.copy(snapshot = BootRailSnapshot(boot, rails))
    }

    private fun ByteBuffer.u16(offset: Int) = getShort(offset).toInt() and 0xffff

    // Only the v2 direct-row layout has verified voltage fields. Configuration
    // records (including duplicate NSP records) are deliberately skipped.
    private fun decode(b: ByteBuffer, model: CprRailOverview): Map<Int, List<BootVoltage>>? {
        val used = b.u16(2)
        val count = b.get(1).toInt() and 0xff
        if (b.get(0).toInt() != 2 || count == 0 ||
            b.u16(4) != b.capacity() || used > b.capacity()
        ) return null
        val result = mutableMapOf<Int, List<BootVoltage>>()
        val seen = mutableSetOf<Int>()
        val byId = model.rails.associateBy { it.id }
        var start = HEADER_BYTES
        repeat(count) {
            if (start + RECORD_HEADER_BYTES > used) return null
            val end = start + b.u16(start)
            if (end !in start + RECORD_HEADER_BYTES..used) return null
            val id = b.getInt(start + 2)
            val rail = byId[id]
            if (rail != null) {
                // An ambiguous ID invalidates only this rail, including any earlier row.
                if (!seen.add(id)) result.remove(id)
                else readLevels(b, start, end, rail)?.let { result[id] = it }
            }
            start = end
        }
        return result.takeIf { start == used && it.isNotEmpty() }
    }

    private fun readLevels(b: ByteBuffer, start: Int, end: Int, rail: CprRailTable): List<BootVoltage>? {
        if (b.get(start + 24).toInt() != 0 || (b.get(start + 29).toInt() and 0xff) != rail.levels.size ||
            (rail.stepUv != 4000 && rail.stepUv != 8000)
        ) return null
        var pos = start + RECORD_HEADER_BYTES
        val levels = rail.levels.mapIndexed { index, mode ->
            if (pos + MODE_HEADER_BYTES > end || index != mode.index || b.getInt(pos) != mode.cornerId ||
                b.u16(pos + 12) != 1
            ) return null
            pos += MODE_HEADER_BYTES + 4 * b.u16(pos + 10)
            if (pos + ROW_BYTES > end) return null
            val hi = b.getInt(pos + 4)
            val lo = b.getInt(pos + 8)
            if (lo !in 200000..hi || hi > 1500000 || hi % rail.stepUv != 0 || lo % rail.stepUv != 0 ||
                b.getInt(pos + 12) != hi || b.getInt(pos + 16) != hi
            ) return null
            pos += ROW_BYTES
            BootVoltage(hi / 1000, lo / 1000)
        }
        return levels.takeIf { pos == end }
    }

    private fun evidence(model: CprRailOverview, snapshot: BootRailSnapshot): BootEvidence {
        var stock = 0
        var key7 = 0
        for (rail in model.rails) {
            // Aging compensation can move the other rails by several mV.
            if (rail.hasAgingSensor || rail.id !in evidenceRails) continue
            val actual = snapshot.rails[rail.id] ?: continue
            for ((i, v) in rail.levels.withIndex()) {
                val original = BootVoltage(v.stockHiMv, v.stockLoMv)
                val reduced = BootVoltage(v.key7HiMv, v.key7LoMv)
                if (original == reduced) continue
                when (actual[i]) {
                    original -> stock++
                    reduced -> key7++
                    else -> return BootEvidence.CONFLICT
                }
            }
        }
        return when {
            stock > 0 && key7 > 0 -> BootEvidence.CONFLICT
            stock >= 2 -> BootEvidence.STOCK
            key7 >= 2 -> BootEvidence.KEY7
            else -> BootEvidence.NONE
        }
    }

    fun resolve(model: CprRailOverview?, plan: DevicePlan?, partition: CdtPartition?, uncertain: Boolean): VoltagePlan {
        if (uncertain) return VoltagePlan(model, RailKey7State.UNCONFIRMED)
        val snapshot = model?.snapshot?.takeIf { it.bootId == (plan?.bootId ?: partition?.bootId) }
        val proof = if (snapshot == null) BootEvidence.NONE else evidence(model, snapshot)
        val state = resolveRailKey7State(plan, partition, proof)
        if (snapshot == null || (state != RailKey7State.STOCK && !state.showComparison)) {
            return VoltagePlan(model, state)
        }
        val rails = model.rails.map { rail ->
            val actual = snapshot.rails[rail.id] ?: return@map rail
            rail.copy(fromSmem = true, levels = rail.levels.mapIndexed { i, v ->
                val boot = actual[i]
                if (state == RailKey7State.STOCK) v.copy(stockHiMv = boot.hiMv, stockLoMv = boot.loMv)
                else v.copy(key7HiMv = boot.hiMv, key7LoMv = boot.loMv)
            })
        }
        return VoltagePlan(model.copy(rails = rails), state)
    }
}
