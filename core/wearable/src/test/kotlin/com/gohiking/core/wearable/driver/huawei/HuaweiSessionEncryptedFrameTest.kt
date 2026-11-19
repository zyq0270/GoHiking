package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber
import java.io.IOException

/**
 * [HuaweiSession] —— **加密帧的收帧路径**（解密 + 日志）。
 *
 * ⚠ **核心纪律**：业务命令语义**未确证** ⇒ **未知命令不产出样本**（PRD 红线：数据不编造）。
 */
class HuaweiSessionEncryptedFrameTest {

    @Test
    fun `加密帧被解开并记下命中的密钥`() = runTest {
        val dataKey = ByteArray(32) { it.toByte() }
        val sessionKey = ByteArray(32) { (it + 1).toByte() }
        val plain = ByteArray(11) { (it * 3 + 1).toByte() }
        val iv = ByteArray(16) { (it + 7).toByte() }
        val frame = encryptedFrame(dataKey, plain, iv)

        val capture = LogCapture()
        Timber.plant(capture)
        val samples = try {
            session(SingleFrameChannel(frame), dataKey, sessionKey).samples().toList()
        } finally {
            Timber.uproot(capture)
        }

        // ⚠ 语义未确证 ⇒ **不产出样本**（不编造数值）
        assertTrue("语义未确证时不得产出任何样本", samples.isEmpty())
        // ⚠ 日志里必须写明**命中哪个密钥**（但不打印密钥的值）
        assertTrue(
            "缺少解密成功日志：" + capture.lines.toString(),
            capture.lines.any { it.contains("wearable.huawei.enc") && it.contains("key=dataKey") },
        )
        // ⚠ 明文以十六进制出现
        assertTrue(
            "日志里没有明文十六进制",
            capture.lines.any { it.contains("plain=" + plain.toHex()) },
        )
    }

    @Test
    fun `sessionKey 兜底时日志写 sessionKey`() = runTest {
        val sessionKey = ByteArray(32) { (it + 1).toByte() }
        val plain = ByteArray(11) { (it * 5).toByte() }
        val iv = ByteArray(16) { (it + 3).toByte() }
        val frame = encryptedFrame(sessionKey, plain, iv)

        val capture = LogCapture()
        Timber.plant(capture)
        try {
            session(SingleFrameChannel(frame), ByteArray(32) { (it + 9).toByte() }, sessionKey)
                .samples().toList()
        } finally {
            Timber.uproot(capture)
        }

        assertTrue(
            "缺少兜底密钥的日志",
            capture.lines.any { it.contains("wearable.huawei.enc") && it.contains("key=sessionKey") },
        )
    }

    @Test
    fun `未知算法时安静放弃不崩`() = runTest {
        val frame = HuaweiFrame(
            command = 0x1f01,
            payload = byteArrayOf(0x1f, 0x01) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x7c, byteArrayOf(0x02)),
                    HuaweiTlv(0x7d, ByteArray(16)),
                    HuaweiTlv(0x7e, ByteArray(27)),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )

        val capture = LogCapture()
        Timber.plant(capture)
        val samples = try {
            session(SingleFrameChannel(frame)).samples().toList()
        } finally {
            Timber.uproot(capture)
        }

        assertTrue(samples.isEmpty())
        assertTrue(
            "缺少未知算法的日志",
            capture.lines.any { it.contains("未知算法") },
        )
    }

    @Test
    fun `明文帧照旧走原路径`() = runTest {
        val frame = HuaweiFrame(
            command = 0x3401,
            payload = byteArrayOf(0x34, 0x01) + HuaweiTlvCodec.build(
                listOf(HuaweiTlv(0x01, byteArrayOf(0x00, 0x01))),
            ),
            control = HuaweiFrameControl.SINGLE,
        )

        val capture = LogCapture()
        Timber.plant(capture)
        val samples = try {
            session(SingleFrameChannel(frame)).samples().toList()
        } finally {
            Timber.uproot(capture)
        }

        assertTrue(samples.isEmpty())
        assertTrue(
            "明文帧不该走进解密日志",
            capture.lines.none { it.contains("wearable.huawei.enc") },
        )
        assertTrue(
            "明文帧应记未知命令日志",
            capture.lines.any { it.contains("wearable.huawei.frame") && it.contains("cmd=3401") },
        )
    }

    // ------------------------------------------------------------------ 辅助

    /** 造一个加密帧（**用给定密钥**加密 ⇒ 用来验证「命中哪个密钥」）。 */
    private fun encryptedFrame(key: ByteArray, plain: ByteArray, iv: ByteArray): HuaweiFrame {
        val cipherText = HuaweiCrypto.aesGcmEncrypt(key, iv, plain)
        return HuaweiFrame(
            command = 0x1f01,
            payload = byteArrayOf(0x1f, 0x01) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x7c, byteArrayOf(0x01)),
                    HuaweiTlv(0x7d, iv),
                    HuaweiTlv(0x7e, cipherText),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    private fun session(
        channel: HuaweiChannel,
        dataKey: ByteArray = ByteArray(32) { it.toByte() },
        sessionKey: ByteArray = ByteArray(32) { (it + 1).toByte() },
    ) = HuaweiSession(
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
            sessionKey = sessionKey,
            dataKey = dataKey,
            messageOrder = HuaweiMessageOrder.PEER_SELF,
        ),
    )

    /** 假通道：给**一帧**，之后按「通道关闭」结束流。 */
    private class SingleFrameChannel(private val frame: HuaweiFrame) : HuaweiChannel {
        private var delivered = false

        override suspend fun readFrame(): HuaweiFrame {
            if (delivered) throw IOException("通道已关闭")
            delivered = true
            return frame
        }

        override suspend fun writeFrame(frame: HuaweiFrame) = Unit

        override fun close() = Unit
    }

    /** 日志收集器（**只收 Timber 的消息**，不碰 `android.util.Log`）。 */
    private class LogCapture : Timber.Tree() {
        val lines: MutableList<String> = mutableListOf()

        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            lines += message
        }
    }
}
