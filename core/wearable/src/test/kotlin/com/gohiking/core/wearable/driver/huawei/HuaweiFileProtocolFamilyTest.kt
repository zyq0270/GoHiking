package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.driver.huawei.HuaweiFileTransfer.HuaweiFileProtocolFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **生产取文件走哪一族命令**的口径（审查修复：**D-149** / SPC-1-02）。
 *
 * ## ⭐ 钉死什么
 *
 * 1. ⚠⚠ **service 44 默认关** —— 新睡眠文件协议位为真**也不自动切族**
 *    （service 44 整族只确证了 `0x2C01` ⇒ 切过去会发「service 44 首命令 + service 10 后续命令」
 *    的**混族序列** ⇒ 表侧大概率不认 ⇒ **睡眠文件取不到**）；
 * 2. ⚠ **显式打开**才切族（⇒ 单测能钉住两条分支、真机确认后再开）；
 * 3. ⚠⚠ **声明的命令序列 = 实际发送的顺序**（否则真机日志会骗人）。
 */
class HuaweiFileProtocolFamilyTest {

    // ------------------------------------------------------------ ① service 44 默认关

    /** ⚠⚠ **默认关**（未确证能力默认关 —— 与探针、「文件名命令」同一套口径）。 */
    @Test
    fun `service 44 的生产开关默认是关`() {
        assertFalse(
            "service 44 整族未确证 ⇒ 生产默认必须关",
            HuaweiFileTransfer.FILE_PROTOCOL_44_ENABLED_DEFAULT,
        )
    }

    /** ⚠⚠ **新协议位为真、开关关（默认）⇒ 仍走 service 10**（这条是本轮修的核心）。 */
    @Test
    fun `新协议位为真但开关关时仍走 service 10`() {
        assertEquals(
            HuaweiFileProtocolFamily.SERVICE_10,
            HuaweiFileTransfer.fileProtocolFamilyToUse(
                supportsNewFileProtocol = true,
                service44Enabled = false,
            ),
        )
    }

    /** ⚠⚠ **默认参数**（不传第二个参数）⇒ 同样走 service 10。 */
    @Test
    fun `不传开关时新协议位为真也走 service 10`() {
        assertEquals(
            HuaweiFileProtocolFamily.SERVICE_10,
            HuaweiFileTransfer.fileProtocolFamilyToUse(supportsNewFileProtocol = true),
        )
    }

    /** ⚠ **显式打开** ⇒ 切 service 44（真机确认后的那一步）。 */
    @Test
    fun `显式打开开关且新协议位为真时走 service 44`() {
        assertEquals(
            HuaweiFileProtocolFamily.SERVICE_44,
            HuaweiFileTransfer.fileProtocolFamilyToUse(
                supportsNewFileProtocol = true,
                service44Enabled = true,
            ),
        )
    }

    /** ⚠ **新协议位为假** ⇒ 任何开关状态下都走 service 10（不凭空切族）。 */
    @Test
    fun `新协议位为假时任何开关都走 service 10`() {
        assertEquals(
            HuaweiFileProtocolFamily.SERVICE_10,
            HuaweiFileTransfer.fileProtocolFamilyToUse(
                supportsNewFileProtocol = false,
                service44Enabled = false,
            ),
        )
        assertEquals(
            HuaweiFileProtocolFamily.SERVICE_10,
            HuaweiFileTransfer.fileProtocolFamilyToUse(
                supportsNewFileProtocol = false,
                service44Enabled = true,
            ),
        )
    }

    // ------------------------------------------- ② 声明的序列 = 实际发送的顺序

    /**
     * ⚠⚠ **service 44 一族的声明序列必须与实发一致**。
     *
     * ⚠ 实发顺序 = `0x2C01` → `0x0A02`（取传输参数）→ `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`
     *   （见 `HuaweiSession.fetchFileRound`）。
     * ⚠ 声明里**少了 `0x0A02`** ⇒ ⇒ 真机日志那一行「流程：…」会**骗人**
     *   ⇒ ⇒ 声明必须**逐条对齐**。
     */
    @Test
    fun `service 44 的声明序列与实际发送一致`() {
        val seq = HuaweiFileTransfer.commandSequence(
            fileNameCommandEnabled = false,
            family = HuaweiFileProtocolFamily.SERVICE_44,
        )
        assertEquals(
            listOf(
                HuaweiFileTransfer.COMMAND_COMMON_FILE_GET,
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
                HuaweiFileTransfer.COMMAND_FILE_BLOCK,
                HuaweiFileTransfer.COMMAND_TRANSFER_END,
            ),
            seq,
        )
        // ⚠ service 44 一族**不发**「文件名命令」（`0x0A01` 只对 service 10 有意义）
        assertFalse(
            "service 44 一族不发 0x0A01",
            seq.contains(HuaweiFileTransfer.COMMAND_GET_FILE),
        )
    }

    /** ⚠ **service 10 的官方睡眠路径**不受影响（默认序列一个字节都不改）。 */
    @Test
    fun `service 10 的默认序列仍是官方睡眠路径`() {
        assertEquals(
            listOf(
                HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
                HuaweiFileTransfer.COMMAND_FILE_BLOCK,
                HuaweiFileTransfer.COMMAND_TRANSFER_END,
            ),
            HuaweiFileTransfer.commandSequence(fileNameCommandEnabled = false),
        )
    }

    /** ⚠ **日志那一行**必须能看出走的是哪一族（真机一眼可判）。 */
    @Test
    fun `日志标签能区分命令族`() {
        val service10 = HuaweiFileTransfer.commandSequenceLabel(
            fileNameCommandEnabled = false,
            family = HuaweiFileProtocolFamily.SERVICE_10,
        )
        val service44 = HuaweiFileTransfer.commandSequenceLabel(
            fileNameCommandEnabled = false,
            family = HuaweiFileProtocolFamily.SERVICE_44,
        )
        assertTrue("service 10 的标签不带命令族后缀：" + service10, !service10.contains("命令族="))
        assertTrue("service 44 的标签必须带命令族：" + service44, service44.contains("命令族=service44"))
        // ⚠ service 44 的标签里**必须出现 0x0A02**（实发顺序 ⇒ 日志不许骗人）
        assertTrue("service 44 的日志必须含 0x0A02：" + service44, service44.contains("0x0A02"))
    }
}
