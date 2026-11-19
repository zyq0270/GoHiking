package com.gohiking.core.wearable.driver.huawei

import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/**
 * **华为 HiChain3 业务命令的构造器**（**纯 Kotlin 纯函数** ⇒ 可 JVM 单测）。
 *
 * ⚠ **本文件只管「字节」**：不碰会话、不碰收帧、不碰线程调度
 * ⇒ 接线（谁发、谁等回包）由上层负责。
 *
 * ## 命令字一览（`serviceId << 8 | commandId`）
 *
 * | 命令字 | 用途 | 构造器 |
 * |---|---|---|
 * | `0x0103` | 能力位图查询 | [capabilityQueryPayload] |
 * | `0x0105` | 写设备时间 | [setDeviceTimePayload] |
 * | `0x0107` | 设备版本 / 信息 | [deviceInfoPayload] |
 * | `0x0135` | 关联信息（置一个开关为开） | [linkageInfoPayload] |
 * | `0x013D` | 查表状态（queryWearStatus） | [wearStatusPayload] |
 * | `0x013E` | 设为主设备 | [primaryDevicePayload] |
 * | `0x0703` | 取今日汇总 | [todaySummaryPayload] |
 * | `0x0704` | 按帧数取健康数据 | [healthByFrameCountPayload] |
 * | `0x0708` | 按帧取健康数据 | [healthByFramePayload] |
 * | `0x070E` | 设上报阈值 | [setReportThresholdPayload] |
 * | `0x070F` | 开设备上报 | [enableReportPayload] |
 * | `0x0723` | 下发新静息心率能力 | [restingHeartRateCapabilityPayload] |
 * | `0x0729` | 下发中高强度心率区间预置值 | [heartRateRangePresetPayload] |
 * | `0x1A01` | 账号（`msc.java` 的构造点） | [accountPayload] |
 * | `0x1A05` | **账号下发**（`SendAccountToDeviceCommand`） | [sendAccountPayload] |
 * | `0x1A06` | 确认用户选择 | [accountConfirmPayload] |
 *
 * ⚠ **语义未确认 ⇒ 载荷只照抄形态**： `0x0135`（具体是哪个开关**未找到**）、
 * `0x0729`（六个值的语义**未确认**）。
 *
 * ## ⚠ 载荷形态
 *
 * 每个构造器返回的是 **命令字之后的明文载荷**（TLV 字节）——
 * 命令字由加密信封（[HuaweiBusinessEnvelope]）拼在最前面。
 *
 * ## ⚠ VarInt
 *
 * 长度 / 计数用的 **VarInt = 大端 7 位组**（`492 → 83 6c`），
 * **与本仓 [HuaweiTlvCodec] 的长度编码同一套** ⇒ 直接复用，**不另造**。
 */
object HuaweiBusinessCommand {

    // ------------------------------------------------------------------ 命令字

    /** 能力位图查询（service `0x01` + command `0x03`）。 */
    const val COMMAND_CAPABILITY_QUERY: Int = 0x0103

    /** 写设备时间（service `0x01` + command `0x05`）。 */
    const val COMMAND_SET_DEVICE_TIME: Int = 0x0105

    /** 设备版本 / 信息（service `0x01` + command `0x07`）。 */
    const val COMMAND_DEVICE_INFO: Int = 0x0107

    /** 取今日汇总（service `0x07` + command `0x03`）。 */
    const val COMMAND_TODAY_SUMMARY: Int = 0x0703

    /** 按帧数取健康数据（service `0x07` + command `0x04`）。 */
    const val COMMAND_HEALTH_BY_FRAME_COUNT: Int = 0x0704

    /** 按帧取健康数据（service `0x07` + command `0x08`）。 */
    const val COMMAND_HEALTH_BY_FRAME: Int = 0x0708

    /** 设上报阈值（service `0x07` + command `0x0E`）。 */
    const val COMMAND_SET_REPORT_THRESHOLD: Int = 0x070E

    /** 开设备上报（service `0x07` + command `0x0F`）。 */
    const val COMMAND_ENABLE_REPORT: Int = 0x070F

    /** 支持服务（service `0x01` + command `0x02`）。 */
    const val COMMAND_SUPPORTED_SERVICES: Int = 0x0102

    /** 设置位图（service `0x01` + command `0x31`）。 */
    const val COMMAND_SET_BITMAP: Int = 0x0131

    /** 扩展位图（service `0x01` + command `0x37`）。 */
    const val COMMAND_EXTENDED_BITMAP: Int = 0x0137

    /** 协议同意（service `0x01` + command `0x30`）。 */
    const val COMMAND_PROTOCOL_CONSENT: Int = 0x0130

    /** 主设备（service `0x01` + command `0x3E`）。 */
    const val COMMAND_PRIMARY_DEVICE: Int = 0x013E

    /** 电量（service `0x01` + command `0x08`）。 */
    const val COMMAND_BATTERY: Int = 0x0108

    /**
     * **账号（`0x1A01`）**（service `0x1A` + command `0x01`）。
     *
     * ## 证据
     *
     * - 反编译 `defpackage/msc.java`（TAG `HwGetAccountIdUtil`）：
     *   `setServiceID(26)` + `setCommandID(1)` ⇒ **service `0x1A` / command `0x01`**。
     * - 载荷 = `TLV { tag=0x01, len=1字节(=UTF-8 字节数), value=账号字符串的原始字节 }`
     *   （见 [accountPayload]）。
     *
     * ⚠ **与 [COMMAND_ACCOUNT_SEND]（`0x1A05`）不是同一条命令**：
     * `0x1A05` 才有明确的**账号下发**构造点（`mrj.java` 的 `SendAccountToDeviceCommand`）
     * ⇒ **「把账号发给手表」走 `0x1A05`**。
     * ⚠ **前置能力位 `"1.19"`**（`configureSupportAuthenticDevice`）—— 表不支持就**不发**。
     */
    const val COMMAND_ACCOUNT: Int = 0x1A01

    /**
     * **确认用户选择**（service `0x1A` + command `0x06`）。
     *
     * ## 证据
     *
     * - 反编译 `defpackage/mri.java` ⇒ 载荷 = `TLV { tag=0x7F, len=4, value=000186A0 }`
     *   （`100000` = 成功码；`ego.i(100000)` 产出 **4 字节大端**）。
     *
     * ⚠ **有响应**（见 [COMMANDS_WITH_RESPONSE]）。
     */
    const val COMMAND_ACCOUNT_CONFIRM: Int = 0x1A06

    /**
     * **账号下发**（service `0x1A` + command `0x05`；官方 `SendAccountToDeviceCommand`）。
     *
     * ## 证据
     *
     * - 反编译 `defpackage/mrj.java`：类名 **`SendAccountToDeviceCommand`**，
     *   TAG `"1A05"`，`getCurrentCommandTag()` 返回 `"1A05"`
     *   ⇒ **`0x1A05` 就是账号下发命令**。
     * - 载荷构造见 `mrj.java:152-241`（见 [sendAccountPayload]）。
     * - 响应语义见 `mrj.java:383-453`（见 [parseAccountStatus]）。
     *
     * ## ⚠ 订正记录
     *
     * - 上一轮把 `0x1A05` 登记成「**定制化握手消息**（载荷未知）」⇒ **已被推翻**：
     *   `0x1A05` 是**账号下发**；真机抓包里那条 `0x1A05`（明文 20 字节）就是它。
     */
    const val COMMAND_ACCOUNT_SEND: Int = 0x1A05

    /**
     * **查表状态**（service `0x01` + command `0x3D`；官方 `queryWearStatus`）。
     *
     * ## 证据
     *
     * - 反编译 `defpackage/mry.java:375-385` ⇒ 载荷 = `TLV { tag=0x01, len=0 }`（即 `01 00`）。
     *
     * ⚠ **有响应**（见 [COMMANDS_WITH_RESPONSE]）。
     */
    const val COMMAND_WEAR_STATUS: Int = 0x013D

    /**
     * **关联信息**（service `0x01` + command `0x35`；官方 `DeviceSettingManager`）。
     *
     * ## 证据
     *
     * - 反编译 `defpackage/mle.java:546-555` ⇒ 载荷 = `TLV(0x01, 0x01)`（即 `01 01 01`）。
     *
     * ⚠ **「置一个开关为开」——具体是哪个开关未找到** ⇒ 载荷只照抄形态，**不编语义**。
     */
    const val COMMAND_LINKAGE_INFO: Int = 0x0135

    /**
     * **下发新静息心率能力**（service `0x07` + command `0x23`；官方 `HwHeartAbility`）。
     *
     * ## 证据
     *
     * - 反编译 `defpackage/npi.java:43-67` ⇒ 载荷 = `TLV(0x01, 00 00 00 01)`
     *   （即 `01 04 00 00 00 01`，**6 字节**；与官方抓包实测明文 6 字节吻合）。
     */
    const val COMMAND_RESTING_HEART_RATE_CAPABILITY: Int = 0x0723

    /**
     * **下发中高强度心率区间预置值**（service `0x07` + command `0x29`）。
     *
     * ## 证据
     *
     * - 反编译 `defpackage/npi.java:69-168` ⇒ 载荷 = **6 个 3 字节 TLV**，
     *   官方拼接顺序 = `01 | 02 | 06 | 03 | 04 | 05`（**注意 6 在 2 之后、3 之前**），
     *   共 **18 字节**（与官方抓包实测明文 18 字节吻合）。
     *
     * ⚠ **六个值的语义未确认**（`qjm` 的 `m()/b()/i()/c()/g()`）⇒ 只照抄**顺序与形态**。
     */
    const val COMMAND_HEART_RATE_RANGE_PRESET: Int = 0x0729

    /** 开自动心率（service `0x07` + command `0x17`）。 */
    const val COMMAND_AUTO_HEART_RATE: Int = 0x0717

    /** 开自动血氧（service `0x07` + command `0x24`）。 */
    const val COMMAND_AUTO_SPO2: Int = 0x0724

    /** 分钟数据计数（service `0x07` + command `0x0A`）。 */
    const val COMMAND_MINUTE_COUNT: Int = 0x070A

    /** 按块取分钟数据（service `0x07` + command `0x0B`）。 */
    const val COMMAND_MINUTE_BLOCK: Int = 0x070B

    /**
     * **官方关联收尾序列**（**真机抓包实测的 phone→watch 顺序**）。
     *
     * ```
     * 0x0107 → 0x0105 → 0x0102 → 0x0103 → 0x0137 → 0x1A05
     *        → 0x0131 → 0x0135 → 0x013E → 0x013D → …
     * ```
     *
     * ## 订正记录（旧结论已被推翻）
     *
     * - ⚠ **能力查询 `0x0103` 在握手终结 `0x0137` 之前**（旧结论相反）；
     * - ⚠ 序列里的 **`0x1A05` 是「账号下发」**（`SendAccountToDeviceCommand`）——
     *   上一轮把它登记成「定制化握手消息」⇒ **已推翻**；
     * - ⚠ **`0x0135` 的语义只知其一角**（载荷是「置一个开关为开」，**具体开关未找到**）。
     *
     * ⚠ 抓包里 `0x013D` 之后还有 `…` ⇒ 本列表只是**已确认的前缀**。
     */
    val OFFICIAL_ASSOCIATION_TAIL_COMMANDS: List<Int> = listOf(
        COMMAND_DEVICE_INFO, // 0x0107
        COMMAND_SET_DEVICE_TIME, // 0x0105
        COMMAND_SUPPORTED_SERVICES, // 0x0102
        COMMAND_CAPABILITY_QUERY, // 0x0103
        COMMAND_EXTENDED_BITMAP, // 0x0137
        COMMAND_ACCOUNT_SEND, // 0x1A05
        COMMAND_SET_BITMAP, // 0x0131
        COMMAND_LINKAGE_INFO, // 0x0135
        COMMAND_PRIMARY_DEVICE, // 0x013E
        COMMAND_WEAR_STATUS, // 0x013D,
    )

    /**
     * **本仓的关联收尾命令顺序**（= [OFFICIAL_ASSOCIATION_TAIL_COMMANDS] + 本仓追加项）。
     *
     * ```
     * 0x0107 → 0x0105 → 0x0102 → 0x0103 → 0x0137 → 0x1A05
     *        → 0x0131 → 0x0135 → 0x013E → 0x013D
     *        → 0x1A01 → 0x0130 → 0x0108 → 0x0717 → 0x0724
     * ```
     *
     * ⚠ **追加项在官方抓包序列里的位置未确认**（`0x1A01` 的官方位置尤其未确认）
     * ⇒ 只保证**已确认前缀的相对顺序**不被改动。
     */
    val ASSOCIATION_TAIL_COMMANDS: List<Int> =
        OFFICIAL_ASSOCIATION_TAIL_COMMANDS + listOf(
            COMMAND_ACCOUNT, // 0x1A01
            COMMAND_PROTOCOL_CONSENT, // 0x0130
            COMMAND_BATTERY, // 0x0108
            COMMAND_AUTO_HEART_RATE, // 0x0717
            COMMAND_AUTO_SPO2, // 0x0724
        )

    /**
     * **不等响应**的命令（**发了就当成了**）。
     *
     * ⚠ `0x013E`（主设备）**不回包** ⇒ 接线时**不能**等它。
     */
    val COMMANDS_WITHOUT_RESPONSE: Set<Int> = setOf(COMMAND_PRIMARY_DEVICE)

    /**
     * **已确认有响应**的命令（**可以等回包**）。
     *
     * ⚠ 本集合只登记**反编译 / 真机抓包已确认**有响应的命令；
     * **未列出的命令不代表无响应**（只是**未确认**）⇒ 接线时以真机实测为准。
     */
    val COMMANDS_WITH_RESPONSE: Set<Int> = setOf(
        COMMAND_ACCOUNT_CONFIRM, // 0x1A06
        COMMAND_WEAR_STATUS, // 0x013D
    )

    /** 协议同意（`0x0130`）里**子 TLV 组**的数量。 */
    const val CONSENT_GROUP_COUNT: Int = 3

    // ------------------------------------------------------------------ 固定常量

    /**
     * 能力位图查询载荷的**容器 tag**（`0x81`）。
     *
     * ⚠ 官方 TLV 解析器（`cqh.java:13`）：**tag ≥ 0x80 即容器**（其 value 递归解析）。
     * ⚠ 官方写的是 `cph.f(TsExtractor.TS_STREAM_TYPE_AC3)`，
     * 而 `TS_STREAM_TYPE_AC3 = 129 = 0x81`（ExoPlayer 常量表里借用的常量池），
     * `cph.f()` 取**最短大端字节** ⇒ 单字节 `0x81`。
     */
    const val CAPABILITY_QUERY_CONTAINER_TAG: Int = 0x81

    /** 写设备时间的载荷长度（字节）—— **6**（4 字节秒 + 2 字节时区）。 */
    const val SET_DEVICE_TIME_PAYLOAD_BYTES: Int = 6

    /** 设备版本 / 信息要问的 **TLV 标签**（每个都是**空值**）。 */
    val DEVICE_INFO_TAGS: List<Int> = listOf(1, 2, 7, 9, 10, 17, 18, 19, 32, 33, 34, 35)

    /** **容器** TLV 的标签（`0x81`）—— 分钟数据块用它装子 TLV。 */
    const val TAG_CONTAINER: Int = 0x81

    /** 分钟条目 TLV 的标签（`0x84`）—— **每个分钟一个**。 */
    const val TAG_MINUTE: Int = 0x84

    /** 子 TLV 标签：**块号** / **块数**（2 字节大端）。 */
    const val TAG_BLOCK_NUMBER: Int = 0x02

    /**
     * 子 TLV 标签：**块号**（2 字节大端）—— **块响应（`0x070B`）里用的是它**。
     *
     * ⚠ **2026-11-19 真机实测**：块响应 = `81 { 0d = 块号, 03 = 块起始秒, 0x84 × N }`
     * ⇒ **块号在块响应里的 tag 是 `0x0d`**；而**计数响应**（`0x070A`）里的「块数」用的是
     * [TAG_BLOCK_NUMBER]（`0x02`）⇒ **两条响应用的 tag 不同**（此前一处按 `0x02` 找块号 ⇒ 取不到）。
     */
    const val TAG_BLOCK_INDEX: Int = 0x0D

    /** 子 TLV 标签：**块起始 unix 秒**（4 字节大端）。 */
    const val TAG_BLOCK_START: Int = 0x03

    /** 子 TLV 标签：**时间区间起始**（4 字节大端，`0x070A` 请求的顶层 tag3）。 */
    const val TAG_RANGE_START: Int = 0x03

    /** 子 TLV 标签：**时间区间结束**（4 字节大端，`0x070A` 请求的顶层 tag4）。 */
    const val TAG_RANGE_END: Int = 0x04

    /** 子 TLV 标签：**分钟的原始字节**（`0x84` 内）。 */
    const val TAG_MINUTE_RAW: Int = 0x06

    /**
     * **1 字节长度字段**能安全表示的最大值（字节）—— **127**。
     *
     * ⚠ 本协议的 TLV 长度默认是 **VarInt**（大端 7 位组）⇒ `≥ 128` 的长度会与
     * VarInt 的**续位标志**撞车 ⇒ 宽度为 1 字节时**上限取 127**。
     */
    const val MAX_SINGLE_BYTE_LENGTH: Int = 0x7F

    /** 账号下发（`0x1A05`）响应里**账号状态码**的 TLV 标签（`0x02`）。 */
    const val TAG_ACCOUNT_STATUS: Int = 0x02

    /** **账号下发**（`0x1A05`）载荷的**恒定头部**（`1A 05 01`）。 */
    private val ACCOUNT_SEND_HEADER: ByteArray = byteArrayOf(0x1A, 0x05, 0x01)

    // ------------------------------------------------------------------ 0x0103 能力位图查询

    /**
     * **能力位图查询**（`0x0103`）的明文载荷（**官方字节级对齐**）。
     *
     * ```
     * 0x81 <varint totalSize> <service 条目…>
     *
     * service 条目 = 0x02 0x01 <varint svcId>
     *             + 0x03 <varint n> <varint cmdId…>
     * ```
     *
     * - `0x81` = **容器 tag**（官方 TLV 解析器：`tag ≥ 0x80` 即容器，见 `cqh.java:13`）；
     * - `totalSize` = **service 条目区**的字节数（= 容器的长度）。
     *
     * ## ⚠⚠ 载荷里**绝不能**出现命令字 `01 03`
     *
     * 官方 5A 帧的物理结构：
     * ```
     * [serviceId][commandId]   ← 2 字节，【明文】，不加密
     * [7C 01 01][7D len IV][7E len ct]
     *    ct = AES-GCM(key, IV, 明文载荷) ‖ 16 字节 tag
     * ```
     * ⇒ **命令字由 [HuaweiCryptoChannel.encrypt] 在密文外拼**（`payload[0]/[1]`）
     * ⇒ 载荷里再写一遍 ⇒ 表侧解密后第一个 tag 变成 `0x01` 而不是 `0x81`
     * ⇒ **TLV 解析失败 ⇒ 静默丢帧 ⇒ 一帧回包都没有**（2026-11-19 真机实测）。
     *
     * ⚠ 官方源码里那段 `put((byte) 1).put((byte) 3)` **就是命令字**
     * （serviceId=1 / commandId=3），**不是** TLV 的 tag+length ⇒ 别误读成「多一层壳」。
     *
     * ⚠ **位序不会因为少问几个 service 而错位** —— 位图是**按 service 独立**
     * 按 `cot.b(z).get(svcId)` 的下标排列（`ckd.java:222`）⇒ 少问只是少几个 key。
     *
     * @param entries 每个 service 要问的 commandId 列表（**必须是官方顺序表的完整列表**
     *   —— 见 [HuaweiCommandOrder.OFFICIAL]；**只发子集会让位图错位**）。
     */
    fun capabilityQueryPayload(entries: List<HuaweiCapabilityQueryEntry>): ByteArray {
        val region = ByteArrayOutputStream()
        for (entry in entries) {
            require(entry.serviceId in 0..0xFF) {
                "serviceId 必须是 1 字节：${entry.serviceId}"
            }
            region.put(0x02)
            region.put(0x01)
            region.put(HuaweiTlvCodec.writeVarInt(entry.serviceId))
            region.put(0x03)
            region.put(HuaweiTlvCodec.writeVarInt(entry.commandIds.size))
            for (commandId in entry.commandIds) {
                require(commandId in 0..0xFF) {
                    "commandId 必须是 1 字节：$commandId"
                }
                region.put(HuaweiTlvCodec.writeVarInt(commandId))
            }
        }
        val body = region.toByteArray()
        val out = ByteArrayOutputStream()
        // ⚠ **只有 TLV**（容器 tag + 长度 + 条目区）——⚠ **命令字由加密层在密文外拼**，
        //   这里再写一遍 ⇒ 表侧解密后第一个 tag 变成 0x01 ⇒ TLV 解析失败 ⇒ 静默丢帧
        out.put(CAPABILITY_QUERY_CONTAINER_TAG)
        out.put(HuaweiTlvCodec.writeVarInt(body.size))
        out.put(body)
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ 0x0105 写设备时间

    /**
     * **写设备时间**（`0x0105`）的明文载荷（**固定 6 字节**）。
     *
     * ```
     * [4B unix 秒（大端）][2B 时区（大端）]
     * ```
     *
     * ⚠ 时区字段 = `(小时 | 0x80(负)) << 8` —— **目前只验证过 `0x0000`**（UTC）
     * ⇒ 默认值取 0；带偏移时按上面的公式编码（**未真机验证**）。
     *
     * @param unixSeconds unix 秒（**大端 4 字节**；超出 32 位 ⇒ 抛异常）。
     * @param timezoneOffsetHours 时区偏移（小时，向东为正）。
     */
    fun setDeviceTimePayload(unixSeconds: Long, timezoneOffsetHours: Int = 0): ByteArray {
        require(unixSeconds in 0..0xFFFFFFFFL) { "unix 秒超出 32 位无符号范围：$unixSeconds" }
        val out = ByteArray(SET_DEVICE_TIME_PAYLOAD_BYTES)
        out[0] = ((unixSeconds shr 24) and 0xFF).toByte()
        out[1] = ((unixSeconds shr 16) and 0xFF).toByte()
        out[2] = ((unixSeconds shr 8) and 0xFF).toByte()
        out[3] = (unixSeconds and 0xFF).toByte()
        val timezone = timezoneField(timezoneOffsetHours)
        out[4] = ((timezone shr 8) and 0xFF).toByte()
        out[5] = (timezone and 0xFF).toByte()
        return out
    }

    /**
     * **时区字段**（2 字节）：`(小时 | 0x80(负)) << 8`。
     *
     * ⚠ **只有 `0x0000` 被真机验证过**；其余值按公式编码（**未验证**）。
     */
    fun timezoneField(offsetHours: Int): Int {
        require(offsetHours in -24..24) { "时区偏移超出合理范围：$offsetHours" }
        val magnitude = kotlin.math.abs(offsetHours) and 0x7F
        val sign = if (offsetHours < 0) 0x80 else 0x00
        return ((magnitude or sign) shl 8) and 0xFFFF
    }

    // ------------------------------------------------------------------ 0x0107 设备版本 / 信息

    /**
     * **设备版本 / 信息**（`0x0107`）的明文载荷：**一串空 TLV**。
     *
     * ```
     * 01 00 02 00 07 00 09 00 0a 00 11 00 12 00 13 00 20 00 21 00 22 00 23 00
     * ```
     *
     * （标签 = [DEVICE_INFO_TAGS]；每个 TLV 的**值都是空的**。）
     */
    fun deviceInfoPayload(): ByteArray =
        HuaweiTlvCodec.build(DEVICE_INFO_TAGS.map { HuaweiTlv(it, ByteArray(0)) })

    // ------------------------------------------------------------------ 0x0703 取今日汇总

    /**
     * **取今日汇总**（`0x0703`）的明文载荷：`01 00`（**一个空 TLV**）。
     */
    fun todaySummaryPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, ByteArray(0))))

    // ------------------------------------------------------------------ 0x0704 按帧数取健康数据

    /**
     * **按帧数取健康数据**（`0x0704`）的明文载荷。
     *
     * ```
     * 01 01 00                      ← TLV(0x01, 值 = 0x00)
     * 03 04 <start 大端 4 字节>      ← TLV(0x03)
     * 04 04 <end   大端 4 字节>      ← TLV(0x04)（**可选**）
     * ```
     *
     * @param startUnixSeconds 起始 unix 秒。
     * @param endUnixSeconds 结束 unix 秒；`null` = **不带结束时间**。
     */
    fun healthByFrameCountPayload(startUnixSeconds: Long, endUnixSeconds: Long? = null): ByteArray {
        val tlvs = mutableListOf(
            HuaweiTlv(0x01, byteArrayOf(0x00)),
            HuaweiTlv(0x03, uint32BigEndian(startUnixSeconds)),
        )
        if (endUnixSeconds != null) {
            tlvs += HuaweiTlv(0x04, uint32BigEndian(endUnixSeconds))
        }
        return HuaweiTlvCodec.build(tlvs)
    }

    // ------------------------------------------------------------------ 0x0708 按帧取健康数据

    /**
     * **按帧取健康数据**（`0x0708`）的明文载荷。
     *
     * ```
     * 81 <varint len> 01 02 <i 大端 2 字节> 03 02 <i2 大端 2 字节>
     * ```
     *
     * （外层 `0x81` 是**容器** TLV；内层是 `TLV(0x01)` 与 `TLV(0x03)`。）
     *
     * ⚠ 两个索引的**确切含义未确证**（反编译只给出了布局）⇒ 名字保持中性。
     *
     * @param frameIndex 内层 `TLV(0x01)` 的 2 字节大端值。
     * @param frameIndex2 内层 `TLV(0x03)` 的 2 字节大端值。
     */
    fun healthByFramePayload(frameIndex: Int, frameIndex2: Int): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x01, uint16BigEndian(frameIndex)),
                HuaweiTlv(0x03, uint16BigEndian(frameIndex2)),
            ),
        )
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))
    }

    // ------------------------------------------------------------------ 0x070E 设上报阈值

    /**
     * **设上报阈值**（`0x070E`）的明文载荷。
     *
     * ```
     * 81 <varint len> 02 05 <id 1B> <flag 1B> <阈值 大端 2B> <ext 1B> …
     * ```
     *
     * （外层 `0x81` 是**容器** TLV；每个子项是 `TLV(0x02, 5 字节)`。）
     *
     * @param items 每个上报项（`id` / `flag` / 阈值 / 扩展字节）。
     */
    fun setReportThresholdPayload(items: List<HuaweiReportThreshold>): ByteArray {
        val inner = ByteArrayOutputStream()
        for (item in items) {
            val value = byteArrayOf(
                item.id.toByte(),
                item.flag.toByte(),
                ((item.threshold shr 8) and 0xFF).toByte(),
                (item.threshold and 0xFF).toByte(),
                item.extended.toByte(),
            )
            inner.put(HuaweiTlvCodec.build(listOf(HuaweiTlv(0x02, value))))
        }
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner.toByteArray())))
    }

    // ------------------------------------------------------------------ 0x070F 开设备上报

    /**
     * **开设备上报**（`0x070F`）的明文载荷：`01 01 01`（`TLV(0x01, 值 = 0x01)`）。
     */
    fun enableReportPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x01))))

    // ------------------------------------------------------------------ 0x0102 支持服务

    /**
     * **支持服务**（`0x0102`）的明文载荷：`TLV(0x01, 服务 id 字节序列)`。
     *
     * ```
     * 01 <varint len> <svcId…>
     * ```
     *
     * ⚠ **没有 count 前缀**（官方 `ckh.java:79-83`：命令字 `01 02` 之后是
     * `01` + `varint(46)` + **46 个 serviceId 字节**）⇒ 那个 varint 是 **TLV 的长度**，
     * **不是**元素个数 ⇒ 我们多塞一个 count ⇒ **与官方不一致**（2026-11-19 反编译订正）。
     *
     * ⚠ 官方是问**全部 46 个候选 service**（`cot.e()` 去掉第 0 个）；我们只问已确证可用的几个
     * ⇒ **响应位图仍按 46 个候选排列**（位图与请求无关）⇒ 解析时要用
     * [HuaweiCommandOrder.SERVICE_ORDER] 对齐下标。
     *
     * @param serviceIds 要问的服务 id（如 `1` / `7`）。
     */
    fun supportedServicesPayload(serviceIds: List<Int>): ByteArray {
        val out = ByteArrayOutputStream()
        for (serviceId in serviceIds) {
            require(serviceId in 0..0xFF) { "serviceId 必须是 1 字节：$serviceId" }
            out.put(serviceId)
        }
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, out.toByteArray())))
    }

    /**
     * 解析 **支持服务**（`0x0102`）响应。
     *
     * ## 两种形态都认（**不猜**）
     *
     * | 形态 | 判据 | 含义 |
     * |---|---|---|
     * | **官方** | `TLV(0x01)` 的值是 **hex 字符串**，解出 **46 个字节** | 每个字节 = 一个候选 service 的支持位（`01` = 支持）⇒ 按 [HuaweiCommandOrder.SERVICE_ORDER] 的**下标 +1** 对齐（官方 `ckh.java:121`：`list2.add(1)` 无条件加 service 1，再 `list.get(i + 1)`） |
     * | 旧形态 | 值是 `varint count` + 若干 id | 直接就是 id 列表 |
     *
     * ⚠ 判不出来 ⇒ 返回**空列表**（**绝不编造**服务列表）。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     */
    fun parseSupportedServices(payload: ByteArray): List<Int> {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return emptyList()
        val value = HuaweiTlvCodec.find(tlvs, 0x01)?.value ?: return emptyList()
        val candidates = HuaweiCommandOrder.SERVICE_ORDER

        // 形态 A（官方）：值是 hex 字符串，解出的字节数 = 候选 service 数 - 1（第 0 个 service 1 无条件）
        val text = value.toString(Charsets.US_ASCII)
        val isHex = text.length >= 2 && text.length % 2 == 0 &&
            text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        if (isHex) {
            val bytes = ByteArray(text.length / 2) { i ->
                text.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            if (bytes.size == candidates.size - 1) {
                val result = mutableListOf(1) // ⚠ 官方无条件包含 service 1
                bytes.forEachIndexed { index, byte ->
                    if (byte.toInt() == 1) {
                        val serviceId = candidates.getOrNull(index + 1) ?: return@forEachIndexed
                        result += serviceId
                    }
                }
                return result
            }
        }

        // 形态 B（旧）：varint count + id 列表
        val count = HuaweiTlvCodec.readVarInt(value, 0) ?: return emptyList()
        val result = mutableListOf<Int>()
        var offset = count.nextOffset
        repeat(count.value) {
            val id = HuaweiTlvCodec.readVarInt(value, offset) ?: return result
            result += id.value
            offset = id.nextOffset
        }
        return result
    }

    // ------------------------------------------------------------------ 0x0137 扩展位图

    /**
     * **扩展位图**（`0x0137`）请求的明文载荷：**tag1 空值**（`01 00`）。
     *
     * ⚠ 响应才是位图（`tag1` = 位图字节）⇒ 用 [parseExtendedBitmap] 解析。
     */
    fun extendedBitmapRequestPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, ByteArray(0))))

    /**
     * 解析 **扩展位图**（`0x0137`）响应里的位图。
     *
     * ⚠ **bit N = `byte[N >> 3]` 的 bit(`N & 7`)**，**LSB first**
     * （bit 0 = 最低位）。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return **置位的 bit 序号**集合；**TLV 解析不了 ⇒ 空集合**。
     */
    fun parseExtendedBitmap(payload: ByteArray): Set<Int> {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return emptySet()
        val bitmap = HuaweiTlvCodec.find(tlvs, 0x01)?.value ?: return emptySet()
        return HuaweiBitmap.enabledBits(bitmap)
    }

    // ------------------------------------------------------------------ 0x0131 设置位图

    /**
     * **设置位图**（`0x0131`）的明文载荷：`TLV(0x01, 位图字节)`。
     *
     * ⚠ **位图的语义（是「替换」还是「按掩码置位」）规格未给** ⇒ 这里只**照抄形态**
     * （与 `0x0137` 的响应同一个位图布局），**不猜语义**。
     *
     * @param bitmap 位图字节（bit N = `byte[N >> 3]` 的 bit(`N & 7)`，LSB first）。
     */
    fun setBitmapPayload(bitmap: ByteArray): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, bitmap)))

    // ------------------------------------------------------------------ 0x1A01 账号下发

    /** 账号 TLV 的**标签**（`0x01`）。 */
    const val TAG_ACCOUNT: Int = 0x01

    /**
     * **账号下发**（`0x1A05`；官方 `SendAccountToDeviceCommand`）的明文载荷。
     *
     * ```
     * 1A 05 01 | <VarInt 账号字节数> | <账号的 UTF-8 原始字节…> | 03 01 01
     * ```
     *
     * ## 证据（反编译 `defpackage/mrj.java:152-241`）
     *
     * - 头部 `1A 05 01` **恒定**；
     * - `strB` = 本地存的 **USER_ID**（= 账号）；`bArr` = `ego.b(strB)` = **账号的 UTF-8 原始字节**；
     *   `length` = **字节数**（VarInt 编码）；
     * - `03 01 01` = 「**支持差异化账号配对优化**」的标记
     *   （官方在能力位 `egs.e(deviceInfo, 172)` 为真时才带 ⇒ **我们默认带上**：
     *   我们就是自写客户端 ⇒ 等价于「支持」）；
     * - `04 01 <accountType>`（账号类型）、`05/06`（账号附加信息 `accountInfo(1010/1014)`）、
     *   `07`（GPS 国家）、`08`（语言地区）、`09 01 <isEurope>`（欧洲标识）
     *   —— **全部依赖官方 App 的账号体系 ⇒ 我们没有 ⇒ 全部不带**。
     *
     * ## ⚠ 空账号
     *
     * - 官方在「没登录」时把 `strB` 置成**空串**并照发 ⇒ 载荷 = `1A 05 01 | 00 | 03 01 01`
     *   ⇒ **官方在「没登录」时确实会发空账号**
     *   （与 `0x1A01` 的「整个不发」**两种空语义**）⇒ 本构造器**能表达空账号**。
     *
     * @param accountId 账号 ID（**HMS Account 的 `uid`**，App 内叫 `huid`；
     *   **不是手机号 / 邮箱 / 昵称**；**长度不固定** ⇒ 禁止写死 17 位）。
     *   **空串 = 官方「没登录」的形态**（会照发）。
     */
    fun sendAccountPayload(accountId: String): ByteArray {
        val value = accountId.trim().toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.put(ACCOUNT_SEND_HEADER)
        out.put(HuaweiTlvCodec.writeVarInt(value.size))
        out.put(value)
        // 「支持差异化账号配对优化」标记（官方条件带 ⇒ 我们默认带）
        out.put(HuaweiTlvCodec.build(listOf(HuaweiTlv(0x03, byteArrayOf(0x01)))))
        return out.toByteArray()
    }

    /**
     * **账号下发响应里的「账号状态码」**（官方 `mrj.java:383-453`）。
     *
     * - 官方解析响应 TLV 里 **tag = `0x02`** 的值：
     *   - **`1` ⇒ 「账号不一致」**（官方会转 `0x1A06` 并报错）；
     *   - 其它值（`0` = 未验证、`4` = 已验证）⇒ 账号**不**不一致，继续下一步。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return 账号状态码；**没有 tag `0x02` / TLV 解不了 ⇒ null**。
     */
    fun parseAccountStatus(payload: ByteArray): Int? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        val tlv = tlvs.firstOrNull { it.tag == TAG_ACCOUNT_STATUS } ?: return null
        return tlv.asUInt().toInt()
    }

    /**
     * **账号（`0x1A01`）**的明文载荷：`TLV(0x01, 账号字节)`。
     *
     * ```
     * 01 <len> <账号字符串的 UTF-8 原始字节…>
     * ```
     *
     * ## 证据（反编译 `defpackage/msc.java`，TAG `HwGetAccountIdUtil`）
     *
     * - `strC = hex(huid)`；`strE = len(strC)/2`（**1 字节**）；`strE2 = "01"`；
     *   写入 `tag || len || hex 解码后的原始字节`
     *   ⇒ **value 就是账号字符串的原始字节**，长度 = **字节数**（**不是 hex 串**）。
     *
     * ## ⚠ 空账号**不构造载荷**
     *
     * - 官方 `msc.java:34-39` 判空后**直接 `return`** ⇒ 账号为空时**根本不发这条命令**
     *   ⇒ **绝不构造「空账号 / 单字节 `0x00`」**（旧结论作废）。
     *
     * ## ⚠ 与 [COMMAND_ACCOUNT_SEND]（`0x1A05`）的**两种空语义**
     *
     * - `0x1A01`：**空 ⇒ 整个不发**；
     * - `0x1A05`：**空 ⇒ 照发**（`1A 05 01 00 03 01 01`）。
     *
     * @param accountId 账号 ID（**HMS Account 的 `uid`**，App 内叫 `huid`；
     *   **不是手机号 / 邮箱 / 昵称**；**长度不固定** ⇒ 禁止写死 17 位）。
     * @throws IllegalArgumentException 账号为空 / 全是空白。
     */
    fun accountPayload(accountId: String): ByteArray {
        val trimmed = accountId.trim()
        require(trimmed.isNotEmpty()) {
            "账号不能为空：官方在账号为空时**根本不下发** 0x1A01（msc.java:34-39）"
        }
        val value = trimmed.toByteArray(Charsets.UTF_8)
        require(value.size <= MAX_SINGLE_BYTE_LENGTH) {
            "账号的 UTF-8 字节数不能超过 $MAX_SINGLE_BYTE_LENGTH（官方长度字段只有 1 字节）：${value.size}"
        }
        // ⚠ 本仓长度编码是 VarInt ⇒ 值 ≤ 127 字节时与官方的「1 字节长度」**逐字节相同**
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(TAG_ACCOUNT, value)))
    }

    /**
     * **这条账号命令该不该发**（**明确的判定入口**）。
     *
     * - 判定口径统一在 [HuaweiAccountId]（长度 4~32、拒绝 `"0"` / `"0000000000"` /
     *   `"com.huawei.health"`）；
     * - ⚠ **官方还有前置能力位 `"1.19"`**（`configureSupportAuthenticDevice`）——
     *   **表不支持就不发**（能力位判定在会话层，**不在本文件**）。
     *
     * @param accountId 用户填写的账号 ID。
     */
    fun shouldSendAccount(accountId: String?): Boolean = HuaweiAccountId.isValid(accountId)

    // ------------------------------------------------------------------ 0x1A06 确认用户选择

    /**
     * **确认用户选择**（`0x1A06`）的明文载荷：`TLV { tag=0x7F, len=4, value=000186A0 }`。
     *
     * ```
     * 7F 04 00 01 86 A0
     * ```
     *
     * ## 证据（反编译 `defpackage/mri.java`）
     *
     * - `ego.i(100000)` 产出 **4 字节大端** `00 01 86 A0`（`100000` = 成功码）。
     */
    fun accountConfirmPayload(): ByteArray =
        HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(
                    HuaweiBusinessResponse.TAG_RESULT_CODE,
                    uint32BigEndian(HuaweiBusinessResponse.RESULT_CODE_SUCCESS.toLong()),
                ),
            ),
        )

    // ------------------------------------------------------------------ 0x013D 查表状态

    /**
     * **查表状态**（`0x013D`；官方 `queryWearStatus`）的明文载荷：`TLV { tag=0x01, len=0 }`。
     *
     * ```
     * 01 00
     * ```
     *
     * ## 证据（反编译 `defpackage/mry.java:375-385`）
     */
    fun wearStatusPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, ByteArray(0))))

    // ------------------------------------------------------------------ 0x0135 关联信息

    /**
     * **关联信息**（`0x0135`；官方 `DeviceSettingManager`）的明文载荷。
     *
     * ```
     * 01 01 01
     * ```
     *
     * ## 证据（反编译 `defpackage/mle.java:546-555`）
     *
     * - `TLV(tag=0x01, len=1, value=0x01)` ⇒ **「置一个开关为开」**。
     *
     * ⚠ **具体是哪个开关未找到** ⇒ 只照抄形态，**不编语义**。
     */
    fun linkageInfoPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x01))))

    // ------------------------------------------------------------------ 0x0723 / 0x0729 心率能力下发

    /**
     * **下发新静息心率能力**（`0x0723`；官方 `HwHeartAbility`）的明文载荷。
     *
     * ```
     * 01 04 00 00 00 01
     * ```
     *
     * ## 证据（反编译 `defpackage/npi.java:43-67`）
     *
     * - `TLV(tag=0x01, len=4, value=00 00 00 01)` ⇒ **6 字节**，
     *   与官方抓包实测明文 **6 字节**吻合。
     */
    fun restingHeartRateCapabilityPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x00, 0x00, 0x00, 0x01))))

    /**
     * **下发中高强度心率区间预置值**（`0x0729`）的明文载荷。
     *
     * ```
     * 01 01 <v1> | 02 01 <v2> | 06 01 <v6> | 03 01 <v3> | 04 01 <v4> | 05 01 <v5>
     * ```
     *
     * ## 证据（反编译 `defpackage/npi.java:69-168`）
     *
     * - **6 个 3 字节 TLV**，官方拼接顺序 = `01 | 02 | 06 | 03 | 04 | 05`
     *   （⚠ **6 在 2 之后、3 之前**）⇒ 共 **18 字节**，
     *   与官方抓包实测明文 **18 字节**吻合。
     *
     * ⚠ **六个值的语义未确认**（`qjm` 的 `m()/b()/i()/c()/g()`）
     * ⇒ 只照抄**顺序与形态**，**不编语义**。
     *
     * @param v1 官方顺序里的**第 1 个**值（TLV tag `0x01`）。
     * @param v2 官方顺序里的**第 2 个**值（TLV tag `0x02`）。
     * @param v6 官方顺序里的**第 3 个**值（TLV tag `0x06`）—— ⚠ **官方就是排在第 3 位**。
     * @param v3 官方顺序里的**第 4 个**值（TLV tag `0x03`）。
     * @param v4 官方顺序里的**第 5 个**值（TLV tag `0x04`）。
     * @param v5 官方顺序里的**第 6 个**值（TLV tag `0x05`）。
     */
    fun heartRateRangePresetPayload(
        v1: Int,
        v2: Int,
        v6: Int,
        v3: Int,
        v4: Int,
        v5: Int,
    ): ByteArray {
        val values = listOf(v1, v2, v6, v3, v4, v5)
        val tags = listOf(0x01, 0x02, 0x06, 0x03, 0x04, 0x05)
        return HuaweiTlvCodec.build(
            tags.mapIndexed { index, tag ->
                val value = values[index]
                require(value in 0..0xFF) { "TLV $tag 的值必须是 1 字节：$value" }
                HuaweiTlv(tag, byteArrayOf(value.toByte()))
            },
        )
    }

    // ------------------------------------------------------------------ 结果码解析

    /**
     * **通用结果码解析**（取**首个** tag `0x7F` 的 TLV 的值，按 **4 字节大端**解读）。
     *
     * ## 结果码约定
     *
     * - **无独立 ack 命令**；**响应里首个 TLV tag `0x7F`** = 结果码；
     * - **值 `100000` = 成功**（`mri.java:105-107` 的 `ego.i(100000)` = **4 字节大端**）。
     *
     * ## ⚠ 与 [HuaweiBusinessResponse.resultCodeOf] 的差别
     *
     * - [HuaweiBusinessResponse.resultCodeOf]：**首个 TLV 必须是 `0x7F`**，
     *   且**先按 VarInt 解**、解不完整个值才回退到大端整数；
     * - [parseResultCode]：**在整串 TLV 里找第一个 `0x7F`**，值**只按大端整数**解读。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return 结果码；**没有 `0x7F` / TLV 解不了 ⇒ null**。
     */
    fun parseResultCode(payload: ByteArray): Int? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        val tlv = tlvs.firstOrNull { it.tag == HuaweiBusinessResponse.TAG_RESULT_CODE } ?: return null
        return tlv.asUInt().toInt()
    }

    // ------------------------------------------------------------------ 0x0130 协议同意

    /**
     * **协议同意**（`0x0130`）的明文载荷：**`0x81` 容器内 3 组子 TLV**。
     *
     * ```
     * 81 <varint len> <组1> <组2> <组3>
     * ```
     *
     * 每组 = **一个容器 TLV**（标签 `0x01` / `0x02` / `0x03`），值 = 该组的子 TLV。
     *
     * ⚠ **每组装什么规格没给** ⇒ 由调用方给（本实现**不编造**同意项的语义）。
     *
     * @param groups **恰好 3 组**（每组是一串子 TLV）。
     */
    fun protocolConsentPayload(groups: List<List<HuaweiTlv>>): ByteArray {
        require(groups.size == CONSENT_GROUP_COUNT) {
            "协议同意必须是 $CONSENT_GROUP_COUNT 组：${groups.size}"
        }
        val inner = groups.mapIndexed { index, group ->
            HuaweiTlv(index + 1, HuaweiTlvCodec.build(group))
        }
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, HuaweiTlvCodec.build(inner))))
    }

    // ------------------------------------------------------------------ 0x013E 主设备

    /** `relationShip` = **主设备**（官方 `"main_relationship"`）。 */
    const val PRIMARY_RELATIONSHIP_MAIN: Int = 1

    /** `relationShip` = **辅助设备**（官方 `"assistant_relationship"`）。 */
    const val PRIMARY_RELATIONSHIP_ASSISTANT: Int = 2

    /**
     * **设为主设备**（`0x013E`）的明文载荷。
     *
     * ```
     * 01 01 <relationShip>                        ← TLV1：1 字节关系（1 = 主 / 2 = 辅助）
     * 02 <len VarInt> <deviceName 的 UTF-8 字节…>  ← TLV2：**长度是 VarInt**
     * 03 01 00                                    ← TLV3：单字节 0x00
     * ```
     *
     * ## 证据（反编译 `defpackage/mry.java:294-317` + `:354-372`）
     *
     * ```java
     * String str2 = ego.e(1) + ego.e(strE.length() / 2) + strE;   // TLV1：len 1 字节
     * String str3 = ego.e(2) + ego.d(strC.length() / 2) + strC;   // TLV2：len **VarInt**
     * String str4 = str2 + str3 + (ego.e(3) + ego.e(strE2.length() / 2) + strE2); // TLV3
     * ```
     *
     * - `ego.e(int)` = **1 字节**长度；`ego.d(int)` = **VarInt** 长度（大端 7 位组）；
     * - TLV1 = **relationShip**（`1` = `"main_relationship"`、`2` = `"assistant_relationship"`）；
     * - TLV2 = **deviceName**（主设备名）；
     * - TLV3 = int（官方传 **0** ⇒ 单字节 `0x00`）。
     *
     * ## ⚠ 算术自洽校验（定长假设被证伪）
     *
     * - 官方抓包 `0x013E` 明文 **33 字节**
     *   ⇒ `TLV1(3) + TLV2(1 + varintLen + N) + TLV3(3) = 33`
     *   ⇒ **`varintLen + N = 26`**（`N` = 设备名的 UTF-8 **字节数**，官方写的是
     *   `strC.length() / 2`，`strC` = `hex(utf8(设备名))` ⇒ 正好是字节数）；
     * - 设备名 **N = 25 字节** ⇒ **`varintLen = 1`** ⇒ 长度字段是**单字节 VarInt** ✔；
     * - 反证：若长度字段是 **2 字节定长**，则 TLV2 的头占 3 字节
     *   ⇒ `N = 33 - 6 - 3 = 24` ⇒ 与「设备名 25 字节」**矛盾** ⇒ **定长假设被证伪**。
     * - ⇒ 三个 TLV **直接用 [HuaweiTlvCodec.build]**（本仓长度编码本来就是 VarInt）。
     *
     * ## ⚠ 旧结论作废
     *
     * - 上一轮把 TLV2 的长度写成 **2 字节定长** ⇒ **已更正为 VarInt**；
     * - 更早一版把三个 TLV 都写 `0x00` ⇒ **`relationShip = 0` 不在官方值域内**（非法）。
     *
     * ⚠ **这条命令不等响应**（见 [COMMANDS_WITHOUT_RESPONSE]）。
     *
     * @param relationship [PRIMARY_RELATIONSHIP_MAIN] / [PRIMARY_RELATIONSHIP_ASSISTANT]；
     *   **其它值 ⇒ 抛异常**。
     * @param deviceName 主设备名（UTF-8）。
     */
    fun primaryDevicePayload(
        relationship: Int = PRIMARY_RELATIONSHIP_MAIN,
        deviceName: String,
    ): ByteArray {
        require(
            relationship == PRIMARY_RELATIONSHIP_MAIN || relationship == PRIMARY_RELATIONSHIP_ASSISTANT,
        ) {
            "relationShip 只能是 $PRIMARY_RELATIONSHIP_MAIN（主设备）或 " +
                "$PRIMARY_RELATIONSHIP_ASSISTANT（辅助设备）：$relationship"
        }
        val nameBytes = deviceName.trim().toByteArray(Charsets.UTF_8)
        return HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x01, byteArrayOf(relationship.toByte())),
                HuaweiTlv(0x02, nameBytes),
                HuaweiTlv(0x03, byteArrayOf(0x00)),
            ),
        )
    }

    // ------------------------------------------------------------------ 0x0108 电量

    /**
     * **电量**（`0x0108`）请求的明文载荷：**tag1 空值**（`01 00`）。
     */
    fun batteryRequestPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, ByteArray(0))))

    // ------------------------------------------------------------------ 0x0717 / 0x0724 自动心率 / 血氧

    /**
     * **开/关自动心率**（`0x0717`）的明文载荷：`TLV(0x01, bool)`（`0x00` / `0x01`）。
     */
    fun autoHeartRatePayload(enabled: Boolean): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(if (enabled) 0x01 else 0x00))))

    /**
     * **开/关自动血氧**（`0x0724`）的明文载荷：`TLV(0x01, bool)`（`0x00` / `0x01`）。
     */
    fun autoSpo2Payload(enabled: Boolean): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(if (enabled) 0x01 else 0x00))))

    // ------------------------------------------------------------------ 0x070A 分钟数据计数

    /**
     * **分钟数据计数**（`0x070A`）请求的明文载荷。
     *
     * ```
     * 81 00                       ← 空的 0x81 容器（**长度 0**）
     * 03 04 <start 大端 4B>       ← 顶层 tag3
     * 04 04 <end   大端 4B>       ← 顶层 tag4
     * ```
     *
     * ⚠ **前面那个 `81 00` 是官方 App 真实发出去的**（不是我们猜的）：
     * 反编译 `mdv.e(long, long)`（= `FitnessSendCommandUtil` 的
     * `sendGetSampleFrameCountCmd` 的载荷构造）第一句就是
     * `byteBufferAllocate.put(bArr)`，其中 `bArr = {-127, 0}` = **`0x81 0x00`**。
     * ⇒ 它是一个**长度为 0 的 0x81 容器**，后面**平级**跟两个 TLV（**不是**被它包住）。
     *
     * ⚠ 此前本载荷**漏了这个前缀** ⇒ 表侧认不出请求格式 ⇒ 查不到块数。
     *
     * @param startUnixSeconds 起始 unix 秒。
     * @param endUnixSeconds 结束 unix 秒。
     */
    fun minuteCountPayload(startUnixSeconds: Long, endUnixSeconds: Long): ByteArray =
        HuaweiTlvCodec.build(
            listOf(
                // ⚠ 官方先发一个**空**的 0x81 容器（见上方证据）
                HuaweiTlv(TAG_CONTAINER, ByteArray(0)),
                HuaweiTlv(TAG_RANGE_START, uint32BigEndian(startUnixSeconds)),
                HuaweiTlv(TAG_RANGE_END, uint32BigEndian(endUnixSeconds)),
            ),
        )

    /**
     * 解析 **分钟数据计数**（`0x070A`）响应里的**块数**。
     *
     * ```
     * 81 { 2 = 块数（2B 大端） }
     * ```
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return 块数；**不是这个形态 / TLV 解不了 ⇒ null**。
     */
    fun parseMinuteBlockCount(payload: ByteArray): Int? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        val container = tlvs.firstOrNull { it.tag == TAG_CONTAINER } ?: return null
        val inner = HuaweiTlvCodec.parse(container.value) ?: return null
        return HuaweiTlvCodec.find(inner, TAG_BLOCK_NUMBER)?.asUInt()?.toInt()
    }

    // ------------------------------------------------------------------ 0x070B 按块取分钟数据

    /**
     * **按块取分钟数据**（`0x070B`）请求的明文载荷。
     *
     * ```
     * 81 04 02 02 <块号 大端 2B>
     * ```
     *
     * （`0x81` 容器里只有 tag2 = **块号**。）
     *
     * @param blockNumber 块号（2 字节大端）。
     */
    fun minuteBlockPayload(blockNumber: Int): ByteArray {
        val inner = HuaweiTlvCodec.build(listOf(HuaweiTlv(TAG_BLOCK_NUMBER, uint16BigEndian(blockNumber))))
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(TAG_CONTAINER, inner)))
    }

    /**
     * 解析 **按块取分钟数据**（`0x070B`）响应里的**块号**。
     *
     * ⚠ **块号在块响应里的 tag 是 `0x0d`，不是 `0x02`**（2026-11-19 真机实测）：
     * 块响应 = `81 { 0d = 块号（2B 大端）, 03 = 块起始秒（4B）, 0x84 × N }`
     * ⇒ 而**计数**响应（`0x070A`）里的块数用的是 **tag `0x02`**（`81 { 02 = 块数 }`）
     * ⇒ **两条响应用的是不同的 tag**（此前按 `0x02` 找块号 ⇒ 永远取不到）。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return 块号；**不是这个形态 / TLV 解不了 ⇒ null**。
     */
    fun parseMinuteBlockNumber(payload: ByteArray): Int? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        val container = tlvs.firstOrNull { it.tag == TAG_CONTAINER } ?: return null
        val inner = HuaweiTlvCodec.parse(container.value) ?: return null
        // ⚠ 先找 `0x0d`（真机实测的块号 tag），再退回 `0x02`（兼容旧口径）
        return HuaweiTlvCodec.find(inner, TAG_BLOCK_INDEX)?.asUInt()?.toInt()
            ?: HuaweiTlvCodec.find(inner, TAG_BLOCK_NUMBER)?.asUInt()?.toInt()
    }

    /**
     * 解析 **按块取分钟数据**（`0x070B`）响应里的**块起始秒**。
     *
     * ```
     * 81 { 2 = 块号, 3 = 块起始 Unix 秒（4B 大端）, 0x84 × N { … } }
     * ```
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return 块起始 unix 秒；**不是这个形态 / TLV 解不了 ⇒ null**。
     */
    fun parseMinuteBlockStartSeconds(payload: ByteArray): Long? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        val container = tlvs.firstOrNull { it.tag == TAG_CONTAINER } ?: return null
        val inner = HuaweiTlvCodec.parse(container.value) ?: return null
        return HuaweiTlvCodec.find(inner, TAG_BLOCK_START)?.asUInt()
    }

    /**
     * 取出 **按块取分钟数据**（`0x070B`）响应里**每个 `0x84` 条目的原始字节**。
     *
     * ```
     * 0x84 × N { 5 = 分钟偏移（1B 有符号）, 6 = 原始字节 }
     * ```
     *
     * ⚠ **只取原始字节**（**不含偏移**）—— 偏移在
     * [parseMinuteBlockStartSeconds] 之外由调用方按
     * [HuaweiMinuteData.parseBlock] 的口径处理。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return 每个分钟的**原始字节**（**按响应里的顺序**）；**解不了 ⇒ 空列表**。
     */
    fun parseMinuteRawBytes(payload: ByteArray): List<ByteArray> {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return emptyList()
        val container = tlvs.firstOrNull { it.tag == TAG_CONTAINER } ?: return emptyList()
        val inner = HuaweiTlvCodec.parse(container.value) ?: return emptyList()
        val result = mutableListOf<ByteArray>()
        for (tlv in inner) {
            if (tlv.tag != TAG_MINUTE) continue
            val nested = HuaweiTlvCodec.parse(tlv.value)
            if (nested != null && nested.any { it.tag == TAG_MINUTE_RAW }) {
                val raw = nested.firstOrNull { it.tag == TAG_MINUTE_RAW } ?: continue
                result += raw.value
            } else {
                // 容错：`0x84` 的值直接是「偏移 1B + 原始字节」（无内嵌 TLV）。
                if (tlv.value.isEmpty()) continue
                result += tlv.value.copyOfRange(1, tlv.value.size)
            }
        }
        return result
    }

    // ------------------------------------------------------------------ 内部

    /** 4 字节大端（无符号）。 */
    private fun uint32BigEndian(value: Long): ByteArray {
        require(value in 0..0xFFFFFFFFL) { "32 位无符号整数越界：$value" }
        return byteArrayOf(
            ((value shr 24) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte(),
        )
    }

    /** 2 字节大端（无符号）。 */
    private fun uint16BigEndian(value: Int): ByteArray {
        require(value in 0..0xFFFF) { "16 位无符号整数越界：$value" }
        return byteArrayOf(((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte())
    }
}

/**
 * **能力位图查询里的一个 service 条目**。
 *
 * @property serviceId 服务号（1 字节；如 `7` = 健康服务）。
 * @property commandIds 要问的 commandId（**顺序必须与官方顺序表一致**）。
 *
 * ⚠ **顺序不能自己排** —— 表侧回的位图按**它自己的官方顺序**排列
 * ⇒ 我们发出去的列表若不是官方那张表的完整列表 ⇒ **位图会错位**。
 * ⇒ 用 [HuaweiCommandOrder.OFFICIAL]。
 */
data class HuaweiCapabilityQueryEntry(
    val serviceId: Int,
    val commandIds: List<Int>,
)

/**
 * **上报阈值的一项**（`0x070E` 的内层 `TLV(0x02)`）。
 *
 * @property id 项 id（1 字节）。
 * @property flag 开关 / 标志（1 字节）。
 * @property threshold 阈值（**大端 2 字节**）。
 * @property extended 扩展字节（1 字节）。
 */
data class HuaweiReportThreshold(
    val id: Int,
    val flag: Int,
    val threshold: Int,
    val extended: Int,
) {
    init {
        require(id in 0..0xFF) { "id 必须是 1 字节：$id" }
        require(flag in 0..0xFF) { "flag 必须是 1 字节：$flag" }
        require(threshold in 0..0xFFFF) { "阈值必须是 16 位无符号：$threshold" }
        require(extended in 0..0xFF) { "extended 必须是 1 字节：$extended" }
    }
}

/**
 * **IV 生成**（**type=4 设备 ⇒ IV 每帧 16 字节全随机**）。
 *
 * ⚠ **本仓目标设备 type=4** ⇒ **IV 16 字节全部随机**、**不挂计数器**。
 * （「后 4 字节放递增计数器」是**老机型**的做法，**我们不用**。）
 *
 * ⇒ 每次 [HuaweiBusinessEnvelope.encrypt] 都应**重新随机**一个 IV（**同一 IV 复用 = GCM 灾难**）。
 */
object HuaweiIv {

    /** IV 总长度（字节）—— **16**。 */
    const val IV_BYTES: Int = 16

    /**
     * 取一个**全新的随机 IV**（16 字节）。
     *
     * @param random 随机源（**测试可注入** ⇒ 流程可确定复现）。
     */
    fun next(random: (Int) -> ByteArray = { size -> secureRandomBytes(size) }): ByteArray {
        val iv = random(IV_BYTES)
        require(iv.size >= IV_BYTES) { "随机源至少要 $IV_BYTES 字节：${iv.size}" }
        return iv.copyOf(IV_BYTES)
    }
}

/**
 * **业务命令的加密信封**（发送形态）。
 *
 * ```
 * [0..1] cmdHi cmdLo                       ← 命令字（**明文在最前**）
 * [2..]  7C 01 01                           ← TLV：算法 = 1（AES/GCM/NoPadding）
 * [..]   7D <varint len> <16B IV>           ← TLV：IV
 * [..]   7E <varint len> <密文 ‖ 16B tag>   ← TLV：密文（**tag 在尾部**）
 * ```
 *
 * - **明文 = 命令字之后的载荷**（不含命令字本身）；
 * - **key = `sessionKey`**（⚠ **不是** `dataKey`）；
 * - `aad = null`；`AES/GCM/NoPadding`；**tag 16 字节附在密文尾部**。
 */
object HuaweiBusinessEnvelope {

    /** TLV：加密算法。 */
    const val TAG_ALGORITHM: Int = 0x7C

    /** TLV：IV（16 字节）。 */
    const val TAG_IV: Int = 0x7D

    /** TLV：密文（含 16 字节 GCM tag）。 */
    const val TAG_CIPHERTEXT: Int = 0x7E

    /** 算法：1 = AES/GCM/NoPadding。 */
    const val ALGORITHM_GCM: Int = 0x01

    /** IV 长度（字节）—— **16**。 */
    const val IV_BYTES: Int = 16

    /** GCM tag 长度（字节）—— **16**（附在密文尾部）。 */
    const val TAG_BYTES: Int = 16

    /**
     * 把明文载荷装进加密信封（**含命令字**）。
     *
     * @param command 命令字（`serviceId << 8 | commandId`）。
     * @param plainPayload **明文载荷**（**不含命令字**）。
     * @param sessionKey **会话密钥 `sessionKey`**（⚠ 不是 `dataKey`）。
     * @param iv 16 字节 IV（**type=4 ⇒ 每帧全随机**；**绝不可复用**）。
     * @return 完整信封字节（命令字 + 三个 TLV）。
     */
    fun encrypt(
        command: Int,
        plainPayload: ByteArray,
        sessionKey: ByteArray,
        iv: ByteArray,
    ): ByteArray {
        require(iv.size == IV_BYTES) { "IV 必须是 $IV_BYTES 字节：${iv.size}" }
        val cipherText = HuaweiCrypto.aesGcmEncrypt(
            key = sessionKey,
            iv = iv,
            plaintext = plainPayload,
            aad = null,
        )
        val body = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(TAG_ALGORITHM, byteArrayOf(ALGORITHM_GCM.toByte())),
                HuaweiTlv(TAG_IV, iv),
                HuaweiTlv(TAG_CIPHERTEXT, cipherText),
            ),
        )
        val payload = ByteArray(HuaweiFrame.COMMAND_SIZE + body.size)
        payload[0] = ((command shr 8) and 0xFF).toByte()
        payload[1] = (command and 0xFF).toByte()
        body.copyInto(payload, HuaweiFrame.COMMAND_SIZE)
        return payload
    }

    /**
     * 同 [encrypt]，但 **IV 自己随机**（**type=4 的默认用法**）。
     *
     * ⚠ **每帧都要重新随机**（同一个 IV 用两次 = GCM 的密钥流复用 ⇒ 灾难）。
     */
    fun encrypt(
        command: Int,
        plainPayload: ByteArray,
        sessionKey: ByteArray,
    ): ByteArray = encrypt(command, plainPayload, sessionKey, HuaweiIv.next())

    /**
     * 解开一个加密信封（⇒ 明文载荷）。
     *
     * @param sessionKey **会话密钥 `sessionKey`**。
     * @param tlvBytes 信封的 **TLV 部分**（**不含命令字**）。
     * @return 明文载荷；**不是加密容器 / tag 校验失败 ⇒ null**。
     */
    fun decrypt(sessionKey: ByteArray, tlvBytes: ByteArray): ByteArray? {
        val tlvs = HuaweiTlvCodec.parse(tlvBytes) ?: return null
        val algorithm = HuaweiTlvCodec.findUInt(tlvs, TAG_ALGORITHM)?.toInt() ?: return null
        if (algorithm != ALGORITHM_GCM) return null
        val iv = HuaweiTlvCodec.find(tlvs, TAG_IV)?.value ?: return null
        if (iv.size != IV_BYTES) return null
        val cipherText = HuaweiTlvCodec.find(tlvs, TAG_CIPHERTEXT)?.value ?: return null
        if (cipherText.size < TAG_BYTES) return null
        return try {
            HuaweiCrypto.aesGcmDecrypt(sessionKey, iv, cipherText, aad = null)
        } catch (e: Exception) {
            // ⚠ 错密钥 / tag 校验失败 / 密钥长度非法 ⇒ 一律「解不开」
            null
        }
    }

    /**
     * 解开一个加密信封**帧**（⇒ 明文载荷）。
     *
     * @param sessionKey **会话密钥 `sessionKey`**。
     * @param frame 加密容器帧（**取它的 TLV 部分**）。
     */
    fun decryptFrame(sessionKey: ByteArray, frame: HuaweiFrame): ByteArray? =
        decrypt(sessionKey, frame.tlvBytes)
}

/**
 * **业务命令响应的解析**（结果码）。
 *
 * ## 结果帧的形态
 *
 * 响应的**第一个 TLV**：
 *
 * - `tag != 0x7F` ⇒ **不是结果帧**（是数据帧）；
 * - `tag == 0x7F` ⇒ **结果码帧**，值 = 整数，**`100000` = 成功**，其它 = 错误码。
 */
object HuaweiBusinessResponse {

    /** 结果码 TLV 的标签。 */
    const val TAG_RESULT_CODE: Int = 0x7F

    /** 成功的结果码。 */
    const val RESULT_CODE_SUCCESS: Int = 100000

    /**
     * 取响应的**结果码**。
     *
     * @param payload **命令字之后**的 TLV 字节（与 [HuaweiFrame.tlvBytes] 同义）。
     * @return 结果码；**不是结果帧（首个 TLV 不是 `0x7F`）或 TLV 解析失败 ⇒ null**。
     */
    fun resultCodeOf(payload: ByteArray): Int? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        val first = tlvs.firstOrNull() ?: return null
        if (first.tag != TAG_RESULT_CODE) return null
        return decodeResultCode(first.value)
    }

    /**
     * 取响应帧的**结果码**（便捷重载）。
     *
     * @param frame 响应帧（**取它的 TLV 部分**）。
     */
    fun resultCodeOfFrame(frame: HuaweiFrame): Int? = resultCodeOf(frame.tlvBytes)

    /**
     * 结果码是不是**成功**。
     */
    fun isSuccess(code: Int): Boolean = code == RESULT_CODE_SUCCESS

    /**
     * 结果码的值 → 整数。
     *
     * ⚠ 华为的整数有两种可能写法，**都认**：
     * 1. **VarInt**（大端 7 位组；`100000 → 86 8d 20`）—— 优先；
     * 2. **大端无符号整数**（`100000 → 00 01 86 a0`）—— VarInt 解不完整个值时回退到它。
     */
    private fun decodeResultCode(value: ByteArray): Int {
        if (value.isEmpty()) return 0
        val varint = HuaweiTlvCodec.readVarInt(value, 0)
        if (varint != null && varint.nextOffset == value.size) {
            return varint.value
        }
        var result = 0L
        for (byte in value) {
            result = (result shl 8) or (byte.toLong() and 0xFF)
        }
        return if (result > Int.MAX_VALUE) Int.MAX_VALUE else result.toInt()
    }
}

/** 共享的 [SecureRandom]（**不要每次调用都新建** —— 太慢）。 */
private val SECURE_RANDOM: SecureRandom = SecureRandom()

/** 随机字节。 */
private fun secureRandomBytes(size: Int): ByteArray =
    ByteArray(size).also { SECURE_RANDOM.nextBytes(it) }

/** 往 [ByteArrayOutputStream] 写一个字节。 */
private fun ByteArrayOutputStream.put(value: Int) {
    write(value)
}

/** 往 [ByteArrayOutputStream] 写一段字节。 */
private fun ByteArrayOutputStream.put(bytes: ByteArray) {
    write(bytes, 0, bytes.size)
}
