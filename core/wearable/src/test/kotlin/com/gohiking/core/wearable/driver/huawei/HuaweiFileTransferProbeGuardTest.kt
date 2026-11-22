package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import timber.log.Timber
import java.io.IOException

/**
 * **探针的「怎么等回包」「什么时候跑」「跑几次」** —— oracle 独立复审点名的三个阻塞问题。
 *
 * ## ⭐ 这组测试要钉死的红线
 *
 * 1. ⭐⭐ **B1｜「有回包」只认「同一个 service」的帧**
 *    - 表侧会**主动推帧**（心跳 / 推送）⇒ 「读到第一帧就返回」会把心跳当成回包
 *      ⇒ ⇒ 探针每一步都会记「有回包」⇒ **判决实验当场失效**；
 *    - ⇒ 判据 = **`(frame.command ushr 8) == 被探步的 serviceId`**；
 *    - ⇒ ⚠ **不要求命令字完全相等**（表可能用同 service 的另一个命令字回应）。
 * 2. ⭐⭐ **B2｜探针排在正式下载之后**（**正式流程不被探针污染**）
 *    + 步超时 **2 s**、总预算 **≤ 60 s**（⇒ 不长时间占着帧锁）。
 * 3. ⭐⭐ **B3｜「跑过」= 「跑过**且至少有一条回包**」**
 *    ⇒ 表没醒时**下次连接再试**；表醒着时**仍只跑一次**。
 * 4. ⭐ **④｜触发条件 = `10.10` == true || `coreSleepNewFileSupport()` == true**
 *    ⇒ 否则 **service 44（`0x2C01`）那 5 步可能根本不跑**。
 * 5. ⭐ **⑤｜`fileTransferProbeEnabled` 是「实例字段」**（⚠ 不是全局 `var`）。
 *
 * ## ⚠ 反向验证（**改动必须让这些测试变红**）
 *
 * - 把 B1 的 **service 过滤**去掉 ⇒ ① 必红（心跳会被当成回包）；
 * - 把 B3 的**复位**去掉 ⇒ ④ 必红（第二次连接不再跑探针）；
 * - 把探针**挪回正式下载之前** ⇒ ③ 必红（命令顺序反了）。
 */
class HuaweiFileTransferProbeGuardTest {

    // 审查修复：STD-2-12 / A5 —— 「探针跑过了没」已改成**驱动实例的字段**
    //   ⇒ ⇒ **不再有进程级可变标志** ⇒ ⇒ 这里的 `setUp` 不再需要静态复位
    //   ⇒ ⇒ 每个用例各自**新建驱动实例** ⇒ 状态天然隔离（互不漏状态）。
    @Before
    fun setUp() {
        // ⚠ 审查修复：STD-2-12 —— 原先这里调的是**静态**方法
        //   `HuaweiHealthDriver.resetFileTransferProbeRanForTest()`（进程级全局状态）
        //   ⇒ ⇒ 现在改成**实例方法**（复位只影响那一个实例）。
        //   ⇒ 本文件里每个用例都**自己新建驱动** ⇒ 复位其实已经多余，
        //   ⇒ 但仍然显式调一次：**顺带把「实例方法」这条契约钉住**。
        driver().resetFileTransferProbeRanForTest()
    }

    // ------------------------------------------------------------------ B1｜怎么等回包

    @Test
    fun `B1 心跳帧不算回包 探针必须继续等 同 service 的帧才算有回包`() = runTest {
        val channel = ProbeScriptChannel { index, _ ->
            if (index == 0) {
                listOf(encryptedFrame(HEARTBEAT_COMMAND), encryptedFrame(SAME_SERVICE_COMMAND))
            } else {
                emptyList()
            }
        }
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = session.runFileTransferProbe()

        val first = report.results.first { it.id == "P1" }
        // ⚠⚠ **同 service 的帧 ⇒ 判「有回包」**
        assertTrue("同 service 的帧必须算「有回包」", first.responded)
        // ⚠⚠ **反向断言**：回包**必须**是那个同 service 的帧，**不是**心跳
        //   （去掉 service 过滤 ⇒ 这里会拿到心跳 ⇒ 必红）
        assertEquals(SAME_SERVICE_COMMAND, first.responseCommand)
        // ⚠ **探针必须继续等** ⇒ 两帧都被读走了
        assertEquals(
            listOf(HEARTBEAT_COMMAND, SAME_SERVICE_COMMAND),
            channel.readCommands.take(2),
        )
    }

    @Test
    fun `B1 只有心跳没有同 service 的帧 判无回包并写明跳过了几帧`() = runTest {
        val channel = ProbeScriptChannel { index, _ ->
            if (index == 0) listOf(encryptedFrame(HEARTBEAT_COMMAND)) else emptyList()
        }
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val capture = ProbeLogCapture()
        Timber.plant(capture)
        val report = try {
            session.runFileTransferProbe()
        } finally {
            Timber.uproot(capture)
        }

        val first = report.results.first { it.id == "P1" }
        assertFalse("心跳不算回包", first.responded)
        assertNull(first.responseCommand)
        // ⚠⚠ **日志必须写明「只收到别的帧：跳过 N 帧」**
        //   （⇒ 明天一眼能分清「表完全不理我们」与「表回了但不是我们这条命令的回包」）
        val line = capture.probeLineOf("P1")
        assertTrue(
            "日志里没有「只收到别的帧」：" + line + "｜全部日志：" + capture.lines.toString(),
            line.contains("只收到别的帧"),
        )
        assertTrue("日志里没有「跳过 1 帧」：" + line, line.contains("跳过 1 帧"))
        assertTrue("日志里没有「无回包」：" + line, line.contains("无回包"))
    }

    @Test
    fun `B1 同 service 的另一个命令字也算有回包 不要求命令字相等`() = runTest {
        // ⚠⚠ 表**可能用同一个 service 的另一个命令字回应**（这里 `0x0A05` 应答 `0x0A02`）
        //   ⇒ ⇒ 若要求命令字完全相等 ⇒ **会误判成「无回包」** ⇒ ⇒ 不许那么判。
        val channel = ProbeScriptChannel { index, _ ->
            if (index == 0) listOf(encryptedFrame(0x0A05)) else emptyList()
        }
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = session.runFileTransferProbe()

        val first = report.results.first { it.id == "P1" }
        assertTrue("同 service 的另一个命令字也算「有回包」", first.responded)
        assertEquals(0x0A05, first.responseCommand)
    }

    @Test
    fun `B1 一个别的帧都没有时日志写明无回包超时`() = runTest {
        val channel = ProbeScriptChannel()
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val capture = ProbeLogCapture()
        Timber.plant(capture)
        val report = try {
            session.runFileTransferProbe()
        } finally {
            Timber.uproot(capture)
        }

        assertFalse(report.anyResponded)
        val line = capture.probeLineOf("P1")
        assertTrue("日志里没有「无回包（超时）」：" + line, line.contains("无回包（超时）"))
    }

    // ------------------------------------------------------------------ B3｜跑几次

    @Test
    fun `B3 全无回包之后标志被复位 下次连接会再跑`() = runTest {
        // ⚠ 审查修复：STD-1-12 —— 探针默认关 ⇒ ⇒ **显式打开**（否则这条断言必红）
        val driver = driver(fileTransferProbeEnabled = true)
        val silent = ProbeScriptChannel()
        val session1 = huaweiTestSession(silent, deadline = VirtualHuaweiDeadline())

        val report1 = driver.runFileTransferProbeIfNeeded(
            session = session1,
            maintenanceGetData = true,
            coreSleepNewFileSupport = false,
        )

        assertNotNull(report1)
        assertFalse(requireNotNull(report1).anyResponded)
        assertEquals(16, silent.requests.size)

        // ⚠⚠ **复位** ⇒ 下次连接**再跑**（表没醒 ⇒ 可重复性不能是 0）
        val again = ProbeScriptChannel()
        val session2 = huaweiTestSession(again, deadline = VirtualHuaweiDeadline())
        val report2 = driver.runFileTransferProbeIfNeeded(
            session = session2,
            maintenanceGetData = true,
            coreSleepNewFileSupport = false,
        )

        assertNotNull("全无回包 ⇒ 标志必须复位 ⇒ 下次连接会再跑", report2)
        assertEquals(16, again.requests.size)
    }

    @Test
    fun `B3 有回包之后不再跑 每个驱动实例只跑一次`() = runTest {
        // ⚠ 审查修复：STD-1-12 —— 探针默认关 ⇒ ⇒ **显式打开**
        val driver = driver(fileTransferProbeEnabled = true)
        val chatty = ProbeScriptChannel { _, command -> listOf(encryptedFrame(command)) }
        val session1 = huaweiTestSession(chatty, deadline = VirtualHuaweiDeadline())

        val report1 = driver.runFileTransferProbeIfNeeded(
            session = session1,
            maintenanceGetData = true,
            coreSleepNewFileSupport = false,
        )

        assertNotNull(report1)
        assertTrue(requireNotNull(report1).anyResponded)
        assertEquals(16, chatty.requests.size)

        // ⚠⚠ **表醒着 ⇒ 不复位 ⇒ 本实例不再跑**
        val quiet = ProbeScriptChannel()
        val session2 = huaweiTestSession(quiet, deadline = VirtualHuaweiDeadline())
        val report2 = driver.runFileTransferProbeIfNeeded(
            session = session2,
            maintenanceGetData = true,
            coreSleepNewFileSupport = false,
        )

        assertNull("有回包之后不该再跑（每个实例一次）", report2)
        assertEquals(0, quiet.requests.size)
    }

    // ------------------------------------------------------------------ ④｜触发条件

    @Test
    fun `④ 10_10 为 false 但新文件协议为 true 时探针仍然跑`() = runTest {
        // ⚠ 审查修复：STD-1-12 —— 探针默认关 ⇒ ⇒ **显式打开**
        val driver = driver(fileTransferProbeEnabled = true)
        val channel = ProbeScriptChannel()
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = driver.runFileTransferProbeIfNeeded(
            session = session,
            maintenanceGetData = false,
            coreSleepNewFileSupport = true,
        )

        assertNotNull("新文件协议为 true ⇒ 探针必须跑（否则 0x2C01 那 5 步白跑）", report)
        assertEquals(16, channel.requests.size)
    }

    @Test
    fun `④ 两个触发条件都不满足时探针不跑`() = runTest {
        // ⚠ 审查修复：STD-1-12 —— **开关是开的**（⇒ 「不跑」只能是因为**触发条件**不满足）
        val driver = driver(fileTransferProbeEnabled = true)
        val channel = ProbeScriptChannel()
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = driver.runFileTransferProbeIfNeeded(
            session = session,
            maintenanceGetData = false,
            coreSleepNewFileSupport = false,
        )

        assertNull(report)
        assertEquals(0, channel.requests.size)
    }

    @Test
    fun `④ 真机链路 10_10 为 false 但 0x0131 的新文件协议位为 true 时探针仍然跑`() = runTest {
        val channel = HuaweiFakeChannel(businessResponder = { frame -> businessResponse(frame, false) })
        // ⚠ 审查修复：STD-1-12 —— 探针默认关 ⇒ ⇒ **显式打开**（否则这 16 步根本不会跑）
        val driver = driver(channel, fileTransferProbeEnabled = true)

        driver.connect(device())

        // ⚠⚠ **service 44（`0x2C01`）那几步必须跑到**
        //   （⇒ 否则「表若不报 10.10 ⇒ 探针一步都不跑」⇒ **明天白跑一次真机**）
        val fileCommands = channel.written.map { it.command }.filter { it in FILE_COMMANDS }
        assertTrue(
            "探针没跑（service 44 的命令一个都没有）：" + fileCommands.toString(),
            fileCommands.count { it == HuaweiFileTransfer.COMMAND_COMMON_FILE_GET } >= 5,
        )
        // ⚠ 审查修复：D-149 —— **正式下载走 service 10**（service 44 默认关），
        //   而**探针**那 16 步里仍含 `0x2C01` 的 5 个载荷变体 ⇒ ⇒ 探针照跑、照留痕。
        val probeCommands = HuaweiFileTransferProbe.matrix().map { it.command }
        assertEquals(
            "探针的 16 步必须都跑到（在正式下载之后）：" + fileCommands.toString(),
            probeCommands,
            fileCommands.takeLast(probeCommands.size),
        )
    }

    // ------------------------------------------------- ③′ 握手顺序（D-104 ① / SPC-2-09）

    /**
     * ⚠⚠ **真机验证过的消息顺序必须是枚举的首位**（审查修复：**SPC-2-09**）。
     *
     * ⚠ **红线**（D-104 ①）：`PEER_SELF_SELF_AUTH_THEN_PEER_AUTH`
     *   （`randPeer || randSelf || authIdSelf || authIdPeer`）是**真机验证值**
     *   ⇒ ⇒ **必须放在枚举首位**（⚠ 它是**首选**顺序 ⇒ 排后面 ⇒ 默认就用了错的顺序）。
     * ⚠ **此前没有任何断言**钉这个「首位」⇒ ⇒ 有人把它挪到中间 / 换掉**都不会红**。
     */
    @Test
    fun `真机验证过的消息顺序必须排在枚举首位`() {
        assertEquals(
            "真机验证过的顺序必须排在枚举首位（挪走 ⇒ 默认就用了错的顺序）",
            HuaweiMessageOrder.PEER_SELF_SELF_AUTH_THEN_PEER_AUTH,
            HuaweiMessageOrder.entries.first(),
        )

        // ⚠⚠ 且**拼出来的字节序**必须逐字等于真机验证值
        val randPeer = byteArrayOf(0x11, 0x22)
        val randSelf = byteArrayOf(0x33, 0x44)
        val authIdPeer = byteArrayOf(0x55, 0x66)
        val authIdSelf = byteArrayOf(0x77.toByte(), 0x88.toByte())
        assertArrayEquals(
            "真机验证值：randPeer || randSelf || authIdSelf || authIdPeer",
            randPeer + randSelf + authIdSelf + authIdPeer,
            HuaweiMessageOrder.PEER_SELF_SELF_AUTH_THEN_PEER_AUTH.buildMessage(
                randPeer = randPeer,
                randSelf = randSelf,
                authIdPeer = authIdPeer,
                authIdSelf = authIdSelf,
            ),
        )
    }

    // ------------------------------------------------- ④′ 能力发布边界（D-119 ⑤ / SPC-2-11）

    /**
     * ⚠⚠ **官方位图读到 ≠ 能力已验证**（审查修复：**SPC-2-11**）。
     *
     * ⚠ **红线**（PRD `F-WEAR-33`）：界面「可用指标」**只认「我们真的从这台设备取到了东西」**
     *   ⇒ ⇒ **官方位图（表侧自述支持）绝不许进「已验证」集合**
     *   ⇒ ⇒ 否则表侧说支持 ⇒ 界面就列出来 ⇒ **界面开始谎报能力**。
     * ⚠ **此前没有这条断言** ⇒ ⇒ 把 `verified` / `claimed` 两行对调**也不会红**。
     */
    @Test
    fun `官方位图读到不等于能力已验证`() = runTest {
        val channel = HuaweiFakeChannel(businessResponder = { frame -> businessResponse(frame, true) })
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        // ⚠ 先读**官方位图**（表侧自述支持哪些能力）
        val bitmap = session.probeCapabilityBitmap(
            HuaweiCommandOrder.capabilityEntries(HuaweiCommandOrder.OFFICIAL_ASKED_SERVICES),
        )
        assertNotNull("官方位图必须读得到（否则这条测不到东西）", bitmap)

        // ⚠⚠ **只读了位图、什么都没真取到 ⇒ 「已验证能力」必须为空**
        assertTrue(
            "官方位图里的能力一律不许进「已验证」集合（位图只说明「表侧声称支持」）",
            session.verifiedCapabilities().isEmpty(),
        )
    }

    // ------------------------------------------------------------------ B2｜什么时候跑

    @Test
    fun `B2 探针排在正式下载之后 正式流程不被污染`() = runTest {
        val channel = HuaweiFakeChannel(businessResponder = { frame -> businessResponse(frame, true) })
        // ⚠ 审查修复：STD-1-12 —— 探针默认关 ⇒ ⇒ **显式打开**
        val driver = driver(channel, fileTransferProbeEnabled = true)

        driver.connect(device())

        val fileCommands = channel.written.map { it.command }.filter { it in FILE_COMMANDS }
        // ⚠⚠ **审查修复：D-149** —— **service 44 一族默认关**（显式开关）
        //   ⇒ ⇒ **正式下载走 service 10**（`0x0A02` 取传输参数 → `0x0A03` 查文件信息）
        //   ⇒ ⇒ **正式下载里不许出现 `0x2C01`**（那是 service 44 的首命令，
        //   而它整族未确证 ⇒ 切过去会发「混族序列」⇒ 表侧大概率不认 ⇒ 文件取不到）。
        val probeCommands = HuaweiFileTransferProbe.matrix().map { it.command }
        val formal = fileCommands.take(fileCommands.size - probeCommands.size)
        assertTrue(
            "正式下载不许发 service 44 的 0x2C01（默认关）：" + formal.toString(),
            formal.none { it == HuaweiFileTransfer.COMMAND_COMMON_FILE_GET },
        )
        assertEquals(
            "正式下载必须以取传输参数打头（= 官方睡眠路径）：" + formal.toString(),
            HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
            formal.first(),
        )
        // ⚠⚠ **探针的 16 步必须全在正式下载之后**
        assertEquals(
            "探针的命令序列不对：" + fileCommands.toString(),
            probeCommands,
            fileCommands.drop(formal.size),
        )
    }

    /**
     * ⚠ **显式打开 service 44 ⇒ 正式下载才改走 `0x2C01` 打头**（真机确认后的那一步）。
     *
     * ⚠⚠ 这是**开关的另一半**：默认关（[D-149]）⇒ 正式下载走 service 10；
     *   显式打开 ⇒ 切 service 44 ⇒ 两条分支都被钉死 ⇒ 将来改默认值时**必须**先看到这里红。
     */
    @Test
    fun `B2 显式打开 service 44 开关时正式下载以 0x2C01 打头`() = runTest {
        val channel = HuaweiFakeChannel(businessResponder = { frame -> businessResponse(frame, true) })
        val driver = driver(channel, fileTransferProbeEnabled = true, fileProtocol44Enabled = true)

        driver.connect(device())

        val fileCommands = channel.written.map { it.command }.filter { it in FILE_COMMANDS }
        assertEquals(
            "显式打开后正式下载必须以 0x2C01 打头：" + fileCommands.toString(),
            HuaweiFileTransfer.COMMAND_COMMON_FILE_GET,
            fileCommands.first(),
        )
    }

    @Test
    fun `B2 步超时与总预算与步数匹配 不会长时间占着帧锁`() {
        val steps = HuaweiFileTransferProbe.matrix()
        // ⚠ 16 步 × 2 秒 = 32 秒 ⇒ 最坏情况 32 秒
        assertEquals(2_000L, HuaweiFileTransferProbe.STEP_TIMEOUT_MS)
        assertEquals(32_000L, steps.size * HuaweiFileTransferProbe.STEP_TIMEOUT_MS)
        // ⚠⚠ 总预算**必须**与步数匹配（⇒ 最坏情况也不会超）
        assertTrue(
            "总预算与步数不匹配",
            steps.size * HuaweiFileTransferProbe.STEP_TIMEOUT_MS <=
                HuaweiFileTransferProbe.TOTAL_BUDGET_MS,
        )
        // ⚠⚠ **硬红线**：≤ 60 秒（旧值 90 秒 ⇒ 会挤掉当天的取数窗口）
        assertTrue(
            "探针总预算超了 60 秒红线",
            HuaweiFileTransferProbe.TOTAL_BUDGET_MS <= 60_000L,
        )
        // ⚠⚠ **反向断言**：**不许**回到旧的 3 秒 / 90 秒
        assertFalse(HuaweiFileTransferProbe.STEP_TIMEOUT_MS == 3_000L)
        assertFalse(HuaweiFileTransferProbe.TOTAL_BUDGET_MS == 90_000L)
    }

    // ------------------------------------------------------------------ ⑤｜开关是实例字段

    @Test
    fun `⑤ fileTransferProbeEnabled 是实例字段 改一个不影响另一个`() {
        val first = driver(fileTransferProbeEnabled = true)
        val second = driver(fileTransferProbeEnabled = true)

        // ⚠ 审查修复：STD-1-12 / A1 —— **默认值是 false**（实验性代码不该随发布走）
        assertFalse(
            "默认必须关（发布版不该每进程首连就发 ~16 条未确证命令）",
            HuaweiHealthDriver.FILE_TRANSFER_PROBE_ENABLED_DEFAULT,
        )
        assertFalse("默认构造的驱动 ⇒ 探针是关的", driver().fileTransferProbeEnabled)
        // ⚠ **显式打开**才开
        assertTrue(first.fileTransferProbeEnabled)
        assertTrue(second.fileTransferProbeEnabled)

        // ⚠⚠ 改**一个**实例 ⇒ **另一个**不受影响（⚠ 旧实现是全局 `var` ⇒ 会漏）
        first.fileTransferProbeEnabled = false

        assertFalse(first.fileTransferProbeEnabled)
        assertTrue(
            "改一个实例不该影响另一个实例（旧的全局 var 会漏）",
            second.fileTransferProbeEnabled,
        )
    }

    // ------------------------------------------------------------------ STD-1-12｜默认值（探针默认不跑）

    @Test
    fun `STD-1-12 默认构造的驱动不跑文件传输探针`() = runTest {
        // ⚠⚠ **默认关** ⇒ ⇒ 一条探针命令都不许发
        //   （⚠ 反向验证点：把 `FILE_TRANSFER_PROBE_ENABLED_DEFAULT` 改回 `true` ⇒ 这里必红）
        val channel = ProbeScriptChannel()
        val driver = driver(channel, fileTransferProbeEnabled = false)

        val report = driver.runFileTransferProbeIfNeeded(
            session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline()),
            maintenanceGetData = true,
            coreSleepNewFileSupport = true,
        )

        assertNull("默认关 ⇒ 探针不跑", report)
        assertEquals("默认关 ⇒ 一条命令都不许发", 0, channel.requests.size)
    }

    @Test
    fun `STD-1-12 显式打开开关时探针才跑`() = runTest {
        // ⚠⚠ **显式打开** ⇒ ⇒ 探针跑（16 步）
        //   （⚠ 反向验证点：把开关忽略掉 ⇒ 这里必红）
        val channel = ProbeScriptChannel()
        val driver = driver(channel, fileTransferProbeEnabled = true)

        val report = driver.runFileTransferProbeIfNeeded(
            session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline()),
            maintenanceGetData = true,
            coreSleepNewFileSupport = false,
        )

        assertNotNull("显式打开 ⇒ 探针必须跑", report)
        assertEquals("探针跑满 16 步", 16, channel.requests.size)
    }

    @Test
    fun `STD-2-12 探针的「跑过了没」是实例状态 两个实例互不影响`() = runTest {
        // ⚠⚠ 审查修复：STD-2-12 —— 原先是 **companion 里的进程级原子布尔**
        //   ⇒ ⇒ 改成实例字段 ⇒ ⇒ 「跑过了没」**按实例**记
        val chatty = ProbeScriptChannel { _, command -> listOf(encryptedFrame(command)) }
        val first = driver(chatty, fileTransferProbeEnabled = true)
        val report1 = first.runFileTransferProbeIfNeeded(
            session = huaweiTestSession(chatty, deadline = VirtualHuaweiDeadline()),
            maintenanceGetData = true,
            coreSleepNewFileSupport = false,
        )
        assertNotNull(report1)
        assertTrue(requireNotNull(report1).anyResponded)

        // ⚠⚠ **另一个实例** ⇒ 「没跑过」⇒ ⇒ 照样跑
        //   （⚠ 反向验证点：把标志放回 companion ⇒ 这里必红 —— 第二个实例会直接不跑）
        val other = ProbeScriptChannel { _, command -> listOf(encryptedFrame(command)) }
        val second = driver(other, fileTransferProbeEnabled = true)
        val report2 = second.runFileTransferProbeIfNeeded(
            session = huaweiTestSession(other, deadline = VirtualHuaweiDeadline()),
            maintenanceGetData = true,
            coreSleepNewFileSupport = false,
        )

        assertNotNull("另一个实例没跑过 ⇒ 必须跑", report2)
        assertEquals("另一个实例照样跑满 16 步", 16, other.requests.size)
    }

    // ------------------------------------------------------------------ 夹具

    /** 日志收集器（**只收 Timber 的消息**）。 */
    private class ProbeLogCapture : Timber.Tree() {
        val lines: MutableList<String> = mutableListOf()

        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            lines += message
        }

        /** 探针某一步的那一行日志（**找不到 ⇒ 空串** ⇒ 断言自己会红）。 */
        fun probeLineOf(stepId: String): String = lines.firstOrNull {
            it.contains("wearable.huawei.probe") && it.contains(" $stepId ")
        } ?: ""
    }

    /**
     * **探针用的假通道**（**能按脚本吐帧** ⇒ 能造「先来心跳、再来真回包」）。
     *
     * ⚠ **一条都不回** = 表完全不理我们（⇒ 读帧会拿到「通道已关闭」⇒ 视同无响应）。
     */
    private class ProbeScriptChannel(
        /** 每收到一条请求就按脚本回帧（**第一个参数 = 第几条请求**）。 */
        private val script: (Int, Int) -> List<HuaweiFrame> = { _, _ -> emptyList() },
    ) : HuaweiChannel {

        /** 客户端发来的请求（**命令字**，按顺序）。 */
        val requests: MutableList<Int> = mutableListOf()

        /** 被读走的帧（**命令字**，按顺序）⇒ 断言「探针有没有继续等」。 */
        val readCommands: MutableList<Int> = mutableListOf()

        private val pending = ArrayDeque<HuaweiFrame>()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            val index = requests.size
            requests += frame.command
            script(index, frame.command).forEach { pending += it }
        }

        override suspend fun readFrame(): HuaweiFrame {
            val frame = pending.removeFirstOrNull() ?: throw IOException("通道已关闭")
            readCommands += frame.command
            return frame
        }

        override fun close() = Unit
    }

    /**
     * **驱动**（**虚拟时钟** ⇒ 单测不真的等）。
     *
     * ⚠ 审查修复：STD-1-12 / A1 —— **探针默认关**（`FILE_TRANSFER_PROBE_ENABLED_DEFAULT = false`）
     *   ⇒ ⇒ 「探针要跑」的用例**必须显式打开**（`fileTransferProbeEnabled = true`）
     *   ⇒ ⇒ 否则「跑了 16 步」的断言会红（**这正是默认值必须被钉住的原因**）。
     *
     * ⚠ 审查修复：STD-2-12 —— `channel` 给**默认值**（一条都不回的假通道）⇒
     *   ⇒ 「只关心开关、��关心通道」的用例可以直接 `driver(fileTransferProbeEnabled = true)`。
     */
    private fun driver(
        channel: HuaweiChannel = ProbeScriptChannel(),
        fileTransferProbeEnabled: Boolean = HuaweiHealthDriver.FILE_TRANSFER_PROBE_ENABLED_DEFAULT,
        fileProtocol44Enabled: Boolean = HuaweiFileTransfer.FILE_PROTOCOL_44_ENABLED_DEFAULT,
    ) = HuaweiHealthDriver(
        channelFactory = { channel },
        localIdentityProvider = {
            HuaweiLocalIdentity(authId = HuaweiFakeChannel.LOCAL_AUTH_ID, deviceName = "测试手机")
        },
        deadline = VirtualHuaweiDeadline(),
        fileTransferProbeEnabled = fileTransferProbeEnabled,
        fileProtocol44Enabled = fileProtocol44Enabled,
    )

    /** **被测设备**。 */
    private fun device() = HealthDevice(
        deviceId = "huawei-1",
        vendorId = null,
        modelName = "HUAWEI WATCH GT 3 Pro",
        identity = DeviceIdentity(
            address = "AA:BB:CC:DD:EE:01",
            serial = null,
            vendorCode = null,
            productCode = null,
        ),
        firmwareVersion = null,
        capabilities = emptySet(),
        connection = DeviceConnectionState.IDLE,
    )

    /**
     * **握手之后的业务应答器**（**明文帧** ⇒ 不需要知道会话密钥）。
     *
     * @param maintenanceGetData 官方位图的 `10.10` 是不是 true。
     * @return 回包；**null = 表侧不回包**。
     */
    private fun businessResponse(frame: HuaweiFrame, maintenanceGetData: Boolean): HuaweiFrame? =
        when (frame.command) {
            // ⚠ 能力位图（`10.10` = 表侧放不放行维护数据）
            HuaweiBusinessCommand.COMMAND_CAPABILITY_QUERY ->
                plainFrame(frame.command, capabilityResponse(maintenanceGetData))
            // ⚠ 扩展位图（`0x0131` 的载荷只能来自它）
            HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP ->
                plainFrame(frame.command, HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x01)))))
            // ⚠ 设置位图的回包（⚠ TLV `0x02` = 位标志 ⇒ bit1 = 「新睡眠文件协议」）
            HuaweiBusinessCommand.COMMAND_SET_BITMAP ->
                plainFrame(frame.command, HuaweiTlvCodec.build(listOf(HuaweiTlv(0x02, byteArrayOf(0x02)))))
            // ⚠ 其它业务命令（文件传输 / 分钟块 …）一律**不回包**
            else -> null
        }

    /** **明文回包**（**不带加密信封** ⇒ 会话层按明文帧解）。 */
    private fun plainFrame(command: Int, tlv: ByteArray): HuaweiFrame = HuaweiFrame(
        command = command,
        payload = byteArrayOf((command shr 8).toByte(), (command and 0xFF).toByte()) + tlv,
        control = HuaweiFrameControl.SINGLE,
    )

    /**
     * **能力位图回包**（真机形态：容器 `0x81` 里 `0x02` / `0x04` 交替）。
     *
     * @param maintenanceGetData service 10 的第 3 组（= `10.10`）是不是 true。
     */
    private fun capabilityResponse(maintenanceGetData: Boolean): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x01)),
                HuaweiTlv(0x04, ByteArray(30)),
                HuaweiTlv(0x02, byteArrayOf(0x07)),
                HuaweiTlv(0x04, ByteArray(27)),
                HuaweiTlv(0x02, byteArrayOf(0x0A)),
                HuaweiTlv(
                    0x04,
                    byteArrayOf(0x01, 0x01, if (maintenanceGetData) 0x01 else 0x00),
                ),
            ),
        )
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))
    }

    /** **加密回包**（⇒ 会话层走的是真的解密路径）。 */
    private fun encryptedFrame(command: Int): HuaweiFrame = HuaweiCryptoChannel.encrypt(
        dataKey = HuaweiFakeMinuteChannel.DATA_KEY,
        command = command,
        plainTlvPayload = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x01)))),
        iv = ByteArray(HuaweiCryptoChannel.IV_BYTES) { it.toByte() },
    )

    private companion object {

        /** **心跳 / 推送帧**的命令字（service 7 ⇒ **与探针的 service 10 / 44 都不同**）。 */
        const val HEARTBEAT_COMMAND: Int = 0x0701

        /** **同 service（10）的另一个命令字**（表**可能**用它来回应）。 */
        const val SAME_SERVICE_COMMAND: Int = 0x0A05

        /** **文件传输那几条命令**（用来从命令流里挑出「正式下载 + 探针」）。 */
        val FILE_COMMANDS: Set<Int> = setOf(
            HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
            HuaweiFileTransfer.COMMAND_GET_FILE,
            HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
            HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
            HuaweiFileTransfer.COMMAND_FILE_BLOCK,
            HuaweiFileTransfer.COMMAND_TRANSFER_END,
            HuaweiFileTransfer.COMMAND_COMMON_FILE_GET,
        )
    }
}
