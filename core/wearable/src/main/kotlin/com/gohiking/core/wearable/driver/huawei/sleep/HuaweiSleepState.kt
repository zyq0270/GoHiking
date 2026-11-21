package com.gohiking.core.wearable.driver.huawei.sleep

// 审查修复：STD-3-08 睡眠输入类型下沉到公共包（huawei 侧只消费公共定义 ⇒ 断开包级循环依赖）
import com.gohiking.core.wearable.sleep.SleepStateParseResult
import com.gohiking.core.wearable.sleep.SleepStateSegment

/**
 * **华为表 `sleep_state.bin`（文件类型 14）解析器** —— **纯 Kotlin 纯函数**。
 *
 * ## ⭐ 文件布局（【实证】，取证报告 `SLEEP-FORMAT.md` §6.1）
 *
 * **无文件头**，**定长 16 字节**记录数组：
 *
 * ```
 * 偏移  长度  内容
 * +0    4     startTime（UTC epoch 秒，u32 **小端**）
 * +4    4     endTime  （UTC epoch 秒，u32 **小端**）
 * +8    2     fieldA（u16，【未知】语义）
 * +10   1     fieldB（u8，【未知】语义）
 * +11   5     未被 native 读取（保留字节）
 * ```
 *
 * 【实证】官方 `SleepInOutTimeMgtMgt::Set`（`0xa18dc`）的循环：`off += 16`（步长 16）。
 * 【实证】官方 `SleepInOutTime::Set`（`0xa1390`）实际只读**前 11 字节**。
 *
 * ⇒ 记录数 = `总字节 / 16`（**只认完整记录**）⇒ 尾部残字节**丢弃并计数**。
 *
 * ## ⚠⚠ 睡眠「阶段」**不在这个文件里**（红线）
 *
 * 【实证】官方 App 用**闭源 `libCPC.so`** 的算法**从 PPG + 加速度重算**阶段
 * （`SleepStatus::ModifyByTimeSeg` + `ProcessCpc::LoadSo`；`libCPC.so` 导出
 * `get_sleeping_stage` / `get_sleep_REM` / `get_deep_sleep_time` …）。
 *
 * ⇒ ⇒ **我们不判定阶段**（抄不了 CPC ⇒ 也做不到）⇒
 * ⇒ **只给「分段 + 每段时长 + 入睡 / 醒来 + 总时长」**。
 *
 * ## ⚠ 两个未知字段（**只解析、不解读**）
 *
 * | 字段 | 位置 | 等级 |
 * |---|---|---|
 * | `unknownFieldA` | 记录 +8（u16） | 【未知】（取证报告 U1 / U12） |
 * | `unknownFieldB` | 记录 +10（u8） | 【未知】（取证报告 U1 / U12） |
 *
 * ⚠⚠ **不许把它们当成「深睡时长」之类** —— 官方自己都没给它们命名 ⇒
 * ⇒ **名字里带 `unknown`**、**日志里不打印**、[toString] 里**打码**
 * ⇒ ⇒ **UI / 日志不可能把它们误读成某个睡眠指标**（PRD 红线：不编数据）。
 *
 * ## ⭐ 输出类型**在公共包**（审查修复：STD-3-08）
 *
 * - [SleepStateSegment] / [SleepStateParseResult] 现在**住在公共包**
 *   `com.gohiking.core.wearable.sleep`（**不含协议字节** ⇒ 厂商无关）
 *   ⇒ ⇒ 通用层（`SleepStageResolver` / `SleepFeatureExtractor` / `SleepStageDiagnostics`）
 *   **不再反向 import 厂商私有包** ⇒ ⇒ 断开包级循环依赖；
 * - ⚠ **协议语义仍留在本文件**（字节布局 / 丢弃规则 / 官方口径）⇒ ⇒ D-89 分层不动。
 *
 * ## ⭐ 它做什么 / 不做什么
 *
 * - **做**：把定长 16 字节记录数组读成「在睡区间」列表 + 记账（记录数 / 丢弃字节数 / 非法记录数）；
 * - **不做**：**不判定睡眠阶段**（官方用闭源 CPC 从 PPG + 加速度算 ⇒ 我们算不了 ⇒ 不编）。
 *
 * ## ⚠⚠ **绝不抛异常**（PRD 红线：不能因为脏数据把连接搞崩）
 *
 * - **空文件** ⇒ 空结果（[SleepStateParseResult.isEmpty] = `true`）；
 * - **垃圾字节** ⇒ 绝大多数会落在「时间非法」里被丢弃 ⇒ **不崩**、如实计数；
 * - **长度不是 16 的倍数** ⇒ 尾部残字节**丢弃并计数**（[SleepStateParseResult.trailingBytesDiscarded]）。
 *
 * ## ⚠ 与官方 native 的**一处刻意差异**（尾部残记录）
 *
 * 【实证】官方 `SleepInOutTime::Set` 的越界检查是 `if (size < off + 10) return false`
 * ⇒ ⇒ **尾部只要还有 ≥ 11 字节，官方就会把它当一条记录读出来**。
 * ⇒ ⇒ 本解析器**更严**：**只认完整的 16 字节记录**，尾部残字节**丢弃并计数**。
 *
 * ⚠ **为什么从严**：残记录 = **传输被截断**的证据 ⇒ 采信它等于**编数据**
 * ⇒ ⇒ 而报告 §8.2 的验证清单第 1 条就是「`len % 16 == 0`」
 * ⇒ ⇒ **真机文件若不是 16 的倍数 ⇒ 说明传输不完整 ⇒ 那一轮就该作废**。
 *
 * ## 证据
 *
 * 取证报告：`C:\Users\hxzha\.local\share\android-reverse\cases\20261118-huawei-watch\SLEEP-FORMAT.md`
 * §6.1（布局 / 丢弃规则）、§6.3（成员偏移）、§9（U1 / U12 未明项）。
 */
object HuaweiSleepState {

    /**
     * **一条记录的字节数**（定长）。
     *
     * 【实证】官方 `off += 16`。
     */
    const val RECORD_SIZE_BYTES: Int = 16

    /**
     * 解析 `sleep_state.bin`。
     *
     * ## ⚠ 字节序 = **小端**；时间 = **UTC epoch 秒**
     *
     * ⚠ **本地时间换算不在这里做** ⇒ 由调用方给时区偏移（见 `HuaweiSleepDay`）
     * ⇒ ⇒ **不依赖系统默认时区** ⇒ 单测才稳。
     *
     * @param bytes 文件原始字节（**一个字节都不改**）。
     * @return 解析结果；**任何输入都不抛异常**。
     */
    fun parseSleepState(bytes: ByteArray): SleepStateParseResult {
        if (bytes.isEmpty()) {
            return SleepStateParseResult(
                segments = emptyList(),
                recordCount = 0,
                invalidRecordCount = 0,
                trailingBytesDiscarded = 0,
                isEmpty = true,
            )
        }
        val recordCount = bytes.size / RECORD_SIZE_BYTES
        val trailing = bytes.size % RECORD_SIZE_BYTES
        val segments = ArrayList<SleepStateSegment>(recordCount)
        var invalid = 0
        for (index in 0 until recordCount) {
            val base = index * RECORD_SIZE_BYTES
            val start = readUInt32LittleEndian(bytes, base)
            val end = readUInt32LittleEndian(bytes, base + 4)
            val fieldA = readUInt16LittleEndian(bytes, base + 8)
            val fieldB = bytes[base + 10].toInt() and 0xFF
            // ⚠⚠ 【实证】官方丢弃规则：`startTime == 0 || endTime <= startTime`
            //   ⇒ 官方记 `errCode 0x66`（取证报告 §6.1「丢弃规则」）。
            //   ⇒ 我们照抄（**不猜**这两条记录是不是「没戴表」）。
            if (start == 0L || end <= start) {
                invalid++
                continue
            }
            segments += SleepStateSegment(
                startEpochSeconds = start,
                endEpochSeconds = end,
                unknownFieldA = fieldA,
                unknownFieldB = fieldB,
            )
        }
        return SleepStateParseResult(
            segments = segments,
            recordCount = recordCount,
            invalidRecordCount = invalid,
            trailingBytesDiscarded = trailing,
            isEmpty = false,
        )
    }
}
