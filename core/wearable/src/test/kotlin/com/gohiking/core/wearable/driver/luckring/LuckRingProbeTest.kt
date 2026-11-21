package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 探针矩阵**（[LuckRingProbe]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **矩阵恰好 11 步** | 加步 / 删步 ⇒ **失败** |
 * | 2 | ⚠ **顺序 = `P0` … `P10`**（不许换位） | 调换顺序 ⇒ **失败** |
 * | 3 | ⚠ **每一步的命令与 dataType** | 改命令号 ⇒ **失败** |
 * | 4 | ⚠ **每一步的载荷字节逐条钉死** | 改载荷 ⇒ **失败** |
 * | 5 | ⚠ **P9 覆盖 5 个实时测量开关**（`24/20/18/45/46`） | 少一个 ⇒ **失败** |
 * | 6 | ⚠ **P10 是只读请求**（`cmd=3` + `dt=25` + **空载荷**） | 改成写命令 / 加开关载荷 ⇒ **失败** |
 * | 7 | ⚠ **步超时 3 s / 总预算 ≤ 45 s** | 改预算 ⇒ **失败** |
 *
 * ⚠ **载荷钉死用的是一组固定的时间参数**（epoch = `1795046400`、时区偏移 = `28800` 秒）
 * ⇒ ⇒ 载荷字节**完全确定** ⇒ 改编码器 / 改参数 ⇒ 这里必红。
 */
class LuckRingProbeTest {

    /** 钉死用的 epoch 秒（2026-11-19T00:00:00Z）。 */
    private val epochSeconds: Long = 1_795_046_400L

    /** 钉死用的时区偏移（秒）= 东八区 `+8:00`。 */
    private val zoneOffsetSeconds: Int = 28_800

    /** 矩阵（固定参数 ⇒ 载荷确定）。 */
    private fun matrix(): List<Step> = LuckRingProbe.matrix(epochSeconds, zoneOffsetSeconds)

    // ------------------------------------------------------------------ ① 步数

    @Test
    fun `矩阵恰好十一步`() {
        // ⚠⚠ **反向验证点**：加一步 / 删一步 ⇒ 这里必红
        assertEquals(11, matrix().size)
    }

    // ------------------------------------------------------------------ ② 顺序

    @Test
    fun `矩阵顺序是P0到P10`() {
        val ids = matrix().map { step -> step.id }

        // ⚠⚠ **反向验证点**：调换顺序 ⇒ 这里必红
        assertEquals(listOf("P0", "P1", "P2", "P3", "P4", "P5", "P6", "P7", "P8", "P9", "P10"), ids)
    }

    // ------------------------------------------------------------------ ③ 命令与 dataType

    @Test
    fun `每一步的命令与业务命令号钉死`() {
        val steps = matrix()

        assertEquals(LuckRingCmd.REQUEST, steps[0].cmd)
        assertEquals(LuckRingDataType.DEVICE_INFO, steps[0].dataType)
        assertEquals(LuckRingCmd.REQUEST, steps[1].cmd)
        assertEquals(LuckRingDataType.DEVICE_INFO, steps[1].dataType)
        assertEquals(LuckRingCmd.SEND, steps[2].cmd)
        assertEquals(LuckRingDataType.TIME, steps[2].dataType)
        assertEquals(LuckRingCmd.REQUEST, steps[3].cmd)
        assertEquals(LuckRingDataType.SLEEP, steps[3].dataType)
        assertEquals(LuckRingCmd.REQUEST, steps[4].cmd)
        assertEquals(LuckRingDataType.BATTERY, steps[4].dataType)
        assertEquals(LuckRingCmd.REQUEST, steps[5].cmd)
        assertEquals(LuckRingDataType.REAL_SPORT, steps[5].dataType)
        assertEquals(LuckRingCmd.REQUEST, steps[6].cmd)
        assertEquals(LuckRingDataType.PEDOMETER, steps[6].dataType)
        assertEquals(LuckRingCmd.SEND, steps[7].cmd)
        assertEquals(LuckRingDataType.PAIR_FINISH, steps[7].dataType)
        assertEquals(LuckRingCmd.SEND, steps[8].cmd)
        assertEquals(LuckRingDataType.MIX_INFO, steps[8].dataType)
        assertEquals(LuckRingCmd.SEND, steps[9].cmd)
        assertEquals(LuckRingDataType.REAL_HR_SWITCH, steps[9].dataType)
        assertEquals(LuckRingCmd.REQUEST, steps[10].cmd)
        assertEquals(LuckRingDataType.EDR_BLE_INFO, steps[10].dataType)
    }

    // ------------------------------------------------------------------ ④ 载荷字节

    @Test
    fun `每一步的载荷字节钉死`() {
        val steps = matrix()

        // P0（目录转储）/ P1（设备信息）/ P3（睡眠）/ P4（电量）/ P5（运动）/ P6（计步器）⇒ **空载荷**
        assertEquals("", steps[0].payloadHex)
        assertEquals("", steps[1].payloadHex)
        assertEquals("", steps[3].payloadHex)
        assertEquals("", steps[4].payloadHex)
        assertEquals("", steps[5].payloadHex)
        assertEquals("", steps[6].payloadHex)

        // P2（时间同步）⇒ 9 字节：epoch 秒 LE4 + 时区偏移秒 LE4 + 格式位 1
        assertEquals(9, steps[2].payload.size)
        assertEquals("003cfe6a8070000000", steps[2].payloadHex)

        // P7（配对完成）⇒ `{1, 0}`
        assertEquals("0100", steps[7].payloadHex)

        // P8（MIX_INFO）⇒ TLV：区段长 18 + 条数 2 + {总长 12 + id 104 + 9 字节} + {总长 5 + id 120 + 2 字节}
        assertEquals(20, steps[8].payload.size)
        assertEquals("1200020c0068003cfe6a80700000000500780100", steps[8].payloadHex)

        // P9（实时测量开关）⇒ `{1}`
        assertEquals("01", steps[9].payloadHex)

        // P10（EDR / 音频蓝牙 MAC + 固件自报名）⇒ **空载荷**（⚠ **只请求、不开关**）
        assertEquals("", steps[10].payloadHex)
    }

    @Test
    fun `时间同步载荷与生产编码器一致`() {
        val steps = matrix()

        // ⚠ 与生产编码器**交叉核对** ⇒ 编码器改了 ⇒ 这里也必红（不会只靠一个字面量）
        val expected = encodeTimeSync(epochSeconds, zoneOffsetSeconds, 0)
        assertTrue(steps[2].payload.contentEquals(expected))
    }

    @Test
    fun `MIX_INFO载荷与生产编码器一致`() {
        val steps = matrix()

        val expected = encodeMixInfo(
            listOf(
                LuckRingMixProperty(LuckRingMixPropertyId.TIME, encodeTimeSync(epochSeconds, zoneOffsetSeconds, 0)),
                LuckRingMixProperty(LuckRingMixPropertyId.PAIR_FINISH, byteArrayOf(1, 0)),
            ),
        )
        assertTrue(steps[8].payload.contentEquals(expected))
    }

    // ------------------------------------------------------------------ ⑤ P9 的 5 个开关

    @Test
    fun `P9覆盖五个实时测量开关`() {
        val switches = LuckRingProbe.realtimeSwitchDataTypes()

        // ⚠⚠ **反向验证点**：少一个 / 换顺序 ⇒ 这里必红
        assertEquals(
            listOf(
                LuckRingDataType.REAL_HR_SWITCH,
                LuckRingDataType.REAL_O2,
                LuckRingDataType.REAL_BP,
                LuckRingDataType.REAL_HRV,
                LuckRingDataType.REAL_TEMP,
            ),
            switches,
        )
        assertEquals(listOf(24, 20, 18, 45, 46), switches.map { type -> type.code })
    }

    // ------------------------------------------------------------------ ⑥ P10 的只读请求

    @Test
    fun `P10是只读请求且不带任何开关载荷`() {
        val step = matrix()[10]

        // ⚠⚠ **反向验证点**：`cmd=3 REQUEST` + `dt=25` + **空载荷**
        // （⚠ 官方 App 从不主动发 `dt=25` ⇒ **我们自己发**；⚠ **只请求、不开关**）
        assertEquals("P10", step.id)
        assertEquals(LuckRingCmd.REQUEST, step.cmd)
        assertEquals(3, step.cmd.code)
        assertEquals(LuckRingDataType.EDR_BLE_INFO, step.dataType)
        assertEquals(25, step.dataType.code)
        assertEquals(0, step.payload.size)
        assertEquals("", step.payloadHex)
    }

    @Test
    fun `P10的步id常量钉死`() {
        assertEquals("P10", LuckRingProbe.STEP_ID_EDR_BLE_INFO)
    }

    @Test
    fun `P10的两行辅助日志格式逐字钉死`() {
        // ⚠⚠ **反向验证点**：改了行格式 ⇒ 这里必红（⚠ 离线分析方按这个格式解析）
        assertEquals(
            "%s %s dt=%d cmd=%d ⇒ EDR MAC 显示序=%s 固件字节序=%s",
            LuckRingProbe.LOG_FORMAT_EDR_MAC,
        )
        assertEquals(
            "%s %s dt=%d cmd=%d ⇒ 固件自报名=%s",
            LuckRingProbe.LOG_FORMAT_EDR_NAME,
        )
    }

    // ------------------------------------------------------------------ ⑦ 预算

    @Test
    fun `步超时与总预算钉死`() {
        // ⚠⚠ **反向验证点**：改预算 ⇒ 这里必红
        assertEquals(3_000L, LuckRingProbe.STEP_TIMEOUT_MS)
        assertEquals(45_000L, LuckRingProbe.TOTAL_BUDGET_MS)
        // ⚠ 11 步 × 3 s = 33 s ⇒ 必须落在总预算之内
        assertTrue(LuckRingProbe.STEP_TIMEOUT_MS * 11 <= LuckRingProbe.TOTAL_BUDGET_MS)
    }

    @Test
    fun `日志tag钉死`() {
        assertEquals("wearable.luckring.probe", LuckRingProbe.LOG_TAG)
    }
}
