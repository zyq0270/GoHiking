package com.gohiking.core.wearable.driver.huawei

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * **华为 service 10 文件传输的「探针矩阵」** —— 顺序 / 载荷 / 预算 / 不崩。
 *
 * ## ⭐ 这组测试要钉死的红线
 *
 * 1. ⭐ **官方时序**：`0x0A02`（维护参数）**必须在 `0x0A01` 之前**
 *    （官方 `muw.java:198-213` ⇒ 上一版 `0x0A01` 打头是错的）；
 * 2. ⭐ **`0x0A02` 睡眠变体 = `06 01 01`**（`mpu.java:599`），**DFX 变体仍可注入**；
 * 3. ⭐ **探针矩阵的顺序与载荷逐条钉死**（探针是**实验** ⇒ 载荷不许悄悄变）；
 * 4. ⭐ **探针总预算有界**（≤ 60 秒）⇒ 不会把会话占死；
 * 5. ⭐ **探针不得崩**（任何异常只记日志）。
 *
 * ## ⚠ 反向验证（**改动必须让这些测试变红**）
 *
 * - 把顺序改回 `0x0A01` 打头 ⇒ `官方时序里 0x0A02 必须在 0x0A01 之前` **必须红**；
 * - 把 `0x0A02` 载荷改回 DFX（`06 01 02 07 01 03`）⇒ `0x0A02 默认是睡眠变体` **必须红**。
 */
class HuaweiFileTransferProbeTest {

    // ------------------------------------------------------------------ ① 官方时序

    @Test
    fun `官方时序里 0x0A02 必须在 0x0A01 之前`() {
        val sequence = HuaweiFileTransfer.OFFICIAL_COMMAND_SEQUENCE

        // ⚠⚠ **官方睡眠路径的第一条就是 0x0A02**（`muw.java:198-213`）
        assertEquals(HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM, sequence.first())
        // ⚠ `0x0A01` 排在第二位（**官方睡眠路径其实不发它** ⇒ 保留但靠后）
        assertEquals(HuaweiFileTransfer.COMMAND_GET_FILE, sequence[1])
        // ⚠ 后面依次是 0x0A03 → 0x0A04 → 0x0A05 → 0x0A06
        assertEquals(
            listOf(
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_GET_FILE,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
                HuaweiFileTransfer.COMMAND_FILE_BLOCK,
                HuaweiFileTransfer.COMMAND_TRANSFER_END,
            ),
            sequence,
        )
        // ⚠⚠ **反向断言**：`0x0A02` 的下标**必须小于** `0x0A01` 的下标
        val paramIndex = sequence.indexOf(HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM)
        val getFileIndex = sequence.indexOf(HuaweiFileTransfer.COMMAND_GET_FILE)
        assertTrue("0x0A02 必须排在 0x0A01 之前", paramIndex < getFileIndex)
    }

    @Test
    fun `会话发出的第一条命令是 0x0A02`() = runTest {
        val channel = ProbeEchoChannel()
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        // ⚠⚠ **第一条必须是 0x0A02**（官方时序）
        assertEquals(HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM, channel.requests.first().first)
        // ⚠⚠ **默认（官方睡眠路径）根本不发 `0x0A01`** ⇒ 少发一条表侧不认的命令
        assertFalse(channel.requests.any { it.first == HuaweiFileTransfer.COMMAND_GET_FILE })
    }

    @Test
    fun `开关打开时 0x0A01 排在 0x0A02 之后 不是打头`() = runTest {
        val channel = ProbeEchoChannel()
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            fileNameCommandEnabled = true,
        )

        session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        // ⚠ `0x0A01` 排在 `0x0A02` **之后**（不是打头）—— 官方就是先握手再问文件
        val paramIndex = channel.requests.indexOfFirst { it.first == HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM }
        val getFileIndex = channel.requests.indexOfFirst { it.first == HuaweiFileTransfer.COMMAND_GET_FILE }
        assertTrue(paramIndex >= 0)
        assertTrue(getFileIndex >= 0)
        assertTrue("0x0A01 不得打头", paramIndex < getFileIndex)
    }

    // ------------------------------------------------------------------ ② 0x0A02 载荷

    @Test
    fun `0x0A02 默认是睡眠变体的 06 01 01`() {
        // ⚠⚠ 官方睡眠路径（`DetailSleepUtil` = `mpu.java:599`）⇒ **`06 01 01`**（一个 TLV）
        assertArrayEquals(hex("060101"), HuaweiFileTransfer.transferParamPayload())
        // ⚠⚠ **反向断言**：不是 DFX 故障包路径那两个 TLV（`muc.java:307`）
        assertFalse(HuaweiFileTransfer.transferParamPayload().contentEquals(hex("060102070103")))
        // ⚠ 默认变体就是 SLEEP
        assertEquals(
            HuaweiFileTransfer.HuaweiTransferParamVariant.SLEEP,
            HuaweiFileTransfer.DEFAULT_TRANSFER_PARAM_VARIANT,
        )
    }

    @Test
    fun `DFX 变体仍可注入`() {
        // ⚠ DFX 变体（`muc.java:307`）**完整保留** ⇒ 真机回 100006 时换一下就能重试
        assertArrayEquals(
            hex("060102070103"),
            HuaweiFileTransfer.transferParamPayload(HuaweiFileTransfer.HuaweiTransferParamVariant.DFX),
        )
        // ⚠ 两个值**仍可逐个注入**
        assertArrayEquals(
            hex("060100070103"),
            HuaweiFileTransfer.transferParamPayload(
                request = 0x00,
                request2 = HuaweiFileTransfer.DEFAULT_TRANSFER_PARAM_REQUEST_2,
            ),
        )
        assertArrayEquals(
            hex("060102070100"),
            HuaweiFileTransfer.transferParamPayload(
                request = HuaweiFileTransfer.DEFAULT_TRANSFER_PARAM_REQUEST,
                request2 = 0x00,
            ),
        )
        // ⚠ 空载荷变体（`mpz.java:992`）也在
        assertArrayEquals(
            ByteArray(0),
            HuaweiFileTransfer.transferParamPayload(HuaweiFileTransfer.HuaweiTransferParamVariant.EMPTY),
        )
    }

    // ------------------------------------------------------------------ ③ 探针矩阵

    @Test
    fun `探针矩阵的顺序与载荷逐条钉死`() {
        val steps = HuaweiFileTransferProbe.matrix(
            fileType = HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
            startEpochSeconds = 0x01020304,
            endEpochSeconds = 0x05060708,
        )

        // ⚠⚠ **顺序**（id 逐条钉死）
        assertEquals(
            listOf("P1", "P2", "P3", "P4", "P5", "P6", "P7", "P8", "P9", "P10"),
            steps.map { it.id },
        )
        // ⚠⚠ **命令字**
        assertEquals(
            listOf(
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_GET_FILE,
                HuaweiFileTransfer.COMMAND_GET_FILE,
                HuaweiFileTransfer.COMMAND_GET_FILE,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_GET_FILE,
                HuaweiFileTransfer.COMMAND_GET_FILE,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
            ),
            steps.map { it.command },
        )
        // ⚠⚠ **载荷**（逐条 hex 钉死）
        val hexName = "736c6565705f73746174652e62696e"
        val range = "0201048f0c100401020304110405060708"
        // ⚠ P6 = `01 0F` + **hex 字符本身**（30 个 ASCII 字节）
        //   ⇒ 它的 hex 是「hex 串的 ASCII 的 hex」
        val hexCharsAsciiHex = hexName.toByteArray(Charsets.US_ASCII)
            .joinToString("") { "%02x".format(it) }
        // ⚠ P10 = `01 0F` + **原始字节**（15 个）⇒ 它的 hex 就是文件名本身的 hex
        assertEquals(
            listOf(
                "060101",
                "060102070103",
                "",
                "0f02000e",
                range,
                "010f" + hexCharsAsciiHex,
                "",
                "0f020e",
                "0f02000e" + range,
                "010f" + hexName,
            ),
            steps.map { it.payloadHex },
        )
    }

    @Test
    fun `探针矩阵里 P1 是睡眠变体 P2 是 DFX 变体 P7 是空载荷`() {
        val steps = HuaweiFileTransferProbe.matrix()
        val byId = steps.associateBy { it.id }

        // ⚠ P1 = `06 01 01`（睡眠路径 `mpu.java:599`）—— **最可能通的一条**
        assertEquals("060101", byId.getValue("P1").payloadHex)
        assertEquals(HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM, byId.getValue("P1").command)
        // ⚠ P2 = `06 01 02 07 01 03`（DFX 路径 `muc.java:307`）
        assertEquals("060102070103", byId.getValue("P2").payloadHex)
        // ⚠ P7 = **空载荷**（通用维护 `mpz.java:992`）
        assertEquals("", byId.getValue("P7").payloadHex)
        assertEquals(0, byId.getValue("P7").payload.size)
        // ⚠ P3 = `0x0A01` **空载荷**（官方 `muw.java:190`「文件类型 == 0 ⇒ 不设载荷」）
        assertEquals("", byId.getValue("P3").payloadHex)
        assertEquals(HuaweiFileTransfer.COMMAND_GET_FILE, byId.getValue("P3").command)
        // ⚠ P4 / P8 = 文件类型的**两种宽度**
        assertEquals("0f02000e", byId.getValue("P4").payloadHex)
        assertEquals("0f020e", byId.getValue("P8").payloadHex)
        // ⚠ P6 / P10 = 文件名的**两种编码**（hex 字符 vs 原始字节）
        //   ⇒ ⚠⚠ 两者**长度不同**（30 vs 15）⇒ **字节内容也不同**（不是同一份东西）
        assertEquals(32, byId.getValue("P6").payload.size)
        assertEquals(17, byId.getValue("P10").payload.size)
        assertFalse(byId.getValue("P6").payload.contentEquals(byId.getValue("P10").payload))
        // ⚠ P6 的值 = hex 字符本身（ASCII）
        assertArrayEquals(
            "736c6565705f73746174652e62696e".toByteArray(Charsets.US_ASCII),
            byId.getValue("P6").payload.copyOfRange(2, 32),
        )
        // ⚠ P10 的值 = 原始字节
        assertArrayEquals(
            "sleep_state.bin".toByteArray(Charsets.UTF_8),
            byId.getValue("P10").payload.copyOfRange(2, 17),
        )
        // ⚠ 每一步都要写清「想验什么」（真机日志里一眼知道在试什么）
        for (step in steps) {
            assertTrue("步骤 ${step.id} 缺目的说明", step.purpose.isNotBlank())
        }
    }

    @Test
    fun `探针的载荷与生产构造器一致 不会漂移`() {
        val steps = HuaweiFileTransferProbe.matrix(
            fileType = HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
            startEpochSeconds = 0x01020304,
            endEpochSeconds = 0x05060708,
        )
        val byId = steps.associateBy { it.id }

        // ⚠ P1 == 生产默认的 `0x0A02` 载荷
        assertArrayEquals(HuaweiFileTransfer.transferParamPayload(), byId.getValue("P1").payload)
        // ⚠ P2 == DFX 变体
        assertArrayEquals(
            HuaweiFileTransfer.transferParamPayload(HuaweiFileTransfer.HuaweiTransferParamVariant.DFX),
            byId.getValue("P2").payload,
        )
        // ⚠ P4 == 生产的 `0x0A01` 载荷（两字节文件类型）
        assertArrayEquals(
            HuaweiFileTransfer.getFilePayload(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE),
            byId.getValue("P4").payload,
        )
        // ⚠ P5 == 生产的「带时间区间」载荷
        assertArrayEquals(
            HuaweiFileTransfer.getFilePayloadWithTimeRange(0x01020304, 0x05060708),
            byId.getValue("P5").payload,
        )
        // ⚠ P6 == 生产的 HEX 编码文件名载荷（上一版）
        assertArrayEquals(
            HuaweiFileTransfer.fileInfoPayload(
                HuaweiFileTransfer.FILE_NAME_SLEEP_STATE,
                HuaweiFileTransfer.HuaweiFileNameEncoding.HEX,
            ),
            byId.getValue("P6").payload,
        )
        // ⚠ P10 == 生产的 RAW 编码文件名载荷（官方口径）
        assertArrayEquals(
            HuaweiFileTransfer.fileInfoPayload(HuaweiFileTransfer.FILE_NAME_SLEEP_STATE),
            byId.getValue("P10").payload,
        )
    }

    @Test
    fun `带时间区间的载荷是 17 字节且逐字节对得上官方`() {
        val payload = HuaweiFileTransfer.getFilePayloadWithTimeRange(0x01020304, 0x05060708)

        // ⚠⚠ 官方 `muc.java:196-211`：`ByteBuffer.allocate(17)` ⇒ **17 字节**
        assertEquals(17, payload.size)
        assertArrayEquals(hex("0201048f0c100401020304110405060708"), payload)
        // ⚠⚠ **反向断言**：**不是**「`16` 当长度」的写法（上一版的疑点）
        assertFalse(payload.contentEquals(hex("02018f0c100401020304110405060708")))
        // ⚠ 容器长度 = 12（两个内层 TLV 各 6 字节）
        assertEquals(0x8F, payload[3].toInt() and 0xFF)
        assertEquals(0x0C, payload[4].toInt() and 0xFF)
        // ⚠ 起点 / 终点的标签分别是 0x10 / 0x11，各 4 字节大端
        assertEquals(0x10, payload[5].toInt() and 0xFF)
        assertEquals(0x04, payload[6].toInt() and 0xFF)
        assertArrayEquals(hex("01020304"), payload.copyOfRange(7, 11))
        assertEquals(0x11, payload[11].toInt() and 0xFF)
        assertEquals(0x04, payload[12].toInt() and 0xFF)
        assertArrayEquals(hex("05060708"), payload.copyOfRange(13, 17))
    }

    // ------------------------------------------------------------------ ④ 预算有界

    @Test
    fun `探针的总预算有界 且步数乘超时不超过它`() {
        // ⚠⚠ 任务红线：总预算 ≤ 60 秒
        assertTrue(HuaweiFileTransferProbe.TOTAL_BUDGET_MS <= 60_000L)
        // ⚠ 每步 3 秒
        assertEquals(3_000L, HuaweiFileTransferProbe.STEP_TIMEOUT_MS)
        // ⚠⚠ **步数 × 超时 ≤ 总预算**（⇒ 最坏情况也不会超）
        val steps = HuaweiFileTransferProbe.matrix()
        assertEquals(10, steps.size)
        assertTrue(
            steps.size * HuaweiFileTransferProbe.STEP_TIMEOUT_MS <= HuaweiFileTransferProbe.TOTAL_BUDGET_MS,
        )
    }

    @Test
    fun `探针预算耗尽时会放弃剩下的步骤`() = runTest {
        // ⚠ 墙钟**每次读都跳 10 分钟** ⇒ 第一步之后就超预算
        val clock = AtomicLong(0L)
        val channel = ProbeEchoChannel()
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            nowNs = { clock.getAndAdd(600_000_000_000L) },
        )

        val report = session.runFileTransferProbe()

        // ⚠ **有界**：不会把 10 步都跑完
        assertTrue("探针必须有界", report.results.size < 10)
        assertTrue(report.budgetExceeded)
        assertTrue(report.skipped > 0)
    }

    // ------------------------------------------------------------------ ⑤ 不崩 / 日志

    @Test
    fun `探针遇到异常也不崩 并且日志一眼能看出哪条通了`() = runTest {
        val channel = ProbeEchoChannel(failOnCommand = HuaweiFileTransfer.COMMAND_GET_FILE)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val capture = ProbeLogCapture()
        Timber.plant(capture)
        val report = try {
            session.runFileTransferProbe()
        } finally {
            Timber.uproot(capture)
        }

        // ⚠⚠ **不崩**：全部 10 步都跑完了
        assertEquals(10, report.results.size)
        // ⚠ 发送失败的那几步**如实记账**（不假装成功）
        assertFalse(report.results.first { it.id == "P4" }.responded)
        assertNotNull(report.results.first { it.id == "P4" }.error)
        // ⚠⚠ **日志格式**：一眼能看出哪条通了
        val lines = capture.lines.filter { it.contains("wearable.huawei.probe") }
        assertTrue("缺少探针日志：" + capture.lines.toString(), lines.isNotEmpty())
        assertTrue(
            "日志里没有 payload：",
            lines.any { it.contains("cmd=0a02") && it.contains("payload=060101") },
        )
        // ⚠ **无回包**的行也要有（格式统一 ⇒ 便于 grep）
        assertTrue(
            "日志里没有「无回包」：",
            lines.any { it.contains("⇒ 无回包") },
        )
        // ⚠ 结尾**自证**：一跑就知道哪几条通了
        assertTrue(
            "缺少结尾汇总：",
            lines.any { it.contains("wearable.huawei.probe 结束") },
        )
    }

    @Test
    fun `探针不回包时如实记账 不编造`() = runTest {
        val channel = ProbeEchoChannel(silent = true)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = session.runFileTransferProbe()

        assertEquals(10, report.results.size)
        assertFalse(report.anyResponded)
        assertTrue(report.respondedIds.isEmpty())
        for (result in report.results) {
            assertFalse(result.responded)
            assertEquals(null, result.responseHex)
        }
    }

    @Test
    fun `探针能认出表回了别的命令也算有回包`() = runTest {
        // ⚠ 表用 `0x0A05` 应答 `0x0A02` ⇒ **也算「有回包」**（这才是判决实验）
        val channel = ProbeEchoChannel(replyCommand = HuaweiFileTransfer.COMMAND_FILE_BLOCK)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = session.runFileTransferProbe()

        assertTrue(report.anyResponded)
        val first = report.results.first()
        assertTrue(first.responded)
        assertEquals(HuaweiFileTransfer.COMMAND_FILE_BLOCK, first.responseCommand)
    }

    @Test
    fun `探针绝不影响取数流程 也绝不声明睡眠能力`() = runTest {
        val channel = ProbeEchoChannel()
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = session.runFileTransferProbe()

        // ⚠ 探针**只发探针那些命令** ⇒ 不碰 `0x0A04` / `0x0A05` / `0x0A06`
        assertTrue(channel.requests.none { it.first == HuaweiFileTransfer.COMMAND_REQUEST_BLOCK })
        assertTrue(channel.requests.none { it.first == HuaweiFileTransfer.COMMAND_TRANSFER_END })
        // ⚠⚠ **绝不声明睡眠能力**（探针位只进日志 ⇒ PRD 红线）
        val mapped = HuaweiCapabilityMap.mapToHealthCapabilities(
            mapOf(
                "1.7" to true,
                HuaweiCapabilityMap.MAINTENANCE_GET_DATA_KEY to true,
            ),
        )
        assertFalse(mapped.contains(com.gohiking.core.wearable.domain.HealthCapability.SLEEP))
        assertEquals(10, report.results.size)
    }

    // ------------------------------------------------------------------ 夹具

    /** 日志收集器（**只收 Timber 的消息**，不碰 `android.util.Log`）。 */
    private class ProbeLogCapture : Timber.Tree() {
        val lines: MutableList<String> = mutableListOf()

        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            lines += message
        }
    }

    /** hex 串 → 字节（**文件级私有** ⇒ 假通道也能用）。 */
    private fun hex(text: String): ByteArray {
        val clean = text.filter { !it.isWhitespace() }
        val out = ByteArray(clean.length / 2)
        for (index in out.indices) {
            out[index] = clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    /**
     * **假通道**：把探针发的每一条都**回一句**（或按配置不回 / 回别的命令）。
     *
     * ⚠ **与生产实现同一条路**（真加密帧端到端）⇒ 测的是「真发出去的那一帧」。
     */
    private class ProbeEchoChannel(
        /** 表侧**一条都不回**。 */
        private val silent: Boolean = false,
        /** 表侧用**哪个命令**回（默认回原命令）。 */
        private val replyCommand: Int? = null,
        /** 发这个命令时**抛异常**（测「不崩」）。 */
        private val failOnCommand: Int? = null,
    ) : HuaweiChannel {

        /** 客户端发来的请求（命令字 → **明文**载荷）。 */
        val requests: MutableList<Pair<Int, ByteArray>> = mutableListOf()

        private val pending = ArrayDeque<HuaweiFrame>()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            val plain = HuaweiCryptoChannel.decrypt(HuaweiFakeMinuteChannel.DATA_KEY, frame)
            checkNotNull(plain) { "请求帧解不开" }
            requests += frame.command to plain
            if (silent) return
            if (failOnCommand != null && frame.command == failOnCommand) {
                throw IOException("表侧拒绝（测试注入）")
            }
            val reply = replyCommand ?: frame.command
            pending += response(reply, HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x01)))))
        }

        override suspend fun readFrame(): HuaweiFrame =
            pending.removeFirstOrNull() ?: throw IOException("通道已关闭")

        override fun close() = Unit

        /** 用**真加密**回一帧（⇒ 会话侧走的是真的解密路径）。 */
        private fun response(command: Int, plain: ByteArray): HuaweiFrame =
            HuaweiCryptoChannel.encrypt(
                dataKey = HuaweiFakeMinuteChannel.DATA_KEY,
                command = command,
                plainTlvPayload = plain,
                iv = ByteArray(HuaweiCryptoChannel.IV_BYTES) { it.toByte() },
            )
    }
}
