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
 * **华为文件传输的「探针矩阵」** —— 顺序 / 载荷 / 预算 / 不崩。
 *
 * ## ⭐ 这组测试要钉死的红线
 *
 * 1. ⭐ **官方时序**：`0x0A02`（维护参数）**必须在 `0x0A01` 之前**
 *    （官方 `muw.java:198-213` ⇒ 上一版 `0x0A01` 打头是错的）；
 * 2. ⭐ **`0x0A02` 睡眠变体 = `06 01 01`**（`mpu.java:599`），**DFX 变体仍可注入**；
 * 3. ⭐ **探针矩阵的顺序与载荷逐条钉死**（探针是**实验** ⇒ 载荷不许悄悄变）；
 * 4. ⭐ **`0x2C01`（service 44）那几条**：service / command / 载荷**逐字节钉死**；
 * 5. ⭐ **「带区间」有两条**（睡眠 `muc.a` / PeriodRRI `muc.d`）⇒ 两条都发且**标明哪条是睡眠**；
 * 6. ⭐ **区间单位 = unix 秒**（`mnx.c(int[])` 口径）⇒ 不是毫秒；
 * 7. ⭐ **探针总预算有界**（**≤ 100 秒**）⇒ 不会把会话占死；
 * 8. ⭐ **探针不得崩**（任何异常只记日志）。
 *
 * ## ⚠ 反向验证（**改动必须让这些测试变红**）
 *
 * - 把顺序改回 `0x0A01` 打头 ⇒ `官方时序里 0x0A02 必须在 0x0A01 之前` **必须红**；
 * - 把 `0x0A02` 载荷改回 DFX（`06 01 02 07 01 03`）⇒ `0x0A02 默认是睡眠变体` **必须红**；
 * - 把 `0x2C01` 的 service 写成 10 ⇒ `0x2C01 的五个变体` **必须红**；
 * - 把睡眠形态的容器 tag `0x83` 改成 `0x8F` ⇒ `睡眠形态的载荷` **必须红**；
 * - 把区间从**秒**改成**毫秒** ⇒ `区间用的是 unix 秒` **必须红**；
 * - 把总预算提到 100 秒以上 ⇒ `探针的总预算不超过 100 秒` **必须红**。
 */
class HuaweiFileTransferProbeTest {

    // ------------------------------------------------------------------ ① 官方时序

    @Test
    fun `官方时序里 0x0A02 必须在 0x0A01 之前`() {
        // ⚠⚠ **2026-11-20 oracle 复审 ⑤**：这条序列**含 `0x0A01`** ⇒ **不是官方睡眠路径**
        //   ⇒ ⇒ 名字**不能**叫 `OFFICIAL…` ⇒ ⇒ 改名成 [HuaweiFileTransfer.COMMAND_SEQUENCE_WITH_FILE_NAME]
        val sequence = HuaweiFileTransfer.COMMAND_SEQUENCE_WITH_FILE_NAME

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
            listOf(
                "P1", "P2", "P3", "P4", "P5", "P6", "P7", "P8", "P9", "P10",
                "P11", "P12", "P13", "P14", "P15", "P16",
            ),
            steps.map { it.id },
        )
        // ⚠⚠ **service 号**（每一步自带 service ⇒ 加 service 44 不用改结构）
        assertEquals(
            List(11) { HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER } +
                List(5) { HuaweiFileTransfer.SERVICE_ID_COMMON_FILE },
            steps.map { it.serviceId },
        )
        // ⚠⚠ **命令字**（组合字 = `serviceId << 8 | commandId`）
        assertEquals(
            listOf(
                "0a02", "0a02", "0a01", "0a01", "0a01", "0a03", "0a02", "0a01", "0a01", "0a03",
                "0a01", "2c01", "2c01", "2c01", "2c01", "2c01",
            ),
            steps.map { "%04x".format(it.command) },
        )
        // ⚠⚠ **载荷**（逐条 hex 钉死）
        val hexName = "736c6565705f73746174652e62696e"
        val rriRange = "0201048f0c100401020304110405060708"
        val sleepRange = "020101830c040401020304050405060708"
        // ⚠ P6 = `01 0F` + **hex 字符本身**（30 个 ASCII 字节）
        //   ⇒ 它的 hex 是「hex 串的 ASCII 的 hex」
        val hexCharsAsciiHex = HuaweiFileTransfer.encodeFileNameHex("sleep_state.bin")
            .toByteArray(Charsets.US_ASCII)
            .joinToString("") { "%02x".format(it) }
        assertEquals(
            listOf(
                "060101",
                "060102070103",
                "",
                "0f02000e",
                rriRange,
                "010f" + hexCharsAsciiHex,
                "",
                "0f020e",
                "0f02000e" + rriRange,
                "010f" + hexName,
                sleepRange,
                "",
                "0f020e",
                "010f" + hexName,
                "0f020e" + "010f" + hexName,
                "010f" + hexName + "02010e",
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
        // ⚠ P6 的值 = hex 字符本身（ASCII）—— ⚠ **大写**（官方 `ego.c(String)` = 大写 hex）
        assertArrayEquals(
            "736C6565705F73746174652E62696E".toByteArray(Charsets.US_ASCII),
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
        // ⚠ P5 == 生产的「带时间区间」载荷（**PeriodRRI** 形态）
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
        // ⚠ P11 == 生产的「睡眠形态带区间」载荷
        assertArrayEquals(
            HuaweiFileTransfer.getFilePayloadWithTimeRangeSleep(0x01020304, 0x05060708),
            byId.getValue("P11").payload,
        )
        // ⚠ P12 == 生产的 `0x2C01` 空载荷
        assertArrayEquals(
            HuaweiFileTransfer.commonFilePayloadEmpty(),
            byId.getValue("P12").payload,
        )
        // ⚠ P13 == 生产的 `0x2C01` 只带类型
        assertArrayEquals(
            HuaweiFileTransfer.commonFilePayloadWithType(HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE),
            byId.getValue("P13").payload,
        )
        // ⚠ P14 == 生产的 `0x2C01` 只带文件名
        assertArrayEquals(
            HuaweiFileTransfer.commonFilePayloadWithFileName(HuaweiFileTransfer.FILE_NAME_SLEEP_STATE),
            byId.getValue("P14").payload,
        )
        // ⚠ P15 == 生产的 `0x2C01` 类型 + 文件名
        assertArrayEquals(
            HuaweiFileTransfer.commonFilePayloadWithTypeAndFileName(
                HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
                HuaweiFileTransfer.FILE_NAME_SLEEP_STATE,
            ),
            byId.getValue("P15").payload,
        )
        // ⚠ P16 == 生产的 `0x2C01` 官方 legacy 形状
        assertArrayEquals(
            HuaweiFileTransfer.commonFilePayloadLegacy(
                HuaweiFileTransfer.FILE_NAME_SLEEP_STATE,
                HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
            ),
            byId.getValue("P16").payload,
        )
    }

    // ------------------------------------------------------------------ ④ `0x2C01`（service 44）

    @Test
    fun `0x2C01 的五个变体 service=44 command=2c01 且载荷逐字节对得上`() {
        val steps = HuaweiFileTransferProbe.matrix(
            fileType = HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
            startEpochSeconds = 0x01020304,
            endEpochSeconds = 0x05060708,
        )
        val byId = steps.associateBy { it.id }
        val hexName = "736c6565705f73746174652e62696e"

        // ⚠⚠ **service / command 逐条钉死**（`0x2C01` = **service 44** / command 1）
        for (id in listOf("P12", "P13", "P14", "P15", "P16")) {
            val step = byId.getValue(id)
            assertEquals("步骤 $id 的 service 必须是 44", 44, step.serviceId)
            assertEquals("步骤 $id 的 command 必须是 1", 1, step.commandId)
            assertEquals("步骤 $id 的命令字必须是 0x2C01", 0x2C01, step.command)
            assertEquals(HuaweiFileTransfer.COMMAND_COMMON_FILE_GET, step.command)
        }
        // ⚠ ① 空载荷
        assertEquals("", byId.getValue("P12").payloadHex)
        assertEquals(0, byId.getValue("P12").payload.size)
        // ⚠ ② 只带文件类型（照 `0x0A01` 的形状 `0F 02 0E` ⇒ **1 字节**类型）
        assertEquals("0f020e", byId.getValue("P13").payloadHex)
        assertEquals(3, byId.getValue("P13").payload.size)
        // ⚠ ③ 只带文件名（`01 0F` + **原始字节**）
        assertEquals("010f" + hexName, byId.getValue("P14").payloadHex)
        assertEquals(17, byId.getValue("P14").payload.size)
        // ⚠ ④ 文件名 + 类型（类型在前）
        assertEquals("0f020e" + "010f" + hexName, byId.getValue("P15").payloadHex)
        assertEquals(20, byId.getValue("P15").payload.size)
        // ⚠ ⑤ 官方 legacy 形状（文件名在前 + `02 01 0E`）
        assertEquals("010f" + hexName + "02010e", byId.getValue("P16").payloadHex)
        assertEquals(20, byId.getValue("P16").payload.size)
        // ⚠⚠ **反向断言**：**不能**把 `0x2C01` 写成 service 10（那会退化成 `0x0A01`）
        assertFalse(byId.getValue("P12").command == HuaweiFileTransfer.COMMAND_GET_FILE)
        // ⚠⚠ **反向断言**：`0F 02 00 0E`（两字节类型）**不是**这一条
        assertFalse(byId.getValue("P13").payloadHex == "0f02000e")
    }

    @Test
    fun `0x2C01 的文件名字节是原始字节 不是 hex 字符`() {
        val steps = HuaweiFileTransferProbe.matrix()
        val byId = steps.associateBy { it.id }

        // ⚠ P14 / P16 的文件名 = **15 个原始字节**
        assertArrayEquals(
            "sleep_state.bin".toByteArray(Charsets.UTF_8),
            byId.getValue("P14").payload.copyOfRange(2, 17),
        )
        assertArrayEquals(
            "sleep_state.bin".toByteArray(Charsets.UTF_8),
            byId.getValue("P16").payload.copyOfRange(2, 17),
        )
        // ⚠ P16 的尾部 = `02 01 0E`（legacy 的类型 TLV：tag `0x02`、长度 1、值 = `ego.e(14)`）
        assertArrayEquals(hex("02010e"), byId.getValue("P16").payload.copyOfRange(17, 20))
    }

    // ------------------------------------------------------------------ ⑤ 区间（秒）与两种形态

    @Test
    fun `0x0A01 睡眠形态与 PeriodRRI 形态是两条不同的载荷`() {
        val steps = HuaweiFileTransferProbe.matrix(
            startEpochSeconds = 0x01020304,
            endEpochSeconds = 0x05060708,
        )
        val byId = steps.associateBy { it.id }

        // ⚠⚠ **睡眠**（`muc.a`）= `02 01 01 │ 83 0C │ 04 04 … │ 05 04 …`
        assertEquals("020101830c040401020304050405060708", byId.getValue("P11").payloadHex)
        assertEquals(17, byId.getValue("P11").payload.size)
        // ⚠⚠ **PeriodRRI**（`muc.d`）= `02 01 04 │ 8F 0C │ 10 04 … │ 11 04 …`
        assertEquals("0201048f0c100401020304110405060708", byId.getValue("P5").payloadHex)
        assertEquals(17, byId.getValue("P5").payload.size)
        // ⚠⚠ **反向断言**：两条**不能**是同一份
        assertFalse(byId.getValue("P11").payload.contentEquals(byId.getValue("P5").payload))
        // ⚠ 而且**目的说明里必须写清哪条是睡眠**（真机日志一眼能分清）
        assertTrue(byId.getValue("P11").purpose.contains("睡眠"))
        assertTrue(byId.getValue("P5").purpose.contains("PeriodRRI"))
    }

    @Test
    fun `睡眠形态的载荷是 17 字节且逐字节对得上官方 muc a`() {
        val payload = HuaweiFileTransfer.getFilePayloadWithTimeRangeSleep(0x01020304, 0x05060708)

        // ⚠⚠ 官方 `muc.java:233-248`：`ByteBuffer.allocate(17)` ⇒ **17 字节**
        assertEquals(17, payload.size)
        assertArrayEquals(hex("020101830c040401020304050405060708"), payload)
        // ⚠ 模式 TLV = `02 01 01`（文件类别：睡眠）
        assertEquals(0x02, payload[0].toInt() and 0xFF)
        assertEquals(0x01, payload[1].toInt() and 0xFF)
        assertEquals(0x01, payload[2].toInt() and 0xFF)
        // ⚠ 容器 = `83 0C`（tag `0x83`、长度 12）
        assertEquals(0x83, payload[3].toInt() and 0xFF)
        assertEquals(0x0C, payload[4].toInt() and 0xFF)
        // ⚠ 起点 / 终点的标签分别是 `0x04` / `0x05`，各 4 字节大端
        assertEquals(0x04, payload[5].toInt() and 0xFF)
        assertEquals(0x04, payload[6].toInt() and 0xFF)
        assertArrayEquals(hex("01020304"), payload.copyOfRange(7, 11))
        assertEquals(0x05, payload[11].toInt() and 0xFF)
        assertEquals(0x04, payload[12].toInt() and 0xFF)
        assertArrayEquals(hex("05060708"), payload.copyOfRange(13, 17))
        // ⚠⚠ **反向断言**：**不是** PeriodRRI 那条（容器 `0x8F` / 子 tag `0x10` / `0x11`）
        assertFalse(payload.contentEquals(hex("0201048f0c100401020304110405060708")))
        assertFalse("容器 tag 必须是 0x83", payload[3].toInt() and 0xFF == 0x8F)
        // ⚠⚠ **反向断言**：**不是**睡眠形态 + 文件类型（官方 `muc.a` **不带**类型）
        assertEquals(17, payload.size)
    }

    @Test
    fun `区间用的是 unix 秒 不是毫秒`() {
        // ⚠⚠ 官方 `mnx.c(int[])` = `{unix 秒起, unix 秒止}`（`HwExerciseRunPlanUtil.java:1381`
        //   用 `startTime / 1000`）⇒ ⇒ 载荷里的时间戳是**秒**，不是毫秒。
        val sleep = HuaweiFileTransfer.getFilePayloadWithTimeRangeSleep(0x01020304, 0x05060708)
        val rri = HuaweiFileTransfer.getFilePayloadWithTimeRange(0x01020304, 0x05060708)

        // ⚠ 起点 = `01 02 03 04`（**就是传入的秒**，没被乘 1000）
        assertArrayEquals(hex("01020304"), sleep.copyOfRange(7, 11))
        assertArrayEquals(hex("01020304"), rri.copyOfRange(7, 11))
        // ⚠ 终点 = `05 06 07 08`
        assertArrayEquals(hex("05060708"), sleep.copyOfRange(13, 17))
        assertArrayEquals(hex("05060708"), rri.copyOfRange(13, 17))
        // ⚠⚠ **反向断言**：**不是**毫秒（毫秒会是 13 位数 ⇒ 远超 2^31）
        assertFalse("区间不许是毫秒", sleep.copyOfRange(7, 11).let { it[0] == 0x00.toByte() })
        assertEquals(0x01, sleep[7].toInt() and 0xFF)
        // ⚠ 默认区间也是**秒**（`defaultRangeEpochSeconds` 返回的是「毫秒 ÷ 1000」）
        val nowMillis = 1_700_000_000_000L
        val range = HuaweiFileTransferProbe.defaultRangeEpochSeconds(nowMillis)
        assertEquals(2, range.size)
        assertTrue("默认区间起点必须是 unix 秒", range[0] in 1_600_000_000..1_800_000_000)
        assertTrue("默认区间终点必须是 unix 秒", range[1] in 1_600_000_000..1_800_000_000)
        // ⚠⚠ **反向断言**：**不是**毫秒（毫秒会是 1.7e12 ⇒ 装不进 Int）
        assertTrue("默认区间不许是毫秒", range[0] < 2_000_000_000)
        assertTrue("默认区间不许是毫秒", range[1] < 2_000_000_000)
    }

    @Test
    fun `探针矩阵的 service 号逐条钉死`() {
        val steps = HuaweiFileTransferProbe.matrix()

        // ⚠⚠ **service 10** 那 11 条（`0x0A`）
        val service10 = steps.filter { it.serviceId == HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER }
        assertEquals(11, service10.size)
        assertEquals(
            listOf("P1", "P2", "P3", "P4", "P5", "P6", "P7", "P8", "P9", "P10", "P11"),
            service10.map { it.id },
        )
        // ⚠⚠ **service 44** 那 5 条（`0x2C`）
        val service44 = steps.filter { it.serviceId == HuaweiFileTransfer.SERVICE_ID_COMMON_FILE }
        assertEquals(5, service44.size)
        assertEquals(listOf("P12", "P13", "P14", "P15", "P16"), service44.map { it.id })
        // ⚠⚠ **反向断言**：service 44 ⇒ 命令字高字节必须是 `0x2C`
        for (step in service44) {
            assertEquals(0x2C, (step.command shr 8) and 0xFF)
            assertEquals(44, step.serviceId)
        }
    }

    @Test
    fun `探针的 ego e 等价实现与生产一致`() {
        // ⚠ `ego.e(int)` = **变长**（类型 14 = 1 字节 `0e`；类型 256 = 2 字节 `0100`）
        assertArrayEquals(hex("0e"), HuaweiFileTransferProbe.egoEBytes(14))
        assertArrayEquals(hex("0f"), HuaweiFileTransferProbe.egoEBytes(15))
        assertArrayEquals(hex("ff"), HuaweiFileTransferProbe.egoEBytes(255))
        assertArrayEquals(hex("0100"), HuaweiFileTransferProbe.egoEBytes(256))
        // ⚠ 与生产实现**逐字节一致**（不许漂移）
        for (value in listOf(0, 1, 14, 15, 16, 255, 256, 65535)) {
            assertArrayEquals(
                "value=$value",
                HuaweiFileTransfer.egoEBytes(value),
                HuaweiFileTransferProbe.egoEBytes(value),
            )
        }
    }

    // ------------------------------------------------------------------ ⑥ 预算有界

    @Test
    fun `探针的总预算有界 且步数乘超时不超过它`() {
        // ⚠⚠ 任务红线：总预算 **≤ 60 秒**（2026-11-20 oracle 复审 B2：从 90 s 收紧）
        assertTrue(HuaweiFileTransferProbe.TOTAL_BUDGET_MS <= 60_000L)
        // ⚠ 每步 **2 秒**（2026-11-20 oracle 复审 B2：从 3 s 收紧 ⇒ 持锁时间减半）
        assertEquals(2_000L, HuaweiFileTransferProbe.STEP_TIMEOUT_MS)
        // ⚠⚠ **步数 × 超时 ≤ 总预算**（⇒ 最坏情况也不会超）
        val steps = HuaweiFileTransferProbe.matrix()
        assertEquals(16, steps.size)
        assertTrue(
            steps.size * HuaweiFileTransferProbe.STEP_TIMEOUT_MS <= HuaweiFileTransferProbe.TOTAL_BUDGET_MS,
        )
    }

    @Test
    fun `探针的总预算不超过 60 秒红线`() {
        // ⚠⚠ **硬红线**：明天还要留时间给分钟块取数 ⇒ 探针**绝不能**超过 60 秒
        assertTrue(
            "探针总预算超了 60 秒红线：" + HuaweiFileTransferProbe.TOTAL_BUDGET_MS,
            HuaweiFileTransferProbe.TOTAL_BUDGET_MS <= 60_000L,
        )
        // ⚠ 16 步 × 2 秒 = 32 秒 ⇒ 最坏情况只占预算的 80%（留 8 s 余量给慢帧）
        assertEquals(32_000L, 16L * HuaweiFileTransferProbe.STEP_TIMEOUT_MS)
        assertTrue(32_000L <= HuaweiFileTransferProbe.TOTAL_BUDGET_MS)
        // ⚠⚠ **反向断言**：**不许**回到旧的 3 秒 / 90 秒
        //   （3 s × 16 步 = 48 s ⇒ 逼近 90 s ⇒ 挤掉当天的取数窗口）
        assertFalse(HuaweiFileTransferProbe.STEP_TIMEOUT_MS == 3_000L)
        assertFalse(HuaweiFileTransferProbe.TOTAL_BUDGET_MS == 90_000L)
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

        // ⚠ **有界**：不会把 16 步都跑完
        assertTrue("探针必须有界", report.results.size < 16)
        assertTrue(report.budgetExceeded)
        assertTrue(report.skipped > 0)
    }

    // ------------------------------------------------------------------ ⑦ 不崩 / 日志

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

        // ⚠⚠ **不崩**：全部 16 步都跑完了
        assertEquals(16, report.results.size)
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
        // ⚠⚠ **service 号也要在日志里**（`0x2C01` 是 **service 44** ⇒ 一眼分得清）
        assertTrue(
            "日志里没有 service 号：",
            lines.any { it.contains("svc=10") && it.contains("cmd=0a02") },
        )
        assertTrue(
            "日志里没有 service 44 的那几条：",
            lines.any { it.contains("svc=44") && it.contains("cmd=2c01") },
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

        assertEquals(16, report.results.size)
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
        assertEquals(16, report.results.size)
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
