package com.gohiking.core.wearable.driver.huawei

import java.util.Calendar

/**
 * **华为「文件传输」的「探针矩阵」**（service **10**（`0x0A`）**+ service 44**（`0x2C`））。
 *
 * ## ⭐ 这份文件解决什么
 *
 * 2026-11-19 23:24 真机实测：**`0x0A01` / `0x0A02` / `0x0A03` 六条命令**（type 14 与 15）
 * **一条都没有回包**（同一时刻**分钟块 `0x070A` 正常在收** ⇒ **不是息屏**）
 * ⇒ ⇒ **表把我们这几条直接忽略了**。
 *
 * ⇒ ⇒ 本矩阵**一次真机运行**就能**定论**：把「命令 / 载荷」的**几种可能**依次发出去，
 * **每条只等 2 秒**（[STEP_TIMEOUT_MS]），**记录哪一条有回包、回包原始 hex 是什么**。
 *
 * ## ⭐⭐ 2026-11-20 取证二次核验带来的**三处新事实**（矩阵已覆盖）
 *
 * 1. ⭐⭐ **睡眠取文件很可能走 `0x2C01`（service 44 / command 1）**，而不是 `0x0A01`
 *    - 官方 `nic.java:238-248` 把 `mnx`（文件名 + 类型 14/15 + 区间）交给 **`myo`**
 *      （`CommonFileRequestManager`）⇒ ⇒ **`myo` 自己拼 `5.44.x` 载荷**
 *      ⇒ ⇒ **既不调 `muw.c`（`0x0A01`）也不调 `muc.d`**；
 *    - ⚠ **哪条路生效由表的 `configureSupportCoreSleepNewFile` 决定**
 *      ⇒ ⇒ **我们真机日志已打出 `flags=0x0e` ⇒ bit1 = 1 ⇒ 新文件协议 = true**
 *      ⇒ ⇒ **`0x2C01` 优先级很高**；
 *    - ⚠ **`0x2C01` 的线格式未确证**（取证报告 U6）⇒ ⇒ **不猜** ⇒ ⇒ **靠探针试 5 个变体**。
 * 2. ⭐⭐ **`0x0A01`「带区间」有两条**（**别搞混**）：
 *    - **睡眠**（`muc.a`，`mub.java:374` 的 `type==2`）⇒ `02 01 01 │ 83 0C │ 04 04 … │ 05 04 …`；
 *    - **PeriodRRI**（`muc.d`，`mub.java:393` 的 `type==4`）⇒ `02 01 04 │ 8F 0C │ 10 04 … │ 11 04 …`
 *      ⇒ ⚠ **这条不是睡眠**（上一版矩阵里它被当成了睡眠）。
 * 3. ⭐⭐ **`ego.e(int)` 是「变长」的**（不是定长 2 字节大端）
 *    ⇒ ⇒ 文件类型 14 ⇒ `ego.e(14)` = `"0e"`（**1 字节**）⇒ ⇒ 类型 TLV = **`0F 02 0E`**（3 字节）
 *    ⇒ ⇒ `0F 02 00 0E`（4 字节）**只在类型 ≥ 256 时才自洽**
 *    ⇒ ⇒ **两条都发**（P4 = `0f02000e` / P8 = `0f020e`）。
 *
 * ## ⭐ 日志格式（**一眼能分清是哪个 service**）
 *
 * ```
 * wearable.huawei.probe P1 svc=10 cmd=0a02 payload=060101 ⇒ 有回包 raw=…
 * wearable.huawei.probe P4 svc=10 cmd=0a01 payload=0f02000e ⇒ 无回包
 * wearable.huawei.probe P12 svc=44 cmd=2c01 payload= ⇒ 有回包 raw=…
 * ```
 *
 * ⚠ `svc=` = **十进制 service 号**；`cmd=` = **4 位十六进制命令字**（`serviceId << 8 | commandId`）。
 *
 * ## ⚠ **探针的纪律**（全部由 [HuaweiFileTransferProbe] 与会话层保证）：
 *
 * 1. **复用同一把帧锁**（会话的 `frameLock`）⇒ 不与分钟块抢帧；
 * 2. **复用 [HuaweiDeadline]** ⇒ **绝不用 `withTimeout`**（真机实证它会被第三方 SDK 卡住）；
 * 3. **有界**：总预算 ≤ [HuaweiFileTransferProbe.TOTAL_BUDGET_MS]（40 秒）；
 * 4. **不得崩**：任何解析 / 发送异常**只记日志**；
 * 5. ⚠ **不解析私有格式**（只回原始 hex）；
 * 6. ⚠ **不声明 [com.gohiking.core.wearable.domain.HealthCapability.SLEEP]**（探针位只进日志）。
 *
 * ## ⚠ 载荷为什么**写死**在这里（而不是调生产代码的构造函数）
 *
 * 探针是**一次性的实验** ⇒ 它的**载荷必须稳定**（改了生产代码也不能悄悄改掉实验）
 * ⇒ ⇒ 这里**手写字节**；
 * ⇒ ⇒ 但另有一条单测钉住「**生产构造器 == 探针里对应的字节**」
 * （见 `HuaweiFileTransferProbeTest`）⇒ 生产代码与探针**不会漂移**。
 *
 * ## 官方出处（本机反编译源）
 *
 * ⚠ `C:\Users\hxzha\.local\share\android-reverse\cases\20261118-huawei-watch\
 * 02-decompiled\jadx\classes11\sources\defpackage\`
 * ⚠ 语义规格：`SLEEP-REFERENCE.md`（`ego` / `mnx` / `myo` 完整语义表）
 *
 * | 变体 | 出处 |
 * |---|---|
 * | `0x0A02` = `06 01 01` | `mpu.java:594-604`（睡眠路径 `DetailSleepUtil`） |
 * | `0x0A02` = `06 01 02 07 01 03` | `muc.java:298-311`（DFX 路径） |
 * | `0x0A02` = 空 | `mpz.java:987-994`（通用维护 `MaintenanceUtil`） |
 * | `0x0A01` = 空 | `muw.java:187-194`（文件类型 `== 0` ⇒ **不设载荷**） |
 * | `0x0A01` = `0F 02 00 0E` | `muc.java:349-356`（`{15, 2, hi, lo}`） |
 * | `0x0A01` = `0F 02 0E` | `muw.java:191`（`ego.e(int)` = **变长** ⇒ 1 字节） |
 * | `0x0A01` = 区间（**睡眠**） | `muc.java:233-248`（`muc.a` ← `mub.java:374`） |
 * | `0x0A01` = 区间（**PeriodRRI**） | `muc.java:196-211`（`muc.d` ← `mub.java:393`） |
 * | `0x0A03` = `01 0F` + **hex 字符** | 本仓**上一版**的写法（⚠ TLV 不自洽） |
 * | `0x0A03` = `01 0F` + **原始字节** | 官方 `muw.java:252-258`（`ego.a(hex)` ⇒ **原始字节**） |
 * | `0x2C01` = service 44 / cmd 1 | `myo.java:694-723`（legacy 5.44.x 载荷） |
 */
object HuaweiFileTransferProbe {

    // ------------------------------------------------------------------ 预算

    /**
     * **每一步等回包的超时**（毫秒）。
     *
     * ⚠ **2 秒** ⇒ 16 步 = 32 秒 ⇒ 落在 [TOTAL_BUDGET_MS] 之内。
     *
     * ## ⚠⚠ **为什么从 3 秒降到 2 秒**（2026-11-20 oracle 独立复审 B2）
     *
     * 探针**整轮持有会话的帧锁**（`frameLock`）⇒ ⇒ **步超时直接决定「会话被占多久」**：
     *
     * - 旧值 3 s ⇒ 16 步最坏 **48 s**（加上慢帧 / 写失败 ⇒ 逼近 90 s 的旧预算）
     *   ⇒ **挤掉当天的取数窗口**（周期取数 20 s 预算 + 样本流读帧**全程排队**）；
     * - 新值 2 s ⇒ 16 步最坏 **32 s** ⇒ **持锁时间减半**。
     *
     * ⚠ **矩阵与载荷一个字都没改**（只改了这两个预算常量）。
     */
    const val STEP_TIMEOUT_MS: Long = 2_000L

    /**
     * **整个探针的墙钟预算**（毫秒）—— **≤ 60 秒**（比旧的 90 秒更紧）。
     *
     * ⚠ 探针**绝不能**把会话占住太久 ⇒ 超了**立刻**放弃剩下的步骤（**如实记账**）。
     *
     * ## ⚠⚠ **为什么定 40 秒**（2026-11-20 oracle 独立复审 B2）
     *
     * - **16 步 × 2 s = 32 s**（最坏情况）⇒ ⇒ **40 s = 32 s + 8 s 余量（25%）**
     *   ⇒ 留给「慢帧 / 写失败 / 调度抖动」；
     * - ⇒ ⇒ **≤ 60 s**（比旧的 90 s 紧）⇒ **不会再把连接拖成分钟级**；
     * - ⇒ ⇒ 驱动层的外层兜底 = `40 s + 5 s`（[com.gohiking.core.wearable.driver.huawei.HuaweiHealthDriver]）
     *   ⇒ **探针最长占住帧锁 ≈ 40 s**（旧实现 ≈ 90 s）。
     */
    const val TOTAL_BUDGET_MS: Long = 40_000L

    // ------------------------------------------------------------------ 探针步骤

    /**
     * **探针的一步**（**纯数据** ⇒ 可 JVM 单测）。
     *
     * @property id **稳定 id**（`P1` … `P16`）—— 日志 / 单测都靠它 ⇒ **不许改**。
     * @property serviceId **service 号**（`10` = 文件传输 / `44` = 通用文件请求）。
     *   ⇒ ⚠ **每一步自带 service** ⇒ ⇒ 加一条 service 44 的命令**不用改结构**。
     * @property commandId **command 号**（`1` / `2` / `3` …）。
     * @property payload 明文载荷（**不含命令字**；空 ⇒ 空数组）。
     * @property purpose 这一步**想验什么**（日志里也打出来 ⇒ 真机一眼知道在试什么）。
     */
    data class Step(
        val id: String,
        val serviceId: Int,
        val commandId: Int,
        val payload: ByteArray,
        val purpose: String,
    ) {
        init {
            require(serviceId in 0..0xFF) { "service 号必须是 1 字节：$serviceId" }
            require(commandId in 0..0xFF) { "command 号必须是 1 字节：$commandId" }
        }

        /**
         * **组合命令字**（`serviceId << 8 | commandId`）—— **发帧就发它**。
         *
         * ⚠ `0x0A01` = service 10 / command 1；`0x2C01` = **service 44** / command 1。
         */
        val command: Int get() = (serviceId shl 8) or (commandId and 0xFF)

        /** 载荷的 hex（**小写**；空载荷 ⇒ 空串）。 */
        val payloadHex: String get() = payload.toHex()

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Step) return false
            return id == other.id &&
                serviceId == other.serviceId &&
                commandId == other.commandId &&
                payload.contentEquals(other.payload) &&
                purpose == other.purpose
        }

        override fun hashCode(): Int {
            var result = id.hashCode()
            result = 31 * result + serviceId
            result = 31 * result + commandId
            result = 31 * result + payload.contentHashCode()
            result = 31 * result + purpose.hashCode()
            return result
        }
    }

    /**
     * ⭐ **探针矩阵**（**顺序与载荷逐条钉死**）。
     *
     * | # | service | 命令 | 载荷 | 目的 |
     * |---|---|---|---|---|
     * | P1 | 10 | `0x0A02` | `060101` | **睡眠变体**维护参数握手（`mpu.java:599`）—— **最可能通的一条** |
     * | P2 | 10 | `0x0A02` | `060102070103` | DFX 变体对照（`muc.java:307`） |
     * | P3 | 10 | `0x0A01` | （空） | 官方 `muw.java:190`「文件类型 == 0 ⇒ **不设载荷**」 |
     * | P4 | 10 | `0x0A01` | `0f02000e` | 类型 14 **两字节大端**（`muc.java:351`；= 本仓上一版） |
     * | P5 | 10 | `0x0A01` | `0201048f0c1004…1104…` | **带区间 = PeriodRRI**（`muc.java:207`）⚠ **不是睡眠** |
     * | P6 | 10 | `0x0A03` | `010f` + **hex 字符** | 查文件信息（= 本仓上一版；⚠ TLV 不自洽） |
     * | P7 | 10 | `0x0A02` | （空） | 通用维护变体：**无载荷**（`mpz.java:992`） |
     * | P8 | 10 | `0x0A01` | `0f020e` | 类型 14 **一字节**（`ego.e(int)` = **变长**） |
     * | P9 | 10 | `0x0A01` | `0f02000e` + 区间 | 文件类型 **+** 区间（⚠ **官方没有这一条** ⇒ 探针专用） |
     * | P10 | 10 | `0x0A03` | `010f` + **原始字节** | 查文件信息（**官方口径**：`ego.a(hex)` ⇒ 原始字节） |
     * | **P11** | 10 | `0x0A01` | `020101830c0404…0504…` | ⭐⭐ **带区间 = 睡眠**（`muc.a`）—— **官方睡眠那一条** |
     * | **P12** | **44** | `0x2C01` | （空） | ⭐ **service 44 空载荷**（先验「这条路活不活」） |
     * | **P13** | **44** | `0x2C01` | `0f020e` | ⭐ **service 44 只带文件类型**（照 `0x0A01` 的形状） |
     * | **P14** | **44** | `0x2C01` | `010f` + **原始字节** | ⭐ **service 44 只带文件名** |
     * | **P15** | **44** | `0x2C01` | `0f020e` + `010f` + **原始字节** | ⭐ **service 44 文件名 + 类型** |
     * | **P16** | **44** | `0x2C01` | `010f` + **原始字节** + `02010e` | ⭐ **service 44 官方 legacy 形状**（`myo.java:694-723`） |
     *
     * ⚠ **P6 与 P10 只差「文件名是 hex 字符还是原始字节」**
     * ⇒ ⇒ 这一对就是「表侧丢弃不自洽 TLV」这条假设的**判决实验**。
     *
     * ⚠ **P5 与 P11 只差「区间那一段的容器 tag / 子 tag」**
     * ⇒ ⇒ 这一对就是「睡眠到底是 `muc.a` 还是 `muc.d`」的**判决实验**。
     *
     * @param fileType 文件类型（默认 14 = `sleep_state.bin`）。
     * @param startEpochSeconds 区间起点（**unix 秒**）。
     * @param endEpochSeconds 区间终点（**unix 秒**）。
     * @return 探针步骤（**顺序即执行顺序**）。
     */
    fun matrix(
        fileType: Int = HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
        startEpochSeconds: Int = 0,
        endEpochSeconds: Int = 0,
    ): List<Step> {
        val fileName = HuaweiFileTransfer.fileNameOf(fileType) ?: HuaweiFileTransfer.FILE_NAME_SLEEP_STATE
        val fileNameBytes = fileName.trim().toByteArray(Charsets.UTF_8)
        val fileNameHexChars = HuaweiFileTransfer.encodeFileNameHex(fileName).toByteArray(Charsets.US_ASCII)
        val rriRange = timeRangePayloadRri(startEpochSeconds, endEpochSeconds)
        val sleepRange = timeRangePayloadSleep(startEpochSeconds, endEpochSeconds)
        // ⚠ `ego.e(int)` = **变长** ⇒ 类型 14 = `0e`（1 字节）⇒ 类型 TLV = `0F 02 0E`
        val typeTlv = hexBytes("0f02") + egoEBytes(fileType)
        val fileNameTlv = hexBytes("010f") + fileNameBytes
        return listOf(
            Step(
                id = "P1",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x02,
                payload = hexBytes("060101"),
                purpose = "睡眠变体维护参数握手（mpu.java:599）",
            ),
            Step(
                id = "P2",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x02,
                payload = hexBytes("060102070103"),
                purpose = "DFX 变体维护参数对照（muc.java:307）",
            ),
            Step(
                id = "P3",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x01,
                payload = ByteArray(0),
                purpose = "0x0A01 空载荷（muw.java:190「文件类型==0 ⇒ 不设载荷」）",
            ),
            Step(
                id = "P4",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x01,
                payload = hexBytes("0f02000e"),
                purpose = "0x0A01 类型 14 两字节大端（muc.java:351）",
            ),
            Step(
                id = "P5",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x01,
                payload = rriRange,
                purpose = "0x0A01 带区间 = PeriodRRI（muc.java:207 布局）⚠ 不是睡眠",
            ),
            Step(
                id = "P6",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x03,
                payload = hexBytes("010f") + fileNameHexChars,
                purpose = "0x0A03 文件名 = hex 字符（本仓上一版；⚠ TLV 不自洽）",
            ),
            Step(
                id = "P7",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x02,
                payload = ByteArray(0),
                purpose = "0x0A02 空载荷（mpz.java:992 通用维护）",
            ),
            Step(
                id = "P8",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x01,
                payload = hexBytes("0f020e"),
                purpose = "0x0A01 类型 14 一字节（ego.e(int) 变长 ⇒ muw.java:191 严格读法）",
            ),
            Step(
                id = "P9",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x01,
                payload = hexBytes("0f02000e") + rriRange,
                purpose = "0x0A01 文件类型 + 区间（⚠ 官方没有这一条；探针专用）",
            ),
            Step(
                id = "P10",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x03,
                payload = fileNameTlv,
                purpose = "0x0A03 文件名 = 原始字节（官方口径 ego.a(hex)）",
            ),
            Step(
                id = "P11",
                serviceId = HuaweiFileTransfer.SERVICE_ID_FILE_TRANSFER,
                commandId = 0x01,
                payload = sleepRange,
                purpose = "0x0A01 带区间 = 睡眠（muc.java:233-248 / muc.a）★ 官方睡眠那一条",
            ),
            Step(
                id = "P12",
                serviceId = HuaweiFileTransfer.SERVICE_ID_COMMON_FILE,
                commandId = 0x01,
                payload = HuaweiFileTransfer.commonFilePayloadEmpty(),
                purpose = "0x2C01（service 44）空载荷 ★ 先验这条路活不活",
            ),
            Step(
                id = "P13",
                serviceId = HuaweiFileTransfer.SERVICE_ID_COMMON_FILE,
                commandId = 0x01,
                payload = typeTlv,
                purpose = "0x2C01 只带文件类型（照 0x0A01 的形状 0F 02 0E）",
            ),
            Step(
                id = "P14",
                serviceId = HuaweiFileTransfer.SERVICE_ID_COMMON_FILE,
                commandId = 0x01,
                payload = fileNameTlv,
                purpose = "0x2C01 只带文件名（01 0F + 原始字节）",
            ),
            Step(
                id = "P15",
                serviceId = HuaweiFileTransfer.SERVICE_ID_COMMON_FILE,
                commandId = 0x01,
                payload = typeTlv + fileNameTlv,
                purpose = "0x2C01 文件类型 + 文件名（0F 02 0E + 01 0F + 原始字节）",
            ),
            Step(
                id = "P16",
                serviceId = HuaweiFileTransfer.SERVICE_ID_COMMON_FILE,
                commandId = 0x01,
                payload = fileNameTlv + hexBytes("0201") + egoEBytes(fileType),
                purpose = "0x2C01 官方 legacy 形状（myo.java:694-723：文件名 + 02 01 <type>）",
            ),
        )
    }

    /**
     * **「带时间区间」那段载荷 —— ⚠⚠ **PeriodRRI** 形态**（官方 `muc.java:196-211` 的 `muc.d`）。
     *
     * ```
     * 02 01 04                ← TLV(tag=0x02, len=1, value=0x04)
     * 8F 0C                   ← TLV(tag=0x8F, len=12)
     *    10 04 <起点 4B 大端>
     *    11 04 <终点 4B 大端>
     * ```
     *
     * ⚠⚠ **17 字节**（`3 + 2 + 12` = 17，与官方 `ByteBuffer.allocate(17)` 对得上）。
     *
     * ⚠⚠ **这条不是睡眠**（是「周期 RR 频次」文件）⇒ 睡眠那一条见 [timeRangePayloadSleep]。
     *
     * @param startEpochSeconds 起点（**unix 秒**）。
     * @param endEpochSeconds 终点（**unix 秒**）。
     */
    fun timeRangePayloadRri(startEpochSeconds: Int, endEpochSeconds: Int): ByteArray =
        hexBytes("0201048f0c1004") +
            hexBytes("%08x".format(startEpochSeconds)) +
            hexBytes("1104") +
            hexBytes("%08x".format(endEpochSeconds))

    /**
     * ⭐⭐ **「带时间区间」那段载荷 —— 睡眠形态**（官方 `muc.java:233-248` 的 `muc.a`）。
     *
     * ```
     * 02 01 01                ← TLV(tag=0x02, len=1, value=0x01 = 「文件类别：睡眠」)
     * 83 0C                   ← TLV(tag=0x83, len=12)
     *    04 04 <起点 4B 大端>
     *    05 04 <终点 4B 大端>
     * ```
     *
     * ⚠⚠ **17 字节**（`3 + 2 + 12` = 17，与官方 `ByteBuffer.allocate(17)` 对得上）。
     *
     * ⚠ **单位 = unix 秒**（`mnx.c(int[])` 口径）；⚠ **4 字节大端**（`ego.i(int)`）。
     *
     * @param startEpochSeconds 起点（**unix 秒**）。
     * @param endEpochSeconds 终点（**unix 秒**）。
     */
    fun timeRangePayloadSleep(startEpochSeconds: Int, endEpochSeconds: Int): ByteArray =
        hexBytes("020101830c0404") +
            hexBytes("%08x".format(startEpochSeconds)) +
            hexBytes("0504") +
            hexBytes("%08x".format(endEpochSeconds))

    /**
     * ⚠ **旧名保留**（= PeriodRRI 形态）⇒ 别和新加的 [timeRangePayloadSleep] 搞混。
     *
     * @param startEpochSeconds 起点（unix 秒）。
     * @param endEpochSeconds 终点（unix 秒）。
     */
    fun timeRangePayload(startEpochSeconds: Int, endEpochSeconds: Int): ByteArray =
        timeRangePayloadRri(startEpochSeconds, endEpochSeconds)

    /**
     * **`ego.e(int)` 的等价字节**（**变长**：整字节、去掉前导 0 ⇒ 类型 14 = `0e`）。
     *
     * ⚠ 官方 `ego.java:12-25`：`0≤i<16` ⇒ `"0"+hex`（1 字节）；`i≥16` ⇒ `toHexString` 补到偶数。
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
     * **默认的时间区间** —— **昨 00:00:00 → 今 23:59:59**（本地时区，**unix 秒**）。
     *
     * ⚠ **单位 = unix 秒**（⭐ 实证：官方 `mnx.c(int[])` = `{start/1000, end/1000}`，
     * `HwExerciseRunPlanUtil.java:1381`）⇒ ⇒ **不是毫秒**。
     *
     * @param nowMillis 当前时刻（**毫秒**；可注入 ⇒ 单测可钉死）。
     * @return `{起点, 终点}`（**unix 秒**）。
     */
    fun defaultRangeEpochSeconds(nowMillis: Long): IntArray {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = nowMillis
        calendar.set(Calendar.HOUR_OF_DAY, 23)
        calendar.set(Calendar.MINUTE, 59)
        calendar.set(Calendar.SECOND, 59)
        calendar.set(Calendar.MILLISECOND, 999)
        val end = (calendar.timeInMillis / 1000L).toInt()
        calendar.add(Calendar.DAY_OF_YEAR, -1)
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        val start = (calendar.timeInMillis / 1000L).toInt()
        return intArrayOf(start, end)
    }

    /**
     * **hex 串 → 字节**（**探针内部**用；**只认偶数长度**）。
     *
     * @param text hex 串（可含空白）。
     */
    fun hexBytes(text: String): ByteArray {
        val clean = text.filter { !it.isWhitespace() }
        require(clean.length % 2 == 0) { "hex 串长度必须是偶数：$text" }
        val out = ByteArray(clean.length / 2)
        for (index in out.indices) {
            out[index] = clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}

/**
 * **探针的一步的结果**（**如实记账**：没回包就是没回包）。
 *
 * @property id 步骤 id（`P1` …）。
 * @property command 命令字（**组合字**：`serviceId << 8 | commandId`）。
 * @property payloadHex 发出去的载荷（hex）。
 * @property purpose 这一步想验什么。
 * @property responded **有没有回包**。
 * @property responseCommand 回包的命令字（**没回包 ⇒ null**）。
 * @property responseHex 回包载荷的 hex（**没回包 ⇒ null**）。
 * @property error 这一步**出错**的原因（**没出错 ⇒ null**）。
 */
data class HuaweiFileProbeResult(
    val id: String,
    val command: Int,
    val payloadHex: String,
    val purpose: String,
    val responded: Boolean,
    val responseCommand: Int? = null,
    val responseHex: String? = null,
    val error: String? = null,
) {
    /** 这一步的 **service 号**（命令字的高字节 ⇒ `0x2C01` ⇒ **44**）。 */
    val serviceId: Int get() = (command shr 8) and 0xFF

    /** 这一步的 **command 号**（命令字的低字节）。 */
    val commandId: Int get() = command and 0xFF

    /** 这条**能不能一眼看懂**（日志行）。 */
    fun describe(): String = if (responded) {
        "%s svc=%d cmd=%04x payload=%s ⇒ 有回包 raw=%s".format(
            id,
            serviceId,
            command,
            payloadHex,
            responseHex ?: "",
        )
    } else {
        "%s svc=%d cmd=%04x payload=%s ⇒ 无回包".format(id, serviceId, command, payloadHex)
    }
}

/**
 * **探针跑完的报告**。
 *
 * @property results 每一步的结果（**按执行顺序**）。
 * @property budgetExceeded 是不是**墙钟预算耗尽**而被放弃（**剩下的步骤没跑**）。
 * @property skipped 因为预算耗尽而**没跑**的步骤数。
 */
data class HuaweiFileProbeReport(
    val results: List<HuaweiFileProbeResult>,
    val budgetExceeded: Boolean = false,
    val skipped: Int = 0,
) {
    /** **哪几条回了包**（**id 列表**）—— 真机复测要的就是这个。 */
    val respondedIds: List<String> get() = results.filter { it.responded }.map { it.id }

    /** **有没有任何一条回了包**。 */
    val anyResponded: Boolean get() = results.any { it.responded }
}
