package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.deviceChannel
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepNights
import com.gohiking.core.wearable.domain.SleepSegment

/**
 * **LuckRing 睡眠载荷 → 一夜一夜**（统一睡眠结构 [SleepNight]）的累加器。
 *
 * ⚠ **纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测。
 *
 * ## ⭐ 口径（三条，全部写死在这里，**别各处另搞一套**）
 *
 * 1. **分段**：由 [LuckRingSleepMapper] 把编解码层的区间翻成领域分段
 *    （**秒 → 毫秒**、**码 4 跳过**、**码 0 保留但阶段缺省**、**非法段丢弃**）；
 * 2. ⚠ **只采信「已闭合」的会话**（详见下方「未闭合会话」一节）；
 * 3. **分夜**：**全仓唯一**的分夜入口 [SleepNights.groupByConnectedComponent]
 *    （⚠ **不自己写分夜逻辑** ⇒ ⇒ 与表侧、戒指侧**逐字同一套判据**）。
 *
 * ## ⭐⭐ 为什么分夜**必须**走 [SleepNights.groupByConnectedComponent]
 *
 * - ⚠⚠ **缺测 / 数据截断** ⇒ ⇒ 缺口两侧就是**两个连通分量** ⇒ ⇒ **两夜**
 *   （⚠ 缺口**绝不许**被连起来 —— 连起来 = 编数据）；
 * - ⚠⚠ **同一个物理夜的不同来源，归属日可能不同**（表侧 23:10 → 07:05 算 11-19；
 *   戒指侧 00:10 → 01:00 算 11-20）⇒ ⇒ 若按「本地日期」分组
 *   ⇒ ⇒ **跨源同夜永远融不到一起** ⇒ ⇒ 「一夜」的不变量破了；
 * - ⇒ ⇒ **判据与表侧逐字一致** ⇒ ⇒ 两个来源的同一夜能被读侧融到一起。
 *
 * ## ⚠⚠ 未闭合会话：**丢掉它的最后一段**（其余段保留）
 *
 * ⚠ [LuckRingSleepSession.closed] = `false` ⇒ 说明**没等到码 4（醒来）** ⇒ **数据被截断**。
 *
 * ⚠⚠ **为什么它的最后一段是假的**：
 * 未闭合会话的 `endSeconds` 取的是**最后一个事件时刻**（不是「真的醒来时刻」）
 * ⇒ ⇒ **最后一段的终点 = 「最后一个事件时刻」** ⇒ ⇒ 把它当成「醒来时刻」= **编了一个没发生过的醒来**
 * ⇒ ⇒ **必须丢弃**（⚠ 其余段**保留** —— 它们的时间覆盖是设备真给过的）。
 *
 * ⚠⚠ **在「原始段」上丢、不是在「过滤后的段」上丢** ⇒ ⇒ 免得「最后一段本来非法（零长）」
 * 时**误伤**前一段（那是把合法数据也丢了）。
 *
 * ## ⚠ 时区偏移**必填注入**（⇒ 单测稳定、归属日不飘）
 *
 * ⚠ **不依赖系统默认时区**（系统默认时区会随机器 / 跑批时刻变 ⇒ 单测会飘）
 * ⇒ ⇒ 偏移由构造参数给（东八区 = `480`）⇒ ⇒ 真机上由调用方给手机当前的本地偏移。
 * ⚠⚠ **不给默认值**（红线：时区一律必填注入）—— 兜底一个「默认偏移 / UTC」
 * ⇒ ⇒ 等于把「归属日算错」藏起来 ⇒ ⇒ 调用方**必须**显式给。
 *
 * ## ⚠⚠ 本类**只**做「LuckRing 载荷 → 一夜一夜」，**不做跨源融合**
 *
 * 融合算法在 [com.gohiking.core.wearable.domain.mergeSleepNights]（领域层）⇒ ⇒ **本类不许**碰别的源。
 */
class LuckRingSleepAccumulator(
    /**
     * 时区偏移（**分钟**，东八区 = `480`）—— ⚠⚠ **必填**。
     *
     * ⚠⚠ **为什么不给默认值**（红线：时区一律必填注入）：
     * - 归属日（那一夜算哪一天）**完全取决于**时区偏移 ⇒ ⇒ 兜底一个「默认偏移」
     *   ⇒ 等于把「归属日算错」这件事**藏起来**；
     * - ⚠ **尤其不许**退化成「UTC」或「读系统默认时区」⇒ ⇒ 系统默认时区会随机器 /
     *   跑批时刻变 ⇒ ⇒ 单测会飘、真机跨时区会飘。
     * ⇒ ⇒ **必须由调用方显式给**（真机上给手机当前的本地偏移；单测里给固定值）。
     */
    private val tzOffsetMinutes: Int,
) {

    /**
     * 把一个睡眠载荷累加成**一夜一夜**（**主入口**）—— 按「**时间连通分量**」分夜。
     *
     * ## ⭐ 为什么分夜与表侧**用同一个函数**
     *
     * - ⚠ 两个来源的「同一夜」要能被读侧融到一起 ⇒ ⇒ 两边的分夜判据**必须逐字一致**
     *   ⇒ ⇒ 这里直接用 [SleepNights.groupByConnectedComponent]（**表侧也用它**）
     *   ⇒ ⇒ **不会**出现「表侧按日期、戒指侧按分量」这种两套口径 ⇒ ⇒ 不会漂移；
     * - ⚠ **判据** = **重叠或相接**（同一分量 ⇒ 一夜）；中间**有空档** ⇒ 不同分量 ⇒ 不同夜
     *   ⇒ ⇒ 缺测 / 截断的两侧 = **两夜**（⚠ 缺口**绝不许**被连起来 —— 连起来 = 编数据）。
     *
     * ## ⚠⚠ **不产出空夜**（落库侧的红线）
     *
     * - 没有合法段 ⇒ ⇒ **返回空列表**（⚠ 落库口要求 `fallAsleepAtMs` / `wakeUpAtMs`
     *   **非空**、且**没有合法段的夜不落库** ⇒ ⇒ 产出空夜 = 往库里塞**永远读不出来的死行**）。
     *
     * @param payload 睡眠载荷（编解码层的解析结果）。
     * @param deviceId 设备稳定 id（写进来源 wire 串；⚠ 可空 ⇒ 那段留空）。
     *   ⚠ **本地 UUID**（⚠ **不含 MAC**）—— 由 `HealthDriverRegistry` 派生、由调用方传入。
     * @param sourceName 来源显示名快照（可空）。
     * @return 夜列表（⚠ **按分量首段起点升序**；⚠ **没有合法段 ⇒ 空列表**）。
     */
    fun accumulateNights(
        payload: LuckRingSleepPayload,
        deviceId: String?,
        sourceName: String? = null,
    ): List<SleepNight> {
        val sourceId = sourceIdOf(deviceId)
        val segments = trustedSegments(payload)
        if (segments.isEmpty()) {
            // ⚠⚠ **不产出空夜**（⚠ 空夜是**永远读不出来的死行** ⇒ 落库侧不落它）
            return emptyList()
        }
        // ⚠⭐ **分夜按「时间连通分量」**（⚠ **全仓唯一入口** ⇒ 与表侧口径逐字一致）
        return SleepNights.groupByConnectedComponent(
            segments = segments,
            sourceId = sourceId,
            sourceName = sourceName,
            tzOffsetMinutes = tzOffsetMinutes,
        )
    }

    /**
     * **只采信「已闭合」会话的分段**（**内部**）。
     *
     * ⚠⚠ **未闭合会话 ⇒ 丢掉它的最后一段**（其余段保留）——
     * 理由见类注释「未闭合会话」一节（**最后一段的终点是假的**）。
     *
     * @param payload 睡眠载荷。
     * @return 领域分段（⚠ **按 `startMs` 升序**）。
     */
    private fun trustedSegments(payload: LuckRingSleepPayload): List<SleepSegment> =
        payload.sessions
            .flatMap { session ->
                // ⚠⚠ **在原始段上丢最后一段** ⇒ 免得「最后一段本来非法」时误伤前一段
                val stages = if (session.closed) session.segments else session.segments.dropLast(1)
                LuckRingSleepMapper.segmentsOfStages(stages)
            }
            .sortedBy { segment -> segment.startMs }

    companion object {

        /**
         * **睡眠的来源 wire 串**（`KIND|vendorId|deviceId|channel`）⇒ 形如
         * `WEARABLE|luckring|<deviceId>|sleep`。
         *
         * ⚠ `vendorId` 取 [LuckRingProtocol.VENDOR_ID]（**唯一出处** ⇒ 驱动层与本层共用同一份
         * ⇒ ⇒ 不会字面量漂移）；`channel` 取 `MetricClass.SLEEP.deviceChannel`（**不写死字符串**）。
         *
         * @param deviceId 设备稳定 id（⚠ 可空 ⇒ 那段留空）。
         */
        fun sourceIdOf(deviceId: String?): String = DataSourceId(
            kind = SourceKind.WEARABLE,
            vendorId = LuckRingProtocol.VENDOR_ID,
            deviceId = deviceId,
            channel = MetricClass.SLEEP.deviceChannel,
        ).wire
    }
}
