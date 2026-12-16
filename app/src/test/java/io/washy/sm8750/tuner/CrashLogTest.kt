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

    @Test
    fun parseCrashLogsIgnoresStaleOplusMinidumpAfterCleanReboot() {
        val bootStartSec = 1_797_326_141L
        val staleMinidumpSec = 1_797_310_468L
        val raw = """
            CRASH_BOOT 0784171a-0a48-4c45-82e0-10c66ceed788
            CRASH_BOOT_MODE reboot
            CRASH_MINIDUMP_MTIME $staleMinidumpSec
            BEGIN last_boot_reason
            kernel crash Minidump [2026-12-15 17:15:56]
            END last_boot_reason
            BEGIN reason
            reboot,
            reboot,
            END reason
            BEGIN shutdown_detect
            === Last shutdown record ===
            SHUTDOWN_ACTION | 1:SYS_RESTART
            SHUTDOWN_STAGE_SYSTEMSERVER | 215662 | 2026/12/15 17:15:20
            SHUTDOWN_STAGE_INIT | 219599 | 2026/12/15 17:15:24
            SHUTDOWN_STAGE_KERNEL | 225776 | 2026/12/15 17:15:30
            SHUTDOWN_STAGE_HARDWARE | 225784 | 2026/12/15 17:15:30
            === Last shutdown record ===
            END shutdown_detect
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = bootStartSec * 1000L, zone = ZoneOffset.UTC)
        assertTrue(scan.entries.isEmpty())
        assertEquals("0784171a-0a48-4c45-82e0-10c66ceed788", scan.bootId)
    }

    @Test
    fun parseCrashLogsIgnoresStaleOplusMinidumpAfterCleanPowerOff() {
        val bootStartSec = 1_797_326_141L
        val raw = """
            CRASH_BOOT 0784171a-0a48-4c45-82e0-10c66ceed788
            CRASH_BOOT_MODE normal
            BEGIN last_boot_reason
            kernel crash Minidump [2026-12-15 17:15:56]
            END last_boot_reason
            BEGIN reason
            reboot,
            reboot,
            END reason
            BEGIN shutdown_detect
            === Last shutdown record ===
            SHUTDOWN_ACTION | 2:SYS_POWER_OFF
            SHUTDOWN_STAGE_KERNEL | 225776 | 2026/12/15 08:00:00
            SHUTDOWN_STAGE_HARDWARE | 225784 | 2026/12/15 08:00:00
            === Last shutdown record ===
            END shutdown_detect
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = bootStartSec * 1000L, zone = ZoneOffset.UTC)
        assertTrue(scan.entries.isEmpty())
    }

    @Test
    fun parseCrashLogsIgnoresStaleOplusMinidumpWithoutShutdownDetect() {
        val bootStartSec = 1_797_326_141L
        val staleMinidumpSec = bootStartSec - 3_600L
        val raw = """
            CRASH_BOOT 0784171a-0a48-4c45-82e0-10c66ceed788
            CRASH_BOOT_MODE normal
            CRASH_MINIDUMP_MTIME $staleMinidumpSec
            BEGIN last_boot_reason
            kernel crash Minidump [2026-12-15 17:15:56]
            END last_boot_reason
            BEGIN reason
            reboot
            reboot
            END reason
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = bootStartSec * 1000L, zone = ZoneOffset.UTC)
        assertTrue(scan.entries.isEmpty())
    }

    @Test
    fun parseCrashLogsKeepsRealOplusMinidumpCrash() {
        val bootStartSec = 1_797_310_460L
        val freshMinidumpSec = 1_797_310_468L
        val raw = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            CRASH_BOOT_MODE normal
            CRASH_MINIDUMP_MTIME $freshMinidumpSec
            BEGIN last_boot_reason
            kernel crash Minidump [2026-12-15 12:54:36]
            END last_boot_reason
            BEGIN reason
            reboot
            reboot
            END reason
            BEGIN shutdown_detect
            === Last shutdown record ===
            SHUTDOWN_MAGIC_INVALID
            === Last shutdown record ===
            END shutdown_detect
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = bootStartSec * 1000L, zone = ZoneOffset.UTC)
        assertEquals(1, scan.entries.size)
        val entry = scan.entries.single()
        assertEquals("boot:2bfd4df3-118d-425c-b528-8f701769e447", entry.id)
        assertEquals("kernel crash Minidump [2026-12-15 12:54:36]", entry.detail)
    }

    @Test
    fun parseCrashLogsKeepsPanicDuringIncompleteShutdown() {
        val bootStartSec = 1_797_310_460L
        val raw = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            CRASH_BOOT_MODE normal
            BEGIN last_boot_reason
            kernel crash Minidump [2026-12-15 12:54:36]
            END last_boot_reason
            BEGIN reason
            reboot
            reboot
            END reason
            BEGIN shutdown_detect
            === Last shutdown record ===
            SHUTDOWN_ACTION | 1:SYS_RESTART
            SHUTDOWN_STAGE_SYSTEMSERVER | 215662 | 2026/12/15 12:54:10
            SHUTDOWN_STAGE_KERNEL | 225776 | 2026/12/15 12:54:15
            === Last shutdown record ===
            END shutdown_detect
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = bootStartSec * 1000L, zone = ZoneOffset.UTC)
        assertEquals(1, scan.entries.size)
    }

    @Test
    fun parseCrashLogsKeepsExplicitBootReasonPropertyFailure() {
        val bootStartSec = 1_797_326_141L
        val raw = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            CRASH_BOOT_MODE reboot
            BEGIN reason
            reboot,kernel_panic
            reboot,kernel_panic
            END reason
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = bootStartSec * 1000L, zone = ZoneOffset.UTC)
        assertEquals(1, scan.entries.size)
        assertEquals("reboot,kernel_panic", scan.entries.single().detail)
    }

    @Test
    fun parseCrashLogsIgnoresNoKernelCrashAndBenignWatchdogInit() {
        val raw = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            BEGIN last_boot_reason
            no kernel crash
            END last_boot_reason
            BEGIN reason
            reboot,userrequested
            reboot,userrequested
            END reason
            BEGIN kernel:console-ramoops-0
            CRASH_HASH ${"a".repeat(64)}
            [    0.000000] Kernel command line: nosoftlockup kernel.panic_on_rcu_stall=1
            [    0.357260] watchdog: Delayed init of the lockup detector failed: -19
            [    0.357262] watchdog: Hard watchdog permanently disabled
            [    0.789101] gh-watchdog hypervisor:qcom,gh-watchdog: QCOM Apps Watchdog Initialized
            END kernel:console-ramoops-0
        """.trimIndent()

        val scan = parseCrashLogs(raw, bootStart = 1_700_000_000_000L, zone = ZoneOffset.UTC)
        assertTrue(scan.entries.isEmpty())
    }

    @Test
    fun parseCrashLogsDetectsRealSoftLockupAndWatchdogBite() {
        val rawSoft = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            BEGIN reason
            reboot
            END reason
            BEGIN kernel:console-ramoops-0
            CRASH_HASH ${"b".repeat(64)}
            [   45.123] watchdog: BUG: soft lockup - CPU#3 stuck for 22s! [kworker/3:1:123]
            END kernel:console-ramoops-0
        """.trimIndent()
        val scanSoft = parseCrashLogs(rawSoft, bootStart = 1_700_000_000_000L, zone = ZoneOffset.UTC)
        assertEquals(1, scanSoft.entries.size)
        assertEquals(CrashKind.CPU, scanSoft.entries.single().kind)

        val rawBite = """
            CRASH_BOOT 2bfd4df3-118d-425c-b528-8f701769e447
            BEGIN reason
            reboot
            END reason
            BEGIN kernel:console-ramoops-0
            CRASH_HASH ${"c".repeat(64)}
            [   90.000] APPS_WDOG_BITE triggered on CPU 1
            END kernel:console-ramoops-0
        """.trimIndent()
        val scanBite = parseCrashLogs(rawBite, bootStart = 1_700_000_000_000L, zone = ZoneOffset.UTC)
        assertEquals(1, scanBite.entries.size)
        assertEquals(CrashKind.WATCHDOG, scanBite.entries.single().kind)
    }

    @Test
    fun crashLogHistoryPrunesStaleFalseBootEntryForCurrentCleanBoot() {
        val currentBoot = "0784171a-0a48-4c45-82e0-10c66ceed788"
        val olderBoot = "2bfd4df3-118d-425c-b528-8f701769e447"
        val staleCurrent = CrashEntry(
            id = "$BOOT_LOG_ID_PREFIX$currentBoot",
            time = 1_797_326_156_000L,
            kind = CrashKind.UNKNOWN,
            source = CRASH_SOURCE_BOOT_REASON,
            detail = "kernel crash Minidump [2026-12-15 17:15:56]",
            bootId = currentBoot,
        )
        val realOlder = CrashEntry(
            id = "$BOOT_LOG_ID_PREFIX$olderBoot",
            time = 1_797_310_476_000L,
            kind = CrashKind.UNKNOWN,
            source = CRASH_SOURCE_BOOT_REASON,
            detail = "kernel crash Minidump [2026-12-15 12:54:36]",
            bootId = olderBoot,
        )
        val history = CrashLogHistory(entries = listOf(staleCurrent, realOlder))
        val cleanScan = CrashScan(bootStartedAt = 1_797_326_141_000L, entries = emptyList(), bootId = currentBoot)
        val updated = history.withScan(cleanScan)
        assertEquals(listOf(realOlder), updated.entries)
    }
}
