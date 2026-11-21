package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.ble.BleCharacteristicSpec
import com.gohiking.core.wearable.driver.ble.BleGattClient
import com.gohiking.core.wearable.driver.ble.BleGattServiceCatalog
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 会话**（[LuckRingHealthSession]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **独占档 ⇒ `refreshSnapshot()` 请求 `dt=2` / `dt=3` / `dt=6`**（今天的行为） | 少一个 ⇒ **失败** |
 * | 2 | ⚠ **共存-保守档 ⇒ 只请求 `dt=2` / `dt=3`，**不请求 `dt=6`**** | 请求了 `dt=6` ⇒ **失败** |
 * | 3 | ⚠ **共存-全量档 ⇒ 请求 `dt=6`** | 不请求 ⇒ **失败** |
 *
 * ## ⚠ 为什么用**真链路 + 假 GATT 客户端**（而不是把链路抽成接口）
 *
 * ⚠ `LuckRingHealthSession` 依赖的是**具体的** [LuckRingLink]（不是接口）⇒ ⇒ 单测里
 * 用**假 GATT 客户端**把链路**真跑起来** ⇒ ⇒ 断言落在「**实际发出去的 dataType**」上
 * ⇒ ⇒ 改命令集 ⇒ 这里必红。
 *
 * ⚠ **纯 JVM** ⇒ 不碰任何 Android API。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LuckRingHealthSessionTest {

    // ------------------------------------------------------------------ 夹具

    /** 通知特征 UUID。 */
    private val notifyUuid: String = "0000f619-0000-1000-8000-00805f9b34fb"

    /** 写特征 UUID。 */
    private val writeUuid: String = "0000f61a-0000-1000-8000-00805f9b34fb"

    /**
     * 造一条链路（**注入测试作用域** ⇒ 通知收集者立刻就位）。
     *
     * @param runMode **运行模式**（⚠ 默认独占 = 今天的行为）。
     */
    private fun TestScope.newLink(
        client: FakeGattClient,
        runMode: LuckRingRunMode = LuckRingRunMode.EXCLUSIVE,
    ): LuckRingLink {
        val link = LuckRingLink(
            client = client,
            writeSpec = BleCharacteristicSpec(uuid = writeUuid, writable = true),
            notifySpec = BleCharacteristicSpec(uuid = notifyUuid, notifiable = true, requiresCccd = true),
            deadline = PassingDeadline(),
            scope = backgroundScope,
            runMode = runMode,
        )
        advanceUntilIdle()
        return link
    }

    /** 造一个会话（⚠ **设备时钟不可信** ⇒ 不落库睡眠 ⇒ 单测只关心「请求了哪些 dataType」）。 */
    private fun newSession(
        link: LuckRingLink,
        runMode: LuckRingRunMode,
    ): LuckRingHealthSession = LuckRingHealthSession(
        device = HealthDevice(
            deviceId = "test-device-id",
            vendorId = LuckRingProtocol.VENDOR_ID,
            modelName = "Smart_Ring_01_18",
            identity = null,
            firmwareVersion = null,
            capabilities = emptySet(),
            connection = DeviceConnectionState.READY,
        ),
        link = link,
        tzOffsetMinutes = 480,
        deviceClockTrusted = false,
        runMode = runMode,
    )

    // ------------------------------------------------------------------ ① 独占档（今天的行为）

    @Test
    fun `独占档刷新快照请求设备信息电量与睡眠`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client, LuckRingRunMode.EXCLUSIVE)
        val session = newSession(link, LuckRingRunMode.EXCLUSIVE)

        session.refreshSnapshot()

        val requested = client.requestedDataTypes()
        assertTrue(requested.contains(LuckRingDataType.DEVICE_INFO.code))
        assertTrue(requested.contains(LuckRingDataType.BATTERY.code))
        // ⚠⚠ **反向验证点**：独占档若不请求 `dt=6` ⇒ 今天的行为变了 ⇒ **失败**
        assertTrue(requested.contains(LuckRingDataType.SLEEP.code))
    }

    // ------------------------------------------------------------------ ② 共存-保守档

    @Test
    fun `共存保守档刷新快照不请求睡眠全量`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client, LuckRingRunMode.COEXIST_CONSERVATIVE)
        val session = newSession(link, LuckRingRunMode.COEXIST_CONSERVATIVE)

        session.refreshSnapshot()

        val requested = client.requestedDataTypes()
        assertTrue(requested.contains(LuckRingDataType.DEVICE_INFO.code))
        assertTrue(requested.contains(LuckRingDataType.BATTERY.code))
        // ⚠⚠ **反向验证点**：共存-保守若还请求 `dt=6`（重传输）⇒ 这里必红
        assertFalse(requested.contains(LuckRingDataType.SLEEP.code))
    }

    // ------------------------------------------------------------------ ③ 共存-全量档

    @Test
    fun `共存全量档刷新快照照旧请求睡眠全量`() = runTest {
        val client = FakeGattClient()
        val link = newLink(client, LuckRingRunMode.COEXIST_FULL)
        val session = newSession(link, LuckRingRunMode.COEXIST_FULL)

        session.refreshSnapshot()

        val requested = client.requestedDataTypes()
        assertTrue(requested.contains(LuckRingDataType.DEVICE_INFO.code))
        assertTrue(requested.contains(LuckRingDataType.BATTERY.code))
        // ⚠⚠ **反向验证点**：共存-全量若不请求 `dt=6` ⇒ 放开重传输这条规则失效 ⇒ **失败**
        assertTrue(requested.contains(LuckRingDataType.SLEEP.code))
    }

    // ------------------------------------------------------------------ 测试替身

    /**
     * **假 GATT 客户端**：收到**请求命令**（`cmd = 3`）就回一条**同 dataType** 的数据帧。
     *
     * ⚠ **只对请求命令回包** —— ACK 帧（`cmd = 4`）也会走 [write] ⇒ 若也回包就会**自激**。
     */
    private class FakeGattClient : BleGattClient {

        override val catalog: BleGattServiceCatalog? = null

        /** 写出去的每一帧（**按顺序**）。 */
        val writes: MutableList<ByteArray> = mutableListOf()

        /** 是否已经 [close] 过。 */
        var closed: Boolean = false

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
            val cmd = value[4].toInt() and 0x0F
            if (cmd != LuckRingCmd.REQUEST.code) return true
            val dataType = LuckRingDataType.fromWire(value[5].toInt() and 0xFF) ?: return true
            notificationFlow.tryEmit(
                LuckRingFrameCodec.encode(LuckRingCmd.SEND, dataType, byteArrayOf(0x55)).first(),
            )
            return true
        }

        override suspend fun read(spec: BleCharacteristicSpec): ByteArray? = null

        override suspend fun subscribe(spec: BleCharacteristicSpec): Boolean = true

        override fun notifications(spec: BleCharacteristicSpec): Flow<ByteArray> = notificationFlow

        override fun linkLost(): Flow<Unit> = lostFlow

        override fun close() {
            closed = true
        }

        /** **被请求过的 dataType**（**只看请求命令** `cmd = 3` ⇒ ACK 帧不算）。 */
        fun requestedDataTypes(): List<Int> = writes.mapNotNull { frame ->
            if (frame.size >= LuckRingProtocol.FRAME_SIZE &&
                (frame[4].toInt() and 0x0F) == LuckRingCmd.REQUEST.code
            ) {
                frame[5].toInt() and 0xFF
            } else {
                null
            }
        }
    }

    /** **永远不超时**的截止时间（**直接跑块**）⇒ 单测不依赖真实时钟。 */
    private class PassingDeadline : ProtocolDeadline {
        override suspend fun <T> within(timeoutMs: Long, label: String, block: suspend () -> T): T? = block()
    }
}
