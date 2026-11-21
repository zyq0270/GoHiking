package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 帧编解码 / 重组**（[LuckRingFrameCodec]、[LuckRingReassembler]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **载荷 ≤ 10 字节 ⇒ 只有头帧、`totalPages = 0`** | 改成也算一页 ⇒ **失败** |
 * | 2 | **载荷 11 字节 ⇒ 1 个续帧**（`totalPages = 1`） | 改成 2 页 ⇒ **失败** |
 * | 3 | 头帧字段布局（`[0]=0 [1]=1 [3]=0 [6..7]=0`） | 写错偏移 ⇒ **失败** |
 * | 4 | 续帧 `[0]` = 序号、`[1..19]` = 后续 19 字节载荷 | 源偏移写成 `19 + (seq-1)*19` ⇒ **失败** |
 * | 5 | ⚠ **续帧跳号 ⇒ 重组失败（不抛异常）** | 改成容忍跳号 / 抛异常 ⇒ **失败** |
 * | 6 | **未知 cmd / 未知 dataType ⇒ 返回 null，不抛** | 改成抛异常 ⇒ **失败** |
 * | 7 | cmd **只取低 4 位**（`0x11` ⇒ SEND） | 改成取全字节 ⇒ **失败** |
 * | 8 | 帧长 < 20 字节 ⇒ `decodeSubFrame` 返回 null | 改成抛异常 ⇒ **失败** |
 * | 9 | 重组后载荷**与组进去的字节完全一致** | 截断 / 补零 ⇒ **失败** |
 * | 10 | 头帧声明总长 0 ⇒ **空载荷消息** | 塞进头帧那 10 字节 ⇒ **失败** |
 * | 11 | 重组完成后**能继续收下一条消息** | 状态不复位 ⇒ **失败** |
 * | 12 | 页数 > 255 ⇒ **抛异常**（⚠ 不静默截断） | 改成截断成 0xFF ⇒ **失败**（红线：截断 = 丢数据） |
 */
class LuckRingFrameCodecTest {

    // ------------------------------------------------------------------ 夹具（手写真实字节，不用 mock）

    /** 把 int 数组变成字节数组（夹具用；⚠ 值都写在用例里，不是随机数）。 */
    private fun hex(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /**
     * **头帧**：cmd = REQUEST(3)、dataType = SLEEP(6)、`totalPages = 2`、声明载荷 **48** 字节。
     *
     * ```
     * [0]=00 [1]=01 [2]=02 [3]=00 [4]=03 [5]=06 [6]=00 [7]=00
     * [8]=30 [9]=00            ← 载荷总长 48（u16 LE）
     * [10..19]=01..0A          ← 载荷第 1 段
     * ```
     */
    private val sleepHead = hex(
        0x00, 0x01, 0x02, 0x00, 0x03, 0x06, 0x00, 0x00,
        0x30, 0x00,
        0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A,
    )

    /** **续帧 1**：seq = 1，19 字节载荷 `0x0B..0x1D`。 */
    private val cont1 = hex(
        0x01,
        0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x12, 0x13,
        0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x1B, 0x1C, 0x1D,
    )

    /** **续帧 2**：seq = 2，19 字节载荷 `0x1E..0x30`。 */
    private val cont2 = hex(
        0x02,
        0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26,
        0x27, 0x28, 0x29, 0x2A, 0x2B, 0x2C, 0x2D, 0x2E, 0x2F, 0x30,
    )

    // ------------------------------------------------------------------ ① 组帧

    @Test
    fun `载荷十字节以内只出头帧`() {
        // ⚠⚠ **反向验证点**：把「≤10 字节不出续帧」改成「也算一页」⇒ 这里会变成 2 帧 ⇒ **本用例必红**
        val payload = ByteArray(10) { it.toByte() }
        val frames = LuckRingFrameCodec.encode(LuckRingCmd.SEND, LuckRingDataType.TIME, payload)

        assertEquals(1, frames.size)
        val head = frames[0]
        assertEquals(20, head.size)
        assertEquals(0, head[0].toInt() and 0xFF) // 头帧标记
        assertEquals(1, head[1].toInt() and 0xFF) // devType = PID_618
        assertEquals(0, head[2].toInt() and 0xFF) // totalPages = 0
        assertEquals(0, head[3].toInt() and 0xFF) // N 恒 0
        assertEquals(LuckRingCmd.SEND.code, head[4].toInt() and 0xFF)
        assertEquals(LuckRingDataType.TIME.code, head[5].toInt() and 0xFF)
        assertEquals(0, head[6].toInt() and 0xFF)
        assertEquals(0, head[7].toInt() and 0xFF)
        assertEquals(10, head[8].toInt() and 0xFF) // 载荷总长低字节
        assertEquals(0, head[9].toInt() and 0xFF) // 载荷总长高字节
        assertArrayEquals(payload, head.copyOfRange(10, 20))
    }

    @Test
    fun `载荷十一字节出一个续帧`() {
        // ⚠⚠ **反向验证点**：页数算错（写成 2 页）⇒ 这里会变成 3 帧 ⇒ **本用例必红**
        val payload = ByteArray(11) { it.toByte() }
        val frames = LuckRingFrameCodec.encode(LuckRingCmd.SEND, LuckRingDataType.TIME, payload)

        assertEquals(2, frames.size)
        assertEquals(1, frames[0][2].toInt() and 0xFF) // totalPages = 1
        assertEquals(11, frames[0][8].toInt() and 0xFF) // 载荷总长 = 11
        val cont = frames[1]
        assertEquals(1, cont[0].toInt() and 0xFF) // 续帧序号 = 1
        // ⚠ 续帧的载荷 = 原载荷的第 11 个字节（源偏移 10 + (1-1)*19）
        assertEquals(payload[10], cont[1])
        assertEquals(0, cont[2].toInt() and 0xFF)
    }

    @Test
    fun `空载荷只出头帧且总长为零`() {
        val frames = LuckRingFrameCodec.encode(LuckRingCmd.REQUEST, LuckRingDataType.SLEEP, ByteArray(0))

        assertEquals(1, frames.size)
        assertEquals(0, frames[0][2].toInt() and 0xFF)
        assertEquals(0, frames[0][8].toInt() and 0xFF)
        assertEquals(0, frames[0][9].toInt() and 0xFF)
    }

    @Test
    fun `四十八字节载荷切成一头两续`() {
        // 10 + 19 + 19 = 48 ⇒ ceil((48-10)/19) = 2 页
        val payload = ByteArray(48) { it.toByte() }
        val frames = LuckRingFrameCodec.encode(LuckRingCmd.SEND, LuckRingDataType.MIX_INFO, payload)

        assertEquals(3, frames.size)
        assertEquals(2, frames[0][2].toInt() and 0xFF)
        assertEquals(1, frames[1][0].toInt() and 0xFF)
        assertEquals(2, frames[2][0].toInt() and 0xFF)
        assertEquals(payload[10], frames[1][1])
        assertEquals(payload[29], frames[2][1])
    }

    @Test
    fun `页数超过上限抛异常而不是截断`() {
        // 10 + 255*19 = 4855 是上限；4856 ⇒ 256 页
        val payload = ByteArray(4856)
        // ⚠⚠ **反向验证点**：改成写 0xFF 截断 ⇒ **本用例必红**（红线：截断 = 静默丢数据）
        assertThrows(IllegalArgumentException::class.java) {
            LuckRingFrameCodec.encode(LuckRingCmd.SEND, LuckRingDataType.MIX_INFO, payload)
        }
    }

    @Test
    fun `ack 帧的命令号是四且载荷是应答码`() {
        val frames = LuckRingFrameCodec.encodeAck(LuckRingDataType.SLEEP, LuckRingAck.SUCCESS)

        assertEquals(1, frames.size)
        val head = frames[0]
        assertEquals(LuckRingCmd.ACK.code, head[4].toInt() and 0xFF)
        assertEquals(LuckRingDataType.SLEEP.code, head[5].toInt() and 0xFF)
        assertEquals(1, head[8].toInt() and 0xFF) // 载荷长 1
        assertEquals(LuckRingAck.SUCCESS, head[10].toInt() and 0xFF)
    }

    // ------------------------------------------------------------------ ② 拆帧

    @Test
    fun `拆头帧拿到元信息`() {
        val sub = requireNotNull(LuckRingFrameCodec.decodeSubFrame(sleepHead))

        assertTrue(sub.isHead)
        assertEquals(1, sub.devType)
        assertEquals(2, sub.totalPages)
        assertEquals(0, sub.n)
        assertEquals(LuckRingCmd.REQUEST, sub.cmd)
        assertEquals(LuckRingDataType.SLEEP, sub.dataType)
        assertEquals(48, sub.payloadLength)
        assertEquals(10, sub.payloadPart.size)
    }

    @Test
    fun `拆续帧拿不到命令号因为那两个字节是载荷`() {
        val sub = requireNotNull(LuckRingFrameCodec.decodeSubFrame(cont1))

        assertEquals(false, sub.isHead)
        assertEquals(1, sub.seq)
        // ⚠⚠ 续帧的 byte1..19 **全是载荷** ⇒ byte4/byte5 不是 cmd/dataType
        assertNull(sub.cmd)
        assertNull(sub.dataType)
        assertEquals(19, sub.payloadPart.size)
    }

    @Test
    fun `未知命令号返回空但不抛异常`() {
        // ⚠⚠ **反向验证点**：改成抛异常 ⇒ **本用例必红**
        val frame = sleepHead.copyOf()
        frame[4] = 0x05 // 未知 cmd

        val sub = requireNotNull(LuckRingFrameCodec.decodeSubFrame(frame))
        assertNull(sub.cmd)
        assertEquals(0x05, sub.rawCmd) // ⚠ 原值要保留
    }

    @Test
    fun `未知业务命令号返回空但不抛异常`() {
        // ⚠⚠ **反向验证点**：改成抛异常 ⇒ **本用例必红**
        val frame = sleepHead.copyOf()
        frame[5] = 0xEE.toByte() // 未知 dataType

        val sub = requireNotNull(LuckRingFrameCodec.decodeSubFrame(frame))
        assertNull(sub.dataType)
        assertEquals(0xEE, sub.rawDataType)
    }

    @Test
    fun `命令号只看低四位`() {
        val frame = sleepHead.copyOf()
        frame[4] = 0x11 // 0b10001 ⇒ 低 4 位 = 1 = SEND

        val sub = requireNotNull(LuckRingFrameCodec.decodeSubFrame(frame))
        // ⚠⚠ **反向验证点**：改成取全字节 ⇒ 这里会变成 null ⇒ **本用例必红**
        assertEquals(LuckRingCmd.SEND, sub.cmd)
    }

    @Test
    fun `帧长不足二十字节返回空`() {
        // ⚠⚠ **反向验证点**：改成抛异常 ⇒ **本用例必红**
        assertNull(LuckRingFrameCodec.decodeSubFrame(ByteArray(19)))
        assertNull(LuckRingFrameCodec.decodeSubFrame(ByteArray(0)))
    }

    // ------------------------------------------------------------------ ③ 重组

    @Test
    fun `头帧之后还没收全`() {
        val reassembler = LuckRingReassembler()
        val result = reassembler.accept(sleepHead)

        assertEquals(LuckRingReassembly.Pending, result)
        assertTrue(reassembler.hasPendingMessage())
    }

    @Test
    fun `两页续帧收齐后还原出完整载荷`() {
        val reassembler = LuckRingReassembler()
        reassembler.accept(sleepHead)
        reassembler.accept(cont1)
        val result = reassembler.accept(cont2)

        val complete = result as LuckRingReassembly.Complete
        assertEquals(48, complete.message.payload.size)
        // ⚠⚠ 载荷必须与手写夹具 0x01..0x30 **逐字节一致**
        val expected = ByteArray(48) { (it + 1).toByte() }
        assertArrayEquals(expected, complete.message.payload)
        assertEquals(LuckRingCmd.REQUEST, complete.message.cmd)
        assertEquals(LuckRingDataType.SLEEP, complete.message.dataType)
        assertEquals(1, complete.message.devType)
    }

    @Test
    fun `续帧跳号导致重组失败但不抛异常`() {
        // ⚠⚠ **反向验证点**：容忍跳号 / 抛异常 ⇒ **本用例必红**
        val reassembler = LuckRingReassembler()
        reassembler.accept(sleepHead)
        val result = reassembler.accept(cont2) // ⚠ 跳过了 seq = 1

        val failed = result as LuckRingReassembly.Failed
        assertEquals(LuckRingReassemblyFailure.SEQUENCE_GAP, failed.reason)
        // ⚠ 失败后当前消息作废 ⇒ 不再持有半截消息
        assertEquals(false, reassembler.hasPendingMessage())
    }

    @Test
    fun `没有头帧时收到续帧判失败`() {
        val reassembler = LuckRingReassembler()
        val result = reassembler.accept(cont1)

        val failed = result as LuckRingReassembly.Failed
        assertEquals(LuckRingReassemblyFailure.UNEXPECTED_CONTINUATION, failed.reason)
    }

    @Test
    fun `帧长不足判失败`() {
        val reassembler = LuckRingReassembler()
        val result = reassembler.accept(ByteArray(19))

        val failed = result as LuckRingReassembly.Failed
        assertEquals(LuckRingReassemblyFailure.SHORT_FRAME, failed.reason)
    }

    @Test
    fun `头帧声明总长为零时载荷为空`() {
        val head = hex(
            0x00, 0x01, 0x00, 0x00, 0x03, 0x06, 0x00, 0x00,
            0x00, 0x00,
            0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99, 0xAA,
        )
        val reassembler = LuckRingReassembler()
        val result = reassembler.accept(head)

        val complete = result as LuckRingReassembly.Complete
        // ⚠⚠ **反向验证点**：把头帧那 10 字节也塞进载荷 ⇒ 这里会变成 10 ⇒ **本用例必红**
        assertEquals(0, complete.message.payload.size)
    }

    @Test
    fun `重组完成后能继续收下一条消息`() {
        val reassembler = LuckRingReassembler()
        reassembler.accept(sleepHead)
        reassembler.accept(cont1)
        reassembler.accept(cont2)
        // ⚠ 状态必须复位 ⇒ 下一条消息能从头开始
        assertEquals(false, reassembler.hasPendingMessage())

        val head2 = hex(
            0x00, 0x01, 0x00, 0x00, 0x01, 0x03, 0x00, 0x00,
            0x01, 0x00,
            0x7F, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        )
        val result = reassembler.accept(head2)
        val complete = result as LuckRingReassembly.Complete
        assertEquals(1, complete.message.payload.size)
        assertEquals(0x7F, complete.message.payload[0].toInt() and 0xFF)
    }

    @Test
    fun `组出来的帧能原样重组回去`() {
        val payload = ByteArray(48) { (it * 3).toByte() }
        val frames = LuckRingFrameCodec.encode(LuckRingCmd.SEND, LuckRingDataType.MIX_INFO, payload)

        val reassembler = LuckRingReassembler()
        var last: LuckRingReassembly? = null
        frames.forEach { last = reassembler.accept(it) }

        val complete = last as LuckRingReassembly.Complete
        // ⚠⚠ **反向验证点**：重组时截断 / 补零 ⇒ 这里会不等 ⇒ **本用例必红**
        assertArrayEquals(payload, complete.message.payload)
    }

    @Test
    fun `页数计算与原厂规则一致`() {
        // 依据 transport-evidence.md §3.3：len <= 10 → 0；否则 ceil((len-10)/19)
        assertEquals(0, LuckRingFrameCodec.pageCountOf(0))
        assertEquals(0, LuckRingFrameCodec.pageCountOf(10))
        assertEquals(1, LuckRingFrameCodec.pageCountOf(11))
        assertEquals(1, LuckRingFrameCodec.pageCountOf(29))
        assertEquals(2, LuckRingFrameCodec.pageCountOf(30))
        assertEquals(2, LuckRingFrameCodec.pageCountOf(48))
        assertEquals(3, LuckRingFrameCodec.pageCountOf(49))
    }

    @Test
    fun `解码入口不会因为坏帧崩掉`() {
        // ⚠ 批量喂各种坏帧 ⇒ 一个都不能抛异常
        val bad = listOf(
            ByteArray(0),
            ByteArray(19),
            ByteArray(20),
            sleepHead.copyOf().also { it[4] = 0x0F },
            sleepHead.copyOf().also { it[5] = 0xFF.toByte() },
        )
        bad.forEach { frame ->
            val reassembler = LuckRingReassembler()
            val result = reassembler.accept(frame)
            assertNotNull(result)
        }
    }
}
