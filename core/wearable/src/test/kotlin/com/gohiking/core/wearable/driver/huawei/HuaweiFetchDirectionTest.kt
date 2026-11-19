package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * **取数方向**（`0x070A` 查块数 → `0x070B` 按块取）—— **2026-11-19 真机实测的 P0 修复**。
 *
 * ## 被测事实（真机 184 块实测）
 *
 * ```
 * block   0  start=11-12 13:13   ← 最旧
 * block 176  start=11-19 07:50
 * block 183  start=11-19 13:26   ← 最新
 * ```
 *
 * ⇒ **块号越大 = 时间越新**。
 *
 * ## 覆盖
 *
 * ① **先请求的是最大的块号**（降序 ⇒ 先拿最近的）；
 * ② 表在中途断掉时，**已经拿到的是最近的块**（不是最旧的）；
 * ③ 正常路径拿到的**块集合不变**（只是顺序反了、样本总数相同、样本仍按时间升序）。
 */
class HuaweiFetchDirectionTest {

    // ------------------------------------------------------------------ ① 方向

    @Test
    fun `先请求最大的块号（块号越大越新所以先取最近的）`() = runTest {
        val channel = FakeMinuteChannel(blockCount = 184)

        session(channel).fetchMinuteSamples(
            startUnixSeconds = BASE_START_SECONDS,
            endUnixSeconds = BASE_START_SECONDS + 7 * 24 * 3600,
            maxBlocks = 64,
            responseTimeoutMs = 100,
        )

        assertEquals(
            "第一个请求的必须是最新的块（183）",
            183,
            channel.requestedBlocks.first(),
        )
        assertEquals(
            "请求顺序必须是降序（183 → 120）",
            (183 downTo 120).toList(),
            channel.requestedBlocks,
        )
    }

    // ------------------------------------------------------------------ ② 中途断掉

    @Test
    fun `表在中途断掉时已经拿到的是最近的块而不是最旧的`() = runTest {
        // ⚠ 表在**更旧的**块上不再应答（降序 ⇒ 183..140 有应答，139 以下无应答）
        val channel = FakeMinuteChannel(blockCount = 184, silentBelowIndex = 140)

        val samples = session(channel).fetchMinuteSamples(
            startUnixSeconds = BASE_START_SECONDS,
            endUnixSeconds = BASE_START_SECONDS + 7 * 24 * 3600,
            maxBlocks = 256,
            responseTimeoutMs = 100,
        )

        assertEquals("第一个请求的必须是最新的块", 183, channel.requestedBlocks.first())
        assertEquals(
            "已取到的块是 183..140（最近的 44 块）",
            (183 downTo 140).toList(),
            channel.requestedBlocks.take(44),
        )
        assertEquals(
            "再往下连续 3 块无响应 ⇒ 放弃更旧的块",
            44 + 3,
            channel.requestedBlocks.size,
        )

        // ⚠⚠ **样本必须全部来自最近的块**
        //   （旧的升序实现会拿到 0..139 ⇒ 全是最旧的 ⇒ 健康页空白）
        val oldestSampleMs = samples.minOf { it.measuredAtMs ?: Long.MAX_VALUE }
        assertTrue(
            "拿到的必须是最新的块（起始秒 ≥ 块 140 的起始秒）",
            oldestSampleMs >= (BASE_START_SECONDS + 140 * SECONDS_PER_BLOCK) * 1000,
        )
        val newestSampleMs = samples.maxOf { it.measuredAtMs ?: 0L }
        assertEquals(
            "最新的样本必须来自块 183",
            (BASE_START_SECONDS + 183 * SECONDS_PER_BLOCK) * 1000,
            newestSampleMs,
        )
        assertEquals("样本数 = 44 块 × 1 分钟 × 2 项", 44 * 2, samples.size)
    }

    // ------------------------------------------------------------------ ③ 正常路径

    @Test
    fun `正常路径拿到的块集合不变只是顺序反了`() = runTest {
        val channel = FakeMinuteChannel(blockCount = 184)

        val samples = session(channel).fetchMinuteSamples(
            startUnixSeconds = BASE_START_SECONDS,
            endUnixSeconds = BASE_START_SECONDS + 7 * 24 * 3600,
            maxBlocks = 256,
            responseTimeoutMs = 100,
        )

        assertEquals(
            "块集合必须不变（0..183 全取到）",
            (0 until 184).toSet(),
            channel.requestedBlocks.toSet(),
        )
        assertEquals(
            "只是顺序反了（降序）",
            (183 downTo 0).toList(),
            channel.requestedBlocks,
        )
        assertEquals(
            "样本总数不变（每块 1 分钟 × 2 项 = 2 个样本）",
            184 * 2,
            samples.size,
        )
        // ⚠ 样本仍按**时间升序**产出 ⇒ 累计量口径不变 ⇒ `SUM_DELTA` 不会算出负增量
        val times = samples.map { it.measuredAtMs ?: 0L }
        assertEquals("样本必须按时间升序产出", times.sorted(), times)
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
            sessionKey = SESSION_KEY,
            dataKey = DATA_KEY,
            messageOrder = HuaweiMessageOrder.PEER_SELF,
        ),
    )

    /**
     * **假通道**：模拟「**块号越大越新**」的表侧。
     *
     * @param blockCount `0x070A` 报的块数。
     * @param baseStartSeconds 块 0 的起始 unix 秒。
     * @param secondsPerBlock 每块覆盖的秒数（真机 = 48 分钟）。
     * @param silentBelowIndex **低于**这个块号的块**不再应答**
     *   （模拟「表在往回取更旧的块时断掉」⇒ 降序下手里仍是**最近**的块）。
     */
    private class FakeMinuteChannel(
        private val blockCount: Int,
        private val baseStartSeconds: Long = BASE_START_SECONDS,
        private val secondsPerBlock: Long = SECONDS_PER_BLOCK,
        private val silentBelowIndex: Int? = null,
    ) : HuaweiChannel {

        /** 表侧收到的**块号请求**（按顺序）。 */
        val requestedBlocks: MutableList<Int> = mutableListOf()

        private val pending = ArrayDeque<HuaweiFrame>()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            when (frame.command) {
                HuaweiBusinessCommand.COMMAND_MINUTE_COUNT -> {
                    pending += countFrame(frame.command, blockCount)
                }
                HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK -> {
                    val index = blockIndexOf(frame)
                    requestedBlocks += index
                    if (silentBelowIndex != null && index < silentBelowIndex) return
                    pending += blockFrame(
                        frame.command,
                        index,
                        baseStartSeconds + index * secondsPerBlock,
                    )
                }
                else -> error("意外的命令字：%04x".format(frame.command))
            }
        }

        override suspend fun readFrame(): HuaweiFrame = pending.removeFirstOrNull()
            ?: throw IOException("通道已关闭")

        override fun close() = Unit

        /** 解开本会话发出的一帧 ⇒ 取出**块号**。 */
        private fun blockIndexOf(frame: HuaweiFrame): Int {
            val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
            val envelope = tlvs?.let { HuaweiEncryptedEnvelopeCodec.of(it) }
            checkNotNull(envelope) { "发出的帧不是加密信封" }
            val outcome = HuaweiDataChannel.decrypt(envelope, DATA_KEY, SESSION_KEY)
            check(outcome is HuaweiDecryptOutcome.Decrypted) { "解不开：$outcome" }
            val plainTlvs = HuaweiTlvCodec.parse((outcome as HuaweiDecryptOutcome.Decrypted).plain)
            val container = plainTlvs?.let { HuaweiTlvCodec.find(it, 0x81) }
            val inner = container?.value?.let { HuaweiTlvCodec.parse(it) }
            val index = inner?.let { HuaweiTlvCodec.find(it, 0x02) }?.asUInt()?.toInt()
            return checkNotNull(index) { "取不到块号" }
        }

        /** `0x070A` 的响应：`81 { 02 = 块数 }`。 */
        private fun countFrame(command: Int, count: Int): HuaweiFrame = HuaweiFrame(
            command = command,
            payload = commandBytes(command) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(
                        0x81,
                        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x02, uint16(count)))),
                    ),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )

        /** `0x070B` 的响应：`81 { 0d = 块号, 03 = 块起始秒, 84 = 一个分钟 }`。 */
        private fun blockFrame(command: Int, index: Int, startSeconds: Long): HuaweiFrame {
            val minute = HuaweiTlv(
                0x84,
                HuaweiTlvCodec.build(
                    listOf(
                        HuaweiTlv(0x05, byteArrayOf(0x00)), // 块内偏移（第 0 分钟）
                        HuaweiTlv(0x06, MINUTE_RAW), // 该分钟的原始字节
                    ),
                ),
            )
            val inner = HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x0D, uint16(index)), // 块号
                    HuaweiTlv(0x03, uint32(startSeconds)), // 块起始秒
                    minute,
                ),
            )
            return HuaweiFrame(
                command = command,
                payload = commandBytes(command) +
                    HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner))),
                control = HuaweiFrameControl.SINGLE,
            )
        }
    }

    private companion object {
        /** 块 0 的起始 unix 秒（2023-11-14 前后；**只是基准**）。 */
        const val BASE_START_SECONDS: Long = 1_700_000_000L

        /** 每块覆盖的秒数（真机实测 = 48 分钟）。 */
        const val SECONDS_PER_BLOCK: Long = 48 * 60L

        /**
         * **一分钟的原始字节**：`mask1 = 0xC0`（0x40 = 有心率、0x80 = 后面跟着 mask2）、
         * `mask2 = 0x01`（血氧）⇒ 心率 70 bpm、血氧 98 %。
         */
        val MINUTE_RAW: ByteArray = byteArrayOf(
            0xC0.toByte(),
            0x01,
            70,
            98,
        )

        val DATA_KEY: ByteArray = ByteArray(32) { it.toByte() }
        val SESSION_KEY: ByteArray = ByteArray(32) { (it + 1).toByte() }
    }
}

/** 命令字的 2 字节大端（帧 payload 的前 2 字节）。 */
internal fun commandBytes(command: Int): ByteArray = byteArrayOf(
    ((command shr 8) and 0xFF).toByte(),
    (command and 0xFF).toByte(),
)

/** 2 字节大端无符号。 */
internal fun uint16(value: Int): ByteArray = byteArrayOf(
    ((value shr 8) and 0xFF).toByte(),
    (value and 0xFF).toByte(),
)

/** 4 字节大端无符号。 */
internal fun uint32(value: Long): ByteArray = byteArrayOf(
    ((value shr 24) and 0xFF).toByte(),
    ((value shr 16) and 0xFF).toByte(),
    ((value shr 8) and 0xFF).toByte(),
    (value and 0xFF).toByte(),
)
