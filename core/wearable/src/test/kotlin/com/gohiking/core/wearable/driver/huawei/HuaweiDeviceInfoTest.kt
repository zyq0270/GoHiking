package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [HuaweiDeviceInfoParser] —— `0x0107`（设备信息）响应的**已知答案向量**（KAT）。
 *
 * ## ⚠ 夹具 = **真机真实字节**（不是编的）
 *
 * 来源：`C:\Users\hxzha\AppData\Local\Temp\opencode\caplog10.txt` 第 155 行
 * （2026-11-19 15:16:28 真机日志，`wearable.huawei.enc cmd=0107 … plain=… plainLen=252`）
 * —— **252 字节的解密后明文 TLV 体**。
 *
 * ⚠ **这是本仓库里第一份 `0x0107` 响应的真实字节**
 * ⇒ 字段含义按官方 App 的解析器 `mlm.java`（`DeviceVersionInfoSetting`）对齐，**不猜、不硬解**。
 */
class HuaweiDeviceInfoTest {

    @Test
    fun `真机的 0107 响应解析出型号 固件 序列号`() {
        val info = requireNotNull(HuaweiDeviceInfoParser.parse(hex(DEVICE_INFO_RESPONSE_HEX)))

        // tag 0x0A ⇒ setDeviceModel（mlm.java 行 274）
        assertEquals("Odin-B19S", info.modelName)
        // tag 0x07 ⇒ setDeviceSoftVersion（mlm.java 行 228）⇒ 界面「固件版本」那一行
        assertEquals("4.0.0.120(C00M08)", info.softwareVersion)
        // tag 0x09 ⇒ setDeviceSn（mlm.java 行 271）⇒ 界面「设备标识」那一行（序列号优先）
        assertEquals("DBXBB24415100441", info.serialNumber)
        assertEquals("DBXBB24415100441", info.identifier)
    }

    @Test
    fun `真机的 0107 响应解析出其它已确证字段`() {
        val info = requireNotNull(HuaweiDeviceInfoParser.parse(hex(DEVICE_INFO_RESPONSE_HEX)))

        // tag 0x01 ⇒ setBtVersion
        assertEquals("1.0.0", info.btVersion)
        // tag 0x02 ⇒ setDeviceType（官方按十六进制字符串转 int ⇒ 0x48 = 72）
        assertEquals(72, info.deviceType)
        // tag 0x0F ⇒ setDeviceOtaPackageName
        assertEquals("com.huawei.ODN-B19.firmware", info.otaPackageName)
        // tag 0x22 ⇒ 多链路 MAC（案卷 §3.12 行 497）
        assertEquals("E4:82:C7:5E:80:2D", info.multiLinkMac)
        // ⚠ 真机上 tag 0x05（蓝牙 MAC）/ 0x06（IMEI）的值是**空的** ⇒ 不编造
        assertNull(info.btMac)
        assertNull(info.imei)
    }

    @Test
    fun `空值 tag 当作没有`() {
        // 01 00 02 01 48 ⇒ tag 0x01 的值是空的 ⇒ 不该当成 "空串"
        val info = requireNotNull(HuaweiDeviceInfoParser.parse(hex("0100" + "020148")))
        assertNull(info.btVersion)
        assertEquals(72, info.deviceType)
        assertNull(info.modelName)
    }

    @Test
    fun `序列号缺失时用多链路 MAC 兜底`() {
        val info = requireNotNull(
            HuaweiDeviceInfoParser.parse(hex("221145343a38323a43373a35453a38303a3244")),
        )
        assertNull(info.serialNumber)
        assertEquals("E4:82:C7:5E:80:2D", info.identifier)
    }

    @Test
    fun `解析不出来就返回 null 而不是瞎猜`() {
        // 空载荷
        assertNull(HuaweiDeviceInfoParser.parse(ByteArray(0)))
        // 半个 TLV（长度不够）⇒ 解析不了 ⇒ null
        assertNull(HuaweiDeviceInfoParser.parse(hex("0a094f64696e")))
        // 乱字节（不是合法 TLV）⇒ null
        assertNull(HuaweiDeviceInfoParser.parse(byteArrayOf(0x7F, 0x7F, 0x7F)))
    }

    private fun hex(raw: String): ByteArray {
        val clean = raw.filterNot { it.isWhitespace() }
        val out = ByteArray(clean.length / 2)
        for (index in out.indices) {
            out[index] = clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    /** 断言非空并**返回它**（JUnit 的 `assertNotNull` 返回 void）。 */
    private fun <T> assertNotNull(value: T?): T {
        org.junit.Assert.assertNotNull(value)
        return requireNotNull(value)
    }

    private companion object {
        /**
         * **真机 `0x0107` 响应的解密明文**（252 字节 = 504 个十六进制字符）。
         *
         * 出处：`caplog10.txt` 第 155 行（2026-11-19 15:16:28，
         * `wearable.huawei.enc cmd=0107 key=dataKey layout=ct|tag plain=… plainLen=252`）。
         *
         * TLV 清单（tag / len / 值）：
         * ```
         * 01 05 "1.0.0"                      02 01 48
         * 03 00  04 00  05 00  06 00         07 11 "4.0.0.120(C00M08)"
         * 08 00  09 10 "DBXBB24415100441"    0a 09 "Odin-B19S"
         * 0b 00  0e 01 01                    11 07 "ODN-B19"
         * 12 01 4e                           15 04 "M0A6"
         * 0f 1b "com.huawei.ODN-B19.firmware" 14 01 01
         * 16 00  1a 01 00                    1d 00  1e 00
         * 22 11 "E4:82:C7:5E:80:2D"          23 33 <证书 blob>
         * 24 15 "ODN-B19-ECOTA 1.1.1.1"      25 02 "NA"
         * 26 13 "HarmonyOS 4.0.0.120"
         * ```
         */
        const val DEVICE_INFO_RESPONSE_HEX: String =
            "0105312e302e3002014803000400050006000711342e302e302e313230284330" +
                "304d30382908000910444258424232343431353130303434310a094f64696e2d" +
                "423139530b000e010111074f444e2d42313912014e15044d3041360f1b636f6d" +
                "2e6875617765692e4f444e2d4231392e6669726d7761726514010116001a0100" +
                "1d001e00221145343a38323a43373a35453a38303a324423334470674c7a5872" +
                "63493832316e7033367a65507238513d3d002c4c4f434e42334f796331645358" +
                "583358734d556161773d3d0024154f444e2d4231392d45434f544120312e312e" +
                "312e3125024e4126134861726d6f6e794f5320342e302e302e313230"
    }
}
