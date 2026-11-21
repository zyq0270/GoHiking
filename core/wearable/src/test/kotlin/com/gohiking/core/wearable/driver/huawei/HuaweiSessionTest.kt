package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * [HuaweiSession] —— **会话契约**（**不碰 Android**）。
 *
 * ⚠ **核心纪律**：业务命令语义**未确证** ⇒ **未知命令不产出样本**
 * （PRD 红线：数据不编造）。
 */
class HuaweiSessionTest {

    @Test
    fun `未知命令不产出样本且不抛`() = runTest {
        val channel = UnknownCommandChannel()
        val session = session(channel)

        val samples = session.samples().toList()

        assertTrue("未知命令不得产出任何样本", samples.isEmpty())
    }

    @Test
    fun `通道结束时样本流安静结束不抛`() = runTest {
        val channel = UnknownCommandChannel(closeAfterFirst = true)
        val session = session(channel)

        val samples = session.samples().toList()

        assertTrue(samples.isEmpty())
    }

    @Test
    fun `没有测量窗口概念`() {
        val session = session(UnknownCommandChannel())

        assertNull(session.measurementRenewalMs)
    }

    @Test
    fun `vendorId 是本驱动的标识`() {
        val session = session(UnknownCommandChannel())

        assertEquals("huawei-watch", session.vendorId)
        // 审查修复：STD-2-13 —— 原断言
        //   `assertEquals("huawei-watch", session.device.deviceId.let { session.vendorId })`
        //   是**恒真断言**（右侧就是被断言的值本身）⇒ ⇒ 改成有意义的断言：
        //   ① 会话的 vendorId **等于驱动的唯一口径常量**（不是某个字面量）；
        //   ② 设备记录里的 vendorId 字段**是 null**（⇒ vendorId 由驱动给，不由设备记录带）。
        assertEquals(
            "vendorId 的唯一口径是驱动的常量",
            HuaweiHealthDriver.VENDOR_ID,
            session.vendorId,
        )
        assertNull("设备记录里没有 vendorId（由驱动提供）", session.device.vendorId)
    }

    @Test
    fun `开测量对尚未确证的能力返回 false`() = runTest {
        val session = session(UnknownCommandChannel())

        // ⚠ 没有确证过的业务命令 ⇒ 不能假装开了（否则上层以为在采集、实际没数据）
        assertEquals(false, session.startMeasurement(HealthCapability.HEART_RATE))
        assertEquals(false, session.startMeasurement(HealthCapability.SPO2))
    }

    @Test
    fun `关闭会话会关闭通道`() {
        val channel = UnknownCommandChannel()
        val session = session(channel)

        session.close()

        assertTrue(channel.closed)
    }

    // ------------------------------------------------------------------ 辅助

    private fun session(channel: HuaweiChannel) = HuaweiSession(
        device = HealthDevice(
            deviceId = "huawei-1",
            vendorId = null,
            modelName = "HUAWEI WATCH GT 3 Pro",
            identity = null,
            firmwareVersion = null,
            capabilities = emptySet(),
            connection = DeviceConnectionState.READY,
        ),
        channel = channel,
        keys = HuaweiSessionKeys(
            key = ByteArray(32),
            psk = ByteArray(32),
            token = ByteArray(32),
            clientToken = ByteArray(32),
            clientTokenCandidates = listOf(ByteArray(32)),
            sessionKey = ByteArray(32),
            dataKey = ByteArray(32),
            messageOrder = HuaweiMessageOrder.PEER_SELF,
        ),
    )

    /** 假通道：只给**未知命令**的帧（⇒ 会话走「未知命令 ⇒ 记日志、不产出样本」）。 */
    private class UnknownCommandChannel(
        private val closeAfterFirst: Boolean = false,
    ) : HuaweiChannel {
        var closed: Boolean = false
            private set

        private var delivered = false

        override suspend fun readFrame(): HuaweiFrame {
            if (closeAfterFirst || delivered) throw IOException("通道已关闭")
            delivered = true
            // 命令字 0x3401（真机里最活跃的业务命令，但**语义未确证**）
            return HuaweiFrame(
                command = 0x3401,
                payload = byteArrayOf(0x34, 0x01) + HuaweiTlvCodec.build(
                    listOf(HuaweiTlv(0x01, byteArrayOf(0x00, 0x01))),
                ),
                control = HuaweiFrameControl.SINGLE,
            )
        }

        override suspend fun writeFrame(frame: HuaweiFrame) = Unit

        override fun close() {
            closed = true
        }
    }
}
