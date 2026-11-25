package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * **service 10（维护 / 文件传输）的文件传输** —— 载荷字节 / 回包解析 / 分片重组 / 错误码。
 *
 * ## ⭐ 这条测试要钉死的红线
 *
 * 1. **载荷逐字节对齐**（官方反编译给的形状 ⇒ 不能自己发明）；
 * 2. **分片重组**要扛得住**乱序 / 缺片 / 重复 / 冲突**；
 * 3. ⚠⚠ **绝不声明睡眠能力** —— 还没拿到**解析出来的**数据 ⇒ 声明就是谎报（PRD 红线）。
 *
 * ## ⚠ 单测只测「纯逻辑」
 *
 * 载荷构造 / 回包解析 / 分片重组**全是纯函数** ⇒ JVM 单测即可；
 * 会话那一层用**假通道**（真加密帧端到端）⇒ 测的是「真发出去的那一帧」。
 */
class HuaweiFileTransferTest {

    // ------------------------------------------------------------------ ① 载荷字节

    @Test
    fun `0x0A01 的载荷是 文件类型 两字节大端 且不带时间区间`() {
        val payload = HuaweiFileTransfer.getFilePayload(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        // ⚠ `0F 02 00 0E` = TLV(tag=0x0F, len=2, 文件类型=14 大端)
        assertArrayEquals(hex("0f02000e"), payload)
        // ⚠⚠ **不带时间区间** ⇒ 载荷只有 4 字节（官方那一对区间变量是**可选**的）
        assertEquals(4, payload.size)
        // 文件类型 15 也是两字节大端
        assertArrayEquals(hex("0f02000f"), HuaweiFileTransfer.getFilePayload(15))
    }

    @Test
    fun `0x0A02 的载荷默认是睡眠变体的 06 01 01`() {
        // ⚠⚠ **官方睡眠路径**（`DetailSleepUtil` = `mpu.java:599`）：
        //   `ego.e(6) + ego.e(1) + ego.e(1)` ⇒ **`06 01 01`**（**一个** TLV）
        assertArrayEquals(hex("060101"), HuaweiFileTransfer.transferParamPayload())
        // ⚠⚠ **反向断言**：**不是** DFX 故障包路径那两个 TLV（上一版取错了路径）
        assertFalse(HuaweiFileTransfer.transferParamPayload().contentEquals(hex("060102070103")))
        // ⚠ 三个官方变体**都**可注入（探针 P1 / P2 / P7 各发一种）
        assertArrayEquals(
            hex("060101"),
            HuaweiFileTransfer.transferParamPayload(HuaweiFileTransfer.HuaweiTransferParamVariant.SLEEP),
        )
        assertArrayEquals(
            hex("060102070103"),
            HuaweiFileTransfer.transferParamPayload(HuaweiFileTransfer.HuaweiTransferParamVariant.DFX),
        )
        assertArrayEquals(
            ByteArray(0),
            HuaweiFileTransfer.transferParamPayload(HuaweiFileTransfer.HuaweiTransferParamVariant.EMPTY),
        )
        // ⚠ DFX 形态的两个值**仍然可注入**（真机回 100006 时一个一个换）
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
    }

    @Test
    fun `0x0A03 的文件名默认是原始字节 官方口径`() {
        // ⚠⚠ **官方口径**（`muw.java:252-258`）：整条载荷先拼 hex 串、最后 `ego.a(str)`
        //   转回**原始字节** ⇒ `sleep_state.bin` ⇒ **15 个原始字节**，长度字段 `0x0F` = 15
        val payload = HuaweiFileTransfer.fileInfoPayload(HuaweiFileTransfer.FILE_NAME_SLEEP_STATE)

        assertArrayEquals(hex("010f") + "sleep_state.bin".toByteArray(Charsets.UTF_8), payload)
        assertEquals(2 + 15, payload.size)
        // ⚠⚠ **TLV 自洽**：长度字段 == 值的字节数 ⇒ `HuaweiTlvCodec` 能直接解
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(payload))
        assertEquals(1, tlvs.size)
        assertEquals(0x01, tlvs[0].tag)
        assertArrayEquals("sleep_state.bin".toByteArray(Charsets.UTF_8), tlvs[0].value)
        // ⚠ **HEX 变体完整保留**（= 本仓上一版；探针 P6 要发）⇒ 值是 30 个 hex 字符
        val hexVariant = HuaweiFileTransfer.fileInfoPayload(
            HuaweiFileTransfer.FILE_NAME_SLEEP_STATE,
            HuaweiFileTransfer.HuaweiFileNameEncoding.HEX,
        )
        assertArrayEquals(
            hex("010f") + "736C6565705F73746174652E62696E".toByteArray(Charsets.US_ASCII),
            hexVariant,
        )
        assertEquals(2 + 30, hexVariant.size)
        // ⚠ hex 串本身（工具函数）不变 —— ⚠ **大写**（官方 `ego.c(String)` = 大写 hex）
        assertEquals(
            "736C6565705F73746174652E62696E",
            HuaweiFileTransfer.encodeFileNameHex("sleep_state.bin"),
        )
    }

    @Test
    fun `文件名 hex 串是大写 官方 ego c String 是大写`() {
        // ⚠⚠ 官方 `ego.java:125-143`：`ego.c(String)` = UTF-8 字符串 → **大写** hex 串
        //   （`ego.a(byte[])` = 字节 → **大写** hex 串）
        // ⇒ ⇒ 探针里那个 HEX 变体按**大写**发（才和官方中间产物一致）
        assertEquals(
            "736C6565705F73746174652E62696E",
            HuaweiFileTransfer.encodeFileNameHex("sleep_state.bin"),
        )
        // ⚠⚠ **反向断言**：**不是**小写
        assertFalse(
            HuaweiFileTransfer.encodeFileNameHex("sleep_state.bin")
                .contains("736c6565705f73746174652e62696e"),
        )
        // ⚠ **不影响 RAW**（默认官方口径：载荷里是**原始字节** ⇒ 大小写根本不存在）
        assertArrayEquals(
            hex("010f") + "sleep_state.bin".toByteArray(Charsets.UTF_8),
            HuaweiFileTransfer.fileInfoPayload(HuaweiFileTransfer.FILE_NAME_SLEEP_STATE),
        )
    }

    @Test
    fun `ego e int 是变长的 类型 14 只有 1 字节`() {
        // ⚠⚠ 官方 `ego.java:12-25`：`ego.e(int)` = **变长**（整字节、去前导 0）
        assertArrayEquals(hex("0e"), HuaweiFileTransfer.egoEBytes(14))
        assertArrayEquals(hex("0f"), HuaweiFileTransfer.egoEBytes(15))
        assertArrayEquals(hex("00"), HuaweiFileTransfer.egoEBytes(0))
        assertArrayEquals(hex("ff"), HuaweiFileTransfer.egoEBytes(255))
        // ⚠ 类型 ≥ 256 ⇒ **2 字节**（⇒ 那时 `0F 02 00 0E` 才自洽）
        assertArrayEquals(hex("0100"), HuaweiFileTransfer.egoEBytes(256))
        // ⚠⚠ **反向断言**：**不是**定长 2 字节大端（那是 `ego.a(int)`）
        assertFalse(HuaweiFileTransfer.egoEBytes(14).contentEquals(hex("000e")))
        // ⚠ 一字节宽度下，类型 TLV = **`0F 02 0E`**（3 字节）
        assertArrayEquals(
            hex("0f020e"),
            HuaweiFileTransfer.getFilePayload(14, fileTypeBytes = 1),
        )
    }

    @Test
    fun `0x2C01 的五个变体载荷逐字节对得上`() {
        val fileName = HuaweiFileTransfer.FILE_NAME_SLEEP_STATE
        val rawName = "sleep_state.bin".toByteArray(Charsets.UTF_8)

        // ⚠ ① 空载荷
        assertArrayEquals(ByteArray(0), HuaweiFileTransfer.commonFilePayloadEmpty())
        // ⚠ ② 只带文件类型（`0F 02 0E` ⇒ **1 字节**类型）
        assertArrayEquals(hex("0f020e"), HuaweiFileTransfer.commonFilePayloadWithType(14))
        // ⚠ ③ 只带文件名（`01 0F` + **原始字节**）
        assertArrayEquals(hex("010f") + rawName, HuaweiFileTransfer.commonFilePayloadWithFileName(fileName))
        // ⚠ ④ 文件类型 + 文件名
        assertArrayEquals(
            hex("0f020e") + hex("010f") + rawName,
            HuaweiFileTransfer.commonFilePayloadWithTypeAndFileName(14, fileName),
        )
        // ⚠ ⑤ 官方 legacy 形状（`myo.java:694-723`：文件名在前 + `02 01 <type>`）
        assertArrayEquals(
            hex("010f") + rawName + hex("02010e"),
            HuaweiFileTransfer.commonFilePayloadLegacy(fileName, 14),
        )
        // ⚠⚠ **反向断言**：legacy 那条的**类型 TLV 标签是 `0x02`**（不是 `0x0F`）
        assertFalse(
            HuaweiFileTransfer.commonFilePayloadLegacy(fileName, 14)
                .contentEquals(hex("010f") + rawName + hex("0f020e")),
        )
        // ⚠ 命令字 = **service 44** / command 1
        assertEquals(44, HuaweiFileTransfer.SERVICE_ID_COMMON_FILE)
        assertEquals(0x2C01, HuaweiFileTransfer.COMMAND_COMMON_FILE_GET)
    }

    @Test
    fun `0x0A01 睡眠形态的区间载荷是 17 字节`() {
        val payload = HuaweiFileTransfer.getFilePayloadWithTimeRangeSleep(0x01020304, 0x05060708)

        // ⚠⚠ 官方 `muc.java:233-248`（`muc.a` ← `mub.java:374` 的 `type==2`）
        assertEquals(17, payload.size)
        assertArrayEquals(hex("020101830c040401020304050405060708"), payload)
        // ⚠⚠ **反向断言**：**不是** PeriodRRI 那条（`muc.d`）
        assertFalse(payload.contentEquals(hex("0201048f0c100401020304110405060708")))
        assertFalse(
            HuaweiFileTransfer.getFilePayloadWithTimeRange(0x01020304, 0x05060708)
                .contentEquals(payload),
        )
    }

    @Test
    fun `0x0A04 的载荷按协议版本决定带不带 offset 与 len`() {
        val fileName = HuaweiFileTransfer.FILE_NAME_SLEEP_DATA

        // ① 版本串为 null ⇒ **带** offset / len（官方 `muw.java:310-312`）
        val noVersion = HuaweiFileTransfer.blockRequestPayload(
            fileName = fileName,
            offset = 4096L,
            length = 1024,
            protocolVersion = null,
        )
        val noVersionTlvs = parseBlockRequest(noVersion)
        assertEquals(2, noVersionTlvs.size)
        assertEquals(0x02, noVersionTlvs[0].tag)
        assertArrayEquals(hex("00001000"), noVersionTlvs[0].value)
        assertEquals(0x03, noVersionTlvs[1].tag)
        assertArrayEquals(hex("00000400"), noVersionTlvs[1].value)

        // ② 版本串**不含 "AW"** ⇒ **带** offset / len（官方 `muw.java:306-309`）
        val otherVersion = HuaweiFileTransfer.blockRequestPayload(
            fileName = fileName,
            offset = 4096L,
            length = 1024,
            protocolVersion = "1.0",
        )
        assertArrayEquals(noVersion, otherVersion)

        // ③ 版本串**含 "AW"** ⇒ **不带** offset / len（官方 `muw.java:305-308`）
        val awVersion = HuaweiFileTransfer.blockRequestPayload(
            fileName = fileName,
            offset = 4096L,
            length = 1024,
            protocolVersion = "AW70",
        )
        assertArrayEquals(HuaweiFileTransfer.fileInfoPayload(fileName), awVersion)
        // ⚠⚠ **反向断言**：AW 分支下**没有** offset / len 那两个 TLV
        assertFalse(awVersion.contentEquals(noVersion))
        // ⚠ **官方口径**（RAW）：文件名是**原始字节** ⇒ 载荷 = `01 <len>` + 文件名
        assertEquals(2 + fileName.length, awVersion.size)
        assertTrue(parseBlockRequest(awVersion).isEmpty())
        // ⚠ 判读规则本身
        assertTrue(HuaweiFileTransfer.shouldIncludeOffsetAndLength(null))
        assertTrue(HuaweiFileTransfer.shouldIncludeOffsetAndLength("1.0"))
        assertFalse(HuaweiFileTransfer.shouldIncludeOffsetAndLength("AW70"))
        assertFalse(HuaweiFileTransfer.shouldIncludeOffsetAndLength("XAW"))
    }

    @Test
    fun `0x0A06 的载荷是 01 01 01`() {
        assertArrayEquals(hex("010101"), HuaweiFileTransfer.transferEndPayload())
    }

    @Test
    fun `文件类型到文件名的映射只认睡眠那两个`() {
        assertEquals("sleep_state.bin", HuaweiFileTransfer.fileNameOf(14))
        assertEquals("sleep_data.bin", HuaweiFileTransfer.fileNameOf(15))
        // ⚠ 未知类型 ⇒ **null**（调用方据此**整个不发**，不编文件名）
        assertNull(HuaweiFileTransfer.fileNameOf(99))
    }

    // ------------------------------------------------------------------ ② 回包解析

    @Test
    fun `0x0A02 的回包能解出传输参数`() {
        val params = requireNotNull(HuaweiFileTransfer.parseTransferParams(paramsResponse()))

        assertEquals("1.0", params.protocolVersion)
        assertEquals(true, params.resumeSupported)
        // ⚠⚠ **标签 ↔ 字段**（官方 `nbs.java:188-211` + `muw.java:215-243`）：
        //   `0x03` = 单元大小、`0x04` = 最大申请大小、`0x05` = 等待超时
        assertEquals(1024, params.unitSize)
        assertEquals(2048, params.maxApplySize)
        assertEquals(30000L, params.waitTimeoutMs)
    }

    @Test
    fun `最大申请大小为 0 时按官方的 732 算`() {
        // ⚠⚠ 官方 `muw.java:223-227`：`if (iC == 0) { this.y = 732; }`
        val params = requireNotNull(
            HuaweiFileTransfer.parseTransferParams(
                HuaweiTlvCodec.build(
                    listOf(
                        HuaweiTlv(0x01, "1.0".toByteArray(Charsets.UTF_8)),
                        HuaweiTlv(0x04, hex("00000000")),
                    ),
                ),
            ),
        )

        assertEquals(732, params.maxApplySize)
        // ⚠ **回包里根本没有这个 TLV**（读出来也是 0）⇒ 同样按 732
        val missing = requireNotNull(
            HuaweiFileTransfer.parseTransferParams(
                HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, "1.0".toByteArray(Charsets.UTF_8)))),
            ),
        )
        assertEquals(732, missing.maxApplySize)
    }

    @Test
    fun `0x0A03 的回包能解出总大小与 CRC`() {
        val info = requireNotNull(HuaweiFileTransfer.parseFileInfo(fileInfoResponse(size = 123456L, crc = 0x12345678L)))

        // ⭐ **size > 0 就是「表里有睡眠文件」的铁证**
        assertEquals(123456L, info.totalSize)
        assertEquals(0x12345678L, info.crc)
    }

    @Test
    fun `0x0A04 的 ack 能解出错误码与偏移`() {
        val ack = requireNotNull(HuaweiFileTransfer.parseBlockAck(hex("000186a000001000")))

        assertEquals(100000, ack.errorCode)
        assertEquals(4096L, ack.applyOffset)
        // ⚠ 只有 4 字节 ⇒ 只有错误码（偏移没有）
        val short = requireNotNull(HuaweiFileTransfer.parseBlockAck(hex("000186a0")))
        assertEquals(100000, short.errorCode)
        assertNull(short.applyOffset)
    }

    @Test
    fun `错误码 100000 是成功 其余都不是 且都有中文说明`() {
        assertTrue(HuaweiFileTransfer.isSuccess(HuaweiFileTransfer.ERROR_SUCCESS))
        assertFalse(HuaweiFileTransfer.isSuccess(HuaweiFileTransfer.ERROR_BAD_PARAM))
        assertEquals("参数错误", HuaweiFileTransfer.describeErrorCode(100006))
        assertEquals("不支持", HuaweiFileTransfer.describeErrorCode(100002))
        assertEquals("无权限", HuaweiFileTransfer.describeErrorCode(100003))
        assertEquals("系统忙", HuaweiFileTransfer.describeErrorCode(100004))
        assertEquals("格式错误", HuaweiFileTransfer.describeErrorCode(100005))
        assertEquals("内存错误", HuaweiFileTransfer.describeErrorCode(100007))
        assertEquals("超时", HuaweiFileTransfer.describeErrorCode(100008))
        // ⚠ 未知码 ⇒ 「未知错误码」（不编）
        assertEquals("未知错误码", HuaweiFileTransfer.describeErrorCode(123456))
    }

    @Test
    fun `0x0A05 的分片能解出序号与数据`() {
        val chunk = requireNotNull(HuaweiFileTransfer.parseChunk(hex("03aabbcc")))

        assertEquals(3, chunk.index)
        assertArrayEquals(hex("aabbcc"), chunk.data)
        // ⚠ 空载荷 ⇒ null
        assertNull(HuaweiFileTransfer.parseChunk(ByteArray(0)))
    }

    @Test
    fun `0x0A05 两种布局都扛得住且不会崩`() {
        // ⚠⚠ 官方 `nbs.java:306-315`：`index` 在**第 3 个字节**（前面有 2 个字节的头）
        //   ⇒ ⇒ **两种布局都得能解**（我们这层剥没剥帧头 ⇒ 靠真机日志定死）
        // ① 带头：`0a05` + index + 数据
        val withHeader = requireNotNull(HuaweiFileTransfer.parseChunk(hex("0a05") + hex("07") + hex("aabb")))
        assertEquals(7, withHeader.index)
        assertArrayEquals(hex("aabb"), withHeader.data)
        // ② 不带头：index + 数据
        val withoutHeader = requireNotNull(HuaweiFileTransfer.parseChunk(hex("07aabb")))
        assertEquals(7, withoutHeader.index)
        assertArrayEquals(hex("aabb"), withoutHeader.data)
        // ⚠ **给了期望长度**时按长度交叉校验（`N + 1` = 不带头；`N + 3` = 带头）
        assertEquals(
            7,
            requireNotNull(
                HuaweiFileTransfer.parseChunk(
                    hex("0a05") + hex("07") + hex("aabb"),
                    expectedDataLength = 2,
                ),
            ).index,
        )
        assertEquals(
            7,
            requireNotNull(HuaweiFileTransfer.parseChunk(hex("07aabb"), expectedDataLength = 2)).index,
        )
        // ⚠⚠ **首字节看起来不像 index 也不能崩**（只解出「看着最像」的那份）
        val weird = requireNotNull(HuaweiFileTransfer.parseChunk(hex("ff00")))
        assertEquals(0xFF, weird.index)
        // ⚠ 只有一个字节 ⇒ 只有 index、没有数据 ⇒ **不崩**（官方 `nbs.java:308` 也认这种）
        val onlyIndex = requireNotNull(HuaweiFileTransfer.parseChunk(hex("0a")))
        assertEquals(0x0A, onlyIndex.index)
        assertEquals(0, onlyIndex.data.size)
        // ⚠ 两个字节 ⇒ 判读不出来 ⇒ **不崩**（index + 1 字节数据）
        assertNotNull(HuaweiFileTransfer.parseChunk(hex("0a05")))
    }

    // ------------------------------------------------------------------ ③ 分片重组

    @Test
    fun `分片乱序也能拼回原文件`() {
        val assembler = HuaweiChunkAssembler()

        assertTrue(assembler.accept(HuaweiFileChunk(2, byteArrayOf(5, 6))))
        assertTrue(assembler.accept(HuaweiFileChunk(0, byteArrayOf(1, 2))))
        assertTrue(assembler.accept(HuaweiFileChunk(1, byteArrayOf(3, 4))))

        // ⚠ **按 index 升序拼接**（不是到达顺序）
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), assembler.assemble())
        assertEquals(6, assembler.receivedBytes)
        assertTrue(assembler.isContiguous())
        assertTrue(assembler.missingIndexes(3).isEmpty())
    }

    @Test
    fun `缺片会被如实记账`() {
        val assembler = HuaweiChunkAssembler()

        assembler.accept(HuaweiFileChunk(0, byteArrayOf(1, 2)))
        assembler.accept(HuaweiFileChunk(2, byteArrayOf(5, 6)))

        // ⚠ 缺第 1 片 ⇒ **如实记账**（不假装完整）
        assertEquals(listOf(1), assembler.missingIndexes(3))
        assertFalse(assembler.isContiguous())
        assertEquals(4, assembler.receivedBytes)
    }

    @Test
    fun `重复片会被丢弃并计数`() {
        val assembler = HuaweiChunkAssembler()

        assertTrue(assembler.accept(HuaweiFileChunk(0, byteArrayOf(1, 2))))
        // ⚠ **内容一样**的重复片 ⇒ 丢弃（不重复拼）
        assertFalse(assembler.accept(HuaweiFileChunk(0, byteArrayOf(1, 2))))
        assertEquals(1, assembler.duplicateCount)
        assertEquals(0, assembler.conflictCount)
        assertEquals(2, assembler.receivedBytes)
    }

    @Test
    fun `冲突片不覆盖先到的那片`() {
        val assembler = HuaweiChunkAssembler()

        assembler.accept(HuaweiFileChunk(0, byteArrayOf(1, 2)))
        // ⚠ **内容不同**的同序号片 ⇒ 冲突计数（**保留先到的那片** ⇒ 宁可留缺口也不乱序）
        assertFalse(assembler.accept(HuaweiFileChunk(0, byteArrayOf(9, 9))))
        assertEquals(0, assembler.duplicateCount)
        assertEquals(1, assembler.conflictCount)
        assertArrayEquals(byteArrayOf(1, 2), assembler.assemble())
    }

    // ------------------------------------------------------------------ ④ 新 / 老协议判读

    @Test
    fun `isSupportCoreSleepNewFile 按 bit1 判读`() {
        // ⚠ `0x0131` 回包：TLV `0x02` 的值 = 位标志 ⇒ **bit1** 置位 = 新协议
        val newFile = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x02, byteArrayOf(0x02))),
        )
        assertEquals(true, HuaweiFileTransfer.parseCoreSleepNewFileSupport(newFile))

        // ⚠ bit1 没置位 ⇒ 老协议
        val oldFile = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x02, byteArrayOf(0x01))),
        )
        assertEquals(false, HuaweiFileTransfer.parseCoreSleepNewFileSupport(oldFile))
    }

    @Test
    fun `判不出新协议时如实返回 null`() {
        // ⚠ 没有 TLV `0x02` ⇒ **null**（不猜）
        assertNull(HuaweiFileTransfer.parseCoreSleepNewFileSupport(ByteArray(0)))
        assertNull(
            HuaweiFileTransfer.parseCoreSleepNewFileSupport(
                HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x02)))),
            ),
        )
        // ⚠ 会话没跑过关联收尾 ⇒ 也是 null
        val session = huaweiTestSession(SleepFileChannel(ByteArray(8)))
        assertNull(session.coreSleepNewFileSupport())
    }

    // ------------------------------------------------------------------ ⑤ 会话端到端

    @Test
    fun `会话能把整个文件取回来且字节数与表侧一致`() = runTest {
        val fileBytes = ByteArray(3000) { (it % 251).toByte() }
        val channel = SleepFileChannel(fileBytes, chunkSize = 1024)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val result = session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        // ⭐ 判据 ②：拼包字节数 == 表侧报的总大小
        assertEquals(fileBytes.size.toLong(), result.expectedSize)
        assertEquals(fileBytes.size, result.bytes.size)
        assertTrue(result.complete)
        assertArrayEquals(fileBytes, result.bytes)
        assertEquals(HuaweiFileTransfer.ERROR_SUCCESS, result.errorCode)
        // ⚠ 时序（**官方睡眠路径**，默认**不发 `0x0A01`**）：0x0A02 → 0x0A03 → 0x0A04 × N → 0x0A06
        //   ⇒ ⚠⚠ **`0x0A02` 必须打头**（官方 `muw.java:198-213`）
        assertEquals(
            listOf(
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
            ),
            channel.requests.map { it.first }.distinct().take(3),
        )
        // ⚠⚠ **默认不发 `0x0A01`**（官方睡眠路径没有它 ⇒ 少发一条表侧不认的命令）
        assertFalse(channel.requests.any { it.first == HuaweiFileTransfer.COMMAND_GET_FILE })
        assertEquals(HuaweiFileTransfer.COMMAND_TRANSFER_END, channel.requests.last().first)
    }

    @Test
    fun `会话发出的 0x0A02 载荷是睡眠变体的 06 01 01`() = runTest {
        val channel = SleepFileChannel(ByteArray(32))
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        val paramRequest = channel.requests
            .first { it.first == HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM }
            .second
        assertArrayEquals(hex("060101"), paramRequest)
        // ⚠⚠ **顺序**：`0x0A02` 必须是**第一条**（官方时序）
        assertEquals(HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM, channel.requests.first().first)
    }

    @Test
    fun `协议版本含 AW 时请求块只带文件名`() = runTest {
        val fileBytes = ByteArray(64) { it.toByte() }
        val channel = SleepFileChannel(fileBytes, chunkSize = 64, protocolVersion = "AW70")
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val result = session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        assertTrue(result.complete)
        assertArrayEquals(fileBytes, result.bytes)
        // ⚠⚠ `0x0A04` 的请求里**只有文件名**（**没有** offset / len 那两个 TLV）
        val blockRequest = channel.requests
            .first { it.first == HuaweiFileTransfer.COMMAND_REQUEST_BLOCK }
            .second
        assertArrayEquals(
            HuaweiFileTransfer.fileInfoPayload(HuaweiFileTransfer.FILE_NAME_SLEEP_STATE),
            blockRequest,
        )
    }

    @Test
    fun `0x0A05 的原始载荷与 0x0A02 的协议版本都打进日志`() = runTest {
        val fileBytes = ByteArray(64) { it.toByte() }
        val channel = SleepFileChannel(fileBytes, chunkSize = 64)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val capture = LogCapture()
        Timber.plant(capture)
        try {
            session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)
        } finally {
            Timber.uproot(capture)
        }

        // ⚠⚠ **0x0A05 的原始载荷必须打出来**（官方说 index 在第 3 个字节 ⇒ 靠日志定死）
        val chunkLine = capture.lines.firstOrNull { it.contains("rx cmd=0a05") }
        assertNotNull("缺少 0x0A05 的回包日志：" + capture.lines.toString(), chunkLine)
        assertTrue(requireNotNull(chunkLine).contains("raw="))
        assertTrue(chunkLine.contains("idx="))
        assertTrue(chunkLine.contains("len="))
        // ⚠⚠ **0x0A02 的协议版本 + 「带不带 offset」一眼可核**
        val paramLine = capture.lines.firstOrNull { it.contains("rx cmd=0a02") }
        assertNotNull("缺少 0x0A02 的回包日志：" + capture.lines.toString(), paramLine)
        assertTrue(requireNotNull(paramLine).contains("proto=1.0"))
        assertTrue(paramLine.contains("带offset=true"))
        // ⚠ **0x0A04 的请求也要打出「带不带 offset」**
        val blockLine = capture.lines.firstOrNull { it.contains("tx cmd=0a04") }
        assertNotNull("缺少 0x0A04 的请求日志：" + capture.lines.toString(), blockLine)
        assertTrue(requireNotNull(blockLine).contains("带offset=true"))
    }

    @Test
    fun `表侧不回包时如实返回空 不编造`() = runTest {
        val channel = SleepFileChannel(ByteArray(64), silent = true)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val result = session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        // ⚠⚠ **一个字节都不许编**
        assertEquals(0, result.bytes.size)
        assertFalse(result.complete)
        assertEquals(0L, result.expectedSize)
        assertNull(result.errorCode)
    }

    @Test
    fun `表侧说没有这个文件时如实返回 size 为 0`() = runTest {
        val channel = SleepFileChannel(ByteArray(0), fileExists = false)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val result = session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_DATA)

        assertEquals(0L, result.expectedSize)
        assertEquals(0, result.bytes.size)
        assertFalse(result.complete)
    }

    @Test
    fun `墙钟预算耗尽时放弃这一轮`() = runTest {
        // ⚠ 墙钟**每次读都跳 10 分钟** ⇒ 第一步就超预算
        val clock = AtomicLong(0L)
        val channel = SleepFileChannel(ByteArray(2048))
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            nowNs = { clock.getAndAdd(600_000_000_000L) },
        )

        val result = session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        assertTrue(result.budgetExceeded)
        assertEquals(0, result.bytes.size)
        assertFalse(result.complete)
    }

    @Test
    fun `预算耗尽时返回已取到的部分`() = runTest {
        val clock = AtomicLong(0L)
        val fileBytes = ByteArray(3000) { (it % 251).toByte() }
        // ⚠ 第一块要完之后**墙钟跳 10 分钟** ⇒ 第二块开始前就放弃
        val channel = SleepFileChannel(
            fileBytes = fileBytes,
            chunkSize = 1024,
            onFrameRead = { command ->
                if (command == HuaweiFileTransfer.COMMAND_FILE_BLOCK) {
                    clock.set(600_000_000_000L)
                }
            },
        )
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            nowNs = { clock.get() },
        )

        val result = session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        assertTrue(result.budgetExceeded)
        // ⚠ **已取到的部分照常保留**（不丢弃、不编造）
        assertEquals(1024, result.bytes.size)
        assertFalse(result.complete)
    }

    @Test
    fun `内层持续成功 ack 也受整轮墙钟预算约束`() = runTest {
        val clock = AtomicLong(0L)
        val channel = SleepFileChannel(
            fileBytes = ByteArray(64),
            floodCommand = HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
            floodPayload = hex("000186a000000000"),
            floodLimit = 100,
            onBlockRequested = { clock.set(900_000_000L) },
            onFrameRead = { command ->
                if (command == HuaweiFileTransfer.COMMAND_REQUEST_BLOCK) {
                    clock.addAndGet(200_000_000L)
                }
            },
        )
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            nowNs = { clock.get() },
        )

        val result = session.fetchFileChunks(
            HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
            totalBudgetMs = 1_000L,
        )

        assertTrue(result.budgetExceeded)
        assertEquals(0, result.bytes.size)
        assertTrue(
            "持续 ACK 应在预算耗尽后及时停止，实际读取 ${channel.readCommands.size} 帧",
            channel.readCommands.count { it == HuaweiFileTransfer.COMMAND_REQUEST_BLOCK } <= 2,
        )
    }

    @Test
    fun `内层噪声帧洪流也受整轮墙钟预算约束`() = runTest {
        val clock = AtomicLong(0L)
        val channel = SleepFileChannel(
            fileBytes = ByteArray(64),
            floodCommand = 0x0101,
            floodPayload = ByteArray(0),
            floodLimit = 100,
            onBlockRequested = { clock.set(900_000_000L) },
            onFrameRead = { clock.addAndGet(200_000_000L) },
        )
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            nowNs = { clock.get() },
        )

        val result = session.fetchFileChunks(
            HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
            totalBudgetMs = 1_000L,
        )

        assertTrue(result.budgetExceeded)
        assertEquals(0, result.bytes.size)
        assertTrue(
            "持续噪声应在预算耗尽后及时停止，实际读取 ${channel.readCommands.size} 帧",
            channel.readCommands.count { it == 0x0101 } <= 2,
        )
    }

    @Test
    fun `未知文件类型不发请求`() = runTest {
        val channel = SleepFileChannel(ByteArray(16))
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val result = session.fetchFileChunks(99)

        // ⚠ **一个请求都不发**（不编文件名 ⇒ 不发必错的请求）
        assertTrue(channel.requests.isEmpty())
        assertEquals(0, result.bytes.size)
        assertNull(result.fileName)
    }

    @Test
    fun `落盘写出的是原始字节`() = runTest {
        val fileBytes = ByteArray(64) { it.toByte() }
        val channel = SleepFileChannel(fileBytes, chunkSize = 64)
        val directory = File(System.getProperty("java.io.tmpdir"), "huawei-file-test-${fileBytes.size}")
        directory.deleteRecursively()
        val session = huaweiTestSession(
            channel,
            deadline = VirtualHuaweiDeadline(),
            fileOutputDir = directory,
        )

        val result = session.fetchFileChunks(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE)

        assertNotNull(result.outputPath)
        val written = File(requireNotNull(result.outputPath))
        assertTrue(written.exists())
        // ⚠⚠ **逐字节一致**（要跟官方 App 的 `CoreSleepLog/sleep_state.bin` 对拍）
        assertArrayEquals(fileBytes, written.readBytes())
        assertEquals("sleep_state.bin", written.name)
        directory.deleteRecursively()
    }

    // ------------------------------------------------------------------ ⑥ 不谎报

    @Test
    fun `拿到文件也绝不声明睡眠能力`() {
        // ⚠⚠ **还没解析出任何睡眠数据** ⇒ 声明 [HealthCapability.SLEEP] 就是谎报（PRD 红线）
        //   ⇒ 官方位图 `10.10` = true（表侧放行）**也不**声明睡眠。
        val mapped = HuaweiCapabilityMap.mapToHealthCapabilities(
            mapOf(
                "1.7" to true,
                "1.8" to true,
                "7.23" to true,
                "7.36" to true,
                HuaweiCapabilityMap.MAINTENANCE_GET_DATA_KEY to true,
            ),
        )

        assertFalse(mapped.contains(HealthCapability.SLEEP))
        // ⚠ 探针位**只**进日志，不进能力表
        assertEquals(
            setOf(
                HealthCapability.DEVICE_INFO,
                HealthCapability.BATTERY,
                HealthCapability.HEART_RATE,
                HealthCapability.SPO2,
            ),
            mapped,
        )
    }

    // ------------------------------------------------------------------ 夹具

    /** `0x0A02` 的响应：协议版本 / 断点续传 / 单元大小 / 最大申请大小 / 等待超时。 */
    private fun paramsResponse(): ByteArray = HuaweiTlvCodec.build(
        listOf(
            HuaweiTlv(0x01, "1.0".toByteArray(Charsets.UTF_8)),
            HuaweiTlv(0x02, byteArrayOf(0x01)),
            // ⚠⚠ 官方标签口径：`0x03` = 单元大小、`0x04` = 最大申请大小、`0x05` = 等待超时
            HuaweiTlv(0x03, hex("00000400")),
            HuaweiTlv(0x04, hex("00000800")),
            HuaweiTlv(0x05, hex("00007530")),
        ),
    )

    /** `0x0A03` 的响应：总大小 + CRC。 */
    private fun fileInfoResponse(size: Long, crc: Long): ByteArray = HuaweiTlvCodec.build(
        listOf(
            HuaweiTlv(0x02, hex("%08x".format(size))),
            HuaweiTlv(0x03, hex("%08x".format(crc))),
        ),
    )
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
 * **从 `0x0A04` 的请求载荷里解出 offset / len 那两个 TLV**。
 *
 * ⚠ **文件名那个 TLV 现在是自洽的**（默认 **RAW** ⇒ 长度字段 == 值长度）
 * ⇒ ⇒ **通用 TLV 解析就能用**。
 *
 * ⚠⚠ **但 HEX 变体（上一版的写法）不自洽**（长度字段 15 / 值 30 个 hex 字符）
 * ⇒ ⇒ 保留一条「按 hex 字符扫」的兜底路径（探针 / 变体测试用）。
 *
 * @param payload `0x0A04` 的请求明文载荷。
 * @return offset / len 两个 TLV（**AW 分支 ⇒ 空列表**）。
 */
private fun parseBlockRequest(payload: ByteArray): List<HuaweiTlv> {
    // ① 官方口径（RAW）：**TLV 自洽** ⇒ 通用解析 ⇒ 只留 offset / len 那两个
    val parsed = HuaweiTlvCodec.parse(payload)
    if (parsed != null) {
        val offsetAndLen = parsed.filter { it.tag == 0x02 || it.tag == 0x03 }
        // ⚠ 「只滤掉了文件名那一个」⇒ 才说明解对了
        if (offsetAndLen.size == parsed.size - 1) return offsetAndLen
    }
    // ② 兜底（HEX 变体）：文件名是 hex 字符 ⇒ 长度字段与值长度对不上 ⇒ 按 hex 字符扫
    var offset = 2 // ⚠ tag(1B) + len(1B)
    while (offset < payload.size && isHexDigit(payload[offset])) offset++
    val rest = payload.copyOfRange(offset, payload.size)
    return HuaweiTlvCodec.parse(rest) ?: emptyList()
}

/** 这个字节是不是一个 hex 数字（**ASCII**）。 */
private fun isHexDigit(byte: Byte): Boolean {
    val char = byte.toInt().toChar()
    return char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'
}

/** 日志收集器（**只收 Timber 的消息**，不碰 `android.util.Log`）。 */
private class LogCapture : Timber.Tree() {
    val lines: MutableList<String> = mutableListOf()

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        lines += message
    }
}

/**
 * **假通道**：模拟表侧的文件传输（`0x0A01` / `0x0A02` / `0x0A03` / `0x0A04` → `0x0A05`）。
 *
 * ⚠ **internal**（不是 `private`）⇒ 同模块的别的测试文件也能用
 * （`HuaweiFileTransferFlowSwitchTest` 要用它断言**两条流程**的命令顺序）。
 *
 * ⚠ **与生产实现同一条路**：[HuaweiCryptoChannel.encrypt] / [decrypt]
 *   ⇒ 测的是「真发出去的那一帧」，不是「自己拼的字节」。
 */
internal class SleepFileChannel(
    /** 表侧那个文件的**内容**。 */
    private val fileBytes: ByteArray,
    /** 每块多少字节（= 一次 `0x0A04` 申请多少）。 */
    private val chunkSize: Int = 1024,
    /** 表侧**一条都不回**（模拟表息屏 / 不认这条命令）。 */
    private val silent: Boolean = false,
    /** 表侧说「没有这个文件」（`0x0A03` 回 size=0）。 */
    private val fileExists: Boolean = true,
    /** `0x0A02` 回的**协议版本串**（⚠ 含 "AW" ⇒ `0x0A04` **不带** offset / len）。 */
    private val protocolVersion: String = "1.0",
    /** 每次 `0x0A04` 之后触发（测试用它「跳墙钟」）。 */
    private val onBlockRequested: () -> Unit = {},
    /** 块请求后持续返回的命令字；null = 正常返回 ACK + 分片。 */
    private val floodCommand: Int? = null,
    /** 持续返回帧的明文载荷。 */
    private val floodPayload: ByteArray = ByteArray(0),
    /** 有限洪流上限，确保回归测试在原实现上也能终止。 */
    private val floodLimit: Int = 100,
    /** 每次读出帧后触发（测试用它推进虚拟墙钟）。 */
    private val onFrameRead: (Int) -> Unit = {},
) : HuaweiChannel {

    /** 客户端发来的请求（命令字 → **明文**载荷）。 */
    val requests: MutableList<Pair<Int, ByteArray>> = mutableListOf()

    /** 实际读出的命令字，用于断言洪流被有界截断。 */
    val readCommands: MutableList<Int> = mutableListOf()

    private val pending = ArrayDeque<HuaweiFrame>()
    private var floodSent = 0

    /** 已经发出的分片数（= 分片序号）。 */
    private var chunkIndex = 0

    override suspend fun writeFrame(frame: HuaweiFrame) {
        val plain = HuaweiCryptoChannel.decrypt(HuaweiFakeMinuteChannel.DATA_KEY, frame)
        checkNotNull(plain) { "请求帧解不开" }
        requests += frame.command to plain
        if (silent) return
        when (frame.command) {
            HuaweiFileTransfer.COMMAND_GET_FILE -> {
                // ⚠ 响应形态未确证 ⇒ 回一个**结果码**（成功）
                pending += response(
                    HuaweiFileTransfer.COMMAND_GET_FILE,
                    hex("7f04000186a0"),
                )
            }
            HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM -> {
                pending += response(
                    HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                    HuaweiTlvCodec.build(
                        listOf(
                            HuaweiTlv(0x01, protocolVersion.toByteArray(Charsets.UTF_8)),
                            HuaweiTlv(0x02, byteArrayOf(0x01)),
                            // ⚠⚠ 官方标签口径：`0x03` = 单元大小、`0x04` = 最大申请大小、`0x05` = 等待超时
                            HuaweiTlv(0x03, hex("%08x".format(chunkSize))),
                            HuaweiTlv(0x04, hex("%08x".format(chunkSize * 2))),
                            HuaweiTlv(0x05, hex("00007530")),
                        ),
                    ),
                )
            }
            HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO -> {
                val size = if (fileExists) fileBytes.size.toLong() else 0L
                pending += response(
                    HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                    HuaweiTlvCodec.build(
                        listOf(
                            HuaweiTlv(0x02, hex("%08x".format(size))),
                            HuaweiTlv(0x03, hex("12345678")),
                        ),
                    ),
                )
            }
            HuaweiFileTransfer.COMMAND_REQUEST_BLOCK -> {
                onBlockRequested()
                // ⚠⚠ **文件名那个 TLV 的长度字段与值长度对不上** ⇒ 不能用通用 TLV 解析
                val tlvs = parseBlockRequest(plain)
                val offset = tlvs.firstOrNull { it.tag == 0x02 }?.asUInt() ?: 0L
                // ⚠ **AW 分支** ⇒ 请求里**没有** offset / len ⇒ 表侧自己决定给多少
                val length = tlvs.firstOrNull { it.tag == 0x03 }?.asUInt()
                    ?: fileBytes.size.toLong()
                // ⚠ ack = `[errorCode 大端 4B][applyOffset 大端 4B]`
                if (floodCommand == null || floodCommand == HuaweiFileTransfer.COMMAND_REQUEST_BLOCK) {
                    pending += response(
                        HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
                        hex("000186a0") + hex("%08x".format(offset)),
                    )
                }
                // ⚠ 分片 = `[index 1B][数据…]；洪流模式刻意不分片。
                if (floodCommand == null) {
                    val from = offset.toInt().coerceIn(0, fileBytes.size)
                    val to = (from + length.toInt()).coerceIn(from, fileBytes.size)
                    val data = fileBytes.copyOfRange(from, to)
                    pending += response(
                        HuaweiFileTransfer.COMMAND_FILE_BLOCK,
                        byteArrayOf(chunkIndex.toByte()) + data,
                    )
                    chunkIndex += 1
                }
            }
            HuaweiFileTransfer.COMMAND_TRANSFER_END -> {
                // ⚠ 官方**不回包** ⇒ 发了就当成了
            }
            else -> error("意外的命令字：%04x".format(frame.command))
        }
    }

    override suspend fun readFrame(): HuaweiFrame {
        val flood = floodCommand
        val frame = pending.removeFirstOrNull() ?: if (flood != null && floodSent < floodLimit) {
            floodSent += 1
            response(flood, floodPayload)
        } else {
            throw IOException("通道已关闭")
        }
        readCommands += frame.command
        onFrameRead(frame.command)
        return frame
    }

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
