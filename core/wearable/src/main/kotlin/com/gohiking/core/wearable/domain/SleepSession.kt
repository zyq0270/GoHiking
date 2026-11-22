package com.gohiking.core.wearable.domain

import java.time.LocalDate

/**
 * **睡眠阶段** —— 统一的四档（深睡 / 浅睡 / 快速眼动 / 清醒）。
 *
 * ## ⚠⚠ 为什么只有这四档
 *
 * 【实证】所有者参考图（2026-11-20）的骨架就是这四种颜色 ⇒ 阶段枚举**照着图定**，
 * 不多不少（加了第五档 ⇒ 图上没法画 ⇒ 就是「多造了一个我们解释不了的东西」）。
 *
 * ## ⚠⚠ 阶段**可以缺省**（红线：不编数据）
 *
 * - **智能戒指**：**有**阶段 ⇒ ⚠ **两代不一样，别混**：
 *   - **旧款 JRing**：**三档**（深睡 / 浅睡 / 清醒）——⚠ **无 REM**
 *     （PRD v1.65 ㉛：「戒指也只有三档（`0x11` 逐分钟值 + 手机侧阈值 `≥80 深 / ≥1 浅 / =0 醒`，
 *     **无 REM**）」；实现见 `driver/jring/sleep/RingSleepStageClassifier`
 *     ⇒ 它**确实不产 REM**）；
 *   - **LuckRing**：**深睡 / 浅睡 / 快速眼动**（固件码 2 / 3 / 5）——⚠ **无清醒**
 *     （码 4 是**会话终点事件**、不是阶段 ⇒ 固件**根本没有「清醒」这一档**）；
 * - **华为表**：**只有区间、没有阶段** ——【实证】阶段判定在官方**闭源 `libCPC.so`**
 *   里（从 PPG + 加速度重算）⇒ ⇒ **我们拿不到**（见 `driver/huawei/sleep/HuaweiSleepState.kt`
 *   的类注释）⇒ ⇒ **绝不许**把「没有阶段」伪装成「有阶段」。
 *
 * ⚠⚠ **口径订正**（审查修复：SPC-3-04）：原注释写「**智能戒指**：**有**阶段（深睡 / 浅睡 / REM / 清醒）」
 *   ⇒ ⇒ 把 **REM 列进了戒指** ⇒ ⇒ 与 PRD v1.65 ㉛ 及 `RingSleepStageClassifier` 的实现**矛盾**
 *   ⇒ ⇒ 现在订正为「戒指 = 三档、**无 REM**」。
 *
 * ⇒ ⇒ **阶段挂在「段」上、且可空**（[SleepSegment.stage]）⇒ ⇒ 「有没有阶段」由**数据**决定，
 * 不靠两套结构、不靠界面猜。
 *
 * ⚠⚠ **REM 不是「所有自有设备都产不出」**（⚠⚠ **旧注释已过时**，2026-11-21 订正）：
 * - ⚠ **表侧自研分期永不产 REM**（红线二 ⇒ 见 `sleep/SleepStageClassifier`）
 *   ⇒ ⇒ **表侧永远不列「快速眼动」**；
 * - ⚠ **LuckRing 产 REM**（【推断】固件码表 ⇒ ⚠ **待真机核对**）⇒ ⇒ **戒指夜会列「快速眼动」**；
 * - ⚠⚠ **旧款 JRing 不产 REM**（【实证】⇒ ⇒ 它的夜**不列**「快速眼动」）。
 * ⇒ ⇒ 「哪一档列不列」由**来源能力**决定（见 `sleep/SleepStageSupport`）⇒ **不是**永久置灰。
 */
enum class SleepStage {
    /** 深睡。 */
    DEEP,

    /** 浅睡。 */
    LIGHT,

    /** 快速眼动（REM）。 */
    REM,

    /** 清醒（睡梦中醒来）。 */
    AWAKE,

    /**
     * ⚠⚠ **「睡眠中（深浅未分）」**（审查修复：**D-148**）。
     *
     * ## ⭐ 为什么需要这一档（而不是直接用「浅睡」）
     *
     * ⚠⚠ **未标定**时我们**只知道「在睡」**（厂商给的睡眠区间 ⇒ 区间内必然在睡）
     *   ⇒ ⇒ 但**深浅分不出来**（分档需要标定后的权重 / 阈值）
     *   ⇒ ⇒ 若把它贴成 [LIGHT]（浅睡）⇒ **那是断言深浅** ⇒ ⇒ **违反「数据不编造」**
     *   ⇒ ⇒ 单开一档，**如实表达「在睡但深浅未知」**。
     *
     * ## ⚠⚠ **谁会产它**
     *
     * - **未标定的自研分期**（华为表侧）⇒ 区间内的每一分钟 ⇒ [ASLEEP]；
     * - ⇒ ⇒ 已标定的设备**照旧**产 [DEEP] / [LIGHT] / [AWAKE]（⚠ 永不产 REM）。
     *
     * ## ⚠⚠ **落库零成本**
     *
     * ⚠ 阶段落库是 **TEXT**（枚举名）⇒ ⇒ 新增这一档**不需要 Room 迁移**
     *   ⇒ ⇒ 老数据照旧读得出来。
     */
    ASLEEP,
}

/**
 * **阶段覆盖度** —— 这一晚的阶段信息**有多少**（三态，⚠ 不是布尔）。
 *
 * ## ⚠⚠ 为什么不是布尔
 *
 * 多源融合后**可能一半有、一半没有**（例如戒指那一段有阶段、华为表那一段没有）
 * ⇒ ⇒ 界面要能说出「**部分时段**没有阶段」⇒ ⇒ 三态。
 */
enum class SleepStageCoverage {
    /** **完全没有**阶段（⚠ 华为表侧就是这一档）。 */
    NONE,

    /** **一部分有、一部分没有**。 */
    PARTIAL,

    /** **全部都有**阶段。 */
    FULL,
}

/**
 * **一段睡眠**（区间 + 阶段（可空））。
 *
 * ## ⭐ 为什么是「毫秒 + 绝对时刻」
 *
 * - **毫秒**：与落库其它健康数据的**时间单位一致**（`health_sample` 用 epoch 毫秒）
 *   ⇒ ⇒ 跨模块换算**零成本**；
 * - **绝对时刻**（不是「相对当天的偏移」）：睡眠**跨本地午夜**（23:10 → 07:05）
 *   ⇒ ⇒ 相对偏移一旦跨天就说不清了 ⇒ ⇒ **存绝对时刻 + 另挂一个归属日**
 *   （[SleepNight.localDate]）。
 *
 * @property startMs 区间开始（epoch 毫秒）。
 * @property endMs 区间结束（epoch 毫秒）。
 * @property stage 该区间的阶段；**null = 没有阶段信息** ⇒ 界面必须走「降级形态」
 *   （⚠ **不许**默认当成「浅睡」——那是在编数据）。
 */
data class SleepSegment(
    val startMs: Long,
    val endMs: Long,
    val stage: SleepStage?,
) {

    /**
     * 这一段的**时长（毫秒）**。
     *
     * ⚠ **可以是负数** —— 那说明这段**非法**（`endMs <= startMs`）⇒ 用 [isValid] 判。
     */
    val durationMs: Long get() = endMs - startMs

    /** 这一段**是否合法**（`endMs > startMs`）。 */
    val isValid: Boolean get() = endMs > startMs
}

/**
 * **一夜睡眠** —— 睡眠的**统一结构**（PRD `F-WEAR-44` ㉔：存储与展示要和「智能戒指」打通）。
 *
 * ## ⭐⭐ 为什么「来源」挂在**夜**这一层（而不是段这一层）
 *
 * - 既有 `health_sample` 的来源是**行级**（每条样本一个来源）；
 * - ⚠ **睡眠的来源是「夜级」** —— 一夜的睡眠是**同一次连续行为**、来自**同一台设备**
 *   ⇒ ⇒ 把来源挂到每一段上 ⇒ 同一个来源被抄 N 遍 ⇒ **没有信息量**；
 * - ⇒ ⇒ **一夜一个来源**（[sourceId] / [sourceName]），段只管「区间 + 阶段」。
 *
 * ## ⭐ 归属口径：**跨本地午夜的分段按「开始时刻」归属到那一天**
 *
 * ⚠ **既有口径**（见 `driver/huawei/sleep/HuaweiSleepDay.kt` 的类注释）：
 * 夜里 23:10 → 第二天 07:05 的那一段 ⇒ **整个算在 11-19 那天**
 * ⇒ ⇒ **本结构沿用它**（D-37「一个口径」）⇒ ⇒ **别改**。
 *
 * @property localDate 这一夜的**归属日**（本地日期）—— ⚠ **按「开始时刻」归属**（见上）。
 * @property fallAsleepAtMs **入睡时刻**（epoch 毫秒）= **各段开始时刻的最小值**；**没有分段 ⇒ null**。
 * @property wakeUpAtMs **醒来时刻**（epoch 毫秒）= **各段结束时刻的最大值**；**没有分段 ⇒ null**。
 *   ⚠⚠ **不是「最后一段的结束」** —— 分段**可能重叠**（多源融合前的原始数据、或脏数据）
 *   ⇒ ⇒ 按开始时刻排序后「最后一段」**不一定是最晚结束的**
 *   ⇒ ⇒ 「醒来」= **这一夜最晚的那一刻** ⇒ ⇒ 只能取**最大值**。
 * @property totalSleepMs **总睡眠时长（毫秒）** = 各段时长之和。
 *   ⚠ **不是首尾跨度**（中间的空档不计时 ⇒ 与既有口径一致）。
 * @property segments 这一夜的分段（**按开始时刻升序**；⚠ 允许**互不重叠**）。
 * @property sourceId ⭐ **数据来源的稳定标识**：口径 = `KIND|vendorId|deviceId|channel`
 *   （与 `HealthSample.sourceId` 同一套 wire 串 ⇒ 落库口径一致）。
 *   ⚠ 睡眠这一格的 channel = `"sleep"`（= `MetricClass.SLEEP.deviceChannel`）。
 * @property sourceName ⭐ **来源显示名的快照**（可空）：写这一夜那一刻的名字
 *   （"HUAWEI WATCH GT 3 Pro"）—— 解绑 / 改名**不影响已落库的夜**（F-WEAR-19）。
 */
data class SleepNight(
    val localDate: LocalDate,
    val fallAsleepAtMs: Long?,
    val wakeUpAtMs: Long?,
    val totalSleepMs: Long,
    val segments: List<SleepSegment>,
    val sourceId: String,
    val sourceName: String?,
) {

    /**
     * 这一夜的**阶段覆盖度**（三态）。
     *
     * ⚠ **界面靠它决定走哪套形态**：全 `NONE` ⇒ 只画区间条（降级形态）；
     * `PARTIAL` ⇒ 有阶段的画彩色、没阶段的画中性色 ⇒ **不许**给没阶段的段编一个颜色。
     */
    val stageCoverage: SleepStageCoverage
        get() {
            if (segments.isEmpty()) return SleepStageCoverage.NONE
            val withStage = segments.count { it.stage != null }
            return when {
                withStage == 0 -> SleepStageCoverage.NONE
                withStage == segments.size -> SleepStageCoverage.FULL
                else -> SleepStageCoverage.PARTIAL
            }
        }

    /**
     * ⚠ **不覆写 `toString`** —— 数据类的默认实现打印的就是上面**这七个字段**。
     *
     * ⚠⚠ **为什么不加「深睡时长 / REM 时长」之类的字段**（红线：不编数据）：
     * 表侧**拿不到阶段** ⇒ 那些数**根本不存在** ⇒ 加了就是编 ⇒ ⇒ **一律不加**。
     */
    companion object {

        /**
         * 由**分段列表**造一夜（**归属日由调用方给**）。
         *
         * ## ⚠ 这里会**丢掉非法段**（`endMs <= startMs`）
         *
         * ⚠ 脏数据（零长 / 负长）不该进结构 ⇒ 造结构时就剔掉 ⇒
         * ⇒ 拿到结构的人**不必**再判一遍（少一个漏判的地方）。
         *
         * @param localDate **归属日**（= 调用方按「开始时刻」算出来的那一天）。
         * @param segments 分段（⚠ **可以乱序** ⇒ 内部按开始时刻排序）。
         * @param sourceId 来源 wire 串。
         * @param sourceName 来源显示名快照（可空）。
         * @return 一夜（⚠ **没有合法段 ⇒ 入睡 / 醒来为 null、总时长为 0**）。
         */
        fun of(
            localDate: LocalDate,
            segments: List<SleepSegment>,
            sourceId: String,
            sourceName: String? = null,
        ): SleepNight {
            val valid = segments.filter { it.isValid }.sortedBy { it.startMs }
            return SleepNight(
                localDate = localDate,
                // ⚠ 入睡 = **各段开始时刻的最小值**（⚠ 排序后第一个 ⇒ 等价）
                fallAsleepAtMs = valid.minOfOrNull { it.startMs },
                // ⚠⚠ 醒来 = **各段结束时刻的最大值**
                //   （⚠ **不是**「最后一段的结束」⇒ 分段重叠时两者不相等 ⇒ 详见 [SleepNight.wakeUpAtMs]）
                wakeUpAtMs = valid.maxOfOrNull { it.endMs },
                totalSleepMs = valid.sumOf { it.durationMs },
                segments = valid,
                sourceId = sourceId,
                sourceName = sourceName,
            )
        }
    }
}
