package io.washy.sm8750.tuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class CrashLogTest {
    @Test
    fun parseCrashLogsAttachesAllSiblingKernelDumpsToLatestEntry() {
        val hash1 = "1".repeat(64)
        val hash2 = "2".repeat(64)
        val raw = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            BEGIN reason
            kernel_panic
            END reason
            BEGIN kernel:dmesg-ramoops-0
            CRASH_HASH $hash1
            [   12.345] Kernel panic - not syncing: Fatal exception
            [   12.346] CPU: 6 PID: 42 Comm: kworker/6:1
            [   12.347] pc : bad_func+0x10/0x20
            END kernel:dmesg-ramoops-0
            BEGIN kernel:console-ramoops-0
            CRASH_HASH $hash2
            [   12.345] Kernel panic - not syncing: Fatal exception
            [   12.348] secondary trailing line
            END kernel:console-ramoops-0
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = 1_700_000_000_000L, zone = ZoneOffset.UTC)
        assertEquals(1, scan.entries.size)
        val latest = scan.entries.single()
        val labels = latest.evidence.map { it.label }.toSet()
        assertTrue("dmesg-ramoops-0" in labels)
        assertTrue("console-ramoops-0" in labels)
        val deleteTargets = latest.evidence.mapNotNull { it.deleteArgs.getOrNull(1) }.toSet()
        assertTrue("dmesg-ramoops-0" in deleteTargets)
        assertTrue("console-ramoops-0" in deleteTargets)
    }

    @Test
    fun parseCrashLogsParsesOplusCriticalBlocksWithDeleteArgs() {
        val raw = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            BEGIN reason
            normal
            END reason
            BEGIN critical
            <kernel-panic-begin>
            log-time: 2026-12-15 10:20:30
            kernel_panic COMM=binder|FST_FRAME=panic_fn+0x4|KEYINFO=Unable to handle kernel paging
            <kernel-panic-end>
            END critical
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = 1_700_000_000_000L, zone = ZoneOffset.UTC)
        assertEquals(1, scan.entries.size)
        val entry = scan.entries.single()
        assertEquals("binder", entry.thread)
        assertEquals("panic_fn+0x4", entry.frame)
        assertEquals(
            listOf(
                "delete_critical",
                "2026-12-15 10:20:30",
                "kernel_panic COMM=binder|FST_FRAME=panic_fn+0x4|KEYINFO=Unable to handle kernel paging",
            ),
            entry.evidence.single().deleteArgs,
        )
    }

    @Test
    fun crashLogHistorySuppressesClearedKernelEntries() {
        val cleared = CrashLogHistory(clearedAt = 2_000L)
        val oldKernel = CrashEntry(
            id = "${KERNEL_LOG_ID_PREFIX}abc",
            time = 1_000L,
            kind = CrashKind.CPU,
            source = "dmesg-ramoops-0",
            bootId = "2bfd4df3-118d-425c-b528-8f701769e447",
        )
        val updated = cleared.withScan(CrashScan(bootStartedAt = 1_500L, entries = listOf(oldKernel)))
        assertTrue(updated.entries.isEmpty())
        assertTrue(oldKernel.id in updated.clearedKernelIds)
    }
}
