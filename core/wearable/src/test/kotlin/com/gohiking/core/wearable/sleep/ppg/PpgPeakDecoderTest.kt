package com.gohiking.core.wearable.sleep.ppg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **PPG 载荷顶层解码器**的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **正常载荷 ⇒ 峰时刻 = 秒×1000 + X×10**、幅度 = Y | 公式改成 `X×20` ⇒ 红 |
 * | 2 | **段序颠倒 ⇒ 自动交换** | 去掉交换 ⇒ 红 |
 * | 3 | **载荷太短 / 空载荷 ⇒ 失败** | 硬解 ⇒ 红 |
 * | 4 | **`count` 与字节数不符 ⇒ 失败** | 忽略余字节 ⇒ 红 |
 * | 5 | **未知 tag ⇒ 失败** | 跳过该段 ⇒ 红 |
 * | 6 | **`X > 999` ⇒ 标为可疑**（不丢弃） | 静默丢弃 ⇒ 红 |
 * | 7 | **RR 越界 ⇒ 标为可疑** | 不标 ⇒ 红 |
 * | 8 | **原始段（0xAA）也能解** | 只认 0xBB ⇒ 红 |
 */
class PpgPeakDecoderTest {

    /** 一条固定的时间戳（2026-11-19T15:10:00Z）。 */
    private val baseSecond: Long = 1_795_101_000L

    // ------------------------------------------------------------------ ① 正常载荷

    @Test
    fun `正常载荷解出峰列表`() {
        val payload = PpgTestVectors.normalPayload(
            timeSeconds = baseSecond,
            offsets = listOf(10, 25, 40),
            amplitudes = listOf(100, 105, 112),
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.failureReason ?: "", result.isSuccess)
        assertEquals(3, result.peaks.size)
        // ⚠ 段二 = 时刻、段一 = 幅度（【实证】报告段序）
        assertEquals(1, result.timeSegmentIndex)
        assertEquals(0, result.amplitudeSegmentIndex)
        assertEquals("报告段序", result.assignmentLabel)
        assertEquals(listOf(100, 105, 112), result.peaks.map { it.amplitude })
    }

    @Test
    fun `峰时刻按秒乘1000加偏移乘10装配`() {
        val payload = PpgTestVectors.normalPayload(
            timeSeconds = baseSecond,
            offsets = listOf(0, 1, 999),
            amplitudes = listOf(1, 2, 3),
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.isSuccess)
        val base = baseSecond * 1000L
        // ⚠⚠ **反向验证**：把 `X × 10` 改成 `X × 20` ⇒ 这三条断言必须红
        assertEquals(base + 0L, result.peaks[0].timeMs)
        assertEquals(base + 10L, result.peaks[1].timeMs)
        assertEquals(base + 9990L, result.peaks[2].timeMs)
    }

    @Test
    fun `原始段的载荷也能解出来`() {
        val payload = PpgTestVectors.payload(
            timeSeconds = baseSecond,
            count = 3,
            first = PpgTestVectors.encodeRawSegment(listOf(100, 105, 112)),
            second = PpgTestVectors.encodeRawSegment(listOf(10, 25, 40)),
            tag1 = PpgTestVectors.TAG_RAW,
            tag2 = PpgTestVectors.TAG_RAW,
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.failureReason ?: "", result.isSuccess)
        assertEquals(3, result.peaks.size)
        assertEquals(listOf(100, 105, 112), result.peaks.map { it.amplitude })
        assertEquals(baseSecond * 1000L + 100L, result.peaks[0].timeMs)
    }

    // ------------------------------------------------------------------ ② 段语义自检

    @Test
    fun `段序颠倒时自动交换两段的角色`() {
        // ⚠ 段一放时刻、段二放幅度 ⇒ **必须**自动交换
        val payload = PpgTestVectors.swappedPayload(
            timeSeconds = baseSecond,
            offsets = listOf(10, 25, 40),
            amplitudes = listOf(100, 105, 112),
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.failureReason ?: "", result.isSuccess)
        assertEquals("段序写反", result.assignmentLabel)
        // ⚠ 交换之后：段一 = 时刻、段二 = 幅度
        assertEquals(0, result.timeSegmentIndex)
        assertEquals(1, result.amplitudeSegmentIndex)
        // ⚠ **峰本身必须与正常段序完全一样**
        assertEquals(listOf(100, 105, 112), result.peaks.map { it.amplitude })
        assertEquals(baseSecond * 1000L + 100L, result.peaks[0].timeMs)
        assertEquals(baseSecond * 1000L + 250L, result.peaks[1].timeMs)
        assertEquals(baseSecond * 1000L + 400L, result.peaks[2].timeMs)
    }

    @Test
    fun `原始段时段序颠倒也会自动交换`() {
        // ⚠⚠ **这条是「段语义自检」的反向验证用例**：
        //    两段都是**原始段** ⇒ 字节数对**所有**候选都自洽
        //    ⇒ ⇒ **唯一**能区分「哪段是时刻」的判据 = **时刻严格递增**
        //    ⇒ ⇒ 把自检关掉 ⇒ 这条测试必须红
        val payload = PpgTestVectors.payload(
            timeSeconds = baseSecond,
            count = 3,
            first = PpgTestVectors.encodeRawSegment(listOf(10, 25, 40)),
            second = PpgTestVectors.encodeRawSegment(listOf(100, 90, 80)),
            tag1 = PpgTestVectors.TAG_RAW,
            tag2 = PpgTestVectors.TAG_RAW,
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.failureReason ?: "", result.isSuccess)
        // ⚠ 段二（幅度）是**下降**的 ⇒ ⇒ 不能当时刻 ⇒ ⇒ 必须换成段一
        assertEquals(0, result.timeSegmentIndex)
        assertEquals(1, result.amplitudeSegmentIndex)
        // ⚠ 峰本身必须正确
        assertEquals(listOf(100, 90, 80), result.peaks.map { it.amplitude })
        assertEquals(baseSecond * 1000L + 100L, result.peaks[0].timeMs)
        assertEquals(baseSecond * 1000L + 250L, result.peaks[1].timeMs)
        assertEquals(baseSecond * 1000L + 400L, result.peaks[2].timeMs)
    }

    @Test
    fun `两段都给不出严格递增的时刻时返回失败而不是硬解`() {
        // ⚠ 两段都是**同一个**流 ⇒ 无论怎么换角色，时刻都不会严格递增（幅度流会下降）
        val stream = PpgTestVectors.encodeAmplitudeSegment(listOf(100, 90, 80))
        val payload = PpgTestVectors.payload(
            timeSeconds = baseSecond,
            count = 3,
            first = stream,
            second = stream,
        )

        val result = PpgPeakDecoder.decode(payload)

        assertFalse(result.isSuccess)
        assertTrue(result.peaks.isEmpty())
        assertNotNull(result.failureReason)
    }

    // ------------------------------------------------------------------ ③ 失败路径

    @Test
    fun `空载荷返回失败`() {
        val result = PpgPeakDecoder.decode(ByteArray(0))

        assertFalse(result.isSuccess)
        assertTrue(result.peaks.isEmpty())
        assertNotNull(result.failureReason)
    }

    @Test
    fun `载荷太短返回失败`() {
        val result = PpgPeakDecoder.decode(byteArrayOf(1, 2, 3))

        assertFalse(result.isSuccess)
        assertNotNull(result.failureReason)
    }

    @Test
    fun `count为零返回失败`() {
        val payload = PpgTestVectors.payload(
            timeSeconds = baseSecond,
            count = 0,
            first = byteArrayOf(0, 0),
            second = byteArrayOf(0, 0),
        )

        val result = PpgPeakDecoder.decode(payload)

        assertFalse(result.isSuccess)
        assertNotNull(result.failureReason)
    }

    @Test
    fun `count与实际字节数不符返回失败`() {
        val payload = PpgTestVectors.normalPayload(
            timeSeconds = baseSecond,
            offsets = listOf(10, 25, 40),
            amplitudes = listOf(100, 105, 112),
        )
        // ⚠ 多塞一个字节 ⇒ 解出来的字节数对不上
        val broken = payload + byteArrayOf(0x00)

        val result = PpgPeakDecoder.decode(broken)

        assertFalse(result.isSuccess)
        assertTrue(result.peaks.isEmpty())
        assertNotNull(result.failureReason)
    }

    @Test
    fun `未知tag返回失败`() {
        val payload = PpgTestVectors.payload(
            timeSeconds = baseSecond,
            count = 3,
            first = PpgTestVectors.encodeAmplitudeSegment(listOf(100, 105, 112)),
            second = PpgTestVectors.encodePeakTimeSegment(listOf(10, 25, 40)),
            tag1 = 0x42,
        )

        val result = PpgPeakDecoder.decode(payload)

        assertFalse(result.isSuccess)
        assertTrue(result.peaks.isEmpty())
        assertNotNull(result.failureReason)
    }

    // ------------------------------------------------------------------ ④ 免费判据

    @Test
    fun `偏移超过999的峰被标为可疑但不被丢弃`() {
        val payload = PpgTestVectors.normalPayload(
            timeSeconds = baseSecond,
            offsets = listOf(100, 200, 1200),
            amplitudes = listOf(100, 105, 112),
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.failureReason ?: "", result.isSuccess)
        // ⚠ **不许静默丢弃** ⇒ 三个峰都还在
        assertEquals(3, result.peaks.size)
        // ⚠ 第三个峰的偏移 = 1200 > 999 ⇒ 可疑
        assertTrue(result.suspiciousPeakIndices.contains(2))
    }

    @Test
    fun `RR越界的峰被标为可疑`() {
        // ⚠ 偏移 10/25/40 ⇒ 时刻 100/250/400 ms ⇒ RR = 150 ms（**< 300** ⇒ 越界）
        val payload = PpgTestVectors.normalPayload(
            timeSeconds = baseSecond,
            offsets = listOf(10, 25, 40),
            amplitudes = listOf(100, 105, 112),
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.isSuccess)
        assertEquals(3, result.peaks.size)
        assertTrue("RR 越界却没有标出来", result.suspiciousPeakCount >= 2)
    }

    @Test
    fun `正常的峰不会被标为可疑`() {
        // ⚠ 偏移 100/400/700 ⇒ 时刻 1000/4000/7000 ms ⇒ RR = 3000 ms（**> 2000** ⇒ 越界）
        //    ⇒ 换成 100/200/300 ⇒ 时刻 1000/2000/3000 ⇒ RR = 1000 ms ⇒ 正常
        val payload = PpgTestVectors.normalPayload(
            timeSeconds = baseSecond,
            offsets = listOf(100, 200, 300),
            amplitudes = listOf(100, 105, 112),
        )

        val result = PpgPeakDecoder.decode(payload)

        assertTrue(result.isSuccess)
        assertEquals(0, result.suspiciousPeakCount)
    }

    // ------------------------------------------------------------------ ⑤ 载荷抽取

    @Test
    fun `从原始文件字节里抽出载荷并解出峰`() {
        // ⚠ 造一个最小的 TLV 流：type=2 的 PPG 记录
        val payload = PpgTestVectors.normalPayload(
            timeSeconds = baseSecond,
            offsets = listOf(100, 200, 300),
            amplitudes = listOf(100, 105, 112),
        )
        val file = byteArrayOf(0x02) +
            byteArrayOf(
                (payload.size and 0xFF).toByte(),
                ((payload.size shr 8) and 0xFF).toByte(),
            ) +
            payload

        val payloads = PpgPayloadExtractor.extract(file)

        assertEquals(1, payloads.size)
        assertEquals(baseSecond, payloads[0].timeEpochSeconds)
        assertEquals(3, payloads[0].count)

        val peaks = PpgPayloadExtractor.extractPeaks(file)
        assertEquals(3, peaks.size)
        assertEquals(baseSecond * 1000L + 1000L, peaks[0].timeMs)
    }

    @Test
    fun `空文件抽不出任何载荷`() {
        assertTrue(PpgPayloadExtractor.extract(ByteArray(0)).isEmpty())
        assertTrue(PpgPayloadExtractor.extractPeaks(ByteArray(0)).isEmpty())
    }

    @Test
    fun `解码垃圾字节时返回失败而不是抛异常`() {
        // ⚠ 垃圾字节 ⇒ 绝不能崩
        val garbage = ByteArray(64) { (it * 7).toByte() }

        val result = PpgPeakDecoder.decode(garbage)

        // ⚠ 要么失败、要么解出东西；**绝不允许**抛异常
        assertTrue(result.isSuccess || result.peaks.isEmpty())
        if (!result.isSuccess) assertNotNull(result.failureReason)
    }
}
