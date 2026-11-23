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
 * | `0x0A01` | 取文件（⚠ **官方睡眠路径其实不发这条** ⇒ 见「官方时序」） | `TLV(0x0F)` = 文件类型（**2B BE**） | ⚠ 形态未确证 ⇒ 只记原始字节 |
 * | `0x0A02` | 取传输参数（⭐ **官方第一条**） | ⚠ **三个官方变体**（见 [HuaweiTransferParamVariant]） | `0x01`=协议版本(str) `0x02`=断点续传(bool) `0x03`=单次传输单元大小 `0x04`=单次最大申请数据大小 `0x05`=等待超时(ms) |
 * | `0x0A03` | 查文件信息 | `TLV(0x01)` = **文件名（原始字节）** | `0x02`=总大小(long) `0x03`=CRC(long) |
 * | `0x0A04` | 请求文件数据块 | `TLV(0x01)`=文件名 `TLV(0x02)`=offset(4B BE) `TLV(0x03)`=len(4B BE) | ack = `[errorCode, applyOffset]` |
 * | `0x0A05` | 文件数据块 | — | ⚠ **不是 TLV**：`[index:1B][data…]` |
 * | `0x0A06` | 传输结束 | `TLV{01 01 01}` | — |
 * | `0x2C01` | **service 44**（通用文件请求 / legacy 5.44.x）—— ⚠ **睡眠很可能走这条** | ⚠ **形态未确证**（U6）⇒ 探针 5 个变体 | ⚠ 只记原始字节 |
 *
 * ## ⭐ 官方时序（**2026-11-20 在本机反编译源二次核验**）
 *
 * ⚠ **官方源就在本机**：`C:\Users\hxzha\.local\share\android-reverse\cases\20261118-huawei-watch\
 * 02-decompiled\jadx\classes11\sources\defpackage\`
 * （⚠ `ego.java` / `mnx.java` / `myo.java` **没被导出** ⇒ 它们的字节宽度只能从**调用点**反推）。
 *
 * ### 睡眠路径（`muw` = `HwFileTransferTaskAw70Manager`）的真实时序
 *
 * ```
 * 0x0A02 取传输参数（maintParametersCommand）
 *   → 回包（Handler what=2 ⇒ nbs.j() ⇒ nbu）
 *   → Handler what=14 ⇒ muw.l() ⇒
 * 0x0A03 查文件信息（**按文件名**）
 *   → 回包（Handler what=3 ⇒ nbs.g() ⇒ nbv）⇒
 * 0x0A04 请求块 → 回包 0x0A04 ack（what=4）/ 0x0A05 分片（what=5）⇒ 循环
 *   → 收满 ⇒
 * 0x0A06 传输结束（transferFileEndProcess）
 * ```
 *
 * 逐条出处：
 *
 * | 步 | 官方代码 | 出处 |
 * |---|---|---|
 * | `0x0A02` | `muw.j()` → `maintenaceInterface.maintParametersCommand()` | `muw.java:198-213` |
 * | `0x0A02` 载荷（睡眠） | `ego.e(6) + ego.e(1) + ego.e(1)` ⇒ **`06 01 01`** | `mpu.java:594-604` |
 * | `0x0A02` 载荷（DFX） | `{6,1,2}` + `{7,1,3}` ⇒ **`06 01 02 07 01 03`** | `muc.java:298-311` |
 * | `0x0A02` 载荷（通用） | **不设载荷** ⇒ **空** | `mpz.java:987-994` |
 * | `0x0A03` | `muw.b(String)`（`ego.c` → hex → `ego.a` → **原始字节**） | `muw.java:245-264` |
 * | `0x0A04` | `muw.c(String,int,int)`（⚠ 版本含 "AW" ⇒ 不带 offset / len） | `muw.java:291-323` |
 * | `0x0A05` | `nbs.h(byte[])`（⚠ **index 在第 3 个字节** ⇒ 前面有 2 字节帧头） | `nbs.java:299-315` |
 * | `0x0A06` | `transferFileEndProcess()` ⇒ **`01 01 01`** | `mpu.java:606-616` / `muc.java:250-261` |
 *
 * ### ⚠⚠ **`0x0A01` 在官方睡眠路径里**根本不发**
 *
 * `muw.java:177-196` 的 `muw.c(int i)`（`0x0A01`）**只在 DFX 分支**被调用
 * （`muw.java:132`：`c(transferFileInfo.getDfxLogType())`）
 * ⇒ ⇒ **睡眠分支的官方时序里没有 `0x0A01`**。
 *
 * ⇒ ⇒ 我们**保留** `0x0A01`（编排层明确要求：它能顺带验出「表认不认这条命令」），
 * 但**必须排在 `0x0A02` 之后**（官方就是先握手再问文件）。
 *
 * ⚠⚠ **2026-11-20 再定**：**正式流程默认不发它**（开关 [FILE_NAME_COMMAND_ENABLED_DEFAULT] = **关**）
 * ⇒ ⇒ 正式流程 = `0x0A02` → `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`
 * ⇒ ⇒ **与官方睡眠路径逐条一致**（少发一条表侧不认的命令 ⇒ 不打断维护态）
 * ⇒ ⇒ 开关「开」时 = 上一版行为（`0x0A02` → `0x0A01` → `0x0A03` → …）⇒ **完整保留**。
 *
 * ### ⚠⚠ **文件名是「原始字节」，不是 hex 串**（**2026-11-20 复核推翻了上一版的结论**）
 *
 * 官方把**整条载荷先拼成 hex 串、最后一次性 `ego.a(str)` 转回字节**
 * （`muw.java:252-258`）：
 *
 * ```java
 * String strC = ego.c(str);                                   // 文件名 → hex 串（30 字符）
 * String str2 = ego.e(1) + ego.e(strC.length() / 2) + strC;   // "01" + "0f" + hex 串
 * deviceCommand.setDataContent(ego.a(str2));                  // hex 串 → **原始字节**
 * ```
 *
 * - `ego.c(String)` = **文本 → hex 串**；`ego.a(String)` = **hex 串 → 字节**
 *   （⚠ 由 `nic.java:221` 的 `ego.a(ego.e(i))`（1 字节值 ⇒ 1 字节）反证）；
 * - ⇒ **载荷里的文件名是 15 个原始字节**（`sleep_state.bin`），
 *   **长度字段 `0x0F` 正好等于 15** ⇒ **TLV 自洽**。
 *
 * ⚠⚠ **上一版（本仓改之前）发的是 hex 字符本身（30 个 ASCII 字节）**
 * ⇒ 长度字段说 15、值却有 30 字节 ⇒ **TLV 不自洽** ⇒ **表侧很可能直接丢弃**
 * ⇒ ⇒ **这是「表一条都不回包」的头号嫌疑之一**。
 *
 * ⇒ ⇒ 文件名编码做成**开关**（[HuaweiFileNameEncoding]）：默认 **RAW（官方）**，
 * **HEX**（上一版）保留 ⇒ 探针两条都发 ⇒ 真机一跑就能定死。
 *
 * ### ⚠⚠ **`ego.e(int)` 是「变长」的**（2026-11-20 取证二次核验）
 *
 * 官方 `ego.java:12-25`：`0≤i<16` ⇒ `"0"+hex`（**1 字节**）；`i≥16` ⇒ `toHexString` 补到偶数
 * ⇒ ⇒ **长度随值变化**（1~4 字节）。
 *
 * ⇒ 文件类型 14 ⇒ `ego.e(14)` = **`"0e"`（1 字节）**
 * ⇒ ⇒ 官方 `muw.java:191` 的 `ego.e(15) + ego.e(2) + ego.e(i)` 在 `i = 14` 时是 **`0F 02 0E`**
 * （⚠ **长度字段说 2、值只有 1 字节** ⇒ 官方自身不自洽；**只有类型 ≥ 256 时才自洽**）。
 *
 * ⚠ 而 `muc.java:349-356`（Part 管理器）用的是 `{15, 2, hi, lo}` ⇒ **`0F 02 00 0E`**（自洽）。
 * ⇒ ⇒ **两种都做成可注入**（[getFilePayload] 的 `fileTypeBytes` 参数）⇒ 探针两条都发。
 *
 * ⚠ **别把 `ego.e(int)`（变长）和 `ego.a(int)`（定长 2 字节大端）搞混**
 * ⇒ ⇒ 我们的等价实现见 [egoEBytes]。
 *
 * ## ⚠ 「时间区间」怎么传 —— **默认不传**（**可切换**）
 *
 * 官方**睡眠路径**（`muw`）的 `0x0A01` **只发文件类型**（`muw.java:177-196`）
 * ⇒ ⇒ **区间不是取睡眠文件的必要参数** ⇒ ⇒ **默认不带**。
 *
 * ⚠ **带区间的是「Part / 新协议」路径**（`muc` = `HwFileTransferTaskManagerPart`）：
 *
 * | 方法 | 语义 | 字节布局 | 出处 |
 * |---|---|---|---|
 * | `muc.a(int,int,…)` | ⭐ **睡眠**（`mub.java:374` 的 `type==2`） | `02 01 01` + `83 0C` + `04 04 <start4>` + `05 04 <end4>` | `muc.java:233-248` |
 * | `muc.d(int,int,…)` | **PeriodRRI**（`mub.java:393` 的 `type==4`） | `02 01 04` + `8F 0C` + `10 04 <start4>` + `11 04 <end4>` | `muc.java:196-211` |
 *
 * ⚠⚠ **2026-11-20 取证订正**：**`muc.d` 那条不是睡眠**（是周期 RR 频次）⇒
 * ⇒ **睡眠那一条是 `muc.a`** ⇒ ⇒ [getFilePayloadWithTimeRangeSleep]（睡眠）
 * 与 [getFilePayloadWithTimeRange]（PeriodRRI）**是两条不同的载荷** ⇒ 探针两条都发。
 *
 * ⚠⚠ **上一条 lane 说的「`{12, 16, 4}` 里 len=16 与只给 4 字节对不上」** —— **已解**：
 * **`16`（0x10）是「标签」不是长度**（`12`（0x0C）才是那段容器的长度 = 12）
 * ⇒ ⇒ 17 个字节**逐字节对得上**（`3 + 2 + 12 = 17`，与 `ByteBuffer.allocate(17)` 一致）。
 *
 * - `ego.i(int)` = **4 字节大端**（`ego.java:192-194`）⇒ 区间时间戳是 **BE4**；
 * - 区间的**单位 = unix 秒**（⭐ **实证**：`mnx.c(int[])` = `{start/1000, end/1000}`，
 *   `HwExerciseRunPlanUtil.java:1381`）⇒ ⇒ **不是毫秒**；
 * - ⚠⚠ **区间不是用 `ego.c(int)` 写的** —— `ego.c(int)` 是 **VarInt 且上限 2097151**
 *   ⇒ unix 秒会**直接抛异常** ⇒ ⇒ 官方那两段用的是 `ego.i(int)`（定长 4B BE）。
 *
 * ⇒ ⇒ [getFilePayloadWithTimeRangeSleep] / [getFilePayloadWithTimeRange] 各自按对应布局造
 * ⇒ ⇒ ⚠ **是否还要叠上文件类型 ⇒ 未确证** ⇒ 探针两种都发（叠 / 不叠）。
 *
 * ## ⭐⭐ **`0x2C01`（service 44）—— 睡眠原文件**很可能走这条**
 *
 * 官方 `nic.java:238-248` → `mnx`（文件名 + 类型 14/15 + 区间）→ **`myo`**
 * （`CommonFileRequestManager`）⇒ ⇒ **`myo` 自己拼 `5.44.x` 载荷**
 * ⇒ ⇒ **既不调 `muw.c`（`0x0A01`）也不调 `muc.d`** ⇒ ⇒ **睡眠取文件很可能走 `0x2C01`**。
 *
 * ⚠ **哪条路生效由表的 `configureSupportCoreSleepNewFile` 决定**（`nic.java:64-76`）
 * ⇒ ⇒ 我们**真机已读到 `flags=0x0e` ⇒ bit1 = 1 ⇒ 新文件协议 = true**
 * ⇒ ⇒ **`0x2C01` 的优先级很高**（但**不猜** ⇒ 两个都探）。
 *
 * ⚠ **`0x2C01` 的线格式未确证**（取证报告 U6）⇒ ⇒ 载荷构造见
 * [commonFilePayloadEmpty] / [commonFilePayloadWithType] / [commonFilePayloadWithFileName] /
 * [commonFilePayloadWithTypeAndFileName] / [commonFilePayloadLegacy]。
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

    // ------------------------------------------------------------------ service 号

    /**
     * **service 10**（文件传输 / 维护）—— 命令字的高字节 = `0x0A`。
     */
    const val SERVICE_ID_FILE_TRANSFER: Int = 0x0A

    /**
     * ⭐⭐ **service 44**（通用文件请求；官方 legacy 5.44.x）—— 命令字的高字节 = `0x2C`。
     *
     * ## ⚠⚠ **为什么它很可能是「睡眠原文件」那条路**
     *
     * 官方 `nic.java:238-248`（`BluetoothTransImpl`）把 `mnx`（文件名 + 文件类型 14/15 +
     * 时间区间）交给 **`myo`（`CommonFileRequestManager`）**⇒ ⇒ **`myo` 自己拼 `5.44.x` 载荷**
     * ⇒ ⇒ **既不调 `muw.c`（`0x0A01`）也不调 `muc.d`** ⇒ ⇒ 睡眠的「取文件」**很可能走 `0x2C01`**。
     *
     * ⚠ **哪条路生效由表侧能力位 `configureSupportCoreSleepNewFile` 决定**
     * （`nic.java:64-76`）⇒ ⇒ 我们**两个都探**（不猜）。
     *
     * ⚠ 官方出处：`myo.java:694-723`（`setServiceID(44)` + `setCommandID(1)`）。
     */
    const val SERVICE_ID_COMMON_FILE: Int = 44

    /**
     * ⭐⭐ **取文件（service 44 / command 1）= `0x2C01`**。
     *
     * ⚠ **线格式未确证**（取证报告 U6）⇒ ⇒ **不猜** ⇒ ⇒ **靠探针试**（空载荷 / 只带类型 /
     * 带文件名 / 带文件名+类型 / 官方 legacy 形状）。
     */
    const val COMMAND_COMMON_FILE_GET: Int = 0x2C01

    // ------------------------------------------------------------------ 命令族（审查修复：SPC-1-01 / SPC-1-02）

    /**
     * ⭐⭐ **生产取文件的「命令族」** —— service 10 一族 还是 service 44 一族。
     *
     * ## ⚠⚠ **为什么要有这一层**（审查修复：SPC-1-01 / SPC-1-02）
     *
     * - 官方 `nic.java:64-76`：**哪条路生效由表的 `configureSupportCoreSleepNewFile` 决定**
     *   ⇒ ⇒ 我们读到的 `0x0131` 回包 TLV `0x02` 的 **bit1** 就是那个开关
     *   ⇒ ⇒ **它为真 ⇒ 生产就该走「service 44」那一族**
     *   （⚠ 原来那个位**只用来放宽探针触发** ⇒ ⇒ **生产仍在走老路**
     *   ⇒ ⇒ 探针结论**没有回灌生产的通路**）；
     * - ⇒ ⇒ 这一层把「哪一族」**显式化**（**可注入** ⇒ 单测能钉住两条分支）。
     */
    enum class HuaweiFileProtocolFamily(
        /** 这个族的**稳定 id**（日志 / 单测用）。 */
        val id: String,
    ) {
        /** **service 10**（`0x0A`）—— 官方睡眠路径那一族（**已确证**）。 */
        SERVICE_10("service10"),

        /**
         * **service 44**（`0x2C`）—— 通用文件请求那一族（⚠ **形态未确证**）。
         *
         * ⚠⚠ **未确证** ⇒ ⇒ **默认不走这一族**（见 [DEFAULT_FILE_PROTOCOL_FAMILY]）
         * ⇒ ⇒ 只有表侧 `0x0131` 的「新睡眠文件协议」位为真时才切过来。
         */
        SERVICE_44("service44"),
    }

    /**
     * **生产默认走哪一族** —— **service 10**（⚠ **service 44 的形态未确证**）。
     *
     * ⚠ **审查修复：SPC-1-02** —— 「**未确证 ⇒ 默认走 service 10**」
     * ⇒ ⇒ 不擅自把**未确证**的线格式当成默认口径（**数据不编造**）。
     */
    val DEFAULT_FILE_PROTOCOL_FAMILY: HuaweiFileProtocolFamily =
        HuaweiFileProtocolFamily.SERVICE_10

    /**
     * ⭐⭐ **service 44 一族的命令序列**（`0x2C01` 打头）。
     *
     * ```
     * 0x2C01 取文件（通用文件请求）→ 0x0A02 取传输参数 → 0x0A03 查文件信息
     *   → 循环 0x0A04（请求块）→ 收 0x0A05（分片）→ 0x0A06 传输结束
     * ```
     *
     * ## ⚠⚠ **为什么块阶段还沿用 service 10 的命令**（审查修复：SPC-1-02）
     *
     * - ⚠ **service 44 的「查信息 / 请求块 / 分片 / 结束」命令号未确证**
     *   （探针只探了 `0x2C01` 的 **5 个载荷变体** ⇒ ⇒ **没探过别的命令号**）
     *   ⇒ ⇒ **不臆造命令号** ⇒ ⇒ 块阶段**沿用已确证的 service 10 命令**；
     * - ⇒ ⇒ 若真机显示 `0x2C01` 之后 service 44 有自己的命令号
     *   ⇒ ⇒ **再登记新命令字**（⚠ **别在生产里猜**）。
     *
     * ## ⚠⚠ **这张表必须与「实际发送的顺序」逐字一致**（审查修复：SPC-1-02 / D-149）
     *
     * ⚠ 它是**日志里那一行流程**的来源（[commandSequenceLabel]）⇒ 声明与实发不一致
     *   ⇒ ⇒ 真机日志会**骗人**（「日志说没发 `0x0A02`，实际发了」）
     *   ⇒ ⇒ **表格 = 实发顺序**（`0x2C01` 之后**确实**先发 `0x0A02` 取传输参数）。
     */
    val COMMON_FILE_COMMAND_SEQUENCE: List<Int> = listOf(
        COMMAND_COMMON_FILE_GET,
        COMMAND_GET_TRANSFER_PARAM,
        COMMAND_QUERY_FILE_INFO,
        COMMAND_REQUEST_BLOCK,
        COMMAND_FILE_BLOCK,
        COMMAND_TRANSFER_END,
    )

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

    // ---- `0x0A01`「带时间区间」那套的标签（官方 `muc.java:196-211`）
    //
    // ⚠⚠ **`16`（0x10）是「标签」不是长度** —— 上一版误以为它是 len（⇒ 「len=16 与只给
    //   4 字节对不上」）⇒ **已解**：那段容器的长度是 `12`（0x0C）⇒ 17 字节逐字节对得上。

    /** 时间区间那段的**模式** TLV 标签（`0x02`；值 = `0x04`）。 */
    const val TAG_TIME_RANGE_MODE: Int = 0x02

    /** 时间区间那段的**容器** TLV 标签（`0x8F`；长度 = 12）。 */
    const val TAG_TIME_RANGE_CONTAINER: Int = 0x8F

    /** 时间区间**起点**的 TLV 标签（`0x10`；4 字节大端）。 */
    const val TAG_TIME_RANGE_START: Int = 0x10

    /** 时间区间**终点**的 TLV 标签（`0x11`；4 字节大端）。 */
    const val TAG_TIME_RANGE_END: Int = 0x11

    // ---- **睡眠**「带时间区间」那套的标签（官方 `muc.java:233-248` = `muc.a`）
    //
    // ⚠⚠ **别和上面那套搞混**：上面那套（`0x8F` / `0x10` / `0x11`）是 **`muc.d` = PeriodRRI**
    // （周期 RR 频次）⇒ **不是睡眠**；睡眠是 **`muc.a`**（`mub.java:374` 的 `type==2` 分支）。

    /** **睡眠**区间那段的**容器** TLV 标签（`0x83`；长度 = 12）。 */
    const val TAG_TIME_RANGE_CONTAINER_SLEEP: Int = 0x83

    /** **睡眠**区间**起点**的 TLV 标签（`0x04`；4 字节大端）。 */
    const val TAG_TIME_RANGE_START_SLEEP: Int = 0x04

    /** **睡眠**区间**终点**的 TLV 标签（`0x05`；4 字节大端）。 */
    const val TAG_TIME_RANGE_END_SLEEP: Int = 0x05

    /** **睡眠**区间那段的**模式值**（`0x02` 的值 = `0x01` = 「文件类别：睡眠」）。 */
    const val TIME_RANGE_MODE_SLEEP: Int = 0x01

    /**
     * **`0x2C01`（service 44）legacy 载荷**里「文件类型」的 TLV 标签（`0x02`）。
     *
     * ⚠ 官方 `myo.java:694-723`：`01 <len> <文件名>` + `02 01 <ego.e(type)>`。
     */
    const val TAG_FILE_TYPE_COMMON: Int = 0x02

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

    // ------------------------------------------------------------------ 官方时序

    /**
     * ⭐ **时序 · 带「文件名命令」**（service `0x0A` 文件传输；**`0x0A02` 必须打头**）。
     *
     * ```
     * 0x0A02 取传输参数 → 0x0A01 取文件 → 0x0A03 查文件信息
     *   → 循环 0x0A04（请求块）→ 收 0x0A05（分片）→ 0x0A06 传输结束
     * ```
     *
     * ⚠ **出处**：`muw.java:198-213`（`0x0A02` 先行）→ `muw.java:245-264`（`0x0A03`）
     * → `muw.java:291-323`（`0x0A04`）→ `nbs.java:299-315`（`0x0A05`）
     * → `mpu.java:606-616`（`0x0A06`）。
     *
     * ## ⚠⚠ **为什么它不叫「官方」**（2026-11-20 oracle 独立复审 ⑤）
     *
     * ⚠⚠ **官方睡眠路径根本不发 `0x0A01`**（它只在 DFX 分支 `muw.java:132` 被调用
     * ⇒ 见本文件 KDoc「`0x0A01` 在官方睡眠路径里根本不发」）
     * ⇒ ⇒ **这一条**（含 `0x0A01`）**不是官方睡眠路径** ⇒ ⇒ **不能叫 `OFFICIAL…`**
     * ⇒ ⇒ 名字差一个词、含义相反 ⇒ **明天改开关的人极可能改错**
     * ⇒ ⇒ 改名为 **[COMMAND_SEQUENCE_WITH_FILE_NAME]**（「**带**文件名命令的那条」）。
     *
     * ⚠ 真正的官方睡眠路径 = [OFFICIAL_SLEEP_COMMAND_SEQUENCE]（**没有 `0x0A01`**）。
     */
    val COMMAND_SEQUENCE_WITH_FILE_NAME: List<Int> = listOf(
        COMMAND_GET_TRANSFER_PARAM,
        COMMAND_GET_FILE,
        COMMAND_QUERY_FILE_INFO,
        COMMAND_REQUEST_BLOCK,
        COMMAND_FILE_BLOCK,
        COMMAND_TRANSFER_END,
    )

    /**
     * ⭐⭐ **官方睡眠路径的真实时序**（**没有 `0x0A01`**）。
     *
     * ```
     * 0x0A02 取传输参数 → 0x0A03 查文件信息
     *   → 循环 0x0A04（请求块）→ 收 0x0A05（分片）→ 0x0A06 传输结束
     * ```
     *
     * ## ⚠⚠ **为什么默认走它**（2026-11-20 官方时序二次核验）
     *
     * - 官方睡眠路径（`muw` = `HwFileTransferTaskAw70Manager`）的 `0x0A01`（`muw.java:177-196`）
     *   **只在 DFX 分支**被调用（`muw.java:132`）⇒ ⇒ **睡眠路径**根本**不发**它；
     * - ⇒ 我们多发一条**表侧不认的命令** ⇒ **有可能打断维护态**
     *   （表可能回错误码、或干脆忽略并让后续 `0x0A03` 失效）
     *   ⇒ ⇒ **正式流程必须最贴近官方睡眠路径** ⇒ ⇒ **默认关**（见 [FILE_NAME_COMMAND_ENABLED_DEFAULT]）。
     */
    val OFFICIAL_SLEEP_COMMAND_SEQUENCE: List<Int> = listOf(
        COMMAND_GET_TRANSFER_PARAM,
        COMMAND_QUERY_FILE_INFO,
        COMMAND_REQUEST_BLOCK,
        COMMAND_FILE_BLOCK,
        COMMAND_TRANSFER_END,
    )

    /**
     * ⭐⭐ **「文件名命令」（`0x0A01`）要不要发** —— **开关的默认值 = 关**。
     *
     * ## ⚠⚠ **为什么默认关**（2026-11-20 官方时序二次核验）
     *
     * - 官方**睡眠路径**的真实时序是
     *   **`0x0A02` → `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`**
     *   （**文件名在 `0x0A03` 的载荷里给**）⇒ ⇒ **官方睡眠路径不发 `0x0A01`**；
     * - ⇒ 我们多发一条**表侧不认的命令** ⇒ **可能打断维护态**
     *   （表可能回错误码、或干脆忽略并让后续 `0x0A03` 失效）
     *   ⇒ ⇒ **正式流程必须最贴近官方睡眠路径** ⇒ ⇒ **默认关**。
     *
     * ## ⚠ **开** = **上一版的行为**（`0x0A02` → `0x0A01` → `0x0A03` → …）—— **完整保留**
     *
     * ⇒ 探针已覆盖它 ⇒ ⇒ **明天若探针显示「必须先发 `0x0A01`」⇒ 只改这一个默认值即可**
     * （或运行时用 [com.gohiking.core.wearable.driver.huawei.HuaweiSession.setFileNameCommandEnabled] 切）。
     *
     * ⚠ **注入点**：会话的构造参数（[com.gohiking.core.wearable.driver.huawei.HuaweiSession]
     * 的 `fileNameCommandEnabled`）⇒ 单测可注入 ⇒ 真机可运行时切。
     *
     * ## ⚠⚠⚠ **规格口径冲突 —— 待所有者裁定**（审查修复：SPC-1-08）
     *
     * - **PRD `F-WEAR-44` ⑳** 字面要求的时序是
     *   **`0x0A02` → `0x0A01` → `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`**
     *   ⇒ ⇒ **按字面**，「文件名命令」应当**默认开**；
     * - **PRD `F-WEAR-44` ㉓** 又说「官方走 `0x2C01`」⇒ ⇒ 与 ⑳ **同向**（都不发 `0x0A01`）；
     * - ⇒ ⇒ **PRD 两处未互相订正** ⇒ ⇒ **实现口径待所有者裁定**。
     *
     * ⚠ **本次不擅自改默认行为**（**保持关** = 与反编译源核验出来的官方睡眠路径逐条一致）
     * ⇒ ⇒ **只如实标注冲突**，等所有者裁定后再改这一行。
     */
    const val FILE_NAME_COMMAND_ENABLED_DEFAULT: Boolean = false

    /**
     * ⭐⭐ **「service 44 一族」在生产要不要用** —— **开关的默认值 = 关**（审查修复：**D-149**）。
     *
     * ## ⚠⚠ **为什么默认关**（而不是「`0x0131` 的新协议位为真就自动切」）
     *
     * ⚠ **service 44 整族只确证了 `0x2C01` 这一条命令**
     *   （探针只探了它的 5 个**载荷**变体 ⇒ **块阶段的命令号从未探过**）
     *   ⇒ ⇒ 若自动切族 ⇒ 生产会发出「**service 44 首命令 + service 10 后续命令**」的
     *   **混族序列** ⇒ ⇒ 表侧大概率不认 ⇒ ⇒ **睡眠文件取不到**（且真机已读到
     *   `flags=0x0e ⇒ newFile=true` ⇒ **这条路径就是生产默认路径** ⇒ 风险是「必现」的）。
     *
     * ⚠ **「未确证能力默认关」是本仓一贯口径**
     *   （探针默认关 [FILE_TRANSFER_PROBE_ENABLED_DEFAULT]、「文件名命令」默认关
     *   [FILE_NAME_COMMAND_ENABLED_DEFAULT]）⇒ ⇒ service 44 也照此办理。
     *
     * ⚠ **要打开就显式打开**（构造参数 [HuaweiHealthDriver.fileProtocol44Enabled]）
     *   ⇒ ⇒ 单测能钉住两条分支、真机确认后再开。
     */
    const val FILE_PROTOCOL_44_ENABLED_DEFAULT: Boolean = false

    /**
     * ⭐⭐ **生产取文件走哪一族**（**纯函数** ⇒ 可 JVM 单测钉死）。
     *
     * ## ⚠⚠ **规则：service 44 只在「显式打开」时用**
     *
     * | 新睡眠文件协议位 | service 44 开关 | 结果 |
     * |---|---|---|
     * | false | 任意 | **service 10**（默认） |
     * | true | **false**（默认） | **service 10** |
     * | true | true | **service 44** |
     *
     * ⚠⚠ **为什么「新协议位为真」也不能自动切**（审查修复：**D-149**）：
     *   service 44 整族只确证了 `0x2C01` ⇒ 切过去会发「service 44 首命令 + service 10 后续命令」
     *   的**混族序列** ⇒ 表侧大概率不认 ⇒ **睡眠文件取不到**。
     */
    fun fileProtocolFamilyToUse(
        supportsNewFileProtocol: Boolean,
        service44Enabled: Boolean = FILE_PROTOCOL_44_ENABLED_DEFAULT,
    ): HuaweiFileProtocolFamily = if (supportsNewFileProtocol && service44Enabled) {
        HuaweiFileProtocolFamily.SERVICE_44
    } else {
        DEFAULT_FILE_PROTOCOL_FAMILY
    }

    /**
     * ⭐ **正式流程的命令序列**（按开关 **+ 按命令族**）。
     *
     * | 开关 | 序列 |
     * |---|---|
     * | **关**（默认） | `0x0A02` → `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`（= 官方睡眠路径） |
     * | 开 | `0x0A02` → `0x0A01` → `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06` |
     *
     * ⚠ **审查修复：SPC-1-02** —— **命令族 = service 44** 时走
     *   [COMMON_FILE_COMMAND_SEQUENCE]（`0x2C01` 打头）⇒ ⇒ 「文件名命令」开关
     *   **只对 service 10 一族有意义**。
     *
     * @param fileNameCommandEnabled 「文件名命令」（`0x0A01`）要不要发。
     * @param family 走哪一族（默认 [DEFAULT_FILE_PROTOCOL_FAMILY] = service 10）。
     * @return 命令序列（**顺序即执行顺序**）。
     */
    fun commandSequence(
        fileNameCommandEnabled: Boolean = FILE_NAME_COMMAND_ENABLED_DEFAULT,
        family: HuaweiFileProtocolFamily = DEFAULT_FILE_PROTOCOL_FAMILY,
    ): List<Int> = when (family) {
        // ⚠ 审查修复：SPC-1-02 —— service 44 一族的序列**另有一张表**（不混用）
        HuaweiFileProtocolFamily.SERVICE_44 -> COMMON_FILE_COMMAND_SEQUENCE
        HuaweiFileProtocolFamily.SERVICE_10 -> if (fileNameCommandEnabled) {
            COMMAND_SEQUENCE_WITH_FILE_NAME
        } else {
            OFFICIAL_SLEEP_COMMAND_SEQUENCE
        }
    }

    /**
     * ⭐ **正式流程的命令序列**（**日志用的一行** ⇒ 真机一眼知道走的是哪条流程）。
     *
     * ```
     * 0x0A02 → 0x0A03 → 0x0A04 → 0x0A05 → 0x0A06（文件名命令=关）
     * ```
     *
     * ⚠ **审查修复：SPC-1-02** —— **默认族（service 10）的文案一个字都不改**
     *   （⇒ 真机日志的历史格式仍可比对）⇒ ⇒ **只有切到 service 44 时**才追加「命令族=…」。
     *
     * @param fileNameCommandEnabled 「文件名命令」（`0x0A01`）要不要发。
     * @param family 走哪一族（默认 [DEFAULT_FILE_PROTOCOL_FAMILY] = service 10）。
     * @return 一行文本（**含开关状态**）。
     */
    fun commandSequenceLabel(
        fileNameCommandEnabled: Boolean = FILE_NAME_COMMAND_ENABLED_DEFAULT,
        family: HuaweiFileProtocolFamily = DEFAULT_FILE_PROTOCOL_FAMILY,
    ): String = commandSequence(fileNameCommandEnabled, family)
        .joinToString(" → ") { "0x%04X".format(it) } +
        "（文件名命令=" + (if (fileNameCommandEnabled) "开" else "关") +
        (if (family == DEFAULT_FILE_PROTOCOL_FAMILY) "" else "，命令族=" + family.id) +
        "）"

    // ------------------------------------------------------------------ 载荷构造

    /**
     * **`0x0A02`（取传输参数）请求载荷的官方变体**。
     *
     * ⚠⚠ **官方有三份互不相同的实现** ⇒ **三个都做成常量** ⇒ 真机一发就能定死
     * （探针矩阵 P1 / P2 / P7 各发一种）。
     */
    enum class HuaweiTransferParamVariant(
        /** 这个变体的**稳定 id**（日志 / 单测用）。 */
        val id: String,
        /** 官方出处（`文件:行`）。 */
        val source: String,
    ) {
        /**
         * **睡眠路径**（`mpu` = `DetailSleepUtil`）—— **单个 TLV**。
         *
         * ⚠ `mpu.java:599`：`ego.e(6) + ego.e(1) + ego.e(1)` ⇒ **`06 01 01`**。
         */
        SLEEP("sleep", "mpu.java:594-604"),

        /**
         * **DFX 故障包路径**（`muc` = `HwFileTransferTaskManagerPart`）—— **两个 TLV**。
         *
         * ⚠ `muc.java:307`：`{6,1,2}` + `{7,1,3}` ⇒ **`06 01 02 07 01 03`**。
         */
        DFX("dfx", "muc.java:298-311"),

        /**
         * **通用维护**（`mpz` = `MaintenanceUtil`）—— **完全不设载荷**。
         *
         * ⚠ `mpz.java:987-994`：只设 service / command / identify ⇒ **空载荷**。
         */
        EMPTY("empty", "mpz.java:987-994"),
    }

    /**
     * **`0x0A02` 默认用哪个变体** —— **睡眠路径**（[HuaweiTransferParamVariant.SLEEP]）。
     *
     * ⚠⚠ **为什么默认是睡眠变体**（而不是上一版的 DFX 变体）：
     *
     * - 我们做的是**睡眠文件**（`sleep_state.bin` / `sleep_data.bin`）
     *   ⇒ ⇒ 对应的官方实现是 `DetailSleepUtil`（`mpu`）⇒ ⇒ 载荷 = **`06 01 01`**；
     * - 上一版取的是 **DFX 故障包**路径（`muc`）⇒ ⇒ **取错了路径**。
     *
     * ⚠ 两个值都**保留成可注入常量** ⇒ 真机回 `100006`（参数错）⇒ 换变体重试即可。
     */
    val DEFAULT_TRANSFER_PARAM_VARIANT: HuaweiTransferParamVariant =
        HuaweiTransferParamVariant.SLEEP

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
     * ⚠ **文件名 hex 的大小写**（**默认大写**）。
     *
     * ## ⭐ **为什么改成大写**（2026-11-20 取证二次核验）
     *
     * 官方 `ego.java` 的语义表：
     *
     * | 方法 | 语义 |
     * |---|---|
     * | `ego.c(String)` | UTF-8 字符串 → **大写** hex 串（`ego.java:125-143`） |
     * | `ego.a(byte[])` | 字节 → **大写** hex 串（`ego.java:82-104`） |
     * | `ego.a(String)` | hex 串 → 字节（**大小写都吃**） |
     *
     * ⇒ ⇒ 官方 `muw.java:252-258` 那条链（`ego.c(str)` → 拼串 → `ego.a(str)`）
     * **中间那串是大写** ⇒ ⇒ **探针里那个 HEX 变体按大写发**（才和官方中间产物一致）。
     *
     * ⚠ **只影响 HEX 变体**（默认 [FILE_NAME_ENCODING] = **RAW** ⇒ 载荷里的文件名是**原始字节**，
     * 大小写**根本不存在**）⇒ ⇒ **生产默认路径零影响**。
     */
    const val FILE_NAME_HEX_UPPER_CASE: Boolean = true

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
     * ⚠ **`0x0A01` 的文件类型占几个字节** —— **默认 2**（`0F 02 00 0E`）。
     *
     * ⚠ **官方两种写法**（见类 KDoc「`ego.e(int)` 是 1 字节」）：
     *
     * | 宽度 | 载荷 | 出处 |
     * |---|---|---|
     * | **2 字节**（默认） | `0F 02 00 0E` | `muc.java:349-356`（`{15, 2, hi, lo}`） |
     * | 1 字节 | `0F 02 0E` | `muw.java:191`（`ego.e(int)` = 1 字节） |
     */
    const val FILE_TYPE_BYTES_DEFAULT: Int = 2

    /**
     * **取文件**（`0x0A01`）的明文载荷。
     *
     * ```
     * 0F 02 <文件类型 大端 2B>
     * ```
     *
     * ⚠ **文件类型是 2 字节大端**（官方文件类型表里的类型号是 16 位）
     * ⚠ **不带时间区间**（见 [getFilePayloadWithTimeRange]）。
     *
     * @param fileType 文件类型（14 = `sleep_state.bin` / 15 = `sleep_data.bin`）。
     * @param fileTypeBytes 文件类型占几个字节（**2** = `muc.java:351`；**1** = `muw.java:191`）。
     */
    fun getFilePayload(
        fileType: Int,
        fileTypeBytes: Int = FILE_TYPE_BYTES_DEFAULT,
    ): ByteArray {
        require(fileType in 0..0xFFFF) { "文件类型必须落在 2 字节无符号范围：$fileType" }
        require(fileTypeBytes in 1..2) { "文件类型只能是 1 或 2 字节：$fileTypeBytes" }
        val value = when (fileTypeBytes) {
            1 -> byteArrayOf(fileType.toByte())
            else -> uint16BigEndian(fileType)
        }
        // ⚠ **长度字段恒为 2**（官方 `ego.e(2)` 是写死的）⇒ 1 字节变体下
        //   **长度字段与值长度对不上**（官方自身就不自洽 ⇒ 照抄，不「修正」）。
        return byteArrayOf(TAG_FILE_TYPE.toByte(), 0x02) + value
    }

    /**
     * **取文件**（`0x0A01`）**带时间区间**的明文载荷 —— ⚠⚠ **这是「PeriodRRI」形态，不是睡眠**。
     *
     * ```
     * 02 01 04                     ← TLV(tag=0x02, len=1, value=0x04)
     * 8F 0C                        ← TLV(tag=0x8F, len=12)
     *    10 04 <起点 4B 大端>       ← TLV(tag=0x10, len=4)
     *    11 04 <终点 4B 大端>       ← TLV(tag=0x11, len=4)
     * ```
     *
     * ⚠⚠ **17 字节**（`3 + 2 + 12`）⇒ 与官方 `ByteBuffer.allocate(17)` **逐字节对得上**
     * （`muc.java:196-211`）。
     *
     * ⚠⚠ **2026-11-20 取证订正**：这条是 **`muc.d` = PeriodRRI（周期 RR 频次）**
     * （`mub.java:393` 的 `type==4` 分支）⇒ ⇒ **不是睡眠**。
     * ⇒ ⇒ **睡眠那一条是 [getFilePayloadWithTimeRangeSleep]**（`muc.a`）。
     *
     * ⚠⚠ **上一版说的「`{12, 16, 4}` 里 len=16 与只给 4 字节对不上」已经解开**：
     * **`16`（0x10）是「标签」不是长度**；`12`（0x0C）才是那段容器的长度。
     *
     * ⚠ **单位 = unix 秒**（官方 `mnx.c(int[])` = `{start/1000, end/1000}`；实证
     * `HwExerciseRunPlanUtil.java:1381`）。
     * ⚠ **4 字节大端**（`ego.i(int)` = 4 字节 BE；`ego.java:192-194`）。
     *
     * ⚠⚠ **这个变体里没有文件类型**（官方 `muc.d` 就没带）⇒
     * **是否要叠上文件类型 ⇒ 未确证** ⇒ 探针两种都发（见 [getFilePayloadWithTimeRangeAndType]）。
     *
     * @param startEpochSeconds 起点（unix 秒）。
     * @param endEpochSeconds 终点（unix 秒）。
     */
    fun getFilePayloadWithTimeRange(
        startEpochSeconds: Int,
        endEpochSeconds: Int,
    ): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(TAG_TIME_RANGE_START, uint32BigEndian(startEpochSeconds.toLong())),
                HuaweiTlv(TAG_TIME_RANGE_END, uint32BigEndian(endEpochSeconds.toLong())),
            ),
        )
        // ⚠ 官方把整段包成 `8F <len=12>` ⇒ 12 = 2 个 TLV 各 6 字节
        val container = ByteArray(2 + inner.size)
        container[0] = TAG_TIME_RANGE_CONTAINER.toByte()
        container[1] = inner.size.toByte()
        inner.copyInto(container, 2)
        val outer = byteArrayOf(TAG_TIME_RANGE_MODE.toByte(), 0x01, 0x04)
        return outer + container
    }

    /**
     * ⭐⭐ **取文件**（`0x0A01`）**带时间区间（睡眠形态）**的明文载荷。
     *
     * ```
     * 02 01 01                     ← TLV(tag=0x02, len=1, value=0x01 = 「文件类别：睡眠」)
     * 83 0C                        ← TLV(tag=0x83, len=12)
     *    04 04 <起点 4B 大端>       ← TLV(tag=0x04, len=4)
     *    05 04 <终点 4B 大端>       ← TLV(tag=0x05, len=4)
     * ```
     *
     * ## ⚠⚠ **这才是「官方睡眠那一条」**
     *
     * - `muc.a(start, end, handler)`（`muc.java:233-248`）
     *   ⇒ 由 **`mub.java:374`** 的 `type == 2`（睡眠）分支调用；
     * - ⇒ **17 字节**（`3 + 2 + 12`）⇒ 与官方 `ByteBuffer.allocate(17)` **逐字节对得上**；
     * - ⇒ **别和 [getFilePayloadWithTimeRange]（`muc.d` = PeriodRRI）搞混**。
     *
     * ⚠ **单位 = unix 秒**（`mnx.c(int[])` 口径）；⚠ **4 字节大端**（`ego.i(int)`）。
     *
     * @param startEpochSeconds 起点（unix 秒）。
     * @param endEpochSeconds 终点（unix 秒）。
     */
    fun getFilePayloadWithTimeRangeSleep(
        startEpochSeconds: Int,
        endEpochSeconds: Int,
    ): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(TAG_TIME_RANGE_START_SLEEP, uint32BigEndian(startEpochSeconds.toLong())),
                HuaweiTlv(TAG_TIME_RANGE_END_SLEEP, uint32BigEndian(endEpochSeconds.toLong())),
            ),
        )
        // ⚠ 官方把整段包成 `83 <len=12>` ⇒ 12 = 2 个 TLV 各 6 字节
        val container = ByteArray(2 + inner.size)
        container[0] = TAG_TIME_RANGE_CONTAINER_SLEEP.toByte()
        container[1] = inner.size.toByte()
        inner.copyInto(container, 2)
        val outer = byteArrayOf(
            TAG_TIME_RANGE_MODE.toByte(),
            0x01,
            TIME_RANGE_MODE_SLEEP.toByte(),
        )
        return outer + container
    }

    /**
     * **取文件**（`0x0A01`）**带时间区间 + 文件类型**的明文载荷。
     *
     * ```
     * 0F 02 <文件类型 大端 2B>     ← 文件类型 TLV（muc.java:349-356 的写法）
     * 02 01 04 8F 0C 10 04 … 11 04 …
     * ```
     *
     * ⚠⚠ **官方没有这一条**（`muc.d` 只发区间、`muc.e` 只发类型）
     * ⇒ ⇒ **这是「探针专用」的组合形态** ⇒ **未确证** ⇒ 真机一试便知。
     *
     * @param fileType 文件类型。
     * @param startEpochSeconds 起点（unix 秒）。
     * @param endEpochSeconds 终点（unix 秒）。
     */
    fun getFilePayloadWithTimeRangeAndType(
        fileType: Int,
        startEpochSeconds: Int,
        endEpochSeconds: Int,
    ): ByteArray = getFilePayload(fileType) + getFilePayloadWithTimeRange(
        startEpochSeconds,
        endEpochSeconds,
    )

    // ------------------------------------------------------------------ `0x2C01`（service 44）载荷

    /**
     * ⭐⭐ **`ego.e(int)` 的等价字节**（**变长**：整字节、去掉前导 0）。
     *
     * ## ⚠⚠ **为什么不能定长 2 字节**
     *
     * 官方 `ego.java:12-25`：
     *
     * | 值 | `ego.e(int)` | 字节数 |
     * |---|---|---|
     * | `14` | `"0e"` | **1** |
     * | `15` | `"0f"` | **1** |
     * | `255` | `"ff"` | **1** |
     * | `256` | `"0100"` | **2** |
     *
     * ⚠ `ego.a(int)` 才是**定长 2 字节大端** ⇒ ⇒ **两者不能混**。
     * ⇒ 文件类型 14 ⇒ **`0F 02 0E`（3 字节）**；`0F 02 00 0E`（4 字节）**只在类型 ≥ 256 时自洽**。
     *
     * @param value 那个 int（**≥ 0**）。
     */
    fun egoEBytes(value: Int): ByteArray {
        require(value >= 0) { "ego.e(int) 只处理非负数：$value" }
        var size = 1
        var rest = value ushr 8
        while (rest != 0) {
            size += 1
            rest = rest ushr 8
        }
        val out = ByteArray(size)
        var remaining = value
        for (index in size - 1 downTo 0) {
            out[index] = (remaining and 0xFF).toByte()
            remaining = remaining ushr 8
        }
        return out
    }

    /**
     * ⭐ **`0x2C01`（service 44 / command 1）的载荷：空**。
     *
     * ⚠ **线格式未确证**（取证报告 U6）⇒ ⇒ **不猜** ⇒ ⇒ **先探「空载荷」**：
     * **只要表回了包（哪怕是错误码）⇒ 这条路就是活的**。
     */
    fun commonFilePayloadEmpty(): ByteArray = ByteArray(0)

    /**
     * ⭐ **`0x2C01` 的载荷：只带文件类型**（**照 `0x0A01` 的形状** ⇒ `0F 02 0E`）。
     *
     * ⚠ `ego.e(14)` = `"0e"`（**1 字节**）⇒ ⇒ 载荷 = **`0F 02 0E`**（3 字节；
     * ⚠ 长度字段写死 `0x02` 是官方 `ego.e(2)` 的写法 ⇒ **官方自身就不自洽** ⇒ **照抄**）。
     *
     * @param fileType 文件类型（14 / 15）。
     */
    fun commonFilePayloadWithType(fileType: Int): ByteArray =
        getFilePayload(fileType, fileTypeBytes = 1)

    /**
     * ⭐ **`0x2C01` 的载荷：只带文件名**（`01 0F` + **原始字节**）。
     *
     * ⚠ 官方 `myo.java:694-723`：`01 <len:1B> <文件名 UTF-8 字节>` ⇒ **原始字节**。
     *
     * @param fileName 文件名（如 `sleep_state.bin`）。
     */
    fun commonFilePayloadWithFileName(fileName: String): ByteArray =
        fileInfoPayload(fileName, HuaweiFileNameEncoding.RAW)

    /**
     * ⭐ **`0x2C01` 的载荷：文件类型 + 文件名**（`0F 02 0E` + `01 0F` + 原始字节）。
     *
     * ⚠ **官方没有这一条** ⇒ ⇒ **探针专用** ⇒ 未确证 ⇒ 真机一试便知。
     *
     * @param fileType 文件类型（14 / 15）。
     * @param fileName 文件名（如 `sleep_state.bin`）。
     */
    fun commonFilePayloadWithTypeAndFileName(
        fileType: Int,
        fileName: String,
    ): ByteArray = getFilePayload(fileType, fileTypeBytes = 1) +
        fileInfoPayload(fileName, HuaweiFileNameEncoding.RAW)

    /**
     * ⭐ **`0x2C01` 的载荷：官方 legacy 5.44.x 的形状**（`myo.java:694-723`）。
     *
     * ```
     * 01 <len> <文件名 UTF-8 原始字节>
     * 02 01 <文件类型 ego.e(type)>        ← ⚠ 这里类型 TLV 的标签是 0x02（不是 0x0F）
     * ```
     *
     * ## ⚠⚠ **官方那条还带两段区间**（`05 04 <start>` / `06 04 <end>`）⇒ ⇒ **我们不抄**
     *
     * 官方用 `ego.c(int)` 写时间 ⇒ **`ego.c(int)` 是 VarInt 且上限 2097151**
     * ⇒ ⇒ **unix 秒（~1.79e9）会直接抛异常** ⇒ ⇒ 官方那条 legacy 路**根本塞不进 unix 秒**
     * ⇒ ⇒ **我们不猜 VarInt 的线格式** ⇒ **只发「文件名 + 类型」这两段**。
     *
     * @param fileName 文件名（如 `sleep_state.bin`）。
     * @param fileType 文件类型（14 / 15）。
     */
    fun commonFilePayloadLegacy(
        fileName: String,
        fileType: Int,
    ): ByteArray = fileInfoPayload(fileName, HuaweiFileNameEncoding.RAW) +
        HuaweiTlvCodec.build(
            listOf(HuaweiTlv(TAG_FILE_TYPE_COMMON, egoEBytes(fileType))),
        )

    /**
     * **取传输参数**（`0x0A02`）的明文载荷 —— **按官方变体**。
     *
     * | 变体 | 载荷 | 出处 |
     * |---|---|---|
     * | [HuaweiTransferParamVariant.SLEEP]（**默认**） | `06 01 01` | `mpu.java:599` |
     * | [HuaweiTransferParamVariant.DFX] | `06 01 02 07 01 03` | `muc.java:307` |
     * | [HuaweiTransferParamVariant.EMPTY] | **空** | `mpz.java:992` |
     *
     * @param variant 变体（默认 [DEFAULT_TRANSFER_PARAM_VARIANT] = 睡眠）。
     */
    fun transferParamPayload(
        variant: HuaweiTransferParamVariant = DEFAULT_TRANSFER_PARAM_VARIANT,
    ): ByteArray = when (variant) {
        HuaweiTransferParamVariant.SLEEP -> HuaweiTlvCodec.build(
            listOf(HuaweiTlv(TAG_TRANSFER_PARAM_REQUEST, byteArrayOf(0x01))),
        )
        HuaweiTransferParamVariant.DFX -> transferParamPayload(
            request = DEFAULT_TRANSFER_PARAM_REQUEST,
            request2 = DEFAULT_TRANSFER_PARAM_REQUEST_2,
        )
        HuaweiTransferParamVariant.EMPTY -> ByteArray(0)
    }

    /**
     * **取传输参数**（`0x0A02`）的明文载荷 —— **DFX 形态（两个 TLV）**，两个值**可注入**。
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
     * ⚠⚠ **两个参数都没有默认值** ⇒ 免得跟 [transferParamPayload]（变体版）**重载歧义**。
     *
     * @param request 第一个 TLV（tag `0x06`）的值（1 字节；官方默认 `0x02`）。
     * @param request2 第二个 TLV（tag `0x07`）的值（1 字节；官方默认 `0x03`）。
     */
    fun transferParamPayload(
        request: Int,
        request2: Int,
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
     * **文件名 TLV 里文件名的编码方式**。
     *
     * ⚠⚠ **官方（2026-11-20 复核）是 [RAW]** —— 见 [fileInfoPayload] 的说明。
     */
    enum class HuaweiFileNameEncoding(
        /** 这个编码的**稳定 id**（日志 / 单测用）。 */
        val id: String,
    ) {
        /**
         * **原始字节**（= **官方口径**）：`sleep_state.bin` ⇒ 15 个字节。
         *
         * ⚠ 官方 `muw.java:252-258` 把**整条载荷先拼成 hex 串、最后一次性转回字节**
         * ⇒ ⇒ 载荷里的文件名就是**原始字节**，长度字段也正好等于它。
         */
        RAW("raw"),

        /**
         * **hex 字符本身**（= **本仓上一版的写法**）：`sleep_state.bin` ⇒ 30 个 ASCII 字节。
         *
         * ⚠⚠ **长度字段与值的长度对不上**（15 vs 30）⇒ **TLV 不自洽**
         * ⇒ ⇒ **保留**（探针要发）⇒ 但**不做默认**。
         */
        HEX("hex"),
    }

    /**
     * **文件名 TLV 默认用哪种编码** —— **[HuaweiFileNameEncoding.RAW]（官方）**。
     *
     * ⚠⚠ **为什么默认改成 RAW**（上一版是 HEX）：
     *
     * 官方把**整条载荷先拼成 hex 串、最后一次性 `ego.a(str)` 转回字节**
     * （`muw.java:252-258`）⇒ ⇒ **载荷里的文件名是原始字节**，
     * **长度字段 `0x0F` 正好等于 15** ⇒ **TLV 自洽**。
     *
     * ⚠ 上一版发的是 **hex 字符本身**（30 字节）⇒ 长度字段说 15 ⇒ **不自洽**
     * ⇒ ⇒ **表侧很可能直接丢弃** ⇒ ⇒ 这是「一条都不回包」的头号嫌疑之一。
     *
     * ⚠ **HEX 变体完整保留** ⇒ 探针两条都发 ⇒ 真机一跑就能定死。
     */
    val FILE_NAME_ENCODING: HuaweiFileNameEncoding = HuaweiFileNameEncoding.RAW

    /**
     * **文件名 → hex 串**（把文件名**编成 hex 字符**用；**不是**载荷里默认的那种）。
     *
     * ⚠ 官方 `muw.java:245-264`：
     * ```java
     * String strC = ego.c(str);                                  // ← 文件名的 hex 串
     * String str2 = ego.e(1) + ego.e(strC.length() / 2) + strC;  // ← 长度 = hex 串长度 ÷ 2
     * ```
     * ⇒ `ego.c(str)` 返回的是**十六进制串**（长度 = 字节数 × 2）
     * ⇒ 但**整条载荷最后会被 `ego.a(str2)` 转回原始字节** ⇒ ⇒ **载荷里是原始字节**。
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
     * 01 <长度> <文件名…>
     * ```
     *
     * ## ⭐ 关键：**文件名是「原始字节」**（**官方口径**，2026-11-20 复核）
     *
     * ⚠ 官方 `muw.java:252-258`：
     * ```java
     * String strC = ego.c(str);                                   // 文件名 → hex 串（30 字符）
     * String str2 = ego.e(1) + ego.e(strC.length() / 2) + strC;   // "01" + "0f" + hex 串
     * deviceCommand.setDataContent(ego.a(str2));                  // hex 串 → **原始字节**
     * ```
     *
     * - `ego.c(String)` = **文本 → hex 串**；`ego.a(String)` = **hex 串 → 字节**
     *   （⚠ 由 `nic.java:221` 的 `ego.a(ego.e(i))`（1 字节值 ⇒ 1 字节）反证）；
     * - ⇒ `sleep_state.bin` ⇒ **15 个原始字节**，**长度字段 `0x0F` 正好 = 15** ⇒ **TLV 自洽**。
     *
     * ⚠⚠ **上一版（本仓改之前）发的是 hex 字符本身**（30 个 ASCII 字节）
     * ⇒ 长度字段说 15、值却有 30 ⇒ **不自洽** ⇒ **表侧很可能直接丢弃**。
     * ⇒ ⇒ **默认改成 [HuaweiFileNameEncoding.RAW]**；**HEX 变体保留**（探针要发）。
     *
     * ⚠ **大小写**：默认**小写**（官方 `ego.a(byte[])` 没导出 ⇒ 未确证）
     * ⇒ 真机若回 `100005` / `100006` ⇒ 把 [FILE_NAME_HEX_UPPER_CASE] 改成 `true` 重试。
     *
     * @param fileName 文件名（如 `sleep_state.bin`）。
     * @param encoding 文件名编码（默认 [FILE_NAME_ENCODING] = 原始字节）。
     */
    fun fileInfoPayload(
        fileName: String,
        encoding: HuaweiFileNameEncoding = FILE_NAME_ENCODING,
    ): ByteArray = fileNameTlv(fileName, encoding)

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
     * @param encoding 文件名编码（默认 [FILE_NAME_ENCODING] = 原始字节）。
     */
    fun blockRequestPayload(
        fileName: String,
        offset: Long,
        length: Int,
        protocolVersion: String? = null,
        encoding: HuaweiFileNameEncoding = FILE_NAME_ENCODING,
    ): ByteArray {
        require(offset in 0..0xFFFFFFFFL) { "offset 超出 32 位无符号范围：$offset" }
        require(length in 0..0xFFFFFFFF) { "length 超出 32 位无符号范围：$length" }
        val nameTlv = fileNameTlv(fileName, encoding)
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
     * 01 <长度> <文件名…>
     * ```
     *
     * ⚠ **RAW（官方，默认）**：长度 = **原始字节数** = 值的长度 ⇒ **TLV 自洽**。
     * ⚠ **HEX（上一版）**：长度 = **原始字节数**（15）但值是 **30 个 hex 字符**
     *   ⇒ **不自洽** ⇒ **只作为探针变体保留**。
     *
     * ⚠ **两种都不能直接用 [HuaweiTlvCodec.build]**（HEX 那个的长度字段要手写）
     * ⇒ ⇒ 这里**手写**。
     *
     * @param fileName 文件名。
     * @param encoding 文件名编码（默认 [FILE_NAME_ENCODING]）。
     */
    private fun fileNameTlv(
        fileName: String,
        encoding: HuaweiFileNameEncoding = FILE_NAME_ENCODING,
    ): ByteArray {
        val bytes = fileName.trim().toByteArray(Charsets.UTF_8)
        require(bytes.isNotEmpty()) { "文件名不能为空" }
        val value = when (encoding) {
            HuaweiFileNameEncoding.RAW -> bytes
            HuaweiFileNameEncoding.HEX -> encodeFileNameHex(fileName).toByteArray(Charsets.US_ASCII)
        }
        val declaredLength = if (encoding == HuaweiFileNameEncoding.HEX && FILE_NAME_TLV_LENGTH_AS_HEX_CHARS) {
            value.size
        } else {
            bytes.size
        }
        val lengthBytes = HuaweiTlvCodec.writeVarInt(declaredLength)
        val out = ByteArray(1 + lengthBytes.size + value.size)
        out[0] = TAG_FILE_NAME.toByte()
        lengthBytes.copyInto(out, 1)
        value.copyInto(out, 1 + lengthBytes.size)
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
     * ## ⚠⚠ **容错必须有下界**（审查修复）
     *
     * 原实现最后一行是「更短 ⇒ 按现有字节当错误码」，但 `readUInt32` **无长度校验**：
     * 1–3 字节的载荷会读 `payload[0..3]` ⇒ `ArrayIndexOutOfBoundsException`。
     * 该异常从 `fetchFileRound` 的块循环（**无 try/catch**）穿出 `frameLock.withLock`，
     * 让**整轮文件传输作废**，且只在上层被兜成一句泛化的「传输失败」——
     * 与「表侧本来就没数据」在日志上无法区分。
     *
     * ⇒ 现在：**不足 4 字节 ⇒ `null`**（交给调用点既有的 `parsed == null ⇒ failed = true`
     *   降级路径）。「解析不出」必须是**可诊断的显式失败**，而不是越界异常。
     *
     * @param payload 响应载荷（**已解密**）。
     * @return ack；**空载荷 / 不足 4 字节 ⇒ null**。
     */
    fun parseBlockAck(payload: ByteArray): HuaweiBlockAck? {
        if (payload.size < ACK_CODE_BYTES) {
            if (payload.isNotEmpty()) {
                Timber.w(
                    "wearable.huawei.file ack 载荷过短 len=%d（需 ≥ %d）⇒ 视为解析失败",
                    payload.size,
                    ACK_CODE_BYTES,
                )
            }
            return null
        }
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
        // 4..7 字节：只有错误码，没有偏移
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

    /**
     * 读 2 字节大端。
     *
     * ⚠ 前两个调用点（`:1528` / `:1613`）已各自做了长度判断；这里补 `require` 是**兜底**：
     *   设备返回的畸形帧不允许把「解析」变成随机越界异常（审查修复）。
     */
    private fun readUInt16(bytes: ByteArray, offset: Int): Int {
        require(offset >= 0 && offset + 2 <= bytes.size) {
            "readUInt16 越界：offset=$offset size=${bytes.size}"
        }
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    /**
     * 读 4 字节大端（无符号）。
     *
     * ⚠ 审查修复：原实现**无长度校验**，1–3 字节的畸变载荷会抛
     *   `ArrayIndexOutOfBoundsException`（不是可诊断的解析失败）。现在越界直接
     *   `IllegalArgumentException` 且消息带 offset / size —— 调用点
     *   [parseBlockAck] 已在入口拦掉短载荷，这里的 `require` 是防止未来新增调用点再踩。
     */
    private fun readUInt32(bytes: ByteArray, offset: Int): Long {
        require(offset >= 0 && offset + 4 <= bytes.size) {
            "readUInt32 越界：offset=$offset size=${bytes.size}"
        }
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
