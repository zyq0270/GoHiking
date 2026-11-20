package com.gohiking.core.wearable.driver.huawei.sleepflow

import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepNights
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepAdapter
import com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepData
import com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepState
import com.gohiking.core.wearable.driver.huawei.sleep.SleepDataParseResult
import com.gohiking.core.wearable.driver.huawei.sleep.SleepStateParseResult
import com.gohiking.core.wearable.sleep.SleepDiagnosticsReport
import com.gohiking.core.wearable.sleep.SleepStageCalibration
import com.gohiking.core.wearable.sleep.SleepStageDiagnostics

/**
 * **协调器的输入** —— 「表侧取到的原始字节 + 换算口径 + 来源」。
 *
 * ## ⭐ 为什么输入是**字节**而不是「解析结果」
 *
 * - 驱动侧手里只有**字节**（`sleep_state.bin` / `sleep_data.bin`）
 *   ⇒ ⇒ 协调器**自己解析**（⇒ 解析只有一处 ⇒ 离线标定台与真机走**同一条路**）；
 * - ⚠ **不做「半解析」**：不存在「外面解析一半、里面再解析一遍」的状态。
 *
 * ## ⚠⚠ 时区偏移**必填**（红线：不许读系统默认时区）
 *
 * - 归属日（那一夜算哪一天）**完全取决于**时区偏移
 *   ⇒ ⇒ 它**必须由调用方注入**（⇒ 单测能换偏移 ⇒ 才证明「不是写死的」）；
 * - ⚠ **协调器内部一律不碰 `TimeZone.getDefault()`** ⇒ ⇒ 换机器、换时区都不影响结果。
 *
 * @property stateBytes `sleep_state.bin` 的原始字节（**null** = 没取到）。
 * @property dataBytes `sleep_data.bin` 的原始字节（**null** = 没取到）。
 * @property tzOffsetMinutes **时区偏移（分钟）**（东八区 = `480`）—— **必填、必注入**。
 * @property deviceId 设备稳定 id（**本地 UUID**，⚠ 不是 MAC ⇒ 不违反 F-WEAR-18）。
 * @property sourceName 来源显示名快照（可空；写这一夜那一刻的名字）。
 */
class HuaweiSleepRequest(
    val stateBytes: ByteArray?,
    val dataBytes: ByteArray?,
    val tzOffsetMinutes: Int,
    val deviceId: String?,
    val sourceName: String? = null,
)

/**
 * **协调器的输出** —— 「几夜 + 解析结果 + 诊断表」。
 *
 * @property nights **产出的一夜一夜**（⚠ **可能多夜**：一个文件里可能有多个物理夜 /
 *   白天补觉；**按分量首段起点升序**；⚠ **没有合法段的夜不产出**）。
 * @property state `sleep_state.bin` 的解析结果（**null** = 没取到 / 没解析）。
 * @property data `sleep_data.bin` 的解析结果（**null** = 没取到 / 没解析）。
 * @property diagnostics **逐分钟诊断表**（⚠ **null** = 缺 `sleep_data.bin`
 *   ⇒ 出不了表；表本身的行也可能为空）。
 * @property tzOffsetMinutes 本次用的时区偏移（**原样透出** ⇒ 落库时要用）。
 * @property sourceId 这一批夜的来源 wire 串（`KIND|vendorId|deviceId|channel`）。
 */
class HuaweiSleepOutcome(
    val nights: List<SleepNight>,
    val state: SleepStateParseResult?,
    val data: SleepDataParseResult?,
    val diagnostics: SleepDiagnosticsReport?,
    val tzOffsetMinutes: Int,
    val sourceId: String,
)

/**
 * **华为表睡眠的协调器** —— 「原始字节 ⇒ 几夜」的那一段（**纯 Kotlin 纯函数** ⇒ 可 JVM 单测）。
 *
 * ## ⭐ 它做什么（一条直线，四步）
 *
 * ```
 * sleep_state.bin / sleep_data.bin 字节
 *   ⇒ parseSleepState / parseSleepData             （解析：一处）
 *   ⇒ SleepNights.groupByConnectedComponent(...)    （分夜：按「时间连通分量」）
 *   ⇒ SleepNight.of(...)                           （统一结构：区间 + 阶段=null）
 *   ⇒ SleepStageDiagnostics.buildReport(...)        （诊断表：明天标定用）
 * ```
 *
 * ## ⚠⚠ 分夜口径：**按「时间连通分量」**（⚠ **不是**按本地日期）
 *
 * ⚠ **判据**（与读侧融合 `mergeSleepNights` 的连通分量**完全一致**）：
 * - **重叠或相接**（下一段的开始 ≤ 当前分量的最远结束）⇒ ⇒ **同一个分量 = 一夜**；
 * - 中间**有空档** ⇒ ⇒ **不同分量 = 不同夜**
 *   （⚠ 白天的小睡与夜里的觉是两段 ⇒ ⇒ 不能并成一夜）。
 *
 * ### ⚠⚠ 为什么**不能**按「本地日期」分夜（旧口径）
 *
 * - ⚠⚠ **同一夜的两段相接、却跨了本地午夜**（例：23:10–00:30 + **00:30**–07:05）
 *   ⇒ ⇒ 按日期分组会把它切成**两夜** ⇒ ⇒ 但两段**相接** ⇒ 其实**是同一夜**
 *   ⇒ ⇒ **库里一行 ≠ 物理夜** ⇒ ⇒ 界面上的「这一夜」被劈成两半；
 * - ⚠ **真的醒了一次**（中间**有缺口**，例 23:10–00:30 + 01:00–07:05）⇒ ⇒ 连通分量口径
 *   **也会**把它分成两夜（⚠ 这是**有意的**：缺测区间不该假装在睡）⇒ ⇒ 界面按
 *   「**醒来时刻落在哪天**」归属 ⇒ 两段都落在同一天 ⇒ 用户看到的是**一条时间轴上的两段**。
 * - ⚠⚠ **同一个物理夜的不同来源，归属日可能不同**（表侧 23:10→07:05 算 11-19；
 *   戒指侧 00:10→01:00 算 11-20）⇒ ⇒ 按日期分组 ⇒ ⇒ **跨源同夜永远融不到一起**。
 *
 * ## ⚠ 归属日**不变**（既有口径：按「开始时刻」）
 *
 * - `localDate` = **分量首段起点**的本地日期（⚠ **不是**「结束时刻」）；
 * - ⚠ **解析层只负责字节级解析**（`sleep_state.bin` / `sleep_data.bin`）；
 *   ⚠ **分夜**由本协调器按**时间连通分量**完成（`SleepNights.groupByConnectedComponent`）
 *   ⇒ ⇒ 解析层**不再有第二套分夜口径**。
 *
 * ## ⚠⚠ **不产出空夜**（落库侧的红线）
 *
 * - 落库口要求 `fallAsleepAtMs` / `wakeUpAtMs` **非空**，且**没有合法段的夜不落库**
 *   ⇒ ⇒ 本协调器**只**产出**至少有一段的夜**（`groupByConnectedComponent` 保证）。
 *
 * ## ⭐⭐ 阶段**恒为 null**（红线：不编数据）
 *
 * - 官方 App 的阶段是**闭源 `libCPC.so`** 从 PPG + 加速度**重算**出来的
 *   ⇒ ⇒ **我们拿不到** ⇒ ⇒ **不许**自己塞阈值、**不许**把「无阶段」伪装成「浅睡」；
 * - ⇒ ⇒ 落库的夜**一律 `stage = null`**（⇒ 界面走 `stageCoverage = NONE` 的**降级形态**）；
 * - ⇒ ⇒ `SleepStageResolver` **本协调器不调用**（它会把区间切成**分钟网格**
 *   ⇒ ⇒ 落库的分段口径就变了 ⇒ ⇒ 与「区间级」既有口径冲突 ⇒ ⇒ 不动）。
 *
 * ## ⚠ 诊断表用**未标定**的标定配置
 *
 * - `SleepStageCalibration.uncalibrated()` ⇒ `score` 列全是 `-`
 *   ⇒ ⇒ **表里那四列（体动 / 心率 / RMSSD / SDNN）才是标定用的**（标量要标定后才出来）。
 *
 * ## ⚠⚠ **不做多源融合**（融合留给以后）
 *
 * - 表侧只有「表」**一个源** ⇒ ⇒ 融合没有对象；
 * - ⇒ ⇒ `SleepNightMerger` **不在这里调用**（⇒ 融合后的夜是**另一个来源**
 *   ⇒ ⇒ 落库口径会变 ⇒ ⇒ 等戒指侧接上再统一收口）。
 */
object HuaweiSleepCoordinator {

    /** 一秒 = 1000 毫秒（厂商文件是**秒**、统一结构是**毫秒** ⇒ 要换算）。 */
    private const val MILLIS_PER_SECOND: Long = 1000L

    /**
     * **协调一次**（解析 ⇒ 分夜 ⇒ 统一结构 ⇒ 诊断表）。
     *
     * ## ⚠ **绝不抛异常**（PRD 红线：脏数据不许把连接搞崩）
     *
     * - 空字节 / 垃圾字节 ⇒ 解析器自己会兜住（见 `HuaweiSleepState` 的类注释）;
     * - 什么也没取到 ⇒ 返回**空的一批**（`nights` 为空、其余为 null）。
     *
     * @param request 输入（字节 + 时区偏移 + 来源）。
     * @return 输出（几夜 + 解析结果 + 诊断表）。
     */
    fun coordinate(request: HuaweiSleepRequest): HuaweiSleepOutcome {
        val state = request.stateBytes?.let { HuaweiSleepState.parseSleepState(it) }
        val data = request.dataBytes?.let { HuaweiSleepData.parseSleepData(it) }
        val sourceId = HuaweiSleepAdapter.sourceIdOf(request.deviceId)
        // ⚠⭐ **分夜按「时间连通分量」**（重叠或相接 ⇒ 同一夜；中间有空档 ⇒ 不同夜）
        //   ⇒ ⇒ 一夜中间醒一次不再被切成两夜 ⇒ ⇒ **库里一行 = 一个物理夜**。
        // ⚠ **归属日口径不变**：`localDate` = **分量首段起点**的本地日期（既有口径：按「开始时刻」）。
        // ⚠ **偏移注入** ⇒ ⇒ 换偏移 ⇒ 归属日随之变化（单测钉住）。
        val nights = if (state != null) {
            SleepNights.groupByConnectedComponent(
                segments = toSegments(state),
                sourceId = sourceId,
                sourceName = request.sourceName,
                tzOffsetMinutes = request.tzOffsetMinutes,
            )
        } else {
            emptyList()
        }
        // ⚠ **诊断表要 `sleep_data.bin`**（体动 / 心率都在里面）⇒ 缺它 ⇒ 出不了表。
        val diagnostics = if (state != null && data != null) {
            SleepStageDiagnostics.buildReport(
                state = state,
                data = data,
                calibration = SleepStageCalibration.uncalibrated(),
                ppgWaveforms = emptyList(),
                tzOffsetMinutes = request.tzOffsetMinutes,
            )
        } else {
            null
        }
        return HuaweiSleepOutcome(
            nights = nights,
            state = state,
            data = data,
            diagnostics = diagnostics,
            tzOffsetMinutes = request.tzOffsetMinutes,
            sourceId = sourceId,
        )
    }

    /**
     * 解析出来的分段 → **统一结构的分段**（**内部**）。
     *
     * ## ⚠⚠ **阶段恒为 null**（红线：不编数据）
     *
     * - 【实证】官方 App 的阶段是**闭源 `libCPC.so`** 从 PPG + 加速度**重算**出来的
     *   ⇒ ⇒ **我们拿不到** ⇒ ⇒ 这里**一律写 `stage = null`**
     *   ⇒ ⇒ 与 `HuaweiSleepAdapter` 的映射**逐字一致**（同一份红线、同一个口径）。
     *
     * @param state `sleep_state.bin` 的解析结果。
     * @return 分段列表（⚠ 非法记录在解析阶段就已被丢弃 ⇒ 这里只做**结构映射**）。
     */
    private fun toSegments(state: SleepStateParseResult): List<SleepSegment> =
        state.segments.map { segment ->
            SleepSegment(
                startMs = segment.startEpochSeconds * MILLIS_PER_SECOND,
                endMs = segment.endEpochSeconds * MILLIS_PER_SECOND,
                // ⚠⚠ **阶段恒为 null**（闭源 `libCPC.so` ⇒ 拿不到 ⇒ **不编**）
                stage = null,
            )
        }
}
