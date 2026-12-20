package io.washy.sm8750.tuner

import androidx.annotation.StringRes

internal enum class RailCategory {
    MEMORY_BUS, GPU, MEDIA_AI, MODEM_LPI,
}

internal enum class RailKey7State {
    STOCK,
    PENDING_REBOOT,
    UNCONFIRMED,
    LOADED,
    INFERRED,
    ACTIVE;

    val showComparison get() = this == ACTIVE || this == INFERRED
}

// A matched CPU curve is indirect evidence only. Never infer from power alone.
private fun DevicePlan.hasLowerCpuCurve(): Boolean {
    if (!baselinePreviousBoot || baselineSource != BaselineSource.PERSISTED) return false
    val stock = baseline ?: return false
    if (stock.size != current.size || current.map { it.domain }.toSet() != topology.domains) return false
    var decreased = false
    for ((i, level) in current.withIndex()) {
        val original = stock[i]
        if (original.domain != level.domain || original.khz != level.khz ||
            original.coefficient != level.coefficient
        ) return false
        val before = original.millivolts ?: return false
        val after = level.millivolts ?: return false
        if (after > before) return false
        if (after < before) decreased = true
    }
    return decreased
}

internal fun resolveRailKey7State(
    plan: DevicePlan?,
    partition: CdtPartition?,
    proof: BootEvidence = BootEvidence.NONE,
): RailKey7State {
    if (plan != null && partition != null &&
        (plan.bootId != partition.bootId || plan.cdtDisk != partition.disk)
    ) return RailKey7State.UNCONFIRMED
    if (plan?.cdtPendingReboot == true || partition?.pendingReboot == true) return RailKey7State.PENDING_REBOOT
    when (partition?.disk ?: plan?.cdtDisk) {
        "stock", "empty" -> return when (proof) {
            BootEvidence.KEY7, BootEvidence.CONFLICT -> RailKey7State.UNCONFIRMED
            else -> RailKey7State.STOCK
        }
        "slt_enabled" -> Unit
        else -> return RailKey7State.UNCONFIRMED
    }
    if ((plan != null && plan.state != PlanState.CDT_WRITTEN) ||
        (partition != null && partition.state != PlanState.CDT_WRITTEN)
    ) return RailKey7State.UNCONFIRMED
    val proc = listOfNotNull(plan?.bootCdt, partition?.bootCdt)
    val xbl = listOfNotNull(plan?.xblCdt, partition?.xblCdt)
    // The boot log has five fields. Fusion is only present on disk.
    if (plan != null && "applied" in proc &&
        plan.bootPlatformInfo.split(',').take(5) != plan.cdtPlatform.split(',').take(5)
    ) return RailKey7State.UNCONFIRMED
    val loaded = "matched" in xbl || "applied" in proc
    val missing = "not_found" in proc || "not_found" in xbl
    val lower = plan?.hasLowerCpuCurve() == true
    return when {
        "conflict" in xbl || (missing && (loaded || lower || proof == BootEvidence.KEY7)) -> RailKey7State.UNCONFIRMED
        missing -> RailKey7State.PENDING_REBOOT
        plan != null && plan.cdtKey7 != "1" -> RailKey7State.UNCONFIRMED
        proof == BootEvidence.CONFLICT || proof == BootEvidence.STOCK -> RailKey7State.UNCONFIRMED
        proof == BootEvidence.KEY7 -> RailKey7State.ACTIVE
        loaded && lower -> RailKey7State.ACTIVE
        loaded -> RailKey7State.LOADED
        lower -> RailKey7State.INFERRED
        else -> RailKey7State.UNCONFIRMED
    }
}

internal data class CprCornerLevel(
    val index: Int,
    val cornerId: Int,
    val vlvl: Int = pakalaCornerToVlvl(cornerId),
    val stockHiMv: Int,
    val stockLoMv: Int,
    val key7HiMv: Int,
    val key7LoMv: Int,
    val sltMarginUv: Int,
) {
    val deltaHiMv: Int get() = key7HiMv - stockHiMv
    val deltaLoMv: Int get() = key7LoMv - stockLoMv
}

internal data class CprRailTable(
    val id: Int,
    val rawName: String,
    val funcId: Int,
    val hasAgingSensor: Boolean,
    val stepUv: Int,
    val levels: List<CprCornerLevel>,
    val fromSmem: Boolean = false,
) {
    val isClosedLoop: Boolean get() = funcId == 2 || funcId == 4
    val affectedLevels: Int get() = levels.count { it.deltaHiMv != 0 }
    val hasVoltageIncrease: Boolean get() = levels.any { it.deltaHiMv > 0 }
    val maxDropMv: Int get() = levels.filter { it.deltaHiMv < 0 }.minOfOrNull { it.deltaHiMv } ?: 0
    val minDropMv: Int get() = levels.filter { it.deltaHiMv < 0 }.maxOfOrNull { it.deltaHiMv } ?: 0
    val minDeltaMv: Int get() = levels.filter { it.deltaHiMv != 0 }.minOfOrNull { it.deltaHiMv } ?: 0
    val maxDeltaMv: Int get() = levels.filter { it.deltaHiMv != 0 }.maxOfOrNull { it.deltaHiMv } ?: 0
    val minStockMv: Int get() = levels.minOfOrNull { it.stockHiMv } ?: 0
    val maxStockMv: Int get() = levels.maxOfOrNull { it.stockHiMv } ?: 0
    val hasStockFloorDifference: Boolean get() = levels.any { it.stockLoMv != it.stockHiMv }
    val hasFloorDifference: Boolean get() = levels.any { it.stockLoMv != it.stockHiMv || it.key7LoMv != it.key7HiMv }
}

internal fun formatRailDeltaSummary(rail: CprRailTable, includeUnit: Boolean): String {
    fun fmt(v: Int) = if (v > 0) "+$v" else "$v"
    val lo = rail.minDeltaMv
    val hi = rail.maxDeltaMv
    val suffix = if (includeUnit) " mV" else ""
    return if (lo == hi) "${fmt(lo)} mV" else "${fmt(lo)} ~ ${fmt(hi)}$suffix"
}

internal data class CprRailOverview(
    val slot: String,
    val socModel: String,
    val socRev: String,
    val cprRev: Int,
    val cprHash: String,
    val cprBinEntries: Int,
    val elapsedUs: Long,
    val rails: List<CprRailTable>,
    val snapshot: BootRailSnapshot? = null,
) {
    val elapsedMs: Double get() = elapsedUs / 1000.0
    val affectedRailCount: Int get() = rails.count { it.affectedLevels > 0 }
    val exactRailCount: Int get() = rails.count { !it.hasAgingSensor }
}

internal data class RailDescriptor(
    val code: String,
    val category: RailCategory,
    @param:StringRes val titleRes: Int,
    @param:StringRes val shortMeaningRes: Int,
    @param:StringRes val meaningRes: Int,
    @param:StringRes val detailNoteRes: Int? = null,
    val highlightRisk: Boolean = false,
)

internal fun descriptorForRail(id: Int, rawName: String): RailDescriptor = when (id) {
    0x104 -> RailDescriptor(
        code = "EBI",
        category = RailCategory.MEMORY_BUS,
        titleRes = R.string.rail_ebi_title,
        shortMeaningRes = R.string.rail_ebi_short,
        meaningRes = R.string.rail_ebi_meaning,
        detailNoteRes = R.string.rail_ebi_note,
        highlightRisk = true,
    )
    0x103 -> RailDescriptor(
        code = "GFX",
        category = RailCategory.GPU,
        titleRes = R.string.rail_gfx_title,
        shortMeaningRes = R.string.rail_gfx_short,
        meaningRes = R.string.rail_gfx_meaning,
    )
    0x10a -> RailDescriptor(
        code = if (rawName.equals("MXG", ignoreCase = true)) "MXG" else "GMXC",
        category = RailCategory.GPU,
        titleRes = R.string.rail_gmxc_title,
        shortMeaningRes = R.string.rail_gmxc_short,
        meaningRes = R.string.rail_gmxc_meaning,
    )
    0x112 -> RailDescriptor(
        code = "BX",
        category = RailCategory.MEMORY_BUS,
        titleRes = R.string.rail_bx_title,
        shortMeaningRes = R.string.rail_bx_short,
        meaningRes = R.string.rail_bx_meaning,
    )
    0x10b -> RailDescriptor(
        code = "DISP",
        category = RailCategory.MEDIA_AI,
        titleRes = R.string.rail_disp_title,
        shortMeaningRes = R.string.rail_disp_short,
        meaningRes = R.string.rail_disp_meaning,
    )
    0x101 -> RailDescriptor(
        code = "CX",
        category = RailCategory.MEMORY_BUS,
        titleRes = R.string.rail_cx_title,
        shortMeaningRes = R.string.rail_cx_short,
        meaningRes = R.string.rail_cx_meaning,
    )
    0x100 -> RailDescriptor(
        code = "MX",
        category = RailCategory.MEMORY_BUS,
        titleRes = R.string.rail_mx_title,
        shortMeaningRes = R.string.rail_mx_short,
        meaningRes = R.string.rail_mx_meaning,
    )
    0x107 -> RailDescriptor(
        code = "MXC",
        category = RailCategory.MEMORY_BUS,
        titleRes = R.string.rail_mxc_title,
        shortMeaningRes = R.string.rail_mxc_short,
        meaningRes = R.string.rail_mxc_meaning,
    )
    0x106 -> RailDescriptor(
        code = "MMCX",
        category = RailCategory.MEDIA_AI,
        titleRes = R.string.rail_mmcx_title,
        shortMeaningRes = R.string.rail_mmcx_short,
        meaningRes = R.string.rail_mmcx_meaning,
    )
    0x108 -> RailDescriptor(
        code = "NSP1",
        category = RailCategory.MEDIA_AI,
        titleRes = R.string.rail_nsp1_title,
        shortMeaningRes = R.string.rail_nsp1_short,
        meaningRes = R.string.rail_nsp1_meaning,
    )
    0x109 -> RailDescriptor(
        code = "NSP2",
        category = RailCategory.MEDIA_AI,
        titleRes = R.string.rail_nsp2_title,
        shortMeaningRes = R.string.rail_nsp2_short,
        meaningRes = R.string.rail_nsp2_meaning,
    )
    0x102 -> RailDescriptor(
        code = "MSS",
        category = RailCategory.MODEM_LPI,
        titleRes = R.string.rail_mss_title,
        shortMeaningRes = R.string.rail_mss_short,
        meaningRes = R.string.rail_mss_meaning,
    )
    0x401 -> RailDescriptor(
        code = "LCX",
        category = RailCategory.MODEM_LPI,
        titleRes = R.string.rail_lcx_title,
        shortMeaningRes = R.string.rail_lcx_short,
        meaningRes = R.string.rail_lcx_meaning,
    )
    0x400 -> RailDescriptor(
        code = "LMX",
        category = RailCategory.MODEM_LPI,
        titleRes = R.string.rail_lmx_title,
        shortMeaningRes = R.string.rail_lmx_short,
        meaningRes = R.string.rail_lmx_meaning,
    )
    else -> RailDescriptor(
        code = rawName,
        category = RailCategory.MEMORY_BUS,
        titleRes = R.string.rail_unknown_title,
        shortMeaningRes = R.string.rail_unknown_meaning,
        meaningRes = R.string.rail_unknown_meaning,
    )
}

internal fun pakalaCornerToVlvl(cornerId: Int): Int = when (cornerId) {
    1 -> 16
    2 -> 48
    3 -> 50
    4 -> 52
    5 -> 56
    6 -> 60
    7 -> 64
    8 -> 72
    9 -> 80
    10 -> 96
    11 -> 128
    12 -> 144
    13 -> 192
    14 -> 224
    15 -> 256
    16 -> 288
    17 -> 320
    18 -> 336
    19 -> 384
    20 -> 400
    21 -> 416
    22 -> 432
    23 -> 448
    24 -> 452
    25 -> 456
    26 -> 464
    27 -> 480
    else -> 0
}

internal fun cornerTag(level: CprCornerLevel): String = cornerTag(level.cornerId, level.vlvl)

internal fun cornerTag(cornerId: Int, vlvl: Int = pakalaCornerToVlvl(cornerId)): String = when (vlvl) {
    16 -> "RET"
    48 -> "MinSVS"
    49 -> "MinSVS D3"
    50 -> "MinSVS D2"
    51 -> "MinSVS D1.5"
    52 -> "MinSVS D1"
    53 -> "LowSVS D4"
    54 -> "LowSVS D3"
    55 -> "LowSVS D2.5"
    56 -> "LowSVS D2"
    58 -> "LowSVS D1.5"
    59 -> "LowSVS D1.2"
    60 -> "LowSVS D1"
    64 -> "LowSVS"
    72 -> "LowSVS L0"
    76 -> "LowSVS L0.5"
    80 -> "LowSVS L1"
    96 -> "LowSVS L2"
    128 -> "SVS"
    144 -> "SVS L0"
    145 -> "SVS L0.2"
    146 -> "SVS L0.5"
    192 -> "SVS L1"
    224 -> "SVS L2"
    225 -> "SVS L2.5"
    256 -> "NOM"
    288 -> "NOM L0"
    289 -> "NOM L0.5"
    320 -> "NOM L1"
    336 -> "NOM L2"
    352 -> "NOM L3"
    384 -> "Turbo"
    400 -> "Turbo L0"
    416 -> "Turbo L1"
    417 -> "Turbo L1.2"
    418 -> "Turbo L1.5"
    419 -> "Turbo L1.7"
    432 -> "Turbo L2"
    448 -> "Turbo L3"
    449 -> "Turbo L3.2"
    450 -> "Turbo L3.5"
    451 -> "Turbo L3.7"
    452 -> "Turbo L4"
    456 -> "Turbo L5"
    457 -> "Turbo L5.2"
    458 -> "Turbo L5.5"
    464 -> "Turbo L6"
    480 -> "SuperTurbo"
    else -> "C$cornerId"
}

@StringRes
internal fun cornerMeaningRes(level: CprCornerLevel): Int = cornerMeaningRes(level.cornerId, level.vlvl)

@StringRes
internal fun cornerMeaningRes(cornerId: Int, vlvl: Int = pakalaCornerToVlvl(cornerId)): Int = when (vlvl) {
    16 -> R.string.corner_ret
    in 48..52 -> R.string.corner_min_svs
    in 53..96 -> R.string.corner_low_svs
    in 128..146 -> R.string.corner_svs
    in 192..225 -> R.string.corner_svs_hi
    in 256..352 -> R.string.corner_nom
    in 384..432 -> R.string.corner_turbo
    in 448..480 -> R.string.corner_peak
    else -> R.string.corner_generic
}

internal fun parseCprRailOverview(raw: String): CprRailOverview {
    var slot = ""
    var socModel = ""
    var socRev = ""
    var cprRev = -1
    var cprHash = ""
    var cprBinEntries = 0
    var elapsedUs = 0L
    var sawOk = false

    data class MutableRail(
        val id: Int,
        val rawName: String,
        val funcId: Int,
        val hasAging: Boolean,
        val stepUv: Int,
        val expectedModes: Int,
        val levels: MutableList<CprCornerLevel> = mutableListOf(),
    )

    val railsById = LinkedHashMap<Int, MutableRail>()

    for (line in raw.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        when {
            trimmed.startsWith("SLOT ") -> slot = trimmed.removePrefix("SLOT ").trim()
            trimmed.startsWith("SOC_MODEL ") -> socModel = trimmed.removePrefix("SOC_MODEL ").trim()
            trimmed.startsWith("SOC_REV ") -> socRev = trimmed.removePrefix("SOC_REV ").trim()
            trimmed.startsWith("CPR_OK ") -> {
                val kv = parseKeyValues(trimmed.removePrefix("CPR_OK "))
                cprRev = kv["cpr_rev"]?.toIntOrNull() ?: error("Invalid cpr_rev")
                cprHash = kv["hash"].orEmpty()
                cprBinEntries = kv["cpr_bin_entries"]?.toIntOrNull() ?: 0
                elapsedUs = kv["elapsed_us"]?.toLongOrNull() ?: 0L
                sawOk = true
            }
            trimmed.startsWith("RAIL ") -> {
                val kv = parseKeyValues(trimmed.removePrefix("RAIL "))
                val id = parseHexOrInt(kv["id"]) ?: error("Invalid rail id")
                val name = kv["name"] ?: error("Missing rail name")
                val func = kv["func"]?.toIntOrNull() ?: 0
                val aging = (kv["aging"]?.toIntOrNull() ?: 0) != 0
                val step = kv["step_uv"]?.toIntOrNull() ?: 4000
                val modes = kv["modes"]?.toIntOrNull() ?: 0
                railsById[id] = MutableRail(id, name, func, aging, step, modes)
            }
            trimmed.startsWith("MODE ") -> {
                val kv = parseKeyValues(trimmed.removePrefix("MODE "))
                val id = parseHexOrInt(kv["id"]) ?: error("Invalid mode rail id")
                val rail = railsById[id] ?: error("Mode before rail 0x${id.toString(16)}")
                val corner = kv["corner"]?.toIntOrNull() ?: error("Missing corner")
                val vlvl = kv["vlvl"]?.toIntOrNull() ?: pakalaCornerToVlvl(corner)
                rail.levels += CprCornerLevel(
                    index = kv["idx"]?.toIntOrNull() ?: rail.levels.size,
                    cornerId = corner,
                    vlvl = vlvl,
                    stockHiMv = kv["stock_hi"]?.toIntOrNull() ?: error("Missing stock_hi"),
                    stockLoMv = kv["stock_lo"]?.toIntOrNull() ?: error("Missing stock_lo"),
                    key7HiMv = kv["key7_hi"]?.toIntOrNull() ?: error("Missing key7_hi"),
                    key7LoMv = kv["key7_lo"]?.toIntOrNull() ?: error("Missing key7_lo"),
                    sltMarginUv = kv["slt_uv"]?.toIntOrNull() ?: 0,
                )
            }
            trimmed.startsWith("CPR_END ") -> {
                val kv = parseKeyValues(trimmed.removePrefix("CPR_END "))
                kv["elapsed_us"]?.toLongOrNull()?.let { elapsedUs = it }
            }
        }
    }

    check(sawOk && railsById.isNotEmpty()) { "Missing CPR rail data" }
    val rails = railsById.values.map { rail ->
        check(rail.levels.size == rail.expectedModes && rail.levels.isNotEmpty()) {
            "Incomplete levels for ${rail.rawName}"
        }
        CprRailTable(
            id = rail.id,
            rawName = rail.rawName,
            funcId = rail.funcId,
            hasAgingSensor = rail.hasAging,
            stepUv = rail.stepUv,
            levels = rail.levels.sortedBy { it.index },
        )
    }
    return CprRailOverview(
        slot = slot,
        socModel = socModel,
        socRev = socRev,
        cprRev = cprRev,
        cprHash = cprHash,
        cprBinEntries = cprBinEntries,
        elapsedUs = elapsedUs,
        rails = rails,
    )
}

private fun parseKeyValues(s: String): Map<String, String> = buildMap {
    for (token in s.split(' ')) {
        val eq = token.indexOf('=')
        if (eq > 0) put(token.substring(0, eq), token.substring(eq + 1))
    }
}

private fun parseHexOrInt(s: String?): Int? {
    if (s == null) return null
    return if (s.startsWith("0x") || s.startsWith("0X")) {
        s.substring(2).toIntOrNull(16)
    } else {
        s.toIntOrNull()
    }
}
