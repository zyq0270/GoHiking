package com.gohiking.core.wearable.driver.jring.sleep

import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.deviceChannel
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepNights
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.driver.jring.JringHealthDriver
import java.time.LocalDate
import timber.log.Timber

/**
 * **戒指逐分钟睡眠帧 → 一夜一夜**（统一睡眠结构 [SleepNight]）的累加器（**纯 Kotlin 纯函数** ⇒ 可 JVM 单测）。
 *
 * ## ⭐ 口径（三条，全部写死在这里，**别各处另搞一套**）
 *
 * 1. **切段**：**连续的、值相同的**分钟合并成一段；⚠ **值不同 ⇒ 切段**
 *    （⚠ 注意：**按「值」而不是按「阶段」切** —— `1` 与 `2` 都是浅睡，但**仍是两段**）；
 * 2. **缺口**：分钟**不连续**（缺帧 / 帧不挨着）⇒ **断开成两段**
 *    （⚠ **绝不**把缺口连起来 —— 那是在编数据）；
 * 3. **分夜**：按「**时间连通分量**」（**与表侧同一个函数** ⇒ ⇒ 不会两套口径漂移）
 *    —— **重叠或相接 ⇒ 同一分量 = 一夜**；中间**有空档** ⇒ **不同分量 = 不同夜**；
 *    ⚠ **归属日** = **分量首段起点**的本地日期
 *    （⚠ 与既有口径一致：**跨本地午夜的分段按「开始时刻」归属**，见 `domain/SleepSession.kt`）。
 *
 * ## ⚠⚠ 为什么**必须**按连通分量分夜（与表侧对齐）
 *
 * - ⚠⚠ **缺测一分钟**（丢帧 / 帧不挨着）⇒ ⇒ 缺口两侧就是**两个分量**
 *   ⇒ ⇒ **两夜**（⚠ 缺口**绝不许**被连起来 —— 连起来 = 编数据）；
 * - ⚠⚠ **同一个物理夜的不同来源，归属日可能不同**（表侧 23:10→07:05 算 11-19；
 *   戒指侧 00:10→01:00 算 11-20）⇒ ⇒ 若按「本地日期」分组
 *   ⇒ ⇒ **跨源同夜永远融不到一起** ⇒ ⇒ 「一夜」的不变量破了；
 * - ⇒ ⇒ **判据与表侧逐字一致** ⇒ ⇒ 两个来源的同一夜能被读侧融到一起。
 *
 * ## ⚠ 时区偏移**必填注入**（⇒ 单测稳定、归属日不飘）
 *
 * ⚠ **不依赖系统默认时区**（系统默认时区会随机器 / 跑批时刻变 ⇒ 单测会飘）
 * ⇒ ⇒ 偏移由构造参数给（东八区 = `480`）⇒ ⇒ 真机上由调用方给手机当前的本地偏移。
 * ⚠⚠ **不给默认值**（红线：时区一律必填注入）—— 兜底一个「默认偏移 / UTC」
 * ⇒ ⇒ 等于把「归属日算错」藏起来 ⇒ ⇒ 调用方**必须**显式给。
 *
 * ## ⚠⚠ 本类**只**做「戒指帧 → 一夜一夜」，**不做跨源融合**
 *
 * 融合算法在别处（`domain/` / arbitration 侧，由另一条 lane 负责）⇒ ⇒ **本类不许**碰别的源。
 *
 * ## ⚠⚠ 阶段是**手机侧阈值**的产物（不是设备官方阶段）
 *
 * 阶段由 [RingSleepStageClassifier] 给 ⇒ ⇒ **深 / 浅 / 醒 三档、永远无 REM**
 * ⇒ ⇒ 戒指**不能**参与「深 > 浅 > REM > 清醒」那套融合优先级（取证报告 §0 / §7.2）。
 *
 * ## ⚠⚠ 阶段的方向与量纲上界**【未知】**
 *
 * ⚠ 「值越大 = 睡得越深」这个**方向**本身**没验过**（官方 App 只是**假定**了它），
 * ⚠ 标量的**有效量纲上界**也**没验过**（官方启发式只用到 `>=80`）⇒ ⇒
 * ⇒ ⇒ **本类不替分类器做方向判断**，**不**在任何文案里断言「越高越深睡」
 * ⇒ ⇒ 方向 / 上界由注入的 [RingSleepStageClassifier] 决定
 * ⇒ ⇒ **默认分类器的方向就是 [RingSleepScalarDirection.UNKNOWN]** ⇒ ⇒ 默认**只给区间、不贴标签**。
 */
class RingSleepAccumulator(
    /**
     * 阶段分类器（默认 = [RingSleepStageClassifier.DEFAULT]）。
     *
     * ⚠⚠ 默认档位的方向是 [RingSleepScalarDirection.UNKNOWN] ⇒ ⇒ **默认恒不贴阶段**
     * ⇒ ⇒ 想要官方那套分档 ⇒ 必须**显式**注入带 [RingSleepScalarDirection.HIGHER_IS_DEEPER] 的分类器。
     */
    private val classifier: RingSleepStageClassifier = RingSleepStageClassifier.DEFAULT,
    /**
     * 时区偏移（**分钟**，东八区 = `480`）—— ⚠⚠ **必填**。
     *
     * ⚠⚠ **为什么不给默认值**（红线：时区一律必填注入）：
     * - 归属日（那一夜算哪一天）**完全取决于**时区偏移 ⇒ ⇒ 兜底一个「默认偏移」
     *   ⇒ 等于把「归属日算错」这件事**藏起来**（用户看到的是错的日期，且没人知道为什么）；
     * - ⚠ **尤其不许**退化成「UTC」或「读系统默认时区」⇒ ⇒ 系统默认时区会随机器 /
     *   跑批时刻变 ⇒ ⇒ 单测会飘、真机跨时区会飘。
     * ⇒ ⇒ **必须由调用方显式给**（真机上给手机当前的本地偏移；单测里给固定值）。
     */
    private val tzOffsetMinutes: Int,
) {

    /**
     * 把若干帧累加成**一夜一夜**（**主入口**）—— 按「**时间连通分量**」分夜。
     *
     * ## ⭐ 为什么分夜与表侧**用同一个函数**
     *
     * - ⚠ 两个来源的「同一夜」要能被读侧融到一起 ⇒ ⇒ 两边的分夜判据**必须逐字一致**
     *   ⇒ ⇒ 这里直接用 `SleepNights.groupByConnectedComponent`（**表侧也用它**）
     *   ⇒ ⇒ **不会**出现「表侧按日期、戒指侧按分量」这种两套口径 ⇒ ⇒ 不会漂移；
     * - ⚠ **判据** = **重叠或相接**（同一分量）；中间**有空档** ⇒ 不同分量
     *   ⇒ ⇒ 缺测一分钟 ⇒ 缺口两侧 = **两夜**（⚠ 缺口**绝不许**被连起来 —— 连起来 = 编数据）。
     *
     * ## ⚠⚠ **不产出空夜**（落库侧的红线）
     *
     * - 没有有效分钟 ⇒ ⇒ **返回空列表**（⚠ 落库口要求 `fallAsleepAtMs` / `wakeUpAtMs`
     *   **非空**、且**没有合法段的夜不落库** ⇒ ⇒ 产出空夜 = 往库里塞**永远读不出来的死行**）。
     *
     * @param frames 逐分钟帧（⚠ **可以乱序 / 可以有缺口** ⇒ 内部会排序并按缺口断开）。
     * @param deviceId 设备稳定 id（写进来源 wire 串；⚠ 可空 ⇒ 那段留空）。
     * @param sourceName 来源显示名快照（可空）。
     * @return 夜列表（⚠ **按分量首段起点升序**；⚠ **没有有效分钟 ⇒ 空列表**）。
     */
    fun accumulateNights(
        frames: List<RingSleepFrame.Sleep>,
        deviceId: String? = null,
        sourceName: String? = null,
    ): List<SleepNight> {
        val sourceId = sourceIdOf(deviceId)
        val minutes = flatten(frames)
        if (minutes.isEmpty()) {
            // ⚠⚠ **不产出空夜**（⚠ 空夜是**永远读不出来的死行** ⇒ 落库侧不落它）
            Timber.i("wearable.jring.sleep nights=0（没有有效分钟）")
            return emptyList()
        }
        val segments = buildSegments(minutes)
        // ⚠⭐ **分夜按「时间连通分量」**（⚠ **与表侧同一个函数** ⇒ ⇒ 两边口径逐字一致）
        val nights = SleepNights.groupByConnectedComponent(
            segments = segments,
            sourceId = sourceId,
            sourceName = sourceName,
            tzOffsetMinutes = tzOffsetMinutes,
        )
        Timber.i(
            "wearable.jring.sleep nights=%d 分段=%d",
            nights.size,
            segments.size,
        )
        return nights
    }

    /**
     * 把若干帧累加成**一夜**（⚠ **单夜视图**：只取**第一个连通分量**）。
     *
     * ## ⚠⚠ **生产侧一律用 [accumulateNights]**
     *
     * - ⚠ 本方法**只返回第一个分量** ⇒ ⇒ 帧序列里有缺口（缺测）时
     *   ⇒ ⇒ **第二个及以后的分量会被丢掉** ⇒ ⇒ **落库口径的坑**；
     * - ⇒ ⇒ 落库 / 展示 / 融合**一律**走 [accumulateNights]（**多夜**）；
     * - ⇒ ⇒ 本方法只留给「只要一个夜的视图」的场合（标定台 / 单测）。
     *
     * @param frames 逐分钟帧（⚠ **可以乱序 / 可以有缺口** ⇒ 内部会排序并按缺口断开）。
     * @param deviceId 设备稳定 id（写进来源 wire 串；⚠ 可空 ⇒ 那段留空）。
     * @param sourceName 来源显示名快照（可空）。
     * @param fallbackLocalDate **没有有效分钟**时的归属日（哨兵，见 [EMPTY_LOCAL_DATE]）。
     * @return 一夜（⚠ **空输入 ⇒ 空夜**：入睡 / 醒来为 null、总时长 0）。
     */
    fun accumulate(
        frames: List<RingSleepFrame.Sleep>,
        deviceId: String? = null,
        sourceName: String? = null,
        fallbackLocalDate: LocalDate = EMPTY_LOCAL_DATE,
    ): SleepNight {
        val night = accumulateNights(frames, deviceId = deviceId, sourceName = sourceName).firstOrNull()
        if (night != null) return night
        Timber.i(
            "wearable.jring.sleep night day=%s 空夜（没有有效分钟）分段=0 总时长=0",
            fallbackLocalDate,
        )
        return SleepNight.of(
            localDate = fallbackLocalDate,
            segments = emptyList(),
            sourceId = sourceIdOf(deviceId),
            sourceName = sourceName,
        )
    }

    /**
     * 帧 → **逐分钟序列**（**内部**）。
     *
     * - 每个帧内的第 `i` 个值 ⇒ 时刻 = `帧头 epoch 秒 + i × 60`（【实证】官方 SDK 同款推进）；
     * - ⚠ **去重**：**同一时刻**只留第一条（防御：设备重推 / 调用方重复喂同一帧 ⇒ 别算两遍）；
     * - ⚠ **排序**：按时刻升序（调用方乱序喂也能拼对）。
     */
    private fun flatten(frames: List<RingSleepFrame.Sleep>): List<Minute> {
        val flattened = ArrayList<Minute>(frames.size * RingSleepFrameParser.MINUTES_PER_FRAME)
        frames.forEach { frame ->
            frame.minuteValues.forEachIndexed { index, value ->
                flattened.add(Minute(epochSeconds = frame.epochSecondsAt(index), value = value))
            }
        }
        if (flattened.isEmpty()) return emptyList()
        val ordered = flattened.sortedBy { it.epochSeconds }
        val deduped = ArrayList<Minute>(ordered.size)
        ordered.forEach { minute ->
            val last = deduped.lastOrNull()
            if (last == null || minute.epochSeconds > last.epochSeconds) deduped.add(minute)
        }
        return deduped
    }

    /**
     * 逐分钟序列 → **分段**（**内部**）。
     *
     * ⚠ **切段的两个条件**（任一满足就断开）：
     *
     * 1. **分钟不连续**（`当前分钟 != 上一分钟 + 60`）⇒ **缺口** ⇒ 断开；
     * 2. **值不同** ⇒ 断开。
     */
    private fun buildSegments(minutes: List<Minute>): List<SleepSegment> {
        val segments = ArrayList<SleepSegment>()
        var segmentStartMs: Long? = null
        var segmentEndMs: Long = 0L
        var segmentValue: Int? = null
        var previousEpochSeconds: Long? = null

        minutes.forEach { minute ->
            val startMs = minute.epochSeconds * MILLIS_PER_SECOND
            val endMs = startMs + MILLIS_PER_MINUTE
            val currentValue = segmentValue
            val isContiguous = previousEpochSeconds != null &&
                minute.epochSeconds == previousEpochSeconds + SECONDS_PER_MINUTE
            if (segmentStartMs == null) {
                segmentStartMs = startMs
                segmentEndMs = endMs
                segmentValue = minute.value
            } else if (isContiguous && currentValue == minute.value) {
                segmentEndMs = endMs
            } else {
                // ⚠ 断开（缺口 **或** 值不同）⇒ 收掉上一段
                segments.add(
                    SleepSegment(
                        startMs = segmentStartMs,
                        endMs = segmentEndMs,
                        stage = classifier.classify(currentValue ?: UNKNOWN_VALUE),
                    ),
                )
                segmentStartMs = startMs
                segmentEndMs = endMs
                segmentValue = minute.value
            }
            previousEpochSeconds = minute.epochSeconds
        }

        val lastStartMs = segmentStartMs
        val lastValue = segmentValue
        if (lastStartMs != null) {
            segments.add(
                SleepSegment(
                    startMs = lastStartMs,
                    endMs = segmentEndMs,
                    stage = classifier.classify(lastValue ?: UNKNOWN_VALUE),
                ),
            )
        }
        return segments
    }

    /** 一个「分钟」：**时刻 + 值**（**内部**）。 */
    private data class Minute(val epochSeconds: Long, val value: Int)

    companion object {

        /** 睡眠的**来源 wire 串**（`KIND|vendorId|deviceId|channel`）。 */
        fun sourceIdOf(deviceId: String?): String = DataSourceId(
            kind = SourceKind.WEARABLE,
            vendorId = JringHealthDriver.VENDOR_ID,
            deviceId = deviceId,
            channel = MetricClass.SLEEP.deviceChannel,
        ).wire

        /** 时区偏移的**合法范围（分钟）** —— 固定偏移只允许 ±18 小时（⚠ 越界由 `SleepNights` 夹到边界）。 */
        const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60

        // ⚠⚠ **刻意没有「默认时区偏移」**：时区一律必填注入（红线）⇒ ⇒ 不提供 UTC 兜底。

        /**
         * **空夜的归属日哨兵**（1970-01-01）。
         *
         * ⚠ **为什么需要它**：没有有效分钟 ⇒ **没有归属日**可言，但 [SleepNight.localDate]
         * 不能为空 ⇒ ⇒ 用一个**一眼可辨的哨兵**（而不是偷偷用「今天」—— 那会让落库数据飘）。
         * ⇒ ⇒ 调用方知道那天是哪天时，用 `accumulate(..., fallbackLocalDate = …)` 覆盖。
         */
        val EMPTY_LOCAL_DATE: LocalDate = LocalDate.ofEpochDay(0)

        /** 一分钟 = 60 秒。 */
        const val SECONDS_PER_MINUTE: Long = 60L

        /** 一秒 = 1000 毫秒。 */
        const val MILLIS_PER_SECOND: Long = 1000L

        /** 一分钟 = 60000 毫秒。 */
        const val MILLIS_PER_MINUTE: Long = 60_000L

        /** 「值未知」的占位（防御用；⚠ 正常路径不会走到 ⇒ 分类器会返回 null）。 */
        private const val UNKNOWN_VALUE: Int = -1
    }
}
