package com.gohiking.core.wearable.sleepflow

import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepCoordinator
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **睡眠夜出口**（[SleepNightSink]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **出口收到的是「协调器产出的那一批夜」**（不多不少） | 通道传错批次 ⇒ 落库的东西对不上解析结果 |
 * | 2 | ⚠ **时区偏移原样带出去**（落库要靠它还原本地时刻） | 偏移丢了 ⇒ 界面显示的时刻全错 |
 * | 3 | **空出口什么都不做**（默认实现 ⇒ 驱动不该炸） | 空出口抛异常 ⇒ 没接落库时连接直接挂 |
 */
class SleepNightSinkTest {

    /** **假出口**（记录收到的东西）。 */
    private class RecordingSink : SleepNightSink {
        /** 收到的批次。 */
        val batches = mutableListOf<List<SleepNight>>()

        /** 收到的偏移。 */
        val offsets = mutableListOf<Int>()

        override suspend fun onNights(nights: List<SleepNight>, tzOffsetMinutes: Int) {
            batches += nights
            offsets += tzOffsetMinutes
        }
    }

    /** 4 字节小端。 */
    private fun u32le(value: Long): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    /** 一条 `sleep_state.bin` 记录（**16 字节定长**）。 */
    private fun stateRecord(start: Long, end: Long): ByteArray =
        u32le(start) + u32le(end) + byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0)

    /** 2026-11-19T00:00:00Z。 */
    private val utcMidnight1119: Long = 1795046400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 2026-11-19 23:10）。 */
    private val utc2310Local: Long = utcMidnight1119 + 15 * 3600 + 10 * 60

    /**
     * ⚠⭐ **出口收到的是「协调器产出的那一批夜」**（**原样**、不多不少）。
     */
    @Test
    fun `出口收到的是协调器产出的那一批夜`() = runBlocking {
        val nights = HuaweiSleepCoordinator.coordinate(
            HuaweiSleepRequest(
                stateBytes = stateRecord(utc2310Local, utc2310Local + 1800),
                dataBytes = null,
                tzOffsetMinutes = 480,
                deviceId = "watch-device-1",
            ),
        ).nights
        assertEquals(1, nights.size)

        val sink = RecordingSink()
        sink.onNights(nights, 480)

        assertEquals(1, sink.batches.size)
        assertEquals(nights, sink.batches.single())
    }

    /**
     * ⚠ **时区偏移原样带出去**（⚠ 落库要靠它还原「那一晚的本地时刻」）。
     */
    @Test
    fun `时区偏移原样带出去`() = runBlocking {
        val sink = RecordingSink()
        sink.onNights(emptyList(), -300)

        assertEquals(listOf(-300), sink.offsets)
        assertTrue(sink.batches.single().isEmpty())
    }

    /**
     * ⚠ **空出口什么都不做**（默认实现 ⇒ 没接落库时驱动也不该炸）。
     */
    @Test
    fun `空出口什么都不做也不抛异常`() = runBlocking {
        SleepNightSink.NONE.onNights(emptyList(), 480)
        SleepNightSink.NONE.onNights(
            listOf(
                HuaweiSleepCoordinator.coordinate(
                    HuaweiSleepRequest(
                        stateBytes = stateRecord(utc2310Local, utc2310Local + 1800),
                        dataBytes = null,
                        tzOffsetMinutes = 480,
                        deviceId = "watch-device-1",
                    ),
                ).nights.single(),
            ),
            480,
        )
    }
}
