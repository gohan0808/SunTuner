package io.washy.sm8750.tuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CdtWriteFailureTest {
    private val stockPartition = CdtPartition(
        bootId = "2bfd4df3-118d-425c-b528-8f701769e447",
        disk = "empty",
        backupStatus = "match",
    )

    @Test
    fun verifiedWriteWarnsIfStatusReadFailsEvenWithoutScmi() {
        for (readPlan in listOf(true, false)) {
            assertEquals(R.string.cdt_verified_status_missing, verifiedCdtReportWarning(null, readPlan, null))
        }
        assertEquals(R.string.cdt_verified_plan_missing, verifiedCdtReportWarning(stockPartition, true, null))
        assertNull(verifiedCdtReportWarning(stockPartition.copy(standalone = true), true, null))
        assertNull(verifiedCdtReportWarning(stockPartition, false, null))
    }

    @Test
    fun enableBlockedByBasebandGuardOffersBuiltCdtExport() {
        val output = """
            CDT_OPERATION_BEGIN
            CDT_RESULT=rolled_back
            CDT_STEP=prepare_journal image_bytes=131072
            CDT_STEP=write_target
            CDT_STEP=write_failed bytes=0/131072 errno=1 (Operation not permitted)
            CDT_STEP=target_write_error attempted=1 errno=1 (Operation not permitted)
            CDT_ACTIVE_LSM=capability,selinux,baseband_guard
            CDT_BLOCKDEV_RO=0
            CDT_ERR=rolled_back
        """.trimIndent()

        val guidance = analyzeCdtWriteFailure("cdt_enable", CdtOutcome.ROLLED_BACK, output, stockPartition)

        assertNotNull(guidance)
        assertTrue(guidance!!.canExportBuiltCdt)
        assertEquals(stockPartition.bootId, guidance.bootId)
        assertEquals(CdtWriteFailureReason.BASEBAND_GUARD, guidance.reason)
    }

    @Test
    fun enableEpermWithoutLsmStillOffersBuiltCdtExport() {
        val output = """
            CDT_OPERATION_BEGIN
            CDT_RESULT=rolled_back
            CDT_STEP=write_target
            CDT_STEP=target_write_error attempted=1 errno=1 (Operation not permitted)
        """.trimIndent()

        val guidance = analyzeCdtWriteFailure("cdt_enable", CdtOutcome.ROLLED_BACK, output, stockPartition)

        assertNotNull(guidance)
        assertTrue(guidance!!.canExportBuiltCdt)
        assertEquals(CdtWriteFailureReason.OPERATION_NOT_PERMITTED, guidance.reason)
    }

    @Test
    fun enableReadOnlyPartitionUnchangedOffersBuiltCdtExport() {
        val output = """
            CDT_OPERATION_BEGIN
            CDT_RESULT=unchanged
            CDT_STEP=write_target
            CDT_STEP=target_write_error attempted=0 errno=30 (Read-only file system)
            CDT_BLOCKDEV_RO=1
        """.trimIndent()

        val guidance = analyzeCdtWriteFailure("cdt_enable", CdtOutcome.UNCHANGED, output, stockPartition)

        assertNotNull(guidance)
        assertTrue(guidance!!.canExportBuiltCdt)
        assertEquals(CdtWriteFailureReason.READ_ONLY, guidance.reason)
    }

    @Test
    fun restoreWriteFailureExplainsReasonWithoutBuiltCdtExport() {
        val enabledPartition = CdtPartition(
            bootId = "2bfd4df3-118d-425c-b528-8f701769e447",
            disk = "slt_enabled",
            backupStatus = "enabled_match",
        )
        val output = """
            CDT_OPERATION_BEGIN
            CDT_RESULT=rolled_back
            CDT_STEP=write_target
            CDT_STEP=target_write_error attempted=1 errno=1 (Operation not permitted)
            CDT_ACTIVE_LSM=capability,selinux,baseband_guard
        """.trimIndent()

        val guidance = analyzeCdtWriteFailure("cdt_restore", CdtOutcome.ROLLED_BACK, output, enabledPartition)

        assertNotNull(guidance)
        assertFalse(guidance!!.canExportBuiltCdt)
        assertEquals(CdtWriteFailureReason.BASEBAND_GUARD, guidance.reason)
    }

    @Test
    fun preWriteOrUnknownFailureDoesNotOfferBuiltCdtExport() {
        val layoutFailure = """
            CDT_OPERATION_BEGIN
            CDT_RESULT=unchanged
            CDT_ERR=layout_unconfirmed:no_match
        """.trimIndent()
        assertNull(analyzeCdtWriteFailure("cdt_enable", CdtOutcome.UNCHANGED, layoutFailure, stockPartition))

        val unknownOutcome = """
            CDT_OPERATION_BEGIN
            CDT_RESULT=unknown
            CDT_STEP=write_target
            CDT_STEP=target_write_error attempted=1 errno=1 (Operation not permitted)
        """.trimIndent()
        assertNull(analyzeCdtWriteFailure("cdt_enable", CdtOutcome.UNKNOWN, unknownOutcome, stockPartition))
    }

    @Test
    fun compatibilityReportDetectsBasebandGuardInActiveLsm() {
        val withBbg = CompatibilityReport(
            text = "MODEL=NX789J\nKERNEL=6.6.144-android15-Wild\n",
            rootReport = "ACTIVE_LSM=capability,selinux,baseband_guard\n",
        )
        val withoutBbg = CompatibilityReport(
            text = "MODEL=PJZ110\nKERNEL=6.6.118-android15\n",
            rootReport = "ACTIVE_LSM=capability,selinux\n",
        )

        assertTrue(withBbg.basebandGuardActive)
        assertFalse(withoutBbg.basebandGuardActive)
    }

    @Test
    fun standalonePartitionSupportsBothEmptyAndStockV5Layouts() {
        val emptyStandalone = CdtPartition(
            bootId = "2bfd4df3-118d-425c-b528-8f701769e447",
            disk = "empty",
            backupStatus = "missing",
            standalone = true,
            layoutCanEnable = true,
        )
        val stockStandalone = emptyStandalone.copy(disk = "stock")
        val unconfirmed = stockStandalone.copy(layoutCanEnable = false)
        val alreadyEnabled = stockStandalone.copy(disk = "slt_enabled")

        assertTrue(emptyStandalone.canEnableWithoutPlan)
        assertTrue(stockStandalone.canEnableWithoutPlan)
        assertFalse(unconfirmed.canEnableWithoutPlan)
        assertFalse(alreadyEnabled.canEnableWithoutPlan)
        assertTrue(alreadyEnabled.canRestore)
    }
}
