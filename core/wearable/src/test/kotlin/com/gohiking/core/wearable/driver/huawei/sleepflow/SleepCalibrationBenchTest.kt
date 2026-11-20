package com.gohiking.core.wearable.driver.huawei.sleepflow

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ⭐⭐ **PC 端离线标定台**的单元测试（**纯 JVM**；⇒ **不用连表**）。
 *
 * ## ⭐⭐ 它是干什么的（明天标定用）
 *
 * ```
 * 把真机的 sleep_state.bin / sleep_data.bin 放到某个目录
 *   ⇒ 跑这条测试
 *   ⇒ 终端上打出那张「逐分钟」表（体动 / HR / RMSSD / SDNN / 标量）
 *   ⇒ 照着表改阈值 ⇒ 本机几秒重跑
 * ```
 *
 * ## ⚠⚠ **文件不在 ⇒ 跳过**（**不是失败**）
 *
 * - 今天文件还没取下来 ⇒ ⇒ 这条测试今天必然是「跳过」⇒ ⇒ **测试必须照样通过**；
 * - ⇒ ⇒ 明天文件到位 ⇒ **直接就能用**（**不用改代码**）。
 *
 * ## ⚠ 怎么指定目录（明天用）
 *
 * 1. **默认**：`C:\Users\hxzha\AppData\Local\Temp\opencode\sleepfiles\`
 *    （把两个文件放进去 ⇒ 直接跑）；
 * 2. **环境变量**：`$env:GO_HIKING_SLEEP_FILES = 'D:\some\dir'`
 *    （⚠ Gradle 守护进程会缓存环境 ⇒ 改完先 `.\gradlew.bat --stop` 或加 `--no-daemon`）；
 * 3. **显式参数**：本测试里 `HuaweiSleepBench.run(explicitDir = ...)`。
 */
class SleepCalibrationBenchTest {

    /** **空目录**（⇒ 标定台必然跳过）。 */
    private fun tempDir(): File {
        val dir = File.createTempFile("gohiking-sleep-bench", "")
        assertTrue(dir.delete())
        assertTrue(dir.mkdirs())
        return dir
    }

    /** 4 字节小端。 */
    private fun u32le(value: Long): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    /** 2 字节小端。 */
    private fun u16le(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
    )

    /** 一条 `sleep_state.bin` 记录（**16 字节定长** ⇒ 过格式校验）。 */
    private fun stateRecord(start: Long, end: Long): ByteArray =
        u32le(start) + u32le(end) + u16le(0) + byteArrayOf(0, 0, 0, 0, 0, 0)

    /** 一条 ACC 记录。 */
    private fun accRecord(time: Long, status: Int): ByteArray =
        byteArrayOf(0x01, 6) + u32le(time) + u16le(status)

    /**
     * ⚠ **文件不在 ⇒ 跳过**（**测试照样通过**）。
     */
    @Test
    fun `离线标定台在文件缺失时跳过且测试通过`() {
        val dir = tempDir()
        try {
            val result = HuaweiSleepBench.run(explicitDir = dir.path)

            assertTrue("没有文件 ⇒ 必须跳过", result.skipped)
            assertNotNull("跳过要有原因（⇒ 明天一眼知道为什么没跑）", result.skipReason)
            println("[标定台] 跳过：${result.skipReason}")
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * ⚠⭐ **有文件 ⇒ 出表**（用**合成字节**代替真机文件 ⇒ 今天也能验这条链路）。
     */
    @Test
    fun `离线标定台在有文件时打印诊断表`() {
        val dir = tempDir()
        try {
            // ⚠ 合成字节：**16 字节定长记录**（过 `parseSleepState` 的格式校验）
            val start = 1795101000L
            File(dir, SleepFileSources.STATE_FILE_NAME).writeBytes(
                stateRecord(start, start + 1800) + stateRecord(start + 3600, start + 5400),
            )
            File(dir, SleepFileSources.DATA_FILE_NAME).writeBytes(
                accRecord(start, 0b1010_1010_1010_1010),
            )

            val result = HuaweiSleepBench.run(explicitDir = dir.path)

            assertFalse("有文件 ⇒ 必须跑起来", result.skipped)
            assertTrue("必须出诊断表", result.text.contains("# sleep diagnostics"))
            assertTrue("表里要有分钟行", result.text.contains("inSleep"))
            println("[标定台] 目录=${result.dir?.path}")
            println(result.text)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * ⚠⭐ **默认目录那条路**（明天把真机文件放进去 ⇒ 直接跑 ⇒ 这里就会打印出表）。
     *
     * ⚠ 今天没有文件 ⇒ **跳过**（测试照样通过）。
     */
    @Test
    fun `离线标定台走默认目录时没有文件就跳过`() {
        val result = HuaweiSleepBench.run()

        if (result.skipped) {
            println("[标定台] 跳过：${result.skipReason}")
            println("[标定台] 把真机文件放到下面的目录里再跑：")
            SleepFileSources.candidateDirs().forEach { println("  · ${it.path}") }
        } else {
            println("[标定台] 目录=${result.dir?.path}")
            println(result.text)
            assertTrue("跑起来了 ⇒ 必须有表", result.text.isNotEmpty())
        }
    }
}
