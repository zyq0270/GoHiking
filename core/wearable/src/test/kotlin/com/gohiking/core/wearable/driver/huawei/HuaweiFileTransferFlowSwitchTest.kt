package com.gohiking.core.wearable.driver.huawei

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber

/**
 * **正式流程的「文件名命令」开关**（`0x0A01` 发不发）。
 *
 * ## ⭐ 这组测试要钉死的红线
 *
 * 1. ⭐ **默认（开关关）⇒ 正式流程 = 官方睡眠路径，逐条一致**：
 *    `0x0A02` → `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`
 *    ⇒ **第一条是 `0x0A02`、第二条是 `0x0A03`、中间没有 `0x0A01`**；
 * 2. ⭐ **开关开 ⇒ 保留上一版的行为**：`0x0A02` → `0x0A01` → `0x0A03` → …；
 * 3. ⭐ **日志里写清走的是哪条流程**（真机一眼知道有没有发 `0x0A01`）。
 *
 * ## ⚠⚠ **为什么默认关**（2026-11-20 官方时序二次核验）
 *
 * 官方睡眠路径（`muw` = `HwFileTransferTaskAw70Manager`）的 `0x0A01`（`muw.java:177-196`）
 * **只在 DFX 分支**被调用（`muw.java:132`）⇒ ⇒ **睡眠路径根本不发它**
 * ⇒ ⇒ 我们多发一条**表侧不认的命令** ⇒ **可能打断维护态**
 * （表可能回错误码、或干脆忽略并让后续 `0x0A03` 失效）
 * ⇒ ⇒ 明天真机只有一次机会 ⇒ ⇒ **正式流程必须最贴近官方睡眠路径**。
 *
 * ## ⚠ 反向验证（**改动必须让这些测试变红**）
 *
 * - 把 [HuaweiFileTransfer.FILE_NAME_COMMAND_ENABLED_DEFAULT] 改成 `true`
 *   ⇒ ⇒ `默认流程是官方睡眠路径` **必须红**。
 */
class HuaweiFileTransferFlowSwitchTest {

    // ------------------------------------------------------------------ ① 默认（关）

    @Test
    fun `默认流程是官方睡眠路径 第一条 0x0A02 第二条 0x0A03 中间没有 0x0A01`() = runTest {
        val channel = SleepFileChannel(ByteArray(64), chunkSize = 64)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        val commands = channel.requests.map { it.first }
        // ⚠⚠ **第一条 = `0x0A02`**（官方时序打头：`muw.java:198-213`）
        assertEquals(HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM, commands.first())
        // ⚠⚠ **第二条 = `0x0A03`**（**中间没有 `0x0A01`** ⇒ 与官方睡眠路径逐条一致）
        assertEquals(HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO, commands[1])
        // ⚠⚠ **整轮都没有 `0x0A01`**（少发一条表侧不认的命令 ⇒ 不打断维护态）
        assertFalse(
            "默认流程不许发 0x0A01：" + commands.joinToString(",") { "%04x".format(it) },
            commands.contains(HuaweiFileTransfer.COMMAND_GET_FILE),
        )
        // ⚠ 收尾还是 `0x0A06`
        assertEquals(HuaweiFileTransfer.COMMAND_TRANSFER_END, commands.last())
    }

    @Test
    fun `官方睡眠路径的命令序列里没有 0x0A01`() {
        // ⚠⚠ **官方睡眠路径**（`muw`）真实时序 ⇒ **没有 `0x0A01`**
        assertEquals(
            listOf(
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
                HuaweiFileTransfer.COMMAND_FILE_BLOCK,
                HuaweiFileTransfer.COMMAND_TRANSFER_END,
            ),
            HuaweiFileTransfer.OFFICIAL_SLEEP_COMMAND_SEQUENCE,
        )
        // ⚠ 默认取到的就是它
        assertEquals(
            HuaweiFileTransfer.OFFICIAL_SLEEP_COMMAND_SEQUENCE,
            HuaweiFileTransfer.commandSequence(),
        )
        assertFalse(
            HuaweiFileTransfer.commandSequence()
                .contains(HuaweiFileTransfer.COMMAND_GET_FILE),
        )
    }

    // ------------------------------------------------------------------ ② 开

    @Test
    fun `开关打开时顺序是 0x0A02 到 0x0A01 到 0x0A03`() = runTest {
        val channel = SleepFileChannel(ByteArray(64), chunkSize = 64)
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            fileNameCommandEnabled = true,
        )

        session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        // ⚠⚠ **上一版的行为完整保留**：`0x0A02` → `0x0A01` → `0x0A03` → …
        assertEquals(
            listOf(
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_GET_FILE,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
            ),
            channel.requests.map { it.first }.take(3),
        )
        // ⚠ 收尾还是 `0x0A06`
        assertEquals(
            HuaweiFileTransfer.COMMAND_TRANSFER_END,
            channel.requests.last().first,
        )
    }

    @Test
    fun `会话可以在运行时切开关 不用改代码`() = runTest {
        val channel = SleepFileChannel(ByteArray(64), chunkSize = 64)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        // ⚠ **先按默认（关）跑一轮** ⇒ 不发 `0x0A01`
        session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)
        assertFalse(channel.requests.any { it.first == HuaweiFileTransfer.COMMAND_GET_FILE })

        // ⚠⚠ **运行时打开** ⇒ 下一轮就发 `0x0A01`（明天真机当场能切）
        session.setFileNameCommandEnabled(true)
        session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        val commands = channel.requests.map { it.first }
        assertTrue(commands.contains(HuaweiFileTransfer.COMMAND_GET_FILE))
        val paramIndex = commands.indexOfFirst { it == HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM }
        val getFileIndex = commands.indexOfFirst { it == HuaweiFileTransfer.COMMAND_GET_FILE }
        assertTrue("0x0A01 不得打头", paramIndex < getFileIndex)
    }

    // ------------------------------------------------------------------ ③ 默认值 + 日志

    @Test
    fun `开关默认值是关 且流程标签写清走的是哪条流程`() {
        // ⚠⚠ **默认值 = 关**（= 官方睡眠路径）—— **改这一行**就能切
        assertFalse(HuaweiFileTransfer.FILE_NAME_COMMAND_ENABLED_DEFAULT)
        // ⚠ 关 ⇒ 官方睡眠路径（逐条一致）
        assertEquals(
            "0x0A02 → 0x0A03 → 0x0A04 → 0x0A05 → 0x0A06（文件名命令=关）",
            HuaweiFileTransfer.commandSequenceLabel(),
        )
        // ⚠ 开 ⇒ 上一版行为
        assertEquals(
            "0x0A02 → 0x0A01 → 0x0A03 → 0x0A04 → 0x0A05 → 0x0A06（文件名命令=开）",
            HuaweiFileTransfer.commandSequenceLabel(true),
        )
    }

    @Test
    fun `会话日志里写清这次走的是哪条流程`() = runTest {
        val channel = SleepFileChannel(ByteArray(64), chunkSize = 64)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val capture = FlowLogCapture()
        Timber.plant(capture)
        try {
            session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)
        } finally {
            Timber.uproot(capture)
        }

        // ⚠⚠ **真机一眼就知道有没有发 `0x0A01`**
        val line = capture.lines.firstOrNull { it.contains("wearable.huawei.file 流程：") }
        assertNotNull("缺少流程日志：" + capture.lines.toString(), line)
        assertTrue(
            "流程日志没写清开关状态：" + requireNotNull(line),
            line.contains("0x0A02 → 0x0A03 → 0x0A04 → 0x0A05 → 0x0A06（文件名命令=关）"),
        )
        // ⚠ **不发 `0x0A01`** ⇒ 连「tx cmd=0a01」都不该有
        assertFalse(capture.lines.any { it.contains("tx cmd=0a01") })
        // ⚠ 但要留一行「为什么没发」
        assertTrue(capture.lines.any { it.contains("跳过 cmd=0a01") })
    }
}

/** **日志收集器**（**只收 Timber 的消息**）。 */
private class FlowLogCapture : Timber.Tree() {
    val lines: MutableList<String> = mutableListOf()

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        lines += message
    }
}
