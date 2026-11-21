package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.driver.ble.BleCharacteristicSpec
import com.gohiking.core.wearable.driver.ble.BleGattClient
import com.gohiking.core.wearable.driver.ble.BleGattServiceCatalog
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 链路层**（[LuckRingLink]）的单元测试（**纯 JVM**，用**手写测试替身**，不用 mock 框架）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **注册 pending → 收帧 → 完成**（请求拿到完整载荷） | 不注册 pending ⇒ **失败** |
 * | 2 | ⚠ **ACK 与数据分流**（数据帧**不顶掉**等 ACK 的挂起点） | 两张表合一 ⇒ **失败** |
 * | 3 | ⚠ **没有 pending 的帧 ⇒ 进推送流** | 直接丢弃 ⇒ **失败** |
 * | 4 | ⚠ **收到完整数据帧 ⇒ 自动回 ACK**（`cmd=4` + 同 dataType + `payload[0]=1`） | 不回 ACK ⇒ **失败** |
 * | 5 | ⚠ **续帧跳号 ⇒ 丢掉整条消息，但链路不死** | 抛异常 / 链路挂死 ⇒ **失败** |
 * | 6 | ⚠ **数据超时 ⇒ 返回 `null`，不断连** | 抛异常 / 断连 ⇒ **失败** |
 * | 7 | ⚠ **ACK 超时 ⇒ 强制断连**（独占档） | 不断连 ⇒ **失败** |
 * | 8 | ⚠ **写失败 ⇒ 返回 `false`，不重试** | 重试 / 抛异常 ⇒ **失败** |
 * | 9 | ⚠ **共存档：不在途的帧 ⇒ 不回 ACK、不投递** | 回 ACK / 投递 ⇒ **失败** |
 * | 10 | ⚠ **共存档：在途的帧 ⇒ 回 ACK + 唤醒等待者** | 不回 ACK ⇒ **失败** |
 * | 11 | ⚠ **独占档：任何帧 ⇒ 照旧回 ACK**（回归保护） | 不回 ACK ⇒ **失败** |
 * | 12 | ⚠ **共存档：ACK 超时 ⇒ 不断连** | 断连 ⇒ **失败** |
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LuckRingLinkTest {

    // ------------------------------------------------------------------ 夹具

    /** 通知特征 UUID。 */
    private val notifyUuid: String = "0000f619-0000-1000-8000-00805f9b34fb"

    /** 写特征 UUID。 */
    private val writeUuid: String = "0000f61a-0000-1000-8000-00805f9b34fb"

    /** 造一条「设备 → App」的帧（**用生产编码器** ⇒ 字节格式不会漂）。 */
    private fun deviceFrame(
        cmd: LuckRingCmd,
        dataType: LuckRingDataType,
        payload: ByteArray,
    ): ByteArray = LuckRingFrameCodec.encode(cmd, dataType, payload).first()

    /** 帧里的 **dataType**（帧 byte5；⚠ 帧长不够 ⇒ `-1`）。 */
    private fun ByteArray.dataType(): Int =
        if (size >= LuckRingProtocol.FRAME_SIZE) this[5].toInt() and 0xFF else -1

    /**
     * 造一条链路（**注入测试作用域** ⇒ 收集者立刻就位）。
     *
     * ⚠ **建好之后立刻 `advanceUntilIdle()`** ⇒ 让通知收集者**先订阅上**
     * （通知流是热流 ⇒ 晚订阅丢帧 ⇒ 单测必须先把它跑起来）。
     *
     * @param runMode **运行模式**（⚠ 默认独占 = 今天的行为）。
     */
    private fun TestScope.newLink(
        client: FakeGattClient,
        deadline: ProtocolDeadline = PassingDeadline(),
        runMode: LuckRingRunMode = LuckRingRunMode.EXCLUSIVE,
    ): LuckRingLink {
        val link = LuckRingLink(
            client = client,
            writeSpec = BleCharacteristicSpec(uuid = writeUuid, writable = true),
            notifySpec = BleCharacteristicSpec(uuid = notifyUuid, notifiable = true, requiresCccd = true),
            deadline = deadline,
            scope = backgroundScope,
            runMode = runMode,
        )
        advanceUntilIdle()
        return link
    }

    // ------------------------------------------------------------------ ① 请求 → 回帧 → 完成

    @Test
    fun `请求收到回帧后拿到完整载荷`() = runTest {
        val client = FakeGattClient()
        val payload = byteArrayOf(0x11, 0x22, 0x33)
        // ⚠ 假客户端：**一收到写**就回一条同 dataType 的数据帧
        client.onWrite = { client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.DEVICE_INFO, payload)) }
        val link = newLink(client)

        val result = link.request(LuckRingDataType.DEVICE_INFO)

        // ⚠⚠ **反向验证点**：pending 没在写之前注册 ⇒ 回包会被误投到推送流 ⇒ 这里必红
        assertNotNull(result)
        assertTrue(requireNotNull(result).contentEquals(payload))
    }

    // ------------------------------------------------------------------ ② ACK 与数据分流

    @Test
    fun `数据帧不会顶掉等应答的挂起点`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client)

        val ackJob = async {
            link.sendAndAwaitAck(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(1))
        }
        advanceUntilIdle()

        // ⚠ 设备先回一条**数据**（同 dataType）⇒ **不该**完成等 ACK 的挂起点
        client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(0x7F)))
        advanceUntilIdle()
        assertFalse(ackJob.isCompleted)

        // ⚠ 再回真正的 ACK ⇒ 完成
        client.emit(deviceFrame(LuckRingCmd.ACK, LuckRingDataType.TIME, byteArrayOf(LuckRingAck.SUCCESS.toByte())))
        advanceUntilIdle()

        assertTrue(ackJob.await())
    }

    // ------------------------------------------------------------------ ③ 没有 pending ⇒ 进推送流

    @Test
    fun `没有待处理应答的帧进推送流`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client)

        val pushed = async { link.pushed.first() }
        advanceUntilIdle()

        client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.REAL_HEART, byteArrayOf(0x01, 0x02)))
        advanceUntilIdle()

        val message = pushed.await()
        assertEquals(LuckRingDataType.REAL_HEART, message.dataType)
        assertEquals(LuckRingCmd.SEND, message.cmd)
    }

    // ------------------------------------------------------------------ ④ 收到数据帧 ⇒ 自动回 ACK

    @Test
    fun `收到完整数据帧后自动回应答`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client)

        val pushed = async { link.pushed.first() }
        advanceUntilIdle()

        client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.REAL_HEART, byteArrayOf(0x01, 0x02)))
        advanceUntilIdle()
        pushed.await()

        // ⚠⚠ **反向验证点**：不自动回 ACK ⇒ 这里找不到 ⇒ **失败**
        val ackWrite = client.writes.firstOrNull { frame ->
            frame.size == LuckRingProtocol.FRAME_SIZE &&
                (frame[4].toInt() and 0x0F) == LuckRingCmd.ACK.code
        }
        assertNotNull(ackWrite)
        assertEquals(LuckRingDataType.REAL_HEART.code, requireNotNull(ackWrite)[5].toInt() and 0xFF)
        assertEquals(LuckRingAck.SUCCESS, requireNotNull(ackWrite)[10].toInt() and 0xFF)
    }

    // ------------------------------------------------------------------ ⑤ 跳号 ⇒ 丢整条消息，但链路不死

    @Test
    fun `续帧跳号丢掉整条消息但链路不死`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client)

        val pushed = mutableListOf<LuckRingMessage>()
        val collector = launch { link.pushed.collect { message -> pushed.add(message) } }
        advanceUntilIdle()

        val job = async { link.request(LuckRingDataType.SLEEP) }
        advanceUntilIdle()

        // ⚠ 30 字节载荷 ⇒ 头帧 + 1 个续帧；**故意把续帧序号改成 2**（跳号）
        val frames = LuckRingFrameCodec.encode(LuckRingCmd.SEND, LuckRingDataType.SLEEP, ByteArray(30))
        val gapFrame = frames[1].copyOf()
        gapFrame[0] = 2
        client.emit(frames[0])
        client.emit(gapFrame)
        advanceUntilIdle()

        // ⚠⚠ **反向验证点**：跳号若不丢整条消息 ⇒ 这里会收到一条 ⇒ **失败**
        assertTrue(pushed.isEmpty())
        job.cancel()

        // ⚠ **链路还活着**：下一条请求照样能收
        val payload = byteArrayOf(0x55)
        client.onWrite = { client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.BATTERY, payload)) }
        val result = link.request(LuckRingDataType.BATTERY)
        assertNotNull(result)
        assertTrue(requireNotNull(result).contentEquals(payload))
        collector.cancel()
    }

    // ------------------------------------------------------------------ ⑥ 数据超时 ⇒ 返回空，不断连

    @Test
    fun `数据超时时返回空且不断连`() = runTest {
        val client = FakeGattClient()
        val deadline = ScriptedDeadline { label -> label.startsWith("luckring-req") }
        val link = newLink(client, deadline)

        val result = link.request(LuckRingDataType.DEVICE_INFO)

        // ⚠⚠ **反向验证点**：超时若抛异常 / 断连 ⇒ 这里必红
        assertNull(result)
        assertFalse(client.closed)
    }

    // ------------------------------------------------------------------ ⑦ ACK 超时 ⇒ 强制断连

    @Test
    fun `应答超时时强制断连`() = runTest {
        val client = FakeGattClient()
        val deadline = ScriptedDeadline { label -> label.startsWith("luckring-ack") }
        val link = newLink(client, deadline)

        val result = link.sendAndAwaitAck(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(1))

        assertFalse(result)
        // ⚠⚠ **反向验证点**：ACK 超时若不断连 ⇒ 这里必红
        assertTrue(client.closed)
    }

    // ------------------------------------------------------------------ ⑧ 写失败 ⇒ 不重试

    @Test
    fun `写失败时返回假且不重试`() = runTest {
        val client = FakeGattClient()
        client.writeSucceeds = false
        val link = newLink(client)

        val result = link.send(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(1))

        assertFalse(result)
        // ⚠⚠ **反向验证点**：写失败若重试 ⇒ 这里的写次数必红
        assertEquals(1, client.writes.size)
        assertFalse(client.closed)
    }

    // ------------------------------------------------------------------ ⑨ 共存档：不在途的帧

    @Test
    fun `共存模式不回应对不在途集合里的帧`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client, runMode = LuckRingRunMode.COEXIST_CONSERVATIVE)

        val pushed = mutableListOf<LuckRingMessage>()
        val collector = launch { link.pushed.collect { message -> pushed.add(message) } }
        advanceUntilIdle()

        // ⚠ 先发一条**自己的**请求 ⇒ 链路进入「有在途请求」的状态
        val requestJob = async { link.request(LuckRingDataType.DEVICE_INFO) }
        advanceUntilIdle()

        // ⚠ 这一帧**不是我们请求过的**（`dt=7`）⇒ 疑似官方 App 的传输
        client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.REAL_HEART, byteArrayOf(0x01, 0x02)))
        // ⚠ 再回我们自己的请求 ⇒ 通知收集器**按顺序**处理 ⇒ 上面那帧**一定已被处理**
        client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.DEVICE_INFO, byteArrayOf(0x11)))
        assertNotNull(requestJob.await())

        // ⚠ 冲刷写队列（**单写者 FIFO** ⇒ 我们的命令写完 ⇒ 前面排队的自动 ACK（若有）必然已写出去）
        assertTrue(link.send(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(0x01)))

        // ⚠⚠ **反向验证点**：回了 ACK ⇒ 官方 App 那一轮传输被我们终止 ⇒ **失败**
        assertNull(client.ackWrites().firstOrNull { frame -> frame.dataType() == LuckRingDataType.REAL_HEART.code })
        // ⚠⚠ **反向验证点**：投递了 ⇒ 把官方 App 的数据当成我们的 ⇒ **失败**
        assertTrue(pushed.isEmpty())
        collector.cancel()
    }

    // ------------------------------------------------------------------ ⑩ 共存档：在途的帧

    @Test
    fun `共存模式回应对在途集合里的帧并唤醒等待者`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client, runMode = LuckRingRunMode.COEXIST_CONSERVATIVE)

        val job = async { link.request(LuckRingDataType.DEVICE_INFO) }
        advanceUntilIdle()

        val payload = byteArrayOf(0x11, 0x22)
        client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.DEVICE_INFO, payload))

        val result = job.await()
        assertNotNull(result)
        assertTrue(requireNotNull(result).contentEquals(payload))
        // ⚠ 冲刷写队列（单写者 FIFO ⇒ 自动 ACK 必然已经写出去）
        assertTrue(link.send(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(0x01)))
        // ⚠⚠ **反向验证点**：在途的帧若不回 ACK ⇒ 设备那一轮永远收不到结束信号 ⇒ **失败**
        val ackWrite = client.ackWrites().firstOrNull { frame -> frame.dataType() == LuckRingDataType.DEVICE_INFO.code }
        assertNotNull(ackWrite)
        assertEquals(LuckRingAck.SUCCESS, requireNotNull(ackWrite)[10].toInt() and 0xFF)
    }

    // ------------------------------------------------------------------ ⑪ 独占档：回归保护

    @Test
    fun `独占模式照旧回应答任何帧`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client, runMode = LuckRingRunMode.EXCLUSIVE)

        val pushed = async { link.pushed.first() }
        advanceUntilIdle()

        client.emit(deviceFrame(LuckRingCmd.SEND, LuckRingDataType.REAL_HEART, byteArrayOf(0x01, 0x02)))
        assertEquals(LuckRingDataType.REAL_HEART, pushed.await().dataType)

        // ⚠ 冲刷写队列（单写者 FIFO ⇒ 自动 ACK 必然已经写出去）
        assertTrue(link.send(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(0x01)))
        // ⚠⚠ **反向验证点**：独占档若被改成「只回在途的」⇒ 这里必红（今天的行为 = 回所有帧）
        val ackWrite = client.ackWrites().firstOrNull { frame -> frame.dataType() == LuckRingDataType.REAL_HEART.code }
        assertNotNull(ackWrite)
        assertEquals(LuckRingAck.SUCCESS, requireNotNull(ackWrite)[10].toInt() and 0xFF)
    }

    // ------------------------------------------------------------------ ⑫ 共存档：ACK 超时不断连

    @Test
    fun `共存模式应答超时时不断连`() = runTest {
        val client = FakeGattClient()
        val deadline = ScriptedDeadline { label -> label.startsWith("luckring-ack") }
        val link = newLink(client, deadline, LuckRingRunMode.COEXIST_CONSERVATIVE)

        val result = link.sendAndAwaitAck(LuckRingCmd.SEND, LuckRingDataType.TIME, byteArrayOf(1))

        assertFalse(result)
        // ⚠⚠ **反向验证点**：共存档 ACK 超时若断连 ⇒ 这里必红（很可能是官方 App 抢走了那一轮）
        assertFalse(client.closed)
    }

    // ------------------------------------------------------------------ 测试替身

    /**
     * **假 GATT 客户端**（**自己写测试替身**，不用 mock 框架）。
     *
     * ⚠ 它能：记录写出去的字节、往通知流里塞帧、模拟写失败 / 断链。
     */
    private class FakeGattClient : BleGattClient {

        override val catalog: BleGattServiceCatalog? = null

        /** 写出去的每一帧（**按顺序**）。 */
        val writes: MutableList<ByteArray> = mutableListOf()

        /** 写是否成功（默认成功）。 */
        var writeSucceeds: Boolean = true

        /** 是否已经 [close] 过。 */
        var closed: Boolean = false

        /** 写回调（**测试用它自动回包**）。 */
        var onWrite: ((ByteArray) -> Unit)? = null

        private val notificationFlow = MutableSharedFlow<ByteArray>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        private val lostFlow = MutableSharedFlow<Unit>(
            replay = 0,
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        override suspend fun connect(timeoutMs: Long): Boolean = true

        override suspend fun write(spec: BleCharacteristicSpec, value: ByteArray): Boolean {
            writes.add(value.copyOf())
            if (!writeSucceeds) return false
            onWrite?.invoke(value.copyOf())
            return true
        }

        override suspend fun read(spec: BleCharacteristicSpec): ByteArray? = null

        override suspend fun subscribe(spec: BleCharacteristicSpec): Boolean = true

        override fun notifications(spec: BleCharacteristicSpec): Flow<ByteArray> = notificationFlow

        override fun linkLost(): Flow<Unit> = lostFlow

        override fun close() {
            closed = true
        }

        /** 塞一帧给链路（**模拟设备 notify**）。 */
        fun emit(frame: ByteArray) {
            notificationFlow.tryEmit(frame)
        }

        /** 写出去的**全部 ACK 帧**（`cmd = 4`；⚠ 请求帧不算）。 */
        fun ackWrites(): List<ByteArray> = writes.filter { frame ->
            frame.size == LuckRingProtocol.FRAME_SIZE &&
                (frame[4].toInt() and 0x0F) == LuckRingCmd.ACK.code
        }
    }

    /** **永远不超时**的截止时间（**直接跑块**）⇒ 单测不依赖真实时钟。 */
    private class PassingDeadline : ProtocolDeadline {
        override suspend fun <T> within(timeoutMs: Long, label: String, block: suspend () -> T): T? = block()
    }

    /**
     * **按标签决定要不要超时**的截止时间。
     *
     * @param shouldExpire 命中 ⇒ **立刻返回 `null`**（= 超时），**不跑块**。
     */
    private class ScriptedDeadline(
        private val shouldExpire: (String) -> Boolean,
    ) : ProtocolDeadline {
        override suspend fun <T> within(timeoutMs: Long, label: String, block: suspend () -> T): T? =
            if (shouldExpire(label)) null else block()
    }
}
