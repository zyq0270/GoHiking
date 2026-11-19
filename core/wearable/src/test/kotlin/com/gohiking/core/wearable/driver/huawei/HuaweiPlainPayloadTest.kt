package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiPlainPayload] —— **明文载荷的形状分析**（**只诊断，不解释语义**）。
 *
 * ⚠ 这里断言的**全部是假设**（假设 A / B / C）⇒ 真机日志拿到真实结构后要改这里。
 */
class HuaweiPlainPayloadTest {

    @Test
    fun `前两字节按命令字解读`() {
        val payload = HuaweiPlainPayload.of(byteArrayOf(0x1f, 0x01, 0x62, 0x00))

        assertEquals(0x1f01, payload.commandWord)
        assertEquals(2, payload.body.size)
        assertEquals(0x6200, (payload.body[0].toInt() and 0xFF) shl 8 or (payload.body[1].toInt() and 0xFF))
    }

    @Test
    fun `服务号在观察到的集合里时标为可信`() {
        assertTrue(HuaweiPlainPayload.of(byteArrayOf(0x1f, 0x01, 0x00)).commandWordPlausible)
        assertFalse(HuaweiPlainPayload.of(byteArrayOf(0x77, 0x01, 0x00)).commandWordPlausible)
    }

    @Test
    fun `不足两字节时没有内层命令字`() {
        val payload = HuaweiPlainPayload.of(byteArrayOf(0x42))

        assertNull(payload.commandWord)
        assertEquals(0, payload.body.size)
        assertFalse(payload.commandWordPlausible)
    }

    @Test
    fun `可打印字符把不可打印的记成点`() {
        val payload = HuaweiPlainPayload.of(byteArrayOf(0x41, 0x00, 0x42, 0xff.toByte()))

        assertEquals("A.B.", payload.printableText())
    }

    @Test
    fun `能按 TLV 解析时给出 tag 列表`() {
        val tlv = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x12, byteArrayOf(1, 2, 3))))
        val payload = HuaweiPlainPayload.of(tlv)

        assertEquals(listOf(0x12), payload.wholeTags)
    }

    @Test
    fun `结构摘要带上假设标记`() {
        val payload = HuaweiPlainPayload.of(byteArrayOf(0x1f, 0x01, 0x62, 0x00))

        val text = payload.describe()

        assertTrue(text.contains("plainLen=4"))
        assertTrue(text.contains("inner=1f01"))
        assertTrue(text.contains("bodyLen=2"))
    }
}
