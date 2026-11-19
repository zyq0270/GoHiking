package com.gohiking.core.wearable.driver.huawei

import java.util.Calendar

/**
 * **华为 service 10（文件传输）的「探针矩阵」**。
 *
 * ## ⭐ 这份文件解决什么
 *
 * 2026-11-19 23:24 真机实测：**`0x0A01` / `0x0A02` / `0x0A03` 六条命令**（type 14 与 15）
 * **一条都没有回包**（同一时刻**分钟块 `0x070A` 正常在收** ⇒ **不是息屏**）
 * ⇒ ⇒ **表把我们这几条直接忽略了**。
 *
 * ⇒ ⇒ 本矩阵**一次真机运行**就能**定论**：把「命令 / 载荷」的**几种可能**依次发出去，
 * **每条只等 3 秒**，**记录哪一条有回包、回包原始 hex 是什么**。
 *
 * ## ⭐ 日志格式（**一眼能看出哪条通了**）
 *
 * ```
 * wearable.huawei.probe P1 cmd=0a02 payload=060101 ⇒ 有回包 raw=…
 * wearable.huawei.probe P4 cmd=0a01 payload=0f02000e ⇒ 无回包
 * ```
 *
 * ⚠ **探针的纪律**（全部由 [HuaweiFileTransferProbe] 与会话层保证）：
 *
 * 1. **复用同一把帧锁**（会话的 `frameLock`）⇒ 不与分钟块抢帧；
 * 2. **复用 [HuaweiDeadline]** ⇒ **绝不用 `withTimeout`**（真机实证它会被第三方 SDK 卡住）；
 * 3. **有界**：总预算 ≤ [HuaweiFileTransferProbe.TOTAL_BUDGET_MS]（60 秒）；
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
 *
 * | 变体 | 出处 |
 * |---|---|
 * | `0x0A02` = `06 01 01` | `mpu.java:594-604`（睡眠路径 `DetailSleepUtil`） |
 * | `0x0A02` = `06 01 02 07 01 03` | `muc.java:298-311`（DFX 路径） |
 * | `0x0A02` = 空 | `mpz.java:987-994`（通用维护 `MaintenanceUtil`） |
 * | `0x0A01` = 空 | `muw.java:187-194`（文件类型 `== 0` ⇒ **不设载荷**） |
 * | `0x0A01` = `0F 02 00 0E` | `muc.java:349-356`（`{15, 2, hi, lo}`） |
 * | `0x0A01` = `0F 02 0E` | `muw.java:191`（`ego.e(int)` = **1 字节**） |
 * | `0x0A01` = 带区间 | `muc.java:196-211`（`02 01 04` + `8F 0C` + `10 04` + `11 04`） |
 * | `0x0A03` = `01 0F` + **hex 字符** | 本仓**上一版**的写法（⚠ TLV 不自洽） |
 * | `0x0A03` = `01 0F` + **原始字节** | 官方 `muw.java:252-258`（`ego.a(hex)` ⇒ **原始字节**） |
 */
object HuaweiFileTransferProbe {

    // ------------------------------------------------------------------ 预算

    /**
     * **每一步等回包的超时**（毫秒）。
     *
     * ⚠ **3 秒** ⇒ 10 步 = 30 秒 ⇒ 落在 [TOTAL_BUDGET_MS] 之内。
     */
    const val STEP_TIMEOUT_MS: Long = 3_000L

    /**
     * **整个探针的墙钟预算**（毫秒）—— **≤ 60 秒**（任务红线）。
     *
     * ⚠ 探针**绝不能**把会话占住太久 ⇒ 超了**立刻**放弃剩下的步骤（**如实记账**）。
     */
    const val TOTAL_BUDGET_MS: Long = 60_000L

    // ------------------------------------------------------------------ 探针步骤

    /**
     * **探针的一步**（**纯数据** ⇒ 可 JVM 单测）。
     *
     * @property id **稳定 id**（`P1` … `P10`）—— 日志 / 单测都靠它 ⇒ **不许改**。
     * @property command 命令字（`0x0A01` / `0x0A02` / `0x0A03`）。
     * @property payload 明文载荷（**不含命令字**；空 ⇒ 空数组）。
     * @property purpose 这一步**想验什么**（日志里也打出来 ⇒ 真机一眼知道在试什么）。
     */
    data class Step(
        val id: String,
        val command: Int,
        val payload: ByteArray,
        val purpose: String,
    ) {
        /** 载荷的 hex（**小写**；空载荷 ⇒ 空串）。 */
        val payloadHex: String get() = payload.toHex()

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Step) return false
            return id == other.id &&
                command == other.command &&
                payload.contentEquals(other.payload) &&
                purpose == other.purpose
        }

        override fun hashCode(): Int {
            var result = id.hashCode()
            result = 31 * result + command
            result = 31 * result + payload.contentHashCode()
            result = 31 * result + purpose.hashCode()
            return result
        }
    }

    /**
     * ⭐ **探针矩阵**（**顺序与载荷逐条钉死**）。
     *
     * | # | 命令 | 载荷 | 目的 |
     * |---|---|---|---|
     * | P1 | `0x0A02` | `060101` | **睡眠变体**维护参数握手（`mpu.java:599`）—— **最可能通的一条** |
     * | P2 | `0x0A02` | `060102070103` | DFX 变体对照（`muc.java:307`） |
     * | P3 | `0x0A01` | （空） | 官方 `muw.java:190`「文件类型 == 0 ⇒ **不设载荷**」 |
     * | P4 | `0x0A01` | `0f02000e` | 类型 14 **两字节大端**（`muc.java:351`；= 本仓上一版） |
     * | P5 | `0x0A01` | `0201048f0c1004…1104…` | **带时间区间**（`muc.java:207` 布局） |
     * | P6 | `0x0A03` | `010f` + **hex 字符** | 查文件信息（= 本仓上一版；⚠ TLV 不自洽） |
     * | P7 | `0x0A02` | （空） | 通用维护变体：**无载荷**（`mpz.java:992`） |
     * | P8 | `0x0A01` | `0f020e` | 类型 14 **一字节**（`muw.java:191` 的严格读法） |
     * | P9 | `0x0A01` | `0f02000e` + 区间 | 文件类型 **+** 时间区间（⚠ **官方没有这一条** ⇒ 探针专用） |
     * | P10 | `0x0A03` | `010f` + **原始字节** | 查文件信息（**官方口径**：`ego.a(hex)` ⇒ 原始字节） |
     *
     * ⚠ **P6 与 P10 只差「文件名是 hex 字符还是原始字节」**
     * ⇒ ⇒ 这一对就是「表侧丢弃不自洽 TLV」这条假设的**判决实验**。
     *
     * @param fileType 文件类型（默认 14 = `sleep_state.bin`）。
     * @param startEpochSeconds 区间起点（unix 秒）。
     * @param endEpochSeconds 区间终点（unix 秒）。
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
        val timeRange = timeRangePayload(startEpochSeconds, endEpochSeconds)
        return listOf(
            Step(
                id = "P1",
                command = HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                payload = hexBytes("060101"),
                purpose = "睡眠变体维护参数握手（mpu.java:599）",
            ),
            Step(
                id = "P2",
                command = HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                payload = hexBytes("060102070103"),
                purpose = "DFX 变体维护参数对照（muc.java:307）",
            ),
            Step(
                id = "P3",
                command = HuaweiFileTransfer.COMMAND_GET_FILE,
                payload = ByteArray(0),
                purpose = "0x0A01 空载荷（muw.java:190「文件类型==0 ⇒ 不设载荷」）",
            ),
            Step(
                id = "P4",
                command = HuaweiFileTransfer.COMMAND_GET_FILE,
                payload = hexBytes("0f02000e"),
                purpose = "0x0A01 类型 14 两字节大端（muc.java:351）",
            ),
            Step(
                id = "P5",
                command = HuaweiFileTransfer.COMMAND_GET_FILE,
                payload = timeRange,
                purpose = "0x0A01 带时间区间（muc.java:207 布局）",
            ),
            Step(
                id = "P6",
                command = HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                payload = hexBytes("010f") + fileNameHexChars,
                purpose = "0x0A03 文件名 = hex 字符（本仓上一版；⚠ TLV 不自洽）",
            ),
            Step(
                id = "P7",
                command = HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
                payload = ByteArray(0),
                purpose = "0x0A02 空载荷（mpz.java:992 通用维护）",
            ),
            Step(
                id = "P8",
                command = HuaweiFileTransfer.COMMAND_GET_FILE,
                payload = hexBytes("0f020e"),
                purpose = "0x0A01 类型 14 一字节（muw.java:191 严格读法）",
            ),
            Step(
                id = "P9",
                command = HuaweiFileTransfer.COMMAND_GET_FILE,
                payload = hexBytes("0f02000e") + timeRange,
                purpose = "0x0A01 文件类型 + 时间区间（⚠ 官方没有这一条；探针专用）",
            ),
            Step(
                id = "P10",
                command = HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
                payload = hexBytes("010f") + fileNameBytes,
                purpose = "0x0A03 文件名 = 原始字节（官方口径 ego.a(hex)）",
            ),
        )
    }

    /**
     * **「带时间区间」那段的载荷**（官方 `muc.java:196-211` 的布局）。
     *
     * ```
     * 02 01 04                ← TLV(tag=0x02, len=1, value=0x04)
     * 8F 0C                   ← TLV(tag=0x8F, len=12)
     *    10 04 <起点 4B 大端>
     *    11 04 <终点 4B 大端>
     * ```
     *
     * ⚠ **17 字节**（与官方 `ByteBuffer.allocate(17)` 对得上）。
     *
     * @param startEpochSeconds 起点（unix 秒）。
     * @param endEpochSeconds 终点（unix 秒）。
     */
    fun timeRangePayload(startEpochSeconds: Int, endEpochSeconds: Int): ByteArray {
        val start = hexBytes("%08x".format(startEpochSeconds))
        val end = hexBytes("%08x".format(endEpochSeconds))
        return hexBytes("0201048f0c1004") + start + hexBytes("1104") + end
    }

    /**
     * **默认的时间区间** —— **昨 00:00:00 → 今 23:59:59**（本地时区，unix 秒）。
     *
     * ⚠ **单位 = unix 秒**（官方 `HwDevicePeriodRriFileManager.i()`：
     * `currentTimeMillis() / 1000`）。
     *
     * @param nowMillis 当前时刻（**毫秒**；可注入 ⇒ 单测可钉死）。
     * @return `{起点, 终点}`。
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
 * @property command 命令字。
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
    /** 这条**能不能一眼看懂**（日志行）。 */
    fun describe(): String = if (responded) {
        "P%s".format(id) + " cmd=%04x payload=%s ⇒ 有回包 raw=%s".format(
            command,
            payloadHex,
            responseHex ?: "",
        )
    } else {
        "P%s".format(id) + " cmd=%04x payload=%s ⇒ 无回包".format(command, payloadHex)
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
