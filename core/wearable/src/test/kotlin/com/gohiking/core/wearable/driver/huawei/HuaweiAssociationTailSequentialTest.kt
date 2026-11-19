package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **关联收尾的「逐条发、逐条等」** —— **2026-11-19 真机实测的 P1 修复**的契约。
 *
 * ## 被测事实
 *
 * - 旧实现把前几条命令标成「不等回包」⇒ `0x0107` / `0x0105` / `0x0102` / `0x0103`
 *   在 4 ms 内连发 ⇒ **表侧其实每条都回了**，但那些回包在等 `0x0137` 时
 *   被当成「非响应帧」**丢掉** ⇒ 结果码从来没被读到 ⇒ `tail done steps=13 ok=0` 永远是 0；
 * - 收尾改成「**逐条发、逐条等**」⇒ 每条命令都能拿到**自己的**回包；
 * - **表不回某一条时只影响那一条**（其余照常）；
 * - **整串耗时不超上限**（表息屏 ⇒ 每步都等超时 ⇒ 也不能顶穿 20 s）。
 */
class HuaweiAssociationTailSequentialTest {

    // ------------------------------------------------------------------ ① 每条都拿到自己的回包

    @Test
    fun `每条命令都拿到自己的回包不再被丢弃`() = runTest {
        val channel = FakeTailChannel(bitmap = byteArrayOf(0x05, 0x00, 0x01))

        val outcomes = session(channel).runAssociation(
            accountId = null,
            deviceName = "测试手机",
            responseTimeoutMs = 1_000,
            totalTimeoutMs = 60_000,
        )

        val steps = HuaweiAssociationTail.steps(accountId = null, deviceName = "测试手机")
        assertEquals("每一步都要有结果", steps.size, outcomes.size)

        val byCommand = outcomes.associateBy { it.command }
        for (step in steps.filter { it.awaitResponse }) {
            assertEquals(
                "命令 %04x 必须拿到自己的结果码（100000）".format(step.command),
                HuaweiBusinessResponse.RESULT_CODE_SUCCESS,
                byCommand[step.command]?.resultCode,
            )
        }
        // ⚠ `0x013E` **官方不回包** ⇒ 不等 ⇒ 没有结果码（但**不是**超时）
        assertNull(byCommand[HuaweiBusinessCommand.COMMAND_PRIMARY_DEVICE]?.resultCode)
        assertEquals(
            "0x013E 不算「被跳过」",
            false,
            byCommand[HuaweiBusinessCommand.COMMAND_PRIMARY_DEVICE]?.skipped,
        )
    }

    // ------------------------------------------------------------------ ② 只影响那一条

    @Test
    fun `表不回某一条时只影响那一条其余照常`() = runTest {
        val silent = HuaweiBusinessCommand.COMMAND_SET_DEVICE_TIME
        val channel = FakeTailChannel(
            silentCommands = setOf(silent),
            bitmap = byteArrayOf(0x05, 0x00, 0x01),
        )

        val outcomes = session(channel).runAssociation(
            accountId = null,
            deviceName = "测试手机",
            responseTimeoutMs = 1_000,
            totalTimeoutMs = 60_000,
        )

        val byCommand = outcomes.associateBy { it.command }
        assertNull("0x0105 不回包 ⇒ 没有结果码", byCommand[silent]?.resultCode)
        assertEquals(
            "0x0105 记为「无响应」（不是被跳过）",
            false,
            byCommand[silent]?.skipped,
        )

        val steps = HuaweiAssociationTail.steps(accountId = null, deviceName = "测试手机")
        for (step in steps.filter { it.awaitResponse && it.command != silent }) {
            assertEquals(
                "除 0x0105 外都要照常拿到结果码（%04x）".format(step.command),
                HuaweiBusinessResponse.RESULT_CODE_SUCCESS,
                byCommand[step.command]?.resultCode,
            )
        }
    }

    // ------------------------------------------------------------------ ③ 整串上限

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `表一条都不回时整串耗时不超上限`() = runTest {
        val channel = FakeTailChannel(silentCommands = ALL_COMMANDS)

        val start = testScheduler.currentTime
        val outcomes = session(channel).runAssociation(
            accountId = null,
            deviceName = "测试手机",
            responseTimeoutMs = 1_500,
            totalTimeoutMs = 6_500,
        )
        val elapsed = testScheduler.currentTime - start

        assertTrue(
            "整串耗时 $elapsed ms 不得超过上限 6500 ms",
            elapsed <= 6_500,
        )
        assertTrue(
            "被掐断的步骤要如实记账（绝不假装跑过）",
            outcomes.any {
                it.reason == "整串超时未执行" || it.reason == "整串超时（等回包时被掐断）"
            },
        )
        assertEquals("结果列表仍然完整（每一步都有记账）", 13, outcomes.size)
    }

    @Test
    fun `整串上限小于驱动层的外层兜底且单步超时够短`() {
        // ⚠ 会话层 18 s < 驱动层 20 s ⇒ 收尾**绝不拖过 20 s**
        assertTrue(
            "会话层整串上限（%d）必须小于驱动层兜底（%d）".format(
                HuaweiSession.ASSOCIATION_TOTAL_TIMEOUT_MS,
                HuaweiHealthDriver.ASSOCIATION_TIMEOUT_MS,
            ),
            HuaweiSession.ASSOCIATION_TOTAL_TIMEOUT_MS < HuaweiHealthDriver.ASSOCIATION_TIMEOUT_MS,
        )
        // ⚠ 单步超时必须够短（表息屏时每步都要等）
        assertTrue(
            "单步超时（%d）必须 ≤ 2 s".format(HuaweiSession.ASSOCIATION_STEP_TIMEOUT_MS),
            HuaweiSession.ASSOCIATION_STEP_TIMEOUT_MS <= 2_000,
        )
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
        // ⚠⚠ **注入虚拟时钟的截止时间**（PRD `F-WEAR-50`）——
        //   生产路径用的是**自带定时线程**的实现（`HuaweiDeadline.Default`），
        //   而本文件断言的是 `testScheduler.currentTime`（**虚拟时间**）
        //   ⇒ 必须注入一个同样走**虚拟时钟**的实现，**绝不**改成真实时间。
        //   ⚠ 真实时钟的行为由 `HuaweiDeadlineTest`（`runBlocking` + 真实时钟）单独钉死。
        deadline = VirtualHuaweiDeadline(),
    )

    /**
     * **假通道**：**按命令顺序逐条回包**（表侧对每条命令都回）。
     *
     * ⚠ [readFrame] 用 `Channel.receive()` **挂起**（而不是抛「通道已关闭」）
     * ⇒ 「表侧不回包」这条路径会真的**等到超时**（虚拟时钟）
     * ⇒ 才能测「整串耗时不超上限」。
     *
     * @param silentCommands **不回包**的命令（模拟「表不回这一条」）。
     * @param bitmap `0x0137` 的响应里带的位图。
     */
    private class FakeTailChannel(
        private val silentCommands: Set<Int> = emptySet(),
        private val bitmap: ByteArray? = null,
    ) : HuaweiChannel {

        /** 表侧收到的命令（按顺序）。 */
        val written: MutableList<HuaweiFrame> = mutableListOf()

        private val queue = Channel<HuaweiFrame>(Channel.UNLIMITED)

        override suspend fun writeFrame(frame: HuaweiFrame) {
            written += frame
            if (frame.command in silentCommands) return
            queue.trySend(responseFor(frame.command))
        }

        override suspend fun readFrame(): HuaweiFrame = queue.receive()

        override fun close() {
            queue.close()
        }

        /** 表侧的成功响应（`7F 04 00 01 86 A0` = 100000）。 */
        private fun responseFor(command: Int): HuaweiFrame {
            val tlvs = mutableListOf(
                HuaweiTlv(HuaweiBusinessResponse.TAG_RESULT_CODE, SUCCESS_CODE),
            )
            if (command == HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP && bitmap != null) {
                tlvs += HuaweiTlv(0x01, bitmap)
            }
            return HuaweiFrame(
                command = command,
                payload = commandBytes(command) + HuaweiTlvCodec.build(tlvs),
                control = HuaweiFrameControl.SINGLE,
            )
        }
    }

    private companion object {
        /** 成功码 `100000`（4 字节大端）。 */
        val SUCCESS_CODE: ByteArray = byteArrayOf(0x00, 0x01, 0x86.toByte(), 0xA0.toByte())

        /** 收尾序列里的**全部**命令字（用于「表一条都不回」的极端场景）。 */
        val ALL_COMMANDS: Set<Int> = setOf(
            HuaweiBusinessCommand.COMMAND_DEVICE_INFO,
            HuaweiBusinessCommand.COMMAND_SET_DEVICE_TIME,
            HuaweiBusinessCommand.COMMAND_SUPPORTED_SERVICES,
            HuaweiBusinessCommand.COMMAND_CAPABILITY_QUERY,
            HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP,
            HuaweiBusinessCommand.COMMAND_ACCOUNT_SEND,
            HuaweiBusinessCommand.COMMAND_SET_BITMAP,
            HuaweiBusinessCommand.COMMAND_LINKAGE_INFO,
            HuaweiBusinessCommand.COMMAND_PRIMARY_DEVICE,
            HuaweiBusinessCommand.COMMAND_WEAR_STATUS,
            HuaweiBusinessCommand.COMMAND_BATTERY,
            HuaweiBusinessCommand.COMMAND_AUTO_HEART_RATE,
            HuaweiBusinessCommand.COMMAND_AUTO_SPO2,
        )

        val DATA_KEY: ByteArray = ByteArray(32) { it.toByte() }
        val SESSION_KEY: ByteArray = ByteArray(32) { (it + 1).toByte() }
    }
}
