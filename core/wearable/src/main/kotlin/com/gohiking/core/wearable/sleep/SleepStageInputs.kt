package com.gohiking.core.wearable.sleep

/**
 * **睡眠阶段自算链路的输入数据**（**厂商无关**）—— 在睡区间 + 活动记录 + PPG 记录。
 *
 * ## ⚠⚠ 为什么这些类型**下沉**到公共包（审查修复：STD-3-08）
 *
 * 通用层（[SleepStageResolver] / [SleepFeatureExtractor] / [SleepStageDiagnostics]）
 * 之前**反向 import** 厂商私有包 `com.gohiking.core.wearable.driver.huawei.sleep`
 * ⇒ ⇒ 与 D-89「**协议字节仍留在厂商私有包**」的分层精神相悖（形成包级循环依赖）⇒
 * ⇒ ⇒ 现在把这些**不含协议字节**的**数据载体**下沉到本包（`core.wearable.sleep`）。
 *
 * ## ⚠ 分层纪律（**下沉的是「数据」，不是「协议」**）
 *
 * | 留在**厂商私有包** | 下沉到**公共包**（本文件） |
 * |---|---|
 * | **字节布局 / 解析器**（`HuaweiSleepState` / `HuaweiSleepData` …） | 解析出来的**数据载体**（本文件） |
 * | 厂商命令字 / 私有 UUID / 帧格式 | —— |
 *
 * ⚠ 本文件**只定义数据结构** ⇒ ⇒ **不含任何厂商协议语义** ⇒ ⇒ 任何厂商的驱动都能把
 * 自己的解析结果映射成这些类型 ⇒ ⇒ 通用层**不再依赖任何厂商包**。
 *
 * @see com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepState 华为表在睡区间解析器
 * @see com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepData 华为表睡眠数据解析器
 */

/**
 * **一个「在睡区间」** —— 设备报告的一段连续在睡时间。
 *
 * ## ⭐ 语义（**厂商无关**）
 *
 * - 一段**连续在睡**的时间窗（**绝对时刻**，UTC epoch 秒）；
 * - ⚠ **不携带任何阶段**（阶段要么由设备直接给、要么由通用层自算 ⇒ **绝不混在这条里**）。
 *
 * @property startEpochSeconds 区间开始（**UTC** epoch 秒）。
 * @property endEpochSeconds 区间结束（**UTC** epoch 秒）。
 * @property unknownFieldA 【未知】厂商记录里的第 1 个未命名字段（**语义未确定 ⇒ 不解读**）。
 * @property unknownFieldB 【未知】厂商记录里的第 2 个未命名字段（**语义未确定 ⇒ 不解读**）。
 */
data class SleepStateSegment(
    val startEpochSeconds: Long,
    val endEpochSeconds: Long,
    val unknownFieldA: Int,
    val unknownFieldB: Int,
) {

    /**
     * 这一段的**时长（秒）**。
     *
     * ⚠ 恒 `≥ 0`（**非法记录在解析阶段就被丢弃了** ⇒ 不会出负数）。
     */
    val durationSeconds: Long get() = endEpochSeconds - startEpochSeconds

    /**
     * ⚠ **打码的 [toString]** —— 两个未知字段**不打印数值**。
     *
     * ⚠⚠ **为什么特意覆写**：数据类的默认 `toString` 会把 `unknownFieldA=3` 这种
     * 数字原样打出来 ⇒ 看到日志的人**极可能**把它当成「某个睡眠指标」
     * ⇒ ⇒ 这里**只打 `<unknown>`** ⇒ **日志层面就杜绝误读**（PRD 红线：不编数据）。
     */
    override fun toString(): String =
        "SleepStateSegment(start=$startEpochSeconds, end=$endEpochSeconds, " +
            "duration=${durationSeconds}s, unknownFieldA=<unknown>, unknownFieldB=<unknown>)"
}

/**
 * **「在睡区间」的解析结果**（**纯数据** ⇒ 可 JVM 单测）。
 *
 * @property segments **可用**的分段（**非法记录已被丢弃**，见 [invalidRecordCount]）。
 * @property recordCount 读到的**完整记录数**。
 * @property invalidRecordCount 因「时间非法」被丢弃的记录数
 *   （⚠ 厂商口径：`startTime == 0 || endTime <= startTime` ⇒ 丢弃）。
 * @property trailingBytesDiscarded 尾部**不足一条记录**而被丢弃的字节数。
 * @property isEmpty 输入是否**完全为空**（0 字节）。
 */
data class SleepStateParseResult(
    val segments: List<SleepStateSegment>,
    val recordCount: Int,
    val invalidRecordCount: Int,
    val trailingBytesDiscarded: Int,
    val isEmpty: Boolean,
)

/**
 * **一条活动（加速度）记录** —— 设备报告的「这段时间有没有动」。
 *
 * ## ⭐ 语义（**厂商无关**）
 *
 * - 一条记录覆盖**一段时间**（⚠ 具体覆盖多久 = **厂商协议** ⇒ 解析器负责展开），
 *   本类型只保留「**绝对时刻** + **原始位域**」；
 * - ⚠ `unknownStatusBits` 是**原始位域**（⚠ **位的含义与极性【未知】** ⇒ 参数化处理，
 *   见 [SleepStageCalibration.activityBitPolarity]）。
 *
 * @property timeEpochSeconds 该条记录的**绝对 UTC epoch 秒**（**不是**相对偏移）。
 * @property unknownStatusBits 【未知】原始位域 —— ⚠⚠ **不是睡眠阶段码** ⇒ 不解读 ⇒ 日志里不打印。
 * @property payloadLength 载荷长度（⚠ 解析器记账用）。
 */
data class SleepAccRecord(
    val timeEpochSeconds: Long,
    val unknownStatusBits: Int,
    val payloadLength: Int,
) {
    /**
     * ⚠ **打码的 [toString]** —— 状态位**不打印数值**（语义未知 ⇒ 防止被误读成阶段码）。
     */
    override fun toString(): String =
        "SleepAccRecord(time=$timeEpochSeconds, payloadLength=$payloadLength, " +
            "unknownStatusBits=<unknown>)"
}

/**
 * **一条 PPG 记录** —— 设备报告的「这一小段光电容积脉搏波」。
 *
 * ## ⭐ 语义（**厂商无关**）
 *
 * - ⚠ **载荷本体**（压缩波形）**由厂商解析器负责解压** ⇒ ⇒ 本类型只保留**元信息**；
 * - ⚠ 解压出来的**峰列表**由通用层消费（[com.gohiking.core.wearable.sleep.ppg.PpgPeak]）。
 *
 * @property timeEpochSeconds 该条记录的**绝对 UTC epoch 秒**。
 * @property count 载荷里声明的**字节数**（⚠ **不是采样点数** ⇒ 采样点数要解压后才知道）。
 * @property payloadLength 载荷长度。
 */
data class SleepPpgRecord(
    val timeEpochSeconds: Long,
    val count: Int,
    val payloadLength: Int,
)

/**
 * **睡眠数据（活动 + PPG）的解析结果**（**纯数据** ⇒ 可 JVM 单测）。
 *
 * @property accRecords 活动记录（**按文件里的出现顺序**）。
 * @property ppgRecords PPG 记录（**按文件里的出现顺序**）。
 * @property unknownTypeCount **未知 type** 的字节个数（⚠ 厂商口径：跳过 1 字节）。
 * @property failureOffset 解析**失败的位置**（字节偏移）；**没有失败 ⇒ null**。
 * @property failureReason 失败原因（如「长度越界」）；**没有失败 ⇒ null**。
 * @property consumedBytes 解析停下时**已消费**的字节数（**没有失败 ⇒ 整个输入长度**）。
 */
data class SleepDataParseResult(
    val accRecords: List<SleepAccRecord>,
    val ppgRecords: List<SleepPpgRecord>,
    val unknownTypeCount: Int,
    val failureOffset: Int?,
    val failureReason: String?,
    val consumedBytes: Int,
) {
    /** 有没有解析失败（**失败 = 如实记账**，不抛异常）。 */
    val hasFailure: Boolean get() = failureOffset != null
}
