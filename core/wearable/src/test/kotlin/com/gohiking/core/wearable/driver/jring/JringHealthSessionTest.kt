package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.SampleOrigin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [JringHealthSession] 的两条「真机前必须成立」的口径：
 *
 * 1. **握手期读到的电量必须能出去** —— `link.frames` 是 `replay = 0` 的热流，握手时还没订阅者，
 *    回包会被直接丢掉（这就是「电量永远为 null」的根因）；会话用 `replay = 1` 的补发槽接住它。
 * 2. **窗口续开间隔 < 窗口时长** —— 心率窗口 180 s ⇒ 续开必须更早（150 s），否则边界一到就停发。
 */
class JringHealthSessionTest {

    @Test
    fun `握手期电量回包能在订阅后出来`() = runTest {
        val transport = FakeRingTransport()
        val session = JringHealthSession(
            device = DEVICE,
            link = JringHealthLink(transport),
            deviceClockTrusted = true,
            initialSnapshots = listOf(batteryFrame(percent = 77)),
        )

        val sample = session.samples().first()

        assertEquals(HealthCapability.BATTERY, sample.capability)
        assertEquals(77.0, requireNotNull(sample.value), 0.001)
        assertEquals(SampleOrigin.DEVICE_SNAPSHOT, sample.origin)
    }

    @Test
    fun `心率帧解析成设备时间轴的样本`() = runTest {
        val transport = FakeRingTransport()
        transport.push(heartRateFrame(timestampSeconds = 1_794_862_821L, bpm = 72))
        val session = JringHealthSession(
            device = DEVICE,
            link = JringHealthLink(transport),
            deviceClockTrusted = true,
        )

        val sample = session.samples().first()

        assertEquals(HealthCapability.HEART_RATE, sample.capability)
        assertEquals(72.0, requireNotNull(sample.value), 0.001)
        assertEquals(1_794_862_821_000L, sample.measuredAtMs)
        assertEquals(SampleOrigin.DEVICE_STREAM, sample.origin)
    }

    @Test
    fun `设备时钟不可信时不给出 measuredAtMs`() = runTest {
        val transport = FakeRingTransport()
        transport.push(heartRateFrame(timestampSeconds = 1_794_862_821L, bpm = 72))
        val session = JringHealthSession(
            device = DEVICE,
            link = JringHealthLink(transport),
            deviceClockTrusted = false,
        )

        val sample = session.samples().first()

        assertNull(sample.measuredAtMs)
    }

    @Test
    fun `值为 0 视为设备没上报`() = runTest {
        val transport = FakeRingTransport()
        transport.push(heartRateFrame(timestampSeconds = 1_794_862_821L, bpm = 0))
        val session = JringHealthSession(
            device = DEVICE,
            link = JringHealthLink(transport),
            deviceClockTrusted = true,
        )

        val sample = session.samples().first()

        assertNull(sample.value)
    }

    @Test
    fun `续开间隔严格小于心率窗口`() {
        val session = JringHealthSession(
            device = DEVICE,
            link = JringHealthLink(FakeRingTransport()),
            deviceClockTrusted = true,
        )

        val renewal = session.measurementRenewalMs

        assertEquals(150_000L, renewal)
        assertEquals(true, requireNotNull(renewal) < RingCommand.HEART_RATE_WINDOW_SECONDS * 1000L)
    }

    @Test
    fun `断链信号透传到会话`() = runTest {
        val transport = FakeRingTransport()
        val session = JringHealthSession(
            device = DEVICE,
            link = JringHealthLink(transport),
            deviceClockTrusted = true,
        )

        val waiter = async(start = CoroutineStart.UNDISPATCHED) { session.linkLost.first() }
        transport.simulateLinkLoss()

        waiter.await()
    }

    /** 会话关掉时底层连接必须一起关（否则 GATT 泄漏，下次连接拿不到服务）。 */
    @Test
    fun `关闭会话会断开传输层`() {
        val transport = FakeRingTransport()
        val session = JringHealthSession(
            device = DEVICE,
            link = JringHealthLink(transport),
            deviceClockTrusted = true,
        )

        session.close()

        assertEquals(true, transport.disconnected)
    }

    private companion object {
        val DEVICE = HealthDevice(
            deviceId = "jring-test",
            vendorId = "jring",
            modelName = "JRing",
            identity = null,
            firmwareVersion = 148,
            capabilities = setOf(HealthCapability.HEART_RATE, HealthCapability.SPO2),
            connection = DeviceConnectionState.READY,
        )

        /** 电量回包：`0x0B` + percent + status。 */
        fun batteryFrame(percent: Int): ByteArray = ByteArray(RingFrameCodec.FRAME_LENGTH).also {
            it[0] = 0x0B
            it[1] = percent.toByte()
            it[2] = 1
        }

        /** 心率回包：`0x14` + LE32 时间戳 + bpm + 睡眠状态。 */
        fun heartRateFrame(timestampSeconds: Long, bpm: Int): ByteArray =
            ByteArray(RingFrameCodec.FRAME_LENGTH).also {
                it[0] = 0x14
                RingBytes.writeLe32(it, 1, timestampSeconds)
                it[5] = bpm.toByte()
            }
    }
}

/**
 * 假传输层：`frames` 带 `replay = 1` 便于「先推帧再订阅」的测试写法
 * （真机实现是 `replay = 0`，所以握手期的回包必须由会话显式补发 —— 见上面第一条断言）。
 */
private class FakeRingTransport : RingTransport {

    private val frameEvents = MutableSharedFlow<ByteArray>(
        replay = 1,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val lostEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    var disconnected: Boolean = false
        private set

    override suspend fun connect(timeoutMs: Long): RingConnectOutcome = RingConnectOutcome.CONNECTED

    override suspend fun write(frame: ByteArray): Boolean = true

    override fun incoming(): Flow<ByteArray> = frameEvents.asSharedFlow()

    override fun linkLost(): Flow<Unit> = lostEvents.asSharedFlow()

    override fun disconnect() {
        disconnected = true
    }

    fun push(frame: ByteArray) {
        frameEvents.tryEmit(frame)
    }

    fun simulateLinkLoss() {
        lostEvents.tryEmit(Unit)
    }
}
