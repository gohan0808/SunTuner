package io.washy.sm8750.tuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BackendErrorLocalizerTest {
    @Test
    fun matchesExactBackendErrors() {
        assertEquals(R.string.backend_err_unsupported_soc, matchBackendError("当前芯片不支持调校")?.resId)
        assertEquals(R.string.backend_err_stress_cleanup, matchBackendError("烤机设置恢复失败，请刷新重试")?.resId)
        assertEquals(R.string.backend_err_qos_parameters, matchBackendError("锁频模块参数校验失败")?.resId)
        val rootRequired = matchBackendError("需要 Root 权限")
        assertNotNull(rootRequired)
        assertEquals(R.string.backend_err_root_required, rootRequired!!.resId)
        assertEquals(emptyList<String>(), rootRequired.args)

        val mismatch = matchBackendError("  当前 CDT 与原厂备份不一致，请先还原分区。 ")
        assertNotNull(mismatch)
        assertEquals(R.string.backend_err_cdt_backup_mismatch, mismatch!!.resId)

        val noBackup = matchBackendError("未找到原始 CDT 备份，若需移除降压配置恢复出厂请二次确认")
        assertNotNull(noBackup)
        assertEquals(R.string.backend_err_cdt_no_backup, noBackup!!.resId)

        val noConfigGz = matchBackendError("内核未提供可读的 /proc/config.gz")
        assertNotNull(noConfigGz)
        assertEquals(R.string.backend_err_no_config_gz, noConfigGz!!.resId)

        val vendorBusy = matchBackendError("厂商进程正在使用日志，请稍后重试")
        assertNotNull(vendorBusy)
        assertEquals(R.string.backend_err_vendor_log_busy, vendorBusy!!.resId)

        val qfpromMissing = matchBackendError("未找到可读的 QFPROM 熔丝节点")
        assertNotNull(qfpromMissing)
        assertEquals(R.string.backend_err_qfprom_not_found, qfpromMissing!!.resId)

        val cprMissing = matchBackendError("当前 XBL 分区未找到匹配的 CPR 电压表结构")
        assertNotNull(cprMissing)
        assertEquals(R.string.backend_err_cpr_table_not_found, cprMissing!!.resId)

        val vplanCprMissing = matchBackendError("当前 vplan 分区未找到匹配的 CPR 电压表结构")
        assertNotNull(vplanCprMissing)
        assertEquals(R.string.backend_err_cpr_vplan_table_not_found, vplanCprMissing!!.resId)
    }

    @Test
    fun matchesParameterizedBackendErrors() {
        val loadFailed = matchBackendError("加载 qcom-scmi-ro.ko 失败（当前内核 6.6.118-android15）")
        assertNotNull(loadFailed)
        assertEquals(R.string.backend_err_module_load_failed, loadFailed!!.resId)
        assertEquals(listOf("qcom-scmi-ro.ko", "6.6.118-android15"), loadFailed.args)

        val moduleBusy = matchBackendError("模块 stress-qos.ko 正在被其他程序使用")
        assertNotNull(moduleBusy)
        assertEquals(R.string.backend_err_module_busy, moduleBusy!!.resId)
        assertEquals(listOf("stress-qos.ko"), moduleBusy.args)

        val noPerf = matchBackendError("policy6 缺少 performance 调速器")
        assertNotNull(noPerf)
        assertEquals(R.string.backend_err_policy_no_perf, noPerf!!.resId)
        assertEquals(listOf("6"), noPerf.args)

        val unsupportedFreq = matchBackendError("policy0 不支持 2400000 kHz")
        assertNotNull(unsupportedFreq)
        assertEquals(R.string.backend_err_policy_unsupported_freq, unsupportedFreq!!.resId)
        assertEquals(listOf("0", "2400000"), unsupportedFreq.args)

        val layoutMismatch = matchBackendError("policy6 的 CPU 簇布局与 6+2 适配不匹配")
        assertNotNull(layoutMismatch)
        assertEquals(R.string.backend_err_policy_layout_mismatch, layoutMismatch!!.resId)
        assertEquals(listOf("6", "6+2"), layoutMismatch.args)

        val triLayoutMismatch = matchBackendError("policy3 的 CPU 簇布局与 3+3+2 适配不匹配")
        assertNotNull(triLayoutMismatch)
        assertEquals(R.string.backend_err_policy_layout_mismatch, triLayoutMismatch!!.resId)
        assertEquals(listOf("3", "3+3+2"), triLayoutMismatch.args)

        val govBusy = matchBackendError("policy6 正被其他程序调频")
        assertNotNull(govBusy)
        assertEquals(R.string.backend_err_policy_governor_busy, govBusy!!.resId)
        assertEquals(listOf("6"), govBusy.args)

        val deleteRefused = matchBackendError("系统拒绝删除 console-ramoops-0")
        assertNotNull(deleteRefused)
        assertEquals(R.string.backend_err_delete_refused, deleteRefused!!.resId)
        assertEquals(listOf("console-ramoops-0"), deleteRefused.args)

        val xblMissing = matchBackendError("未找到 xbl_b 分区")
        assertNotNull(xblMissing)
        assertEquals(R.string.backend_err_xbl_partition_not_found, xblMissing!!.resId)
        assertEquals(listOf("xbl_b"), xblMissing.args)

        val vplanMissing = matchBackendError("未找到 vplan_mini_a 分区")
        assertNotNull(vplanMissing)
        assertEquals(R.string.backend_err_xbl_partition_not_found, vplanMissing!!.resId)
        assertEquals(listOf("vplan_mini_a"), vplanMissing.args)

        val qfRead = matchBackendError("无法读取 QFPROM 熔丝 (/sys/bus/nvmem/devices)")
        assertNotNull(qfRead)
        assertEquals(R.string.backend_err_qfprom_read_failed, qfRead!!.resId)
        assertEquals(listOf("/sys/bus/nvmem/devices"), qfRead.args)

        val xblRead = matchBackendError("无法读取 XBL 分区 (/dev/block/by-name/xbl_b)")
        assertNotNull(xblRead)
        assertEquals(R.string.backend_err_xbl_read_failed, xblRead!!.resId)
        assertEquals(listOf("/dev/block/by-name/xbl_b"), xblRead.args)
    }

    @Test
    fun leavesUnknownStderrUntouched() {
        assertNull(matchBackendError("cdt_tool: write & verify /dev/block/by-name/cdt failed: Operation not permitted"))
        assertNull(matchBackendError(""))
    }
}
