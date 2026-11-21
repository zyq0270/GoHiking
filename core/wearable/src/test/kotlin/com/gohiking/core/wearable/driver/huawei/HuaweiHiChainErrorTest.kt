package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [HuaweiHiChain] 的**错误帧识别** —— `errorCodeOf()` 与 `groupError()` 的单元测试。
 *
 * ## ⚠⚠ 为什么必须有这一份（审查修复：STD-2-03 / SPC-2-03）
 *
 * DEV §9.3 **D-97 ③** 明文要求：
 *
 * > `HuaweiHiChain` **单独识别 `groupErrorMsg`** ⇒ 报「手表拒绝握手：groupErrorMsg=32896（0x8080）」，
 * > 而不是含义为空的「step1 响应缺少 payload」。
 *
 * ⚠⚠ 此前**零覆盖**（测试目录 grep `32896` / `0x8080` **0 命中**）
 * ⇒ ⇒ **删掉那个识别分支，测试全绿** ⇒ ⇒ 表侧拒绝时我们只会说「缺少 payload」，
 * **真机排查时完全看不出是「分组检查没过」**。
 *
 * ## ⭐ 关键事实（真机实测 2026-11-18）
 *
 * - 表拒绝我们的 **op=0x02** 时回 `{"groupErrorMsg":"32896"}`（= **0x8080**，分组模块的通用错误标记）；
 * - 表拒绝我们的 **step2** 时回 `{"payload":{"errorCode":"16390"},"message":32896,…}`
 *   （`16390 = 0x3FFE`，**细节码**）。
 */
class HuaweiHiChainErrorTest {

    // ------------------------------------------------------------------ ① errorCodeOf

    @Test
    fun `errorCodeOf 认出 groupErrorMsg`() {
        // ⚠⚠ **D-97 ③ 的核心**：groupErrorMsg 必须被**单独识别**出来
        assertEquals("32896", HuaweiHiChain.errorCodeOf(errorFrame(GROUP_ERROR_JSON)))
    }

    @Test
    fun `errorCodeOf 认出 payload 里的 errorCode`() {
        assertEquals("16390", HuaweiHiChain.errorCodeOf(errorFrame(ERROR_CODE_JSON)))
    }

    @Test
    fun `errorCodeOf 对正常响应返回 null`() {
        // ⚠⚠ **正常帧不是错误帧** ⇒ 必须返回 null（⇒ 握手流程不会被误判成失败）
        assertNull(HuaweiHiChain.errorCodeOf(errorFrame(NORMAL_JSON)))
    }

    @Test
    fun `errorCodeOf 对没有 JSON 的帧返回 null`() {
        // ⚠ 没有 TLV 0x01 ⇒ 不是错误帧
        val frame = HuaweiFrame(
            command = HuaweiHiChain.DEVICE_AUTH_COMMAND,
            payload = byteArrayOf(0x01, 0x28) + HuaweiTlvCodec.build(
                listOf(HuaweiTlv(0x02, byteArrayOf(0x01))),
            ),
            control = HuaweiFrameControl.SINGLE,
        )

        assertNull(HuaweiHiChain.errorCodeOf(frame))
    }

    @Test
    fun `errorCodeOf 对解析不了的 JSON 返回 null`() {
        val frame = errorFrame("这不是 JSON")

        assertNull(HuaweiHiChain.errorCodeOf(frame))
    }

    @Test
    fun `errorCodeOf 会去掉 JSON 结尾的 NUL`() {
        // ⚠ 真机回包的 JSON **带 NUL 结尾** ⇒ 不去掉 ⇒ 解析失败 ⇒ 错误帧被当成正常帧
        val frame = errorFrame(GROUP_ERROR_JSON, withNul = true)

        assertEquals("32896", HuaweiHiChain.errorCodeOf(frame))
    }

    // ------------------------------------------------------------------ ② groupError（走公开入口）

    @Test
    fun `step1 响应带 groupErrorMsg 时报手表拒绝握手而不是缺少 payload`() {
        // ⚠⚠ **D-97 ③ 的文案契约**：
        //   「手表拒绝握手：groupErrorMsg=32896（0x8080）」
        //   ⇒ 而**不是**含义为空的「step1 响应缺少 payload」
        val error = expectFailure {
            HuaweiHiChain.parseStep1Response(errorFrame(GROUP_ERROR_JSON))
        }

        assertEquals(DeviceReason.DEVICE_NOT_POWERED, error.reason)
        val message = requireNotNull(error.message)
        assertTrue("消息里必须有 groupErrorMsg：" + message, message.contains("手表拒绝握手"))
        assertTrue("消息里必须有 groupErrorMsg=32896：" + message, message.contains("groupErrorMsg=32896"))
        assertTrue("消息里必须有 0x8080：" + message, message.contains("0x8080"))
        // ⚠⚠ **反向断言**：绝不能退回「缺少 payload」那种没信息量的文案
        assertTrue(
            "绝不能退化成「缺少 payload」：" + message,
            !message.contains("缺少 payload"),
        )
    }

    @Test
    fun `step1 响应带 payload errorCode 时报细节码`() {
        val error = expectFailure {
            HuaweiHiChain.parseStep1Response(errorFrame(ERROR_CODE_JSON))
        }

        val message = requireNotNull(error.message)
        assertTrue("消息里必须有 errorCode=16390：" + message, message.contains("errorCode=16390"))
        // ⚠ 16390 = **0x4006**（审查修复：原用例误写成 0x3ffe ⇒ 那是另一个码）
        assertTrue("消息里必须有 0x4006：" + message, message.contains("0x4006"))
    }

    @Test
    fun `step2 响应带 groupErrorMsg 时报手表拒绝握手`() {
        val error = expectFailure {
            HuaweiHiChain.parseStep2Response(errorFrame(GROUP_ERROR_JSON))
        }

        val message = requireNotNull(error.message)
        assertTrue("消息里必须有 groupErrorMsg=32896：" + message, message.contains("groupErrorMsg=32896"))
    }

    @Test
    fun `step3 响应带 errorCode 时报被手表拒绝`() {
        // ⚠ step3 走的是 `errorCodeOf`（不是 groupError）⇒ 文案是「step3 被手表拒绝：…」
        val error = expectFailure {
            HuaweiHiChain.parseStep3Response(
                frame = errorFrame(ERROR_CODE_JSON),
                sessionKey = ByteArray(32),
                challenge = ByteArray(16),
            )
        }

        val message = requireNotNull(error.message)
        assertTrue("消息里必须有 errorCode=16390：" + message, message.contains("errorCode"))
        assertTrue("消息里必须写明是 step3：" + message, message.contains("step3"))
    }

    @Test
    fun `groupErrorMsg 的十进制与十六进制都要出现在文案里`() {
        val error = expectFailure {
            HuaweiHiChain.parseStep1Response(errorFrame(GROUP_ERROR_JSON))
        }

        // ⚠ 32896 = 0x8080 ⇒ 文案里两个都要有（真机排查时两种口径都要能搜到）
        val message = requireNotNull(error.message)
        assertTrue("32896 与 0x8080 必须同时出现：" + message, message.contains("32896") && message.contains("0x8080"))
    }

    // ------------------------------------------------------------------ 辅助

    /** 造一个 `0x0128` 的响应帧（TLV 0x01 = JSON 文本）。 */
    private fun errorFrame(json: String, withNul: Boolean = false): HuaweiFrame {
        val bytes = json.toByteArray(Charsets.UTF_8) + if (withNul) byteArrayOf(0) else ByteArray(0)
        return HuaweiFrame(
            command = HuaweiHiChain.DEVICE_AUTH_COMMAND,
            payload = byteArrayOf(0x01, 0x28) + HuaweiTlvCodec.build(
                listOf(HuaweiTlv(0x01, bytes)),
            ),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /** 跑一段会抛 `DeviceConnectionException` 的代码 ⇒ 返回那个异常。 */
    private fun expectFailure(block: () -> Unit): DeviceConnectionException {
        try {
            block()
        } catch (e: DeviceConnectionException) {
            return e
        }
        fail("期望抛出 DeviceConnectionException")
        throw IllegalStateException("不会到这里")
    }

    private companion object {
        /** 表侧拒绝分组时的回包（**真机实测 2026-11-18**）。 */
        const val GROUP_ERROR_JSON: String = "{\"groupErrorMsg\":\"32896\"}"

        /** 表侧拒绝 step2 时的回包（**真机实测**）。 */
        const val ERROR_CODE_JSON: String =
            "{\"payload\":{\"errorCode\":\"16390\"},\"message\":32896,\"requestId\":\"x\"}"

        /** 正常响应（**没有**任何错误标记）。 */
        const val NORMAL_JSON: String = "{\"payload\":{\"isoSalt\":\"00\"},\"message\":32769}"
    }
}
