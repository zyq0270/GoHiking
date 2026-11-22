package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepStageSupport
import com.gohiking.core.wearable.driver.jring.sleep.RingSleepStageClassifier
import com.gohiking.core.wearable.driver.luckring.LuckRingSleepCode
import com.gohiking.core.wearable.driver.luckring.LuckRingSleepMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **「来源可产阶段」声明表的回归**（2026-11-21「睡眠阶段按来源能力显示」）。
 *
 * ## ⭐ 这份测试钉死四件事
 *
 * 1. ⚠⚠⚠ **LuckRing 的表值 == 代码真能产出的像集**（★ **机检对拍**）
 *    ⇒ ⇒ 人改了产出逻辑却没改表 ⇒ ⇒ **这里必须失败**；
 * 2. ⚠⚠ **表侧**：未标定 ⇒ **∅**；已标定 ⇒ **{深睡, 浅睡, 清醒}**；⚠ **永不产 REM**；
 * 3. ⚠ **旧款 JRing ⇒ ∅**（⚠ 手机侧分档器**方向默认 UNKNOWN** ⇒ **恒返回 `null`**）；
 * 4. ⚠⚠ **未知厂商 / 非法 wire / `null`** ⇒ ⇒ **返回 `null` 且不抛异常**（fail-safe）。
 *
 * ## ⚠⚠ 为什么第 4 条这么重要（**fail-safe**）
 *
 * - ⚠⚠ 查不到声明 ⇒ ⇒ **返回 `null`**（= **不作任何断言**）
 *   ⇒ ⇒ 调用方把 `null` 当成「**四档全可产**」⇒ ⇒ **一档都不删**；
 * - ⇒ ⇒ 理由：**删档是有损的**（藏掉一档 ⇒ 用户再也看不见它）⇒ ⇒ **宁可多列**。
 */
class SleepStageSupportTest {

    // ——————————————————————————— ① LuckRing：机检对拍 ———————————————————————————

    @Test
    fun `LuckRing 表值等于产出代码的像集`() {
        // ⚠⚠⚠ **机检对拍**：表里写的 {深睡, 浅睡, 快速眼动} 必须等于
        //   「[LuckRingSleepCode] 全部码经 [LuckRingSleepMapper.stageOf] 映射后的像集」
        //   ⇒ ⇒ 人改了产出代码却没改表 ⇒ ⇒ **这条测试必须失败**。
        val expected = LuckRingSleepCode.entries.mapNotNull { LuckRingSleepMapper.stageOf(it) }.toSet()
        val actual = checkNotNull(sleepStageSupportOfVendor("luckring")) { "luckring 必须有声明" }
        assertEquals("⚠⚠⚠ 表值必须与产出代码的像集逐字相等", expected, actual.producibleStages)
        assertEquals(
            "当前 LuckRing 产得出 深睡 / 浅睡 / 快速眼动（⚠ **无清醒**）",
            setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM),
            actual.producibleStages,
        )
        assertFalse(
            "⚠ 固件没有「清醒」这一档（码 4 = 会话终点 ⇒ 不是阶段）",
            actual.producibleStages.contains(SleepStage.AWAKE),
        )
    }

    @Test
    fun `LuckRing 声明集合由产出代码推导`() {
        // ⚠ 驱动侧那份集合是**推导**出来的（⚠ 不手写 ⇒ 不会与产出逻辑漂移）
        assertEquals(
            "PRODUCIBLE_STAGES == stageOf 的像集",
            LuckRingSleepCode.entries.mapNotNull { LuckRingSleepMapper.stageOf(it) }.toSet(),
            LuckRingSleepMapper.PRODUCIBLE_STAGES,
        )
    }

    // ——————————————————————————— ② 表侧：未标定 / 已标定 ———————————————————————————

    @Test
    fun `表侧 未标定时只产得出睡眠中`() {
        // ⚠⚠ **今天就是未标定** ⇒ ⇒ **只产得出「睡眠中（深浅未分）」**（审查修复：D-148）
        //   ⇒ ⇒ 深睡 / 浅睡 / 快速眼动 / 清醒**都产不出**（⚠ 那才是断言深浅）
        assertTrue("今天的标定 = 未标定", !HuaweiSleepStageSupport.stageCalibration.isStageCalibrated)
        assertEquals(
            "未标定 ⇒ 可产阶段 = {睡眠中}",
            setOf(SleepStage.ASLEEP),
            HuaweiSleepStageSupport.producibleStages,
        )
        assertEquals(
            "表值与表侧的可产阶段一致（{睡眠中}）",
            HuaweiSleepStageSupport.producibleStages,
            sleepStageSupportOfVendor("huawei-watch")?.producibleStages,
        )
    }

    @Test
    fun `表侧 标定落地后产得出深睡浅睡清醒但永不产REM`() {
        // ⚠⚠ **已标定**那一档今天测不到（表侧还没标定）⇒ ⇒ 用一份**注入的**标定配置来测规则
        val calibrated = calibratedCalibration()
        assertEquals(
            "⚠ 已标定 ⇒ {深睡, 浅睡, 清醒}",
            setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.AWAKE),
            HuaweiSleepStageSupport.producibleStagesOf(calibrated),
        )
        assertFalse(
            "⚠⚠ 表侧自研分期**永不产 REM**（红线二）",
            HuaweiSleepStageSupport.producibleStagesOf(calibrated).contains(SleepStage.REM),
        )
    }

    @Test
    fun `分档器 永不返回REM`() {
        // ⚠⚠ 红线二（机检）：分档器在**任何**标定下都**不产 REM**
        val calibration = calibratedCalibration()
        val thresholds = checkNotNull(calibration.thresholds) { "已标定 ⇒ 阈值必须到位" }
        val scalars = listOf(0, 1, 40, 59, 60, 100)
        scalars.forEach { value ->
            val stage = SleepStageClassifier.classifyByThresholds(
                SleepDepthScalar(startMs = 0L, value = value, reason = null),
                thresholds,
            )
            assertFalse("⚠⚠ 标量 $value ⇒ 不许产 REM", stage == SleepStage.REM)
        }
    }

    // ——————————————————————————— ③ 旧款 JRing ⇒ ∅ ———————————————————————————

    @Test
    fun `旧款JRing 产不出任何一档`() {
        // ⚠⚠ 【实证】手机侧阈值分档器**方向默认 UNKNOWN** ⇒ ⇒ **恒返回 `null`**
        //   ⇒ ⇒ JRing 产不出任何阶段 ⇒ ⇒ 可产集合 = **∅**
        val classifier = RingSleepStageClassifier()
        listOf(0, 1, 40, 79, 80, 255).forEach { value ->
            assertNull("⚠ 方向未知 ⇒ 恒不贴标签（value=$value）", classifier.classify(value))
        }
        assertEquals(
            "jring ⇒ ∅",
            emptySet<SleepStage>(),
            sleepStageSupportOfVendor("jring")?.producibleStages,
        )
    }

    // ——————————————————————————— ④ 未知 / 非法 ⇒ null（fail-safe） ———————————————————————————

    @Test
    fun `未知厂商与非法wire都返回null且不抛异常`() {
        // ⚠⚠ **fail-safe**：查不到 ⇒ ⇒ **不作任何断言**（⚠ 调用方按「四档全可产」处理）
        assertNull("未知厂商", sleepStageSupportOfVendor("some-unknown-vendor"))
        assertNull("空串", sleepStageSupportOfVendor(""))
        assertNull("null", sleepStageSupportOfVendor(null))
        assertNull("非法 wire（没有分隔符）", sleepStageSupportOf("not-a-wire"))
        assertNull("非法 wire（段数不对）", sleepStageSupportOf("WEARABLE|luckring"))
        assertNull("非法 wire（类别不认识）", sleepStageSupportOf("NOPE|luckring|dev-1|sleep"))
        assertNull("null wire", sleepStageSupportOf(null))
    }

    @Test
    fun `wire第二段就是厂商段`() {
        // ⚠⚠ **wire 格式已核实**：`KIND|vendorId|deviceId|channel` ⇒ ⇒ **第 2 段 = vendorId**
        assertEquals(
            "WEARABLE|luckring|<deviceId>|sleep ⇒ 厂商段 = luckring",
            setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM),
            sleepStageSupportOf("WEARABLE|luckring|dev-1|sleep")?.producibleStages,
        )
        assertEquals(
            "WEARABLE|huawei-watch|<deviceId>|sleep ⇒ 厂商段 = huawei-watch（未标定 ⇒ 只产睡眠中）",
            setOf(SleepStage.ASLEEP),
            sleepStageSupportOf("WEARABLE|huawei-watch|dev-1|sleep")?.producibleStages,
        )
        assertEquals(
            "⚠ 融合源（FUSED）⇒ 厂商段 = fused ⇒ 查不到 ⇒ **null**（⇒ 并集必须在融合前算）",
            null,
            sleepStageSupportOf("FUSED|fused||sleep-stage-priority"),
        )
    }

    // ——————————————————————————— 夹具 ———————————————————————————

    /** 一份**已标定**的标定配置（⚠ 权重 + 阈值都填好、状态 = `CALIBRATED`）。 */
    private fun calibratedCalibration(): SleepStageCalibration = SleepStageCalibration(
        state = SleepCalibrationState.CALIBRATED,
        ppgSampleRateHz = null,
        activitySource = ActivitySource.ACC_STATUS_BITS,
        activityBitMask = SleepStageCalibration.ALL_ACTIVITY_BITS,
        activityBitOrder = ActivityBitOrder.MSB_FIRST,
        activityBitPolarity = ActivityBitPolarity.BIT_SET_IS_ACTIVE,
        activityPolarityVerified = false,
        ppgDetection = PpgDetectionParams(),
        weights = SleepDepthWeights(
            baseScore = 50,
            activityWeight = 1.0,
            rmssdWeight = 1.0,
            heartRateWeight = 1.0,
            rmssdReferenceMs = 50.0,
            heartRateReferenceBpm = 70.0,
        ),
        thresholds = SleepStageThresholds(deepThreshold = 60, lightThreshold = 20),
    )
}
