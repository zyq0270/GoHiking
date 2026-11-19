package com.gohiking.core.wearable.driver.huawei

/**
 * **华为「设备信息」（`0x0107`）的解析结果**。
 *
 * ## 字段含义的**证据出处**（**不猜、不硬解**）
 *
 * 官方 App（华为运动健康）自己解析 `0x0107` 响应的类：
 * `02-decompiled/jadx/classes11/sources/defpackage/mlm.java`（日志 tag = `DeviceVersionInfoSetting`）。
 * 它的两个 `setDeviceXxx` 循环就是**官方的字段表**：
 *
 * | tag | 官方 setter（`mlm.java` 行号） | 本类字段 |
 * |---|---|---|
 * | `0x01` | `setBtVersion`（行 210） | [btVersion] |
 * | `0x02` | `setDeviceType`（行 213，值按十六进制字符串转 int） | [deviceType] |
 * | `0x03` | `setDeviceVersion`（行 216） | [deviceVersion] |
 * | `0x04` | `setDevicePhoneNumber`（行 219） | ——（本 App 不展示） |
 * | `0x05` | `setDeviceBtMac`（行 222） | [btMac] |
 * | `0x06` | `setDeviceImei`（行 225） | [imei] |
 * | `0x07` | **`setDeviceSoftVersion`**（行 228） | **[softwareVersion]（固件版本）** |
 * | `0x08` | `setDeviceOpenSourceVersion`（行 268） | —— |
 * | `0x09` | **`setDeviceSn`**（行 271） | **[serialNumber]（序列号）** |
 * | `0x0A` | **`setDeviceModel`**（行 274） | **[modelName]（型号）** |
 * | `0x0B` | `setDeviceEmmcId`（行 278） | —— |
 * | `0x0F` | `setDeviceOtaPackageName`（行 263） | [otaPackageName] |
 * | `0x14` | 「OTA 版本支持」（行 287） | —— |
 * | `0x22` | 案卷 `EVIDENCE.md` §3.12 行 497 记为「**多链路 MAC**」 | [multiLinkMac] |
 *
 * ⚠ **`0x22` 的证据比其它项弱一档**：官方那个类没解析它 ⇒ 依据是
 *   「案卷记录的字段清单」+「**值本身就是 MAC 形态**」（`E4:82:C7:5E:80:2D`）。
 *   ⇒ 它只作**兜底**（序列号缺失时才用），不冒充已确证字段。
 *
 * ⚠ **没查到的字段一律不编造**：本类**只暴露上面这张表里的**字段；
 *   其余 tag（如 `0x11` = `ODN-B19`、`0x26` = `HarmonyOS 4.0.0.120`）**不猜含义**、不进模型。
 *
 * @property btVersion 蓝牙协议版本（tag `0x01`）。
 * @property deviceType 设备类型（tag `0x02`；官方按十六进制字符串转 int）。
 * @property deviceVersion 设备版本（tag `0x03`）。
 * @property btMac 设备蓝牙 MAC（tag `0x05`；**真机上这一项是空的** ⇒ 多链路设备另见 [multiLinkMac]）。
 * @property imei 设备 IMEI（tag `0x06`）。
 * @property softwareVersion **软版本 / 固件版本**（tag `0x07`）—— 设备详情页「固件版本」那一行。
 * @property serialNumber **序列号**（tag `0x09`）—— 设备详情页「设备标识」那一行的首选值。
 * @property modelName **型号**（tag `0x0A`）—— 设备详情页「型号」那一行。
 * @property otaPackageName OTA 包名（tag `0x0F`；诊断用）。
 * @property multiLinkMac 多链路 MAC（tag `0x22`；序列号缺失时的兜底标识）。
 */
data class HuaweiDeviceInfo(
    val btVersion: String? = null,
    val deviceType: Int? = null,
    val deviceVersion: String? = null,
    val btMac: String? = null,
    val imei: String? = null,
    val softwareVersion: String? = null,
    val serialNumber: String? = null,
    val modelName: String? = null,
    val otaPackageName: String? = null,
    val multiLinkMac: String? = null,
) {
    /**
     * **界面上「设备标识」显示什么**。
     *
     * ⚠ **序列号优先**：它是官方 `setDeviceSn`（`mlm.java` 行 271）**已确证**的字段；
     *   多链路 MAC（`0x22`）的证据弱一档 ⇒ 只作兜底。
     */
    val identifier: String? get() = serialNumber?.takeIf { it.isNotBlank() } ?: multiLinkMac
}

/**
 * **`0x0107`（设备信息）响应的解析器**（**纯函数** ⇒ 可 JVM 单测）。
 *
 * ## 响应结构
 *
 * `0x0107` 的响应明文就是一串 **TLV**（`tag(1B) | VarInt len | value`），
 * 官方 App 用同一个 TLV 解析器 `egr`/`egu` 拆（`mlm.java` 行 192、206）⇒ **同一套口径**。
 *
 * ⚠ **长度是 VarInt**（大端 7 位组）⇒ 复用 [HuaweiTlvCodec]，**不自己另写一套**。
 */
object HuaweiDeviceInfoParser {

    /** BT 版本（`setBtVersion`）。 */
    const val TAG_BT_VERSION: Int = 0x01

    /** 设备类型（`setDeviceType`）。 */
    const val TAG_DEVICE_TYPE: Int = 0x02

    /** 设备版本（`setDeviceVersion`）。 */
    const val TAG_DEVICE_VERSION: Int = 0x03

    /** 设备蓝牙 MAC（`setDeviceBtMac`）。 */
    const val TAG_BT_MAC: Int = 0x05

    /** 设备 IMEI（`setDeviceImei`）。 */
    const val TAG_IMEI: Int = 0x06

    /** **软版本 / 固件版本**（`setDeviceSoftVersion`）。 */
    const val TAG_SOFTWARE_VERSION: Int = 0x07

    /** **序列号**（`setDeviceSn`）。 */
    const val TAG_SERIAL_NUMBER: Int = 0x09

    /** **型号**（`setDeviceModel`）。 */
    const val TAG_MODEL_NAME: Int = 0x0A

    /** OTA 包名（`setDeviceOtaPackageName`）。 */
    const val TAG_OTA_PACKAGE_NAME: Int = 0x0F

    /** 多链路 MAC（案卷 §3.12 行 497）。 */
    const val TAG_MULTI_LINK_MAC: Int = 0x22

    /**
     * 解析 `0x0107` 的响应明文。
     *
     * @param payload `0x0107` 响应的**明文 TLV 体**（**不含**命令字）。
     * @return 解析结果；**解析不出来 ⇒ null**（调用方据此显示「未读取到」，**绝不编造**）。
     */
    fun parse(payload: ByteArray): HuaweiDeviceInfo? {
        if (payload.isEmpty()) return null
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        if (tlvs.isEmpty()) return null
        return HuaweiDeviceInfo(
            btVersion = stringOf(tlvs, TAG_BT_VERSION),
            deviceType = HuaweiTlvCodec.find(tlvs, TAG_DEVICE_TYPE)?.asUInt()?.toInt(),
            deviceVersion = stringOf(tlvs, TAG_DEVICE_VERSION),
            btMac = stringOf(tlvs, TAG_BT_MAC),
            imei = stringOf(tlvs, TAG_IMEI),
            softwareVersion = stringOf(tlvs, TAG_SOFTWARE_VERSION),
            serialNumber = stringOf(tlvs, TAG_SERIAL_NUMBER),
            modelName = stringOf(tlvs, TAG_MODEL_NAME),
            otaPackageName = stringOf(tlvs, TAG_OTA_PACKAGE_NAME),
            multiLinkMac = stringOf(tlvs, TAG_MULTI_LINK_MAC),
        )
    }

    /** 取字符串值；**空串当没有**（真机上很多 tag 的值就是空的）。 */
    private fun stringOf(tlvs: List<HuaweiTlv>, tag: Int): String? =
        HuaweiTlvCodec.findString(tlvs, tag)?.takeIf { it.isNotBlank() }
}
