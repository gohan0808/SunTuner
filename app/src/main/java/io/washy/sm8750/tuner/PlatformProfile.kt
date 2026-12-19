package io.washy.sm8750.tuner

import android.os.Build
import androidx.annotation.StringRes

internal enum class ClusterRole(
    @param:StringRes val titleRes: Int,
    @param:StringRes val shortLabelRes: Int,
) {
    LITTLE(R.string.voltage_cluster_little, R.string.voltage_cluster_short_little),
    MID(R.string.voltage_cluster_mid, R.string.voltage_cluster_short_mid),
    BIG(R.string.voltage_cluster_big, R.string.voltage_cluster_short_big),
    PRIME(R.string.voltage_cluster_prime, R.string.voltage_cluster_short_prime),
}

internal data class ClusterSpec(
    val domain: Int,
    val policy: Int,
    val firstCore: Int,
    val lastCore: Int,
    val role: ClusterRole,
) {
    val cores: IntRange get() = firstCore..lastCore
    val coreSet: Set<Int> get() = cores.toSet()
}

internal data class CpuTopology(val clusters: List<ClusterSpec>) {
    init {
        require(clusters.isNotEmpty()) { "CPU topology must define at least one cluster" }
    }

    private val byDomain = clusters.associateBy(ClusterSpec::domain)
    private val byPolicy = clusters.associateBy(ClusterSpec::policy)
    private val orderByDomain = clusters.withIndex().associate { (index, spec) -> spec.domain to index }

    val allCores: Set<Int> = clusters.flatMap(ClusterSpec::cores).toSet()
    val domains: Set<Int> = byDomain.keys

    fun clusterForCore(core: Int): ClusterSpec? = clusters.firstOrNull { core in it.cores }
    fun clusterForDomain(domain: Int): ClusterSpec? = byDomain[domain]
    fun clusterForPolicy(policy: Int): ClusterSpec? = byPolicy[policy]

    fun domainForCore(core: Int): Int =
        clusterForCore(core)?.domain ?: error("Unknown CPU core $core in topology")

    fun domainForPolicy(policy: Int): Int =
        clusterForPolicy(policy)?.domain ?: clusterForCore(policy)?.domain
            ?: error("Unknown cpufreq policy $policy in topology")

    fun orderIndexForDomain(domain: Int): Int = orderByDomain[domain] ?: (clusters.size + domain)

    fun corePresets(): List<CorePreset> {
        val allPreset = CorePreset(R.string.core_preset_all, allCores)
        val topCluster = clusters.last()
        val singleTopCore = CorePreset(R.string.core_preset_cpu6, setOf(topCluster.firstCore))
        return when (clusters.size) {
            2 -> listOf(
                allPreset,
                CorePreset(R.string.core_preset_big, clusters[1].coreSet),
                CorePreset(R.string.core_preset_little, clusters[0].coreSet),
                singleTopCore,
            )
            3 -> listOf(
                allPreset,
                CorePreset(R.string.core_preset_prime, clusters[2].coreSet),
                CorePreset(R.string.core_preset_mid, clusters[1].coreSet),
                CorePreset(R.string.core_preset_little_tri, clusters[0].coreSet),
                singleTopCore,
            )
            else -> buildList {
                add(allPreset)
                for (cluster in clusters.asReversed()) {
                    add(CorePreset(cluster.role.titleRes, cluster.coreSet))
                }
                add(singleTopCore)
            }
        }
    }

    companion object {
        val DUAL_6_2 = CpuTopology(
            listOf(
                ClusterSpec(domain = 0, policy = 0, firstCore = 0, lastCore = 5, role = ClusterRole.LITTLE),
                ClusterSpec(domain = 1, policy = 6, firstCore = 6, lastCore = 7, role = ClusterRole.BIG),
            ),
        )

        val TRI_3_3_2 = CpuTopology(
            listOf(
                ClusterSpec(domain = 1, policy = 0, firstCore = 0, lastCore = 2, role = ClusterRole.LITTLE),
                ClusterSpec(domain = 2, policy = 3, firstCore = 3, lastCore = 5, role = ClusterRole.MID),
                ClusterSpec(domain = 0, policy = 6, firstCore = 6, lastCore = 7, role = ClusterRole.PRIME),
            ),
        )

        fun parse(raw: String): CpuTopology {
            data class RawCluster(val domain: Int, val policy: Int, val firstCore: Int, val lastCore: Int)
            val parsed = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { token ->
                val parts = token.split(':')
                require(parts.size == 3) { "Invalid topology entry: $token" }
                val domain = parts[0].toInt()
                val policy = parts[1].toInt()
                val first = parts[2].substringBefore('-').toInt()
                val last = parts[2].substringAfter('-', parts[2]).toInt()
                require(domain >= 0 && policy >= 0 && first >= 0 && first <= last) {
                    "Invalid topology range: $token"
                }
                RawCluster(domain, policy, first, last)
            }.sortedBy(RawCluster::firstCore)
            require(parsed.isNotEmpty()) { "Empty topology" }
            val clusters = parsed.mapIndexed { index, item ->
                val role = when {
                    parsed.size == 1 -> ClusterRole.BIG
                    parsed.size == 2 -> if (index == 0) ClusterRole.LITTLE else ClusterRole.BIG
                    index == 0 -> ClusterRole.LITTLE
                    index == parsed.lastIndex -> ClusterRole.PRIME
                    else -> ClusterRole.MID
                }
                ClusterSpec(item.domain, item.policy, item.firstCore, item.lastCore, role)
            }
            return CpuTopology(clusters)
        }
    }
}

internal data class ScmiVoltageModel(
    val coeffsByDomain: Map<Int, Long>,
    val gridMv: Int = 4,
) {
    fun apply(levels: List<Level>): List<Level> =
        levels.map { it.copy(coefficient = coeffsByDomain[it.domain]) }

    fun explainsAll(levels: List<Level>): Boolean =
        levels.isNotEmpty() && apply(levels).all { it.millivolts != null }
}

internal data class PlatformProfile(
    val family: String,
    val supported: Boolean,
    val defaultTopology: CpuTopology,
    val usesSysfsFrequencies: Boolean,
    val strictVoltageModel: Boolean,
    val estimatedScmiVoltage: Boolean,
    val fixedLevelCountPerDomain: Int?,
    val voltageModels: List<ScmiVoltageModel>,
    val skipPreLoadPlanReRead: Boolean = false,
    val supportsCprRails: Boolean = supported,
) {
    companion object {
        private val SM8750_MODEL = ScmiVoltageModel(mapOf(0 to 100L, 1 to 136L))
        private val SM8850_MODEL = ScmiVoltageModel(mapOf(0 to 100L, 1 to 150L))
        private val SM89XX_MODEL = ScmiVoltageModel(mapOf(0 to 150L, 1 to 75L, 2 to 100L))

        val SM8750 = PlatformProfile(
            family = "SM8750",
            supported = true,
            defaultTopology = CpuTopology.DUAL_6_2,
            usesSysfsFrequencies = false,
            strictVoltageModel = false,
            estimatedScmiVoltage = false,
            fixedLevelCountPerDomain = 16,
            voltageModels = listOf(SM8750_MODEL),
        )

        val SM8750P = PlatformProfile(
            family = "SM8750P",
            supported = true,
            defaultTopology = CpuTopology.DUAL_6_2,
            usesSysfsFrequencies = true,
            strictVoltageModel = false,
            estimatedScmiVoltage = true,
            fixedLevelCountPerDomain = 16,
            voltageModels = listOf(SM8750_MODEL, SM8850_MODEL),
        )

        val SM8845 = PlatformProfile(
            family = "SM8845",
            supported = true,
            defaultTopology = CpuTopology.DUAL_6_2,
            usesSysfsFrequencies = true,
            strictVoltageModel = false,
            estimatedScmiVoltage = true,
            fixedLevelCountPerDomain = 16,
            voltageModels = listOf(SM8750_MODEL, SM8850_MODEL),
            skipPreLoadPlanReRead = true,
        )

        val SM8850 = PlatformProfile(
            family = "SM8850",
            supported = true,
            defaultTopology = CpuTopology.DUAL_6_2,
            usesSysfsFrequencies = true,
            strictVoltageModel = true,
            estimatedScmiVoltage = true,
            fixedLevelCountPerDomain = null,
            voltageModels = listOf(SM8850_MODEL),
        )

        val SM8950 = PlatformProfile(
            family = "SM8950",
            supported = true,
            defaultTopology = CpuTopology.TRI_3_3_2,
            usesSysfsFrequencies = true,
            strictVoltageModel = true,
            estimatedScmiVoltage = true,
            fixedLevelCountPerDomain = null,
            voltageModels = listOf(SM89XX_MODEL),
        )

        val SM8975 = PlatformProfile(
            family = "SM8975",
            supported = true,
            defaultTopology = CpuTopology.TRI_3_3_2,
            usesSysfsFrequencies = true,
            strictVoltageModel = true,
            estimatedScmiVoltage = true,
            fixedLevelCountPerDomain = null,
            voltageModels = listOf(SM89XX_MODEL),
        )

        fun forSocModel(socModel: String?): PlatformProfile {
            val upper = socModel?.trim()?.uppercase().orEmpty()
            return when (upper) {
                "SM8750" -> SM8750
                "SM8750P" -> SM8750P
                "SM8845" -> SM8845
                "SM8850", "SM8850P" -> SM8850
                "SM8950", "SM8950P" -> SM8950
                "SM8975", "SM8975P" -> SM8975
                else -> SM8750.copy(family = upper, supported = false, supportsCprRails = false)
            }
        }

        fun currentDevice(): PlatformProfile {
            if (Build.VERSION.SDK_INT < 31) return forSocModel(null)
            return forSocModel(Build.SOC_MODEL)
        }
    }
}
