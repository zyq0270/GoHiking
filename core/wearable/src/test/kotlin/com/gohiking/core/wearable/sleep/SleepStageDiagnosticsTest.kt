package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.driver.huawei.sleep.SleepAccRecord
import com.gohiking.core.wearable.driver.huawei.sleep.SleepDataParseResult
import com.gohiking.core.wearable.driver.huawei.sleep.SleepStateParseResult
import com.gohiking.core.wearable.driver.huawei.sleep.SleepStateSegment
import com.gohiking.core.wearable.sleep.ppg.PpgPeak
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **标定诊断器**的单元测试（**纯 JVM**）—— ⭐ **明天拿真机文件就要用的那个**。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **输出行数 = 分钟数** | 行数写死 ⇒ 红 |
 * | 2 | **诊断器不产阶段**（表里没有阶段列） | 加一列阶段 ⇒ 红 |
 * | 3 | **未标定 ⇒ 标量列全是 `-`** | 填一个假标量 ⇒ 红 |
 * | 4 | **文本是纯 ASCII**（列才对得齐） | 塞中文 ⇒ 红 |
 * | 5 | **区间外的分钟标量为 0（醒）** | 给别的值 ⇒ 红 |
 */
class SleepStageDiagnosticsTest {

    // ------------------------------------------------------------------ 夹具

    /** 2026-11-19T15:10:00Z（**整分钟**）。 */
    private val baseSecond: Long = 1_795_101_000L

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 一条在睡区间。 */
    private fun segment(start: Long, end: Long) = SleepStateSegment(
        startEpochSeconds = start,
        endEpochSeconds = end,
        unknownFieldA = 0,
        unknownFieldB = 0,
    )

    /** `sleep_state.bin` 的解析结果。 */
    private fun stateOf(vararg segments: SleepStateSegment) = SleepStateParseResult(
        segments = segments.toList(),
        recordCount = segments.size,
        invalidRecordCount = 0,
        trailingBytesDiscarded = 0,
        isEmpty = segments.isEmpty(),
    )

    /** 一条 ACC 记录（`status` 的 16 位 = 16 个 4 秒格，**MSB 在前**）。 */
    private fun accRecord(time: Long, status: Int) = SleepAccRecord(
        timeEpochSeconds = time,
        unknownStatusBits = status,
        payloadLength = 6,
    )

    /** `sleep_data.bin` 的解析结果。 */
    private fun dataOf(vararg records: SleepAccRecord) = SleepDataParseResult(
        accRecords = records.toList(),
        ppgRecords = emptyList(),
        unknownTypeCount = 0,
        failureOffset = null,
        failureReason = null,
        consumedBytes = 0,
    )

    /**
     * **合成峰列表**（每 `intervalMs` 一个峰，跨两分钟）。
     *
     * ⚠ 峰时刻是 **10 ms 量化的**（【实证】）⇒ ⇒ 间隔取整 10 ms。
     */
    private fun syntheticPeaks(
        startMs: Long = baseSecond * 1000L,
        count: Int = 60,
        intervalMs: Long = 2000L,
    ): List<PpgPeak> = (0 until count).map { index ->
        PpgPeak(timeMs = startMs + index * intervalMs, amplitude = 100)
    }

    // ------------------------------------------------------------------ 测试

    @Test
    fun `输出行数与分钟数一致`() {
        // ⚠ 3 分钟的区间 ⇒ 3 行
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 180)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        assertEquals(3, report.minuteCount)
        assertEquals(3, report.rows.size)
        assertEquals(baseSecond * 1000L, report.rows[0].startMs)
        assertEquals(baseSecond * 1000L + 120_000L, report.rows[2].startMs)
    }

    @Test
    fun `跨区间的空档也算进表里并标成不在睡`() {
        // ⚠ 23:10–23:13 与 23:20–23:21 ⇒ 中间 7 分钟是空档
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(
                segment(baseSecond, baseSecond + 180),
                segment(baseSecond + 600, baseSecond + 660),
            ),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠ 11 分钟（23:10 … 23:20）
        assertEquals(11, report.rows.size)
        assertTrue(report.rows[0].inSleep)
        assertTrue(report.rows[2].inSleep)
        // ⚠ 第 4 分钟起是空档（区间止于 23:13，**不含** 23:13 这一分钟）
        assertFalse(report.rows[3].inSleep)
        assertFalse(report.rows[9].inSleep)
        assertTrue(report.rows[10].inSleep)
    }

    @Test
    fun `诊断器不产阶段`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 180)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠⚠ **表里不许有阶段列**（阶段由人看表之后填阈值）
        listOf("DEEP", "LIGHT", "AWAKE", "REM", "stage").forEach { forbidden ->
            assertFalse(
                "诊断表里出现了 $forbidden",
                report.text.contains(forbidden),
            )
        }
    }

    @Test
    fun `未标定时标量列全是横杠`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 180)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        assertFalse(report.calibrated)
        assertTrue(report.rows.all { it.score == null })
        // ⚠ 三行都是 `-`
        val dataLines = report.text.lines().filter { it.startsWith("23:") }
        assertEquals(3, dataLines.size)
        assertTrue(dataLines.all { it.trim().endsWith("-") })
    }

    @Test
    fun `标定后标量列有值`() {
        val calibration = SleepStageCalibration.uncalibrated().copy(
            state = SleepCalibrationState.CALIBRATED,
            weights = SleepDepthWeights(
                baseScore = 50,
                activityWeight = 40.0,
                rmssdWeight = 20.0,
                heartRateWeight = 20.0,
                rmssdReferenceMs = 50.0,
                heartRateReferenceBpm = 80.0,
            ),
        )

        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 180)),
            data = dataOf(accRecord(baseSecond, 0x0000)),
            calibration = calibration,
            tzOffsetMinutes = tzPlus8,
        )

        assertTrue(report.calibrated)
        assertTrue(report.rows.all { it.score != null })
        // ⚠ 体动为 0 ⇒ 分数 = 基准分
        assertEquals(50, report.rows[0].score)
    }

    @Test
    fun `文本是纯ASCII`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 180)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        report.text.forEach { character ->
            assertTrue(
                "诊断表出现了非 ASCII 字符：$character",
                character.code < 128,
            )
        }
    }

    @Test
    fun `没有区间时给出空报告而不崩`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(),
            data = dataOf(),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        assertEquals(0, report.rows.size)
        assertEquals(0, report.minuteCount)
        assertTrue(report.text.contains("no sleep interval"))
    }

    // ------------------------------------------------------------------ ⑥ 峰侧证据

    @Test
    fun `峰数列与RR列会出现在表里`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 120)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            // ⚠ RR = 3000 ms（**> 2000** ⇒ 超界）⇒ ⇒ 心率/HRV 判为不可用
            ppgPeaks = syntheticPeaks(intervalMs = 3000L),
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠ 每分钟 20 个峰（3 秒一个 ⇒ 20 拍/分钟）
        assertEquals(20, report.rows[0].ppgPeakCount)
        assertEquals(20, report.rows[1].ppgPeakCount)
        // ⚠ RR 均值 = 3000 ms ⇒ **超界** ⇒ ⇒ 心率/HRV 判为不可用
        assertEquals(3000.0, report.rows[0].ppgRrMeanMs!!, 1e-9)
        assertNull(report.rows[0].heartRateBpm)
        // ⚠ 表头里要有峰数列
        assertTrue(report.text.contains("peaks"))
    }

    @Test
    fun `心率正常时HR与RR列都有值`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 120)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            ppgPeaks = syntheticPeaks(intervalMs = 1000L),
            tzOffsetMinutes = tzPlus8,
        )

        assertEquals(60.0, report.rows[0].heartRateBpm!!, 1e-6)
        assertEquals(1000.0, report.rows[0].ppgRrMeanMs!!, 1e-9)
        assertNotNull(report.rows[0].rmssdMs)
        assertNotNull(report.rows[0].sdnnMs)
    }

    @Test
    fun `ACC极性的双份输出都有`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 120)),
            data = dataOf(accRecord(baseSecond, 0x00FF)),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠ `0x00FF` ⇒ 本分钟观测到的 15 格里有 **7** 个 1
        assertEquals(7, report.rows[0].activityOnesCount)
        // ⚠ 另一份口径 = 15 − 7 = 8
        assertEquals(8, report.rows[0].activityOnesInverse)
        // ⚠ 汇总行也要有两份
        assertTrue(report.text.contains("# actPolarity"))
        assertTrue(report.text.contains("act1="))
        assertTrue(report.text.contains("actInv"))
    }

    @Test
    fun `全夜RR分布那行有最小中位最大`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 120)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            ppgPeaks = syntheticPeaks(intervalMs = 1000L),
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠ 全部 RR 都是 1000 ms ⇒ min = median = max = 1000
        assertTrue(report.text.contains("# rrNight"))
        assertTrue(report.text.contains("min=1000.00"))
        assertTrue(report.text.contains("median=1000.00"))
        assertTrue(report.text.contains("max=1000.00"))
    }

    @Test
    fun `没有峰时峰数列是横杠`() {
        val report = SleepStageDiagnostics.buildReport(
            state = stateOf(segment(baseSecond, baseSecond + 120)),
            data = dataOf(accRecord(baseSecond, 0xFFFF)),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
        )

        assertNull(report.rows[0].ppgPeakCount)
        assertNull(report.rows[0].ppgRrMeanMs)
        // ⚠ 没有峰 ⇒ 全夜 RR 分布也是空的
        assertTrue(report.text.contains("# rrNight min=- median=- max=- n=0"))
    }
}
