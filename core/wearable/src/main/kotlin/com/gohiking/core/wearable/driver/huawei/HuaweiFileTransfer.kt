package com.gohiking.core.wearable.driver.huawei

import timber.log.Timber
import java.io.File

/**
 * **华为「维护 / 文件传输」service 10 的文件传输协议**（**命令族 `0x0A`**）。
 *
 * ## ⭐ 这条通道解决什么
 *
 * 睡眠数据在**表侧**就是两个文件：
 *
 * | 文件 | 文件类型 | 官方文件类型表 |
 * |---|---|---|
 * | `sleep_state.bin` | **14** | `myt.java:11-22` |
 * | `sleep_data.bin` | **15** | `myt.java:11-22` |
 *
 * 官方用**通用 BT 文件管理器**（`myo` = `CommonFileRequestManager`）传它们
 * （同一机制也传 GPS / PDR 轨迹、RRI、运动轨迹）⇒ ⇒ **纯表侧**（不碰账号、不碰云）。
 *
 * ## ⚠⚠ 本文件**只做到「拿到原始字节」**
 *
 * - ⚠ **不解析私有格式** —— `sleep_state.bin` 里**分段与阶段码是表侧算好的**
 *   （⇒ 我们**不必**实现睡眠分期算法）；但**字节格式未确证** ⇒ 只能先落原始字节
 *   （官方口径就是「格式不明时先落原始字节」）。
 * - ⚠ **不产出任何能力声明** —— 还没拿到**解析出来的**数据 ⇒ 声明睡眠能力就是
 *   **谎报能力**（PRD 红线）⇒ 见 `HuaweiCapabilityMap.mapToHealthCapabilities`
 *   （它**故意不**含 `HealthCapability.SLEEP`）。
 *
 * ## 命令一览（service `0x0A` ⇒ 命令字高字节 = `0x0A`）
 *
 * | 命令字 | 作用 | 请求载荷 | 响应 |
 * |---|---|---|---|
 * | `0x0A01` | 取文件 | `TLV(0x0F)` = 文件类型（**2B BE**） | ⚠ 形态未确证 ⇒ 只记原始字节 |
 * | `0x0A02` | 取传输参数 | **两个 TLV**：`TLV(0x06)`=1B + `TLV(0x07)`=1B | `0x01`=协议版本(str) `0x02`=断点续传(bool) `0x03`=单次传输单元大小 `0x04`=单次最大申请数据大小 `0x05`=等待超时(ms) |
 * | `0x0A03` | 查文件信息 | `TLV(0x01)` = **文件名的 hex 串**（长度字段 = **原始字节数**） | `0x02`=总大小(long) `0x03`=CRC(long) |
 * | `0x0A04` | 请求文件数据块 | `TLV(0x01)`=文件名(hex) `TLV(0x02)`=offset(4B BE) `TLV(0x03)`=len(4B BE) | ack = `[errorCode, applyOffset]` |
 * | `0x0A05` | 文件数据块 | — | ⚠ **不是 TLV**：`[index:1B][data…]` |
 * | `0x0A06` | 传输结束 | `TLV{01 01 01}` | — |
 *
 * ## 官方出处（反编译；⚠ **2026-11-20 已在本机二次核验**）
 *
 * ⚠ **官方源就在本机**：`C:\Users\hxzha\.local\share\android-reverse\cases\20261118-huawei-watch\
 * 02-decompiled\jadx\classes11\sources\defpackage\`
 * （⚠ `ego.java` **没被导出** ⇒ 它的字节宽度只能从**调用点**反推）。
 *
 * - `0x0A01`：`muc.java:349-356`（`{15, 2, hi, lo}` = TLV(0x0F) + 2B BE 文件类型）；
 *   睡眠路径见 `muw.java:177-196`；时间区间见 `nic.java:240-246`（**可选**变量）；
 * - `0x0A02`：**载荷**见 `muc.java:298-311`（**两个 TLV**：`06 01 02` + `07 01 03`）；
 *   **响应字段**见 `nbs.java:188-211` + `muw.java:215-243`（⚠ **max 为 0 ⇒ 默认 732**）；
 * - `0x0A03`：**载荷**见 `muw.java:245-264`（⚠ **文件名是 hex 串**）；
 *   响应字段（总大小 / CRC）见 `nbs.java:230-253`；
 * - `0x0A04`：**载荷**见 `muw.java:291-323`（⚠ **协议版本含 "AW" ⇒ 不带 offset / len**）
 *   / `muc.java:478-504`；ack 见 `nbs.java:266-277` + `nbs.java:58-76`；
 * - `0x0A05`：**分片格式**见 `nbs.java:299-315`（⚠ **index 在第 3 个字节** ⇒ 前面有 2 字节头）；
 *   重组见 `mub.java:862-904`；
 * - `0x0A06`：`muc.java:250-261`（`{1, 1, 1}`）；
 * - 错误码表：`muc.java:124-155`。
 *
 * ## ⚠ 「时间区间」怎么传 —— **不传**（**这一层是有理由的**）
 *
 * 官方**睡眠路径**（`muw` = `HwFileTransferTaskAw70Manager`）的 `0x0A01` **只发文件类型**
 * （`muw.java:177-196`）⇒ ⇒ **区间不是取睡眠文件的必要参数**。
 *
 * ⚠ **带区间的是 DFX 路径**（`muc` = `HwFileTransferTaskManagerPart`）：
 * `muc.d(int,int,…)` `muc.java:196-211`、`muc.b(int,int,…)` `muc.java:213-231`、
 * `muc.a(int,int,…)` `muc.java:233-248` ⇒ 那三个方法拼的是
 * `02 01 04 …` / `07 01 …` / `09 02 …` 之类的**别的 TLV 组合**（**不是**睡眠路径那一套）
 * ⇒ ⇒ **我们走睡眠路径 ⇒ 不带区间**（⚠ 那一对变量的**字节布局未确证** ⇒ 不猜）。
 *
 * ⚠ 若真机回 `100006`（参数错）⇒ 说明表侧要区间 ⇒ 届时**再**按 DFX 路径那一对
 * 变量补上（⚠ 未确证 ⇒ 不猜）。
 *
 * ## ⚠ 纯逻辑 ⇒ 可 JVM 单测
 *
 * 本文件**不碰会话、不碰收帧、不碰线程** ⇒ 载荷字节级断言 / 回包解析 / 分片重组
 * / 错误码处理**全部可单测**（见 `HuaweiFileTransferTest`）。
 */
object HuaweiFileTransfer {

    // ------------------------------------------------------------------ 命令字

    /** 取文件（service `0x0A` + command `0x01`）。 */
    const val COMMAND_GET_FILE: Int = 0x0A01

    /** 取传输参数（service `0x0A` + command `0x02`）。 */
    const val COMMAND_GET_TRANSFER_PARAM: Int = 0x0A02

    /** 查文件信息（service `0x0A` + command `0x03`）。 */
    const val COMMAND_QUERY_FILE_INFO: Int = 0x0A03

    /** 请求文件数据块（service `0x0A` + command `0x04`）。 */
    const val COMMAND_REQUEST_BLOCK: Int = 0x0A04

    /** 文件数据块（service `0x0A` + command `0x05`）—— **表侧主动发**。 */
    const val COMMAND_FILE_BLOCK: Int = 0x0A05

    /** 传输结束（service `0x0A` + command `0x06`）。 */
    const val COMMAND_TRANSFER_END: Int = 0x0A06

    // ------------------------------------------------------------------ 文件类型

    /** `sleep_state.bin` 的**文件类型**（官方文件类型表 `myt.java:11-22`）。 */
    const val FILE_TYPE_SLEEP_STATE: Int = 14

    /** `sleep_data.bin` 的**文件类型**（官方文件类型表 `myt.java:11-22`）。 */
    const val FILE_TYPE_SLEEP_DATA: Int = 15

    /** `sleep_state.bin` 的文件名。 */
    const val FILE_NAME_SLEEP_STATE: String = "sleep_state.bin"

    /** `sleep_data.bin` 的文件名。 */
    const val FILE_NAME_SLEEP_DATA: String = "sleep_data.bin"

    /**
     * **文件类型 → 文件名**（官方文件类型表 `myt.java:11-22`）。
     *
     * ⚠ `0x0A03` / `0x0A04` 的请求里带的是**文件名**（不是文件类型）
     * ⇒ ⇒ 必须有这张对照表才发得了请求。
     * ⚠ **只登记确证的两个** ⇒ **未知的文件类型一律不发**（不编文件名）。
     */
    val FILE_NAMES: Map<Int, String> = mapOf(
        FILE_TYPE_SLEEP_STATE to FILE_NAME_SLEEP_STATE,
        FILE_TYPE_SLEEP_DATA to FILE_NAME_SLEEP_DATA,
    )

    /**
     * 文件类型 → 文件名（**未知类型 ⇒ null** ⇒ 调用方**不要**发请求）。
     *
     * @param fileType 文件类型（14 / 15）。
     */
    fun fileNameOf(fileType: Int): String? = FILE_NAMES[fileType]

    // ------------------------------------------------------------------ TLV 标签

    /** 请求里**文件名**的 TLV 标签（`0x0A03` / `0x0A04`）。 */
    const val TAG_FILE_NAME: Int = 0x01

    /** 请求里 **offset** 的 TLV 标签（`0x0A04`）。 */
    const val TAG_OFFSET: Int = 0x02

    /** 请求里 **len** 的 TLV 标签（`0x0A04`）。 */
    const val TAG_LENGTH: Int = 0x03

    /** 请求里 **传输参数请求字节**的 TLV 标签（`0x0A02` 的**第一个** TLV）。 */
    const val TAG_TRANSFER_PARAM_REQUEST: Int = 0x06

    /** 请求里 **传输参数请求字节**的 TLV 标签（`0x0A02` 的**第二个** TLV）。 */
    const val TAG_TRANSFER_PARAM_REQUEST_2: Int = 0x07

    /** 请求里 **文件类型**的 TLV 标签（`0x0A01`）。 */
    const val TAG_FILE_TYPE: Int = 0x0F

    // ---- `0x0A02` 响应里的标签
    //
    // ⚠⚠ **官方字段与标签的对应**（`nbs.java:188-211` + `muw.java:215-243` 交叉核验）：
    //
    // | 标签 | 官方 setter（`nbu`） | 官方 getter | 官方日志里的名字 |
    // |---|---|---|---|
    // | `0x01` | `c(String)` | `a()` | 协议版本（`protocalVersion`） |
    // | `0x02` | `b(boolean)` | `e()` | `breakPointEnable`（断点续传） |
    // | `0x03` | `d(int)` | `b()` | `mTransferUnitSize`（单元大小） |
    // | `0x04` | `a(int)` | `c()` | `mMaxApplyDataSize`（最大申请） |
    // | `0x05` | `b(int)` | `d()` | `mWaitTimeout`（等待超时） |

    /** `0x0A02` 响应：**协议版本**（字符串）。 */
    const val TAG_PARAM_PROTOCOL_VERSION: Int = 0x01

    /** `0x0A02` 响应：**是否支持断点续传**（布尔）。 */
    const val TAG_PARAM_RESUME: Int = 0x02

    /** `0x0A02` 响应：**单次传输单元大小**（字节）。 */
    const val TAG_PARAM_UNIT_SIZE: Int = 0x03

    /** `0x0A02` 响应：**单次最大申请数据大小**（字节）。 */
    const val TAG_PARAM_MAX_APPLY_SIZE: Int = 0x04

    /** `0x0A02` 响应：**等待超时**（毫秒）。 */
    const val TAG_PARAM_WAIT_TIMEOUT: Int = 0x05

    /**
     * **「单次最大申请数据大小」为 0 时的默认值**（字节）。
     *
     * ⚠⚠ **官方硬编码的 732**（`muw.java:223-227`：`if (iC == 0) { this.y = 732; }`）
     * ⇒ ⇒ **这不是我们猜的** ⇒ 回包里没这个字段时**就按 732 算**。
     */
    const val DEFAULT_MAX_APPLY_SIZE: Int = 732

    // ---- `0x0A03` 响应里的标签

    /** `0x0A03` 响应：**文件总大小**（字节）。 */
    const val TAG_FILE_SIZE: Int = 0x02

    /** `0x0A03` 响应：**文件 CRC**。 */
    const val TAG_FILE_CRC: Int = 0x03

    // ------------------------------------------------------------------ 错误码

    /** **成功**。 */
    const val ERROR_SUCCESS: Int = 100000

    /** 未知错误。 */
    const val ERROR_UNKNOWN: Int = 100001

    /** 不支持（表侧不认这条命令 / 这个能力）。 */
    const val ERROR_NOT_SUPPORTED: Int = 100002

    /** 无权限。 */
    const val ERROR_NO_PERMISSION: Int = 100003

    /** 系统忙。 */
    const val ERROR_SYSTEM_BUSY: Int = 100004

    /** 格式错误。 */
    const val ERROR_BAD_FORMAT: Int = 100005

    /** 参数错误（⇒ **多半是载荷不对** ⇒ 头号排查点）。 */
    const val ERROR_BAD_PARAM: Int = 100006

    /** 内存错误。 */
    const val ERROR_OUT_OF_MEMORY: Int = 100007

    /** 超时。 */
    const val ERROR_TIMEOUT: Int = 100008

    /**
     * 错误码 → **中文说明**（日志用；**不猜语义**，只照抄官方那一组）。
     *
     * @param code 错误码。
     * @return 说明；**未知码 ⇒ 「未知错误码」**（不编）。
     */
    fun describeErrorCode(code: Int): String = when (code) {
        ERROR_SUCCESS -> "成功"
        ERROR_UNKNOWN -> "未知错误"
        ERROR_NOT_SUPPORTED -> "不支持"
        ERROR_NO_PERMISSION -> "无权限"
        ERROR_SYSTEM_BUSY -> "系统忙"
        ERROR_BAD_FORMAT -> "格式错误"
        ERROR_BAD_PARAM -> "参数错误"
        ERROR_OUT_OF_MEMORY -> "内存错误"
        ERROR_TIMEOUT -> "超时"
        else -> "未知错误码"
    }

    /**
     * 是不是**成功**码。
     *
     * @param code 错误码。
     */
    fun isSuccess(code: Int): Boolean = code == ERROR_SUCCESS

    // ------------------------------------------------------------------ 载荷构造

    /**
     * **取传输参数**（`0x0A02`）请求里 **第一个 TLV（tag `0x06`）**的值 —— **默认值**。
     *
     * ⚠⚠ **官方代码里没有常量名** ⇒ 取自 `muc.java:307` 的**硬编码字节**：
     * ```java
     * byteBufferAllocate.put(new byte[]{6, 1, 2}).put(new byte[]{7, 1, 3});
     * ```
     * ⇒ **官方载荷 = `06 01 02` + `07 01 03`**（6 字节、**两个 TLV**）。
     *
     * ⚠ 那一字节的**语义未确证** ⇒ **做成可注入常量**（[transferParamPayload]）
     * ⇒ 真机回 `100006`（参数错）⇒ **只改这一个值**就能重试（`0x00` / `0x01` / `0x03` …）
     * ⇒ **靠实验定位，不靠猜**。
     */
    const val DEFAULT_TRANSFER_PARAM_REQUEST: Int = 0x02

    /**
     * **取传输参数**（`0x0A02`）请求里 **第二个 TLV（tag `0x07`）**的值 —— **默认值**。
     *
     * ⚠⚠ **官方代码里没有常量名** ⇒ 取自 `muc.java:307` 的**硬编码字节**（`{7, 1, 3}`）。
     *
     * ⚠ 同样**可注入**（[transferParamPayload]）⇒ 真机排查时**一个值一个值**地换。
     */
    const val DEFAULT_TRANSFER_PARAM_REQUEST_2: Int = 0x03

    /**
     * **协议版本串里**「**AW**」这个标记 —— 命中就**不带 offset / len**。
     *
     * ⚠ 官方 `muw.java:305-312` / `muc.java:487-495` 都是 `contains("AW")`。
     */
    const val PROTOCOL_VERSION_AW_MARKER: String = "AW"

    /**
     * ⚠ **文件名 hex 的大小写**（**默认小写**）。
     *
     * ⚠⚠ **官方的大小写未确证** —— `ego.a(byte[])`（bytes → hex）**没被导出**
     * ⇒ ⇒ 默认**小写**（十六进制的常规写法）。
     *
     * ⚠ **真机若回 `100005`（格式错）/ `100006`（参数错）⇒ 把这个改成 `true`（大写）重试**
     * ⇒ ⇒ **一次只改这一个开关**（⇒ 真机一眼能定位是大小写的问题）。
     */
    const val FILE_NAME_HEX_UPPER_CASE: Boolean = false

    /**
     * ⚠ **文件名 TLV 的长度字段**用哪个数（**默认 = 原始字节数**，= 官方口径）。
     *
     * - `false`（**默认**）= **原始文件名的字节数**（官方 `muw.java:253`：
     *   `ego.e(1) + ego.e(strC.length() / 2) + strC` ⇒ 长度 = hex 串长度 ÷ 2）；
     * - `true` = **hex 字符数**（= 字节数 × 2）⇒ ⚠ **只在真机回 `100005` / `100006` 时试**。
     *
     * ⚠ 官方口径下**长度字段与值的长度对不上**（值是 2 倍长的 hex 串）
     * ⇒ ⇒ 表侧要么**特殊解析**这个字段，要么官方那套是**按 hex 串长度**算的
     * ⇒ ⇒ **做成开关** ⇒ 真机一次改。
     */
    const val FILE_NAME_TLV_LENGTH_AS_HEX_CHARS: Boolean = false

    /**
     * **取文件**（`0x0A01`）的明文载荷。
     *
     * ```
     * 0F 02 <文件类型 大端 2B>
     * ```
     *
     * ⚠ **文件类型是 2 字节大端**（官方文件类型表里的类型号是 16 位）
     * ⚠ **不带时间区间**（见类 KDoc「时间区间怎么传」）。
     *
     * @param fileType 文件类型（14 = `sleep_state.bin` / 15 = `sleep_data.bin`）。
     */
    fun getFilePayload(fileType: Int): ByteArray {
        require(fileType in 0..0xFFFF) { "文件类型必须落在 2 字节无符号范围：$fileType" }
        return HuaweiTlvCodec.build(
            listOf(HuaweiTlv(TAG_FILE_TYPE, uint16BigEndian(fileType))),
        )
    }

    /**
     * **取传输参数**（`0x0A02`）的明文载荷。
     *
     * ```
     * 06 01 <1 字节>     ← TLV(tag=0x06, len=1)
     * 07 01 <1 字节>     ← TLV(tag=0x07, len=1)
     * ```
     *
     * ⚠⚠ **官方载荷就是这 6 个字节**（`muc.java:298-311`）⇒ **照抄，不发明**。
     *
     * ⚠ 两个值的**语义官方没给名字** ⇒ **可注入**（真机回 `100006` 时**一个一个换**）。
     *
     * @param request 第一个 TLV（tag `0x06`）的值（1 字节；默认 `0x02`）。
     * @param request2 第二个 TLV（tag `0x07`）的值（1 字节；默认 `0x03`）。
     */
    fun transferParamPayload(
        request: Int = DEFAULT_TRANSFER_PARAM_REQUEST,
        request2: Int = DEFAULT_TRANSFER_PARAM_REQUEST_2,
    ): ByteArray {
        require(request in 0..0xFF) { "第一个 TLV 的值必须是 1 字节：$request" }
        require(request2 in 0..0xFF) { "第二个 TLV 的值必须是 1 字节：$request2" }
        return HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(TAG_TRANSFER_PARAM_REQUEST, byteArrayOf(request.toByte())),
                HuaweiTlv(TAG_TRANSFER_PARAM_REQUEST_2, byteArrayOf(request2.toByte())),
            ),
        )
    }

    /**
     * **文件名 → hex 串**（**官方口径**：文件名是以 **hex 字符（ASCII）** 发出去的）。
     *
     * ⚠ 官方 `muw.java:245-264`：
     * ```java
     * String strC = ego.c(str);                                  // ← 文件名的 hex 串
     * String str2 = ego.e(1) + ego.e(strC.length() / 2) + strC;  // ← 长度 = hex 串长度 ÷ 2
     * ```
     * ⇒ `ego.c(str)` 返回的是**十六进制串**（长度 = 字节数 × 2）
     * ⇒ ⇒ **不是原始 UTF-8 字节**。
     *
     * @param fileName 文件名（如 `sleep_state.bin`）。
     * @return **小写**（默认）hex 串（`sleep_state.bin` ⇒ 30 个字符）。
     */
    fun encodeFileNameHex(fileName: String): String {
        val bytes = fileName.trim().toByteArray(Charsets.UTF_8)
        require(bytes.isNotEmpty()) { "文件名不能为空" }
        val digits = if (FILE_NAME_HEX_UPPER_CASE) HEX_UPPER_DIGITS else HEX_LOWER_DIGITS
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            out.append(digits[value shr 4])
            out.append(digits[value and 0x0F])
        }
        return out.toString()
    }

    /**
     * **查文件信息**（`0x0A03`）的明文载荷。
     *
     * ```
     * 01 <长度> <文件名的 hex 串…>
     * ```
     *
     * ## ⭐ 关键：**文件名是 hex 编码**的（**不是原始 UTF-8 字节**）
     *
     * ⚠ 官方 `muw.java:245-264` ⇒ `ego.c(str)` = **hex 串**
     * ⇒ `sleep_state.bin` ⇒ `736c6565705f73746174652e62696e`（**30 个字符**）
     * ⇒ **长度字段 = 15**（= **原始字节数**，官方 `strC.length() / 2`）。
     *
     * ⚠ **大小写**：默认**小写**（官方 `ego.a(byte[])` 没导出 ⇒ 未确证）
     * ⇒ 真机若回 `100005` / `100006` ⇒ 把 [FILE_NAME_HEX_UPPER_CASE] 改成 `true` 重试。
     *
     * @param fileName 文件名（如 `sleep_state.bin`）。
     */
    fun fileInfoPayload(fileName: String): ByteArray = fileNameTlv(fileName)

    /**
     * **请求文件数据块**（`0x0A04`）的明文载荷。
     *
     * ```
     * 01 <长度> <文件名的 hex 串…>
     * 02 04 <offset 大端 4B>      ← ⚠ **协议版本含 "AW" 时没有这两段**
     * 03 04 <len    大端 4B>
     * ```
     *
     * ## ⚠⚠ **offset / len 可能要省略**（官方 `muw.java:291-323`）
     *
     * ```java
     * String strA = nbuVar.a();          // ← 0x0A02 回包 TLV 0x01 的「协议版本」串
     * if (strA != null) {
     *     if (!strA.contains("AW")) {
     *         str2 = str2 + str3 + str4; // ← 只有「不含 AW」才带 offset / len
     *     }
     * } else {
     *     str2 = str2 + str3 + str4;     // ← 版本串为 null ⇒ 带
     * }
     * ```
     *
     * ⚠ **「总是带 offset / len」在版本串含 "AW" 的机型上是错的** ⇒ 规则见
     * [shouldIncludeOffsetAndLength]。
     *
     * @param fileName 文件名。
     * @param offset 起始偏移（字节；**4 字节大端**）。
     * @param length 要多少字节（**4 字节大端**）。
     * @param protocolVersion `0x0A02` 回包里的**协议版本串**（**null** = 没读到）。
     */
    fun blockRequestPayload(
        fileName: String,
        offset: Long,
        length: Int,
        protocolVersion: String? = null,
    ): ByteArray {
        require(offset in 0..0xFFFFFFFFL) { "offset 超出 32 位无符号范围：$offset" }
        require(length in 0..0xFFFFFFFF) { "length 超出 32 位无符号范围：$length" }
        val nameTlv = fileNameTlv(fileName)
        if (!shouldIncludeOffsetAndLength(protocolVersion)) {
            // ⚠⚠ **版本串含 "AW" ⇒ 只带文件名**（官方 `muw.java:305-312`）
            return nameTlv
        }
        val offsetTlv = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(TAG_OFFSET, uint32BigEndian(offset))),
        )
        val lengthTlv = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(TAG_LENGTH, uint32BigEndian(length.toLong()))),
        )
        return nameTlv + offsetTlv + lengthTlv
    }

    /**
     * **`0x0A04` 要不要带 offset / len**（官方 `muw.java:305-312` 的口径）。
     *
     * | 协议版本串 | 带 offset / len？ |
     * |---|---|
     * | `null`（没读到） | **带** |
     * | 不含 `"AW"` | **带** |
     * | 含 `"AW"` | **不带**（只带文件名） |
     *
     * @param protocolVersion `0x0A02` 回包 TLV `0x01` 的协议版本串；**null** = 没读到。
     */
    fun shouldIncludeOffsetAndLength(protocolVersion: String?): Boolean {
        if (protocolVersion == null) return true
        return !protocolVersion.contains(PROTOCOL_VERSION_AW_MARKER)
    }

    /**
     * **文件名 TLV**（`0x0A03` / `0x0A04` 共用）。
     *
     * ```
     * 01 <长度> <文件名的 hex 串…>
     * ```
     *
     * ⚠⚠ **长度字段 ≠ 值的长度**（官方口径：长度 = **原始字节数**，值 = 2 倍长的 hex 串）
     * ⇒ ⇒ **不能**用 [HuaweiTlvCodec.build]（它按**值的长度**写长度）⇒ 这里**手写**。
     *
     * @param fileName 文件名。
     */
    private fun fileNameTlv(fileName: String): ByteArray {
        val bytes = fileName.trim().toByteArray(Charsets.UTF_8)
        require(bytes.isNotEmpty()) { "文件名不能为空" }
        val hexValue = encodeFileNameHex(fileName).toByteArray(Charsets.US_ASCII)
        val declaredLength = if (FILE_NAME_TLV_LENGTH_AS_HEX_CHARS) {
            hexValue.size
        } else {
            bytes.size
        }
        val lengthBytes = HuaweiTlvCodec.writeVarInt(declaredLength)
        val out = ByteArray(1 + lengthBytes.size + hexValue.size)
        out[0] = TAG_FILE_NAME.toByte()
        lengthBytes.copyInto(out, 1)
        hexValue.copyInto(out, 1 + lengthBytes.size)
        return out
    }

    /**
     * **传输结束**（`0x0A06`）的明文载荷：`01 01 01`（= `TLV(0x01, 0x01)`）。
     *
     * ⚠ 官方 `mpu.java:606-616` / `muc.java:250-261` 就是这三个字节 ⇒ **照抄**。
     */
    fun transferEndPayload(): ByteArray =
        HuaweiTlvCodec.build(listOf(HuaweiTlv(TAG_FILE_NAME, byteArrayOf(0x01))))

    // ------------------------------------------------------------------ 回包解析

    /**
     * 解析 **传输参数**（`0x0A02` 的响应）。
     *
     * ```
     * 01 <len> <协议版本（字符串）>
     * 02 <len> <断点续传（0x00 / 0x01）>
     * 03 <len> <单次传输单元大小>
     * 04 <len> <单次最大申请数据大小>
     * 05 <len> <等待超时（毫秒）>
     * ```
     *
     * ⚠⚠ **标签 ↔ 字段的对应**（`nbs.java:188-211` 的 setter + `muw.java:215-243`
     * 的 getter 交叉核验）：**`0x03` = 单元大小**、**`0x04` = 最大申请大小**、
     * **`0x05` = 等待超时**（⚠ **不是**「03=超时 / 04=单元 / 05=最大」）。
     *
     * ## ⭐ **最大申请大小 = 0 ⇒ 默认 732**（官方 `muw.java:223-227`）
     *
     * ```java
     * int iC = this.x.c();
     * this.y = iC;
     * if (iC == 0) { this.y = 732; }
     * ```
     *
     * ⇒ **回包里没这个 TLV**（读出来是 0）⇒ **也按 732 算**。
     *
     * @param payload 响应载荷（**命令字之后**的明文；**已解密**）。
     * @return 解析结果；**一个字段都没有 ⇒ null**（不编默认值）。
     */
    fun parseTransferParams(payload: ByteArray): HuaweiTransferParams? {
        val tlvs = payloadTlvs(payload, COMMAND_GET_TRANSFER_PARAM) ?: return null
        val version = HuaweiTlvCodec.find(tlvs, TAG_PARAM_PROTOCOL_VERSION)?.asString()
        val resume = HuaweiTlvCodec.find(tlvs, TAG_PARAM_RESUME)?.value?.let { value ->
            if (value.isEmpty()) null else (value[0].toInt() != 0)
        }
        val timeout = HuaweiTlvCodec.find(tlvs, TAG_PARAM_WAIT_TIMEOUT)?.let { decodeInt(it.value) }
        val unit = HuaweiTlvCodec.find(tlvs, TAG_PARAM_UNIT_SIZE)?.let { decodeInt(it.value) }
        val maxApply = HuaweiTlvCodec.find(tlvs, TAG_PARAM_MAX_APPLY_SIZE)?.let { decodeInt(it.value) }
        if (version == null && resume == null && timeout == null && unit == null && maxApply == null) {
            return null
        }
        // ⚠⚠ 官方口径：**最大申请大小为 0（**含「回包里没这个 TLV**）⇒ 默认 732**
        val maxApplySize = (maxApply ?: 0L).let {
            if (it == 0L) DEFAULT_MAX_APPLY_SIZE.toLong() else it
        }.toInt()
        return HuaweiTransferParams(
            protocolVersion = version,
            resumeSupported = resume,
            waitTimeoutMs = timeout,
            unitSize = unit?.toInt(),
            maxApplySize = maxApplySize,
        )
    }

    /**
     * 解析 **文件信息**（`0x0A03` 的响应）。
     *
     * ```
     * 02 <len> <文件总大小>
     * 03 <len> <文件 CRC>
     * ```
     *
     * @param payload 响应载荷（**命令字之后**的明文；**已解密**）。
     * @return 文件信息；**没有总大小 ⇒ null**。
     */
    fun parseFileInfo(payload: ByteArray): HuaweiFileInfo? {
        val tlvs = payloadTlvs(payload, COMMAND_QUERY_FILE_INFO) ?: return null
        val size = HuaweiTlvCodec.find(tlvs, TAG_FILE_SIZE)?.asUInt() ?: return null
        val crc = HuaweiTlvCodec.find(tlvs, TAG_FILE_CRC)?.asUInt()
        return HuaweiFileInfo(totalSize = size, crc = crc)
    }

    /**
     * 解析 **数据块 ack**（`0x0A04` 的响应）。
     *
     * ## ⚠ 形态：**不是 TLV**
     *
     * ```
     * [errorCode 大端 4B][applyOffset 大端 4B]
     * ```
     *
     * ⚠ `errorCode` = `100000` = 成功（官方 `muc.java:124-155`）。
     *
     * ## ⚠⚠ **官方还有「TLV 形态」的 ack**（`nbs.java:58-76`）
     *
     * ```java
     * if (iY != 2) {
     *     if (iY != 127) { ...default... }
     *     else if (size > 0) { iArr[0] = CommonUtil.y(strA); }   // tag 127 = 错误码
     * } else if (size > 1) {
     *     iArr[1] = CommonUtil.y(strA);                          // tag 2 = 申请偏移
     * }
     * ```
     *
     * ⇒ **TLV 形态** = `TLV(0x7F)=错误码` + `TLV(0x02)=偏移`
     * ⇒ ⇒ **先按 TLV 试**（能解出 `0x7F` 就用它）⇒ **别**把 TLV 误当成两个大端整数。
     *
     * ⚠ **容错**：只有 4 字节 ⇒ 只有错误码；更短 ⇒ 按现有字节当错误码。
     *
     * @param payload 响应载荷（**已解密**）。
     * @return ack；**空载荷 ⇒ null**。
     */
    fun parseBlockAck(payload: ByteArray): HuaweiBlockAck? {
        if (payload.isEmpty()) return null
        // ⚠⚠ **先试官方那个 TLV 形态**（tag `0x7F` = 错误码、tag `0x02` = 偏移）
        val tlvs = HuaweiTlvCodec.parse(payload)
        val tlvCode = tlvs?.firstOrNull { it.tag == HuaweiBusinessResponse.TAG_RESULT_CODE }
            ?.let { decodeInt(it.value) }
        if (tlvCode != null) {
            val tlvOffset = tlvs.firstOrNull { it.tag == TAG_OFFSET }?.let { decodeInt(it.value) }
            return HuaweiBlockAck(errorCode = tlvCode.toInt(), applyOffset = tlvOffset)
        }
        if (payload.size >= ACK_BYTES) {
            return HuaweiBlockAck(
                errorCode = readUInt32(payload, 0).toInt(),
                applyOffset = readUInt32(payload, 4),
            )
        }
        if (payload.size == ACK_CODE_BYTES) {
            return HuaweiBlockAck(errorCode = readUInt32(payload, 0).toInt(), applyOffset = null)
        }
        return HuaweiBlockAck(errorCode = readUInt32(payload, 0).toInt(), applyOffset = null)
    }

    /**
     * 解析 **文件数据块**（`0x0A05` 的响应）。
     *
     * ## ⚠ 形态：**不是 TLV**
     *
     * ```
     * [index 1B][数据…]
     * ```
     *
     * ⚠ **index 是 1 字节** ⇒ 它是**分片序号**（不是字节偏移；偏移由 `0x0A04` 的
     * 请求带）⇒ ⇒ 重组时**按 index 排序拼接**。
     *
     * ## ⚠⚠ **两种布局都要扛住**（**官方那一处没定死 ⇒ 靠真机日志定**）
     *
     * ⚠ 官方 `nbs.java:306-315`：
     * ```java
     * byte b = bArr[2];                                   // ← index 在**第 3 个字节**
     * byte[] data = Arrays.copyOfRange(bArr, 3, bArr.length);
     * ```
     * ⇒ 官方那个 `bArr` **前面有 2 个字节的头**（service + command）
     * ⇒ ⇒ **我们这层已经把帧头剥了**（载荷就是 `[index][data…]`）
     * ⇒ ⇒ 但**万一**载荷里还带着那 2 个字节 ⇒ **也要能解**（两种布局**都不崩**）。
     *
     * ⚠⚠ **宁可解析不出来，也不要崩掉整轮取数** ⇒ 这里**任何情况都不抛异常**
     * ⇒ ⇒ 判读不出来就返回 `null`（会话层**跳过这一片**，其余照常）。
     *
     * @param payload 响应载荷（**已解密**）。
     * @param expectedDataLength 本次**期望**的数据长度（= `0x0A04` 请求的 len）。
     *   ⚠ **只用它做长度交叉校验**（长度对不上 ⇒ 更可能是「带头 / 不带头」判错了）。
     * @return 分片；**空载荷 ⇒ null**。
     */
    fun parseChunk(payload: ByteArray, expectedDataLength: Int? = null): HuaweiFileChunk? {
        if (payload.isEmpty()) return null
        val offset = chunkHeaderOffset(payload, expectedDataLength)
        if (payload.size <= offset) return null
        return HuaweiFileChunk(
            index = payload[offset].toInt() and 0xFF,
            data = payload.copyOfRange(offset + 1, payload.size),
        )
    }

    /**
     * **分片载荷前面有没有那 2 个字节的头**（官方 `nbs.java:306-315` 的 index 在 `[2]`）。
     *
     * ⚠ 判据（**从严 ⇒ 不猜**）：
     *
     * 1. **带期望长度**时：`N + 1` = index + 数据 ⇒ **没带头**；
     *    `N + 3` 且前 2 字节是命令字 `0x0A05` ⇒ **带头** ⇒ 剥 2；
     * 2. **没有期望长度**时：前 2 字节是命令字 `0x0A05` ⇒ **带头**；否则 ⇒ **没带头**。
     *
     * @return 头部长度（`0` 或 `2`）。
     */
    private fun chunkHeaderOffset(payload: ByteArray, expectedDataLength: Int?): Int {
        if (expectedDataLength != null) {
            if (payload.size == expectedDataLength + 1) return 0
            if (payload.size == expectedDataLength + 3 &&
                readUInt16(payload, 0) == COMMAND_FILE_BLOCK
            ) {
                return 2
            }
        }
        if (payload.size >= 3 && readUInt16(payload, 0) == COMMAND_FILE_BLOCK) return 2
        return 0
    }

    // ------------------------------------------------------------------ 新 / 老协议判读

    /**
     * **`0x0131` 回包**里「睡眠文件协议」标志位的 TLV 标签。
     *
     * ⚠ 官方 `mrn.java:110` / `:214-224` ⇒ 标签 `0x02` 的值是**位标志**。
     */
    const val TAG_CORE_SLEEP_FLAGS: Int = 0x02

    /**
     * **`isSupportCoreSleepNewFile` 对应的 bit 序号**（= **bit1**，掩码 `0x02`）。
     *
     * ⚠⚠ **位序未二次核验**（官方 `mrn.java:110` 给的是「bit1」）
     * ⇒ ⇒ 做成**常量** ⇒ 真机一跑就能改（并把全部位打进日志）。
     */
    const val BIT_CORE_SLEEP_NEW_FILE: Int = 1

    /**
     * 判读「**表侧走新协议还是老协议**」。
     *
     * ## ⭐ 判据
     *
     * `0x0131` 回包里 **TLV tag `0x02`** 的值 = 位标志 ⇒ **bit1 置位**
     * ⇒ `isSupportCoreSleepNewFile` = **true**（**新协议**）。
     *
     * ⚠ **用法**：读**我们已有的 `0x0131` 回包**（关联收尾里那条命令的响应）
     * ⇒ ⇒ 不额外发命令。
     *
     * @param payload `0x0131` 的响应载荷（**已解密**）。
     * @return `true` = 新协议；`false` = 老协议；**读不到 ⇒ null**（**不猜**）。
     */
    fun parseCoreSleepNewFileSupport(payload: ByteArray): Boolean? {
        val bits = parseCoreSleepFlags(payload) ?: return null
        return isBitSet(bits, BIT_CORE_SLEEP_NEW_FILE)
    }

    /**
     * 取出 `0x0131` 回包里 **TLV tag `0x02`** 的**原始字节**（位标志）。
     *
     * ⚠ **找不到就 null**（不编）；**多层容器里也找**（`0x81` 容器会套一层）。
     *
     * @param payload `0x0131` 的响应载荷（**已解密**）。
     */
    fun parseCoreSleepFlags(payload: ByteArray): ByteArray? {
        val tlvs = payloadTlvs(payload, HuaweiBusinessCommand.COMMAND_SET_BITMAP) ?: return null
        return findTlvDeep(tlvs, TAG_CORE_SLEEP_FLAGS)?.value
    }

    // ------------------------------------------------------------------ 内部

    /** 小写 hex 数字表。 */
    private const val HEX_LOWER_DIGITS = "0123456789abcdef"

    /** 大写 hex 数字表。 */
    private const val HEX_UPPER_DIGITS = "0123456789ABCDEF"

    /** ack 的**总长度**（字节）= 错误码 4 + 偏移 4。 */
    const val ACK_BYTES: Int = 8

    /** ack 里**错误码**的长度（字节）。 */
    const val ACK_CODE_BYTES: Int = 4

    /**
     * 解析一串 TLV（**容错**：明文里可能带内层命令字）。
     *
     * ## ⚠ 明文里有没有内层命令字
     *
     * 2026-11-19 真机实测：加密响应的明文**就是 TLV 体**，**没有内层命令字**
     * ⇒ ⇒ **先直接解析**；**解析失败**才去试「剥掉前 2 字节」（假设 A 的形态）。
     *
     * ⚠ 这样取舍是安全的：TLV 能直解 ⇒ **绝不**动它（不会把 `0x0A 0x02` 这种
     * 合法 TLV 头误当成命令字）。
     */
    private fun payloadTlvs(payload: ByteArray, command: Int): List<HuaweiTlv>? {
        val direct = HuaweiTlvCodec.parse(payload)
        if (direct != null) return direct
        if (payload.size > 2 && readUInt16(payload, 0) == command) {
            return HuaweiTlvCodec.parse(payload.copyOfRange(2, payload.size))
        }
        return null
    }

    /** 在 TLV 列表里**递归**找某个标签（**容器 `0x81` 也会往下找**）。 */
    private fun findTlvDeep(tlvs: List<HuaweiTlv>, tag: Int): HuaweiTlv? {
        for (tlv in tlvs) {
            if (tlv.tag == tag) return tlv
            val inner = HuaweiTlvCodec.parse(tlv.value) ?: continue
            val found = findTlvDeep(inner, tag) ?: continue
            return found
        }
        return null
    }

    /**
     * 整数解码（**VarInt 优先，解不完整个值回退到大端整数**）。
     *
     * ⚠ 与本仓既有的结果码解码（[HuaweiBusinessResponse]）**同一套口径**
     * ⇒ 华为的整数两种写法都认。
     */
    private fun decodeInt(value: ByteArray): Long? {
        if (value.isEmpty()) return null
        val varint = HuaweiTlvCodec.readVarInt(value, 0)
        if (varint != null && varint.nextOffset == value.size) return varint.value.toLong()
        var result = 0L
        for (byte in value) {
            result = (result shl 8) or (byte.toLong() and 0xFF)
        }
        return result
    }

    /** 某个 bit 是否置位（**LSB first**：bit 0 = 第 0 字节的最低位）。 */
    private fun isBitSet(value: ByteArray, bit: Int): Boolean {
        if (bit < 0) return false
        val index = bit shr 3
        if (index >= value.size) return false
        return (value[index].toInt() and (1 shl (bit and 7))) != 0
    }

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

    /** 读 2 字节大端。 */
    private fun readUInt16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    /** 读 4 字节大端（无符号）。 */
    private fun readUInt32(bytes: ByteArray, offset: Int): Long {
        var result = 0L
        for (index in offset until offset + 4) {
            result = (result shl 8) or (bytes[index].toLong() and 0xFF)
        }
        return result
    }
}

/**
 * **传输参数**（`0x0A02` 的响应解析结果）。
 *
 * @property protocolVersion 协议版本（字符串）；**没有 ⇒ null**。
 *   ⚠⚠ **它决定 `0x0A04` 要不要带 offset / len**（含 `"AW"` ⇒ 不带）⇒
 *   ⇒ **必须一路透传到 [blockRequestPayload]**（见 [shouldIncludeOffsetAndLength]）。
 * @property resumeSupported 是否支持断点续传；**没有 ⇒ null**。
 * @property waitTimeoutMs 等待超时（毫秒）；**没有 ⇒ null**。
 * @property unitSize 单次传输单元大小（字节）；**没有 ⇒ null**。
 * @property maxApplySize 单次最大申请数据大小（字节）。
 *   ⚠⚠ **官方口径：为 0 ⇒ 默认 [DEFAULT_MAX_APPLY_SIZE]（732）** ⇒ ⇒ **不会是 null**。
 */
data class HuaweiTransferParams(
    val protocolVersion: String?,
    val resumeSupported: Boolean?,
    val waitTimeoutMs: Long?,
    val unitSize: Int?,
    val maxApplySize: Int,
)

/**
 * **文件信息**（`0x0A03` 的响应解析结果）。
 *
 * @property totalSize 文件总大小（字节）—— ⚠ **> 0 就是「表里有这个文件」的铁证**。
 * @property crc 文件 CRC；**没有 ⇒ null**。
 */
data class HuaweiFileInfo(
    val totalSize: Long,
    val crc: Long?,
)

/**
 * **数据块 ack**（`0x0A04` 的响应解析结果）。
 *
 * @property errorCode 错误码（**`100000` = 成功**）。
 * @property applyOffset 表侧回填的偏移；**没有 ⇒ null**。
 */
data class HuaweiBlockAck(
    val errorCode: Int,
    val applyOffset: Long?,
)

/**
 * **一个文件数据块**（`0x0A05` 的响应解析结果）。
 *
 * @property index 分片序号（**1 字节** ⇒ 0..255）。
 * @property data 这一片的**原始字节**。
 */
data class HuaweiFileChunk(
    val index: Int,
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiFileChunk) return false
        return index == other.index && data.contentEquals(other.data)
    }

    override fun hashCode(): Int = 31 * index + data.contentHashCode()
}

/**
 * **分片重组器**（`0x0A05` 的分片 → 文件字节）。
 *
 * ## ⚠ 为什么要有它
 *
 * 表侧把文件**切成若干片**回传 ⇒ 分片可能**乱序**、可能**缺片**、可能**重复**
 * ⇒ ⇒ 必须**按 index 重组**，且**如实记账**（缺片 / 重复 / 冲突都要能看到）。
 *
 * ## ⚠ 重组口径
 *
 * - **按 index 升序拼接**（index 是**分片序号**，不是字节偏移）；
 * - **重复片**：内容一样 ⇒ 计入 [duplicateCount] 并**丢弃**；内容不一样 ⇒
 *   计入 [conflictCount] 并**保留先到的那片**（⚠ **不覆盖**：宁可留缺口，也不让
 *   顺序错乱的文件看起来「完整」）。
 *
 * ⚠ **纯逻辑 ⇒ 可 JVM 单测**（乱序 / 缺片 / 多片）。
 */
class HuaweiChunkAssembler {

    /** 已收到的分片（**按 index 存**）。 */
    private val chunks = LinkedHashMap<Int, ByteArray>()

    /** **重复**（内容一致）的分片数。 */
    var duplicateCount: Int = 0
        private set

    /** **冲突**（index 相同但内容不同）的分片数。 */
    var conflictCount: Int = 0
        private set

    /**
     * 收一片。
     *
     * @param chunk 分片。
     * @return `true` = **新收的**；`false` = 重复 / 冲突（**已丢弃**）。
     */
    fun accept(chunk: HuaweiFileChunk): Boolean {
        val existing = chunks[chunk.index]
        if (existing != null) {
            if (existing.contentEquals(chunk.data)) duplicateCount++ else conflictCount++
            return false
        }
        chunks[chunk.index] = chunk.data
        return true
    }

    /** 已收到的**总字节数**。 */
    val receivedBytes: Int get() = chunks.values.sumOf { it.size }

    /** 已收到的**分片序号**（升序）。 */
    val indexes: List<Int> get() = chunks.keys.sorted()

    /** 已收到的**分片数**。 */
    val chunkCount: Int get() = chunks.size

    /**
     * **缺了哪些片**（`0..expectedChunks-1` 里没收到的）。
     *
     * @param expectedChunks 期望的分片数。
     */
    fun missingIndexes(expectedChunks: Int): List<Int> {
        if (expectedChunks <= 0) return emptyList()
        val result = mutableListOf<Int>()
        for (index in 0 until expectedChunks) {
            if (!chunks.containsKey(index)) result += index
        }
        return result
    }

    /**
     * 是不是**连续**的（从 [start] 起中间没有缺口）。
     *
     * @param start 起始序号（默认 0）。
     */
    fun isContiguous(start: Int = 0): Boolean {
        var expected = start
        for (index in indexes) {
            if (index != expected) return false
            expected += 1
        }
        return true
    }

    /**
     * **拼起来的字节**（按 index 升序；**有缺口时结果不完整** ⇒ 调用方必须自己核对长度）。
     */
    fun assemble(): ByteArray {
        val out = ByteArray(receivedBytes)
        var offset = 0
        for (index in indexes) {
            val data = chunks[index] ?: continue
            data.copyInto(out, offset)
            offset += data.size
        }
        return out
    }
}

/**
 * **一轮文件传输的结果**（`HuaweiSession.fetchFileChunks` 的返回值）。
 *
 * ## ⚠ 口径
 *
 * - **不完整也是结果**（表侧中途断了 / 预算耗尽 ⇒ **如实记账**，绝不编造）；
 * - [bytes] 是**原始字节**（⚠ **不解析**私有格式）。
 *
 * @property fileType 文件类型（14 / 15）。
 * @property fileName 文件名；**没定下来 ⇒ null**。
 * @property expectedSize 表侧报的文件总大小（**`0` = 没查到**）。
 * @property crc 表侧报的文件 CRC；**没有 ⇒ null**。
 * @property bytes **已取到的原始字节**。
 * @property complete 是不是**取全了**（`bytes.size == expectedSize`）。
 * @property errorCode 最后一次 ack 的错误码；**没拿到 ack ⇒ null**。
 * @property budgetExceeded 是不是**墙钟预算耗尽**而被放弃。
 * @property missingChunks 缺了哪些分片。
 * @property outputPath **落盘路径**；**没落盘 ⇒ null**。
 */
data class HuaweiFileFetchResult(
    val fileType: Int,
    val fileName: String?,
    val expectedSize: Long,
    val crc: Long?,
    val bytes: ByteArray,
    val complete: Boolean,
    val errorCode: Int?,
    val budgetExceeded: Boolean,
    val missingChunks: List<Int>,
    val outputPath: String?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiFileFetchResult) return false
        return fileType == other.fileType &&
            fileName == other.fileName &&
            expectedSize == other.expectedSize &&
            crc == other.crc &&
            bytes.contentEquals(other.bytes) &&
            complete == other.complete &&
            errorCode == other.errorCode &&
            budgetExceeded == other.budgetExceeded &&
            missingChunks == other.missingChunks &&
            outputPath == other.outputPath
    }

    override fun hashCode(): Int {
        var result = fileType
        result = 31 * result + (fileName?.hashCode() ?: 0)
        result = 31 * result + expectedSize.hashCode()
        result = 31 * result + (crc?.hashCode() ?: 0)
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + complete.hashCode()
        result = 31 * result + (errorCode ?: 0)
        result = 31 * result + budgetExceeded.hashCode()
        result = 31 * result + missingChunks.hashCode()
        result = 31 * result + (outputPath?.hashCode() ?: 0)
        return result
    }
}

/**
 * **把一轮结果落盘**（**原始字节** ⇒ 一个字节都不改）。
 *
 * ## ⚠ 为什么只落原始字节
 *
 * 私有格式**未确证** ⇒ 官方口径是「**格式不明时先落原始字节**」
 * ⇒ ⇒ 这份文件要能跟官方 App 的 `CoreSleepLog/sleep_state.bin` **逐字节对拍**
 * ⇒ ⇒ **绝不能**在这里做任何转换（连字节序都不许动）。
 *
 * ⚠ **不完整 ⇒ 落成 `.partial`**（避免拿一个半截文件去对拍）。
 *
 * @param result 一轮的结果。
 * @param directory 落盘目录。
 * @return 落盘路径；**没落成 ⇒ null**。
 */
fun HuaweiFileFetchResult.writeTo(directory: File): String? {
    val name = fileName ?: return null
    if (bytes.isEmpty()) return null
    return try {
        if (!directory.exists()) directory.mkdirs()
        val target = File(directory, if (complete) name else "$name.partial")
        target.writeBytes(bytes)
        target.absolutePath
    } catch (e: Exception) {
        Timber.w("wearable.huawei.file 落盘失败：%s", e.message)
        null
    }
}
