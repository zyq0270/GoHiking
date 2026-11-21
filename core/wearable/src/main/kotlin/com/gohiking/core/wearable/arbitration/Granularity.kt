package com.gohiking.core.wearable.arbitration

/**
 * **输出颗粒度**（PRD v1.43 §6.11.3.1 / DEV §9.3 **D-115**）—— 仲裁出口上的**时间窗口**大小。
 *
 * ## 它管什么
 *
 * 颗粒度决定「**一个值代表多长时间**」⇒ 同时决定**界面显示什么**与**落库存什么**
 * ⇒ ⚠ **展示与落库消费的是同一个出口**（界面层**不做**二次加工 —— D-37「一份口径」的延续）。
 *
 * ## 为什么只有两档
 *
 * 所有者 2026-11-19 选定：**1 分钟 / 30 分钟**。
 * - **1 分钟** ⇒ 运动场景的缺省（实时性优先，窗口要细）；
 * - **30 分钟** ⇒ 日常场景的缺省（长期留存，窗口要粗、库体积小）。
 *
 * ⚠ **不做「保留原始」档** —— 落库**只存聚合行**（`F-WEAR-42`）⇒ 原始样本不落库
 * ⇒ 「原始」这一档**无处可取** ⇒ 给了也是假选项。
 */
enum class Granularity(val windowMs: Long) {

    /** **1 分钟**（60 000 ms）—— 运动场景缺省。 */
    ONE_MINUTE(60_000L),

    /** **30 分钟**（1 800 000 ms）—— 日常场景缺省。 */
    THIRTY_MINUTES(1_800_000L),
    ;

    /** 该窗口的**起点**（**墙钟对齐**）：`floor(时刻 / 窗口) × 窗口`。 */
    fun windowStartOf(timestampMs: Long): Long =
        Math.floorDiv(timestampMs, windowMs) * windowMs
}

/**
 * **场景套**（PRD `F-WEAR-41`）—— 两套颗粒度，**各自可改**、互不影响。
 *
 * ⚠ **切换场景不重算历史** —— 颗粒度**只对新采集的数据生效**
 * （已落库的是聚合结果，拆不回原始）。
 */
enum class GranularityScenario {

    /**
     * **运动**（记录进行中）—— 实时性优先 ⇒ 缺省**小窗口**。
     */
    SPORT,

    /**
     * **日常**（常态采集，不在记录中）—— 长期留存 ⇒ 缺省**大窗口**。
     */
    AMBIENT,
}

/**
 * **窗口内怎么聚合**（PRD `F-WEAR-40`）。
 *
 * ⚠ **按数据类区分** —— 不同的量在窗口内的「代表值」算法不同：
 * 率值可以取均值，可累加量必须取**增量**，瞬时量只能取最后一个。
 */
enum class AggregationMode {

    /**
     * **均值**（率值类：心率 / 血氧 / 体温 / 压力 / 气压 / 海拔 / 配速 / 速度）。
     *
     * ⚠ 这是**同一个源内部**按时间窗口取均值（降采样），
     * **不是**跨源平均 —— 跨源平均是 `F-WEAR-27` 明令禁止的伪数据。
     */
    MEAN,

    /**
     * **增量之和**（可累加类：步数 / 爬升）。
     *
     * ⚠ **不是**把窗口内的值直接相加（那是累计值 ⇒ 曲线一路爬升），
     * 也不是「取最后一个累计值」（那不是增量）⇒ 取的是**相邻两点的差之和**。
     */
    SUM_DELTA,

    /**
     * **最后一个**（设备属性类：电量 / 设备信息）—— 设备状态是**瞬时量**，
     * 取窗口内最后一次上报的值（不是平均 —— 平均一个电量没有意义）。
     */
    LATEST,

    /**
     * **不聚合**（睡眠）—— 睡眠是「一段」而非连续流
     * ⇒ 按时间窗口切它没有意义 ⇒ 样本**原样透传**。
     *
     * ⚠ 睡眠**不进数值仲裁**（走区间仲裁 `domain.mergeSleepNights`）⇒ 这里只是
     *   「窗口聚合器遇到睡眠时**不切窗口**」的兜底语义（睡眠的窗口化由区间仲裁负责）。
     */
    NONE,
}

/**
 * 该数据类在窗口内的**聚合方式**（PRD `F-WEAR-40` 的语义表）。
 *
 * ⚠ **可累加量（步数 / 爬升）必须走 [AggregationMode.SUM_DELTA]** ——
 * 它们报的是**累计值** ⇒ 直接取均值会得到「平均值随时间变大」的荒谬曲线，
 * 直接取最后一个又拿不到「这一段走了多少」。
 */
val MetricClass.aggregationMode: AggregationMode
    get() = when (this) {
        // 率值类：窗口内取均值（并保留最高 / 最低作副信息）
        MetricClass.HEART_RATE,
        MetricClass.SPO2,
        MetricClass.TEMPERATURE,
        MetricClass.STRESS,
        // ⚠ 血压也是**生理量**（低频按需测量）⇒ 与其余生理量**同口径**：窗口内取均值
        //   （⚠ 本轮血压**不落库** ⇒ 这条分支目前只是**语义兜底**，等真机产出后直接生效）
        MetricClass.BLOOD_PRESSURE,
        MetricClass.PRESSURE,
        MetricClass.ALTITUDE,
        MetricClass.PACE,
        MetricClass.SPEED,
        -> AggregationMode.MEAN

        // 可累加量：窗口内取**增量之和**
        MetricClass.STEPS,
        MetricClass.ASCENT,
        // ⚠ 活动距离 / 活动卡路里同样是**累计量**（源报累计值）⇒ 窗口值必须是**增量之和**
        //   （否则曲线一路爬升 ⇒ 看不出「这一段走了多远」）
        MetricClass.DISTANCE,
        MetricClass.CALORIES,
        -> AggregationMode.SUM_DELTA

        // 设备属性：瞬时量 ⇒ 取窗口内最后一个
        MetricClass.BATTERY,
        MetricClass.DEVICE_INFO,
        -> AggregationMode.LATEST

        // 睡眠：一段而非连续流 ⇒ 不聚合
        MetricClass.SLEEP,
        -> AggregationMode.NONE
    }

/**
 * 该数据类在某个场景下的**缺省颗粒度**。
 *
 * ## 缺省表（为什么这么分）
 *
 * - **共享量**（心率 / 血氧 / 步数 / 气压 / 海拔 / 配速 / 速度 …）
 *   ⇒ 运动 **1 分钟** / 日常 **30 分钟**（所有者 2026-11-19 指示：
 *   「运动（实时，颗粒度小）或日常（颗粒度大）」）；
 * - **慢变量**（电量 / 设备信息）⇒ 两套都 **1 分钟**
 *   —— 它们本来就是慢变量，窗口粗不粗都无所谓，而细窗口**不增加存储成本**
 *   （一天也才几百行）；
 * - **睡眠** ⇒ 两套都 **1 分钟**（它不聚合，窗口大小实际不参与计算）。
 */
fun MetricClass.defaultGranularityOf(scenario: GranularityScenario): Granularity =
    when (this) {
        MetricClass.BATTERY,
        MetricClass.DEVICE_INFO,
        MetricClass.SLEEP,
        -> Granularity.ONE_MINUTE

        else -> when (scenario) {
            GranularityScenario.SPORT -> Granularity.ONE_MINUTE
            GranularityScenario.AMBIENT -> Granularity.THIRTY_MINUTES
        }
    }

/**
 * **颗粒度设置**（每项指标 × 每场景，可覆盖缺省）。
 *
 * ⚠ **缺省永远有值** —— 没有「未设置」态 ⇒ 界面永远显示一个具体档位，
 * 不会因为「没配过」而空着（空着反而让用户以为功能坏了）。
 *
 * ⚠ **可恢复缺省**（[reset] / [resetAll]）—— 界面上的「恢复缺省」按钮要用。
 *
 * @property overrides 覆盖表：指标 → 场景 → 颗粒度。**没覆盖的用缺省**。
 */
data class GranularitySettings(
    private val overrides: Map<MetricClass, Map<GranularityScenario, Granularity>> = emptyMap(),
) {

    /** 某指标在某场景下的**生效颗粒度**（没覆盖 ⇒ 缺省）。 */
    fun granularityOf(metric: MetricClass, scenario: GranularityScenario): Granularity =
        overrides[metric]?.get(scenario) ?: metric.defaultGranularityOf(scenario)

    /** 该项是否被**用户覆盖过**（界面用它显示「已改」标记 / 「恢复缺省」是否可点）。 */
    fun isOverridden(metric: MetricClass, scenario: GranularityScenario): Boolean =
        overrides[metric]?.containsKey(scenario) == true

    /** 覆盖一项（界面下拉选择 ⇒ 调它）。 */
    fun withOverride(
        metric: MetricClass,
        scenario: GranularityScenario,
        granularity: Granularity,
    ): GranularitySettings {
        val next = overrides.toMutableMap()
        val perMetric = next[metric].orEmpty().toMutableMap()
        perMetric[scenario] = granularity
        next[metric] = perMetric
        return copy(overrides = next)
    }

    /** 恢复某一项的**缺省**（去掉这一项的覆盖）。 */
    fun reset(metric: MetricClass, scenario: GranularityScenario): GranularitySettings {
        val perMetric = overrides[metric] ?: return this
        val nextMetric = perMetric.toMutableMap()
        nextMetric.remove(scenario)
        val next = overrides.toMutableMap()
        if (nextMetric.isEmpty()) next.remove(metric) else next[metric] = nextMetric
        return copy(overrides = next)
    }

    /** 全部恢复缺省。 */
    fun resetAll(): GranularitySettings = GranularitySettings()

    companion object {
        /**
         * 由「**已解析的颗粒度表**」构造（某场景下每项指标一个值）。
         *
         * ⚠ **只收录与缺省不同的档位** ⇒ [isOverridden] 仍然表示「值偏离了缺省」；
         *   「用户到底改过没有」以 [EffectiveArbitrationConfig.isOverridden] 为准
         *   （用户把值改回缺省**也算改过** —— 界面上的「已改」标记要如实显示）。
         */
        fun of(
            granularities: Map<MetricClass, Granularity>,
            scenario: GranularityScenario,
        ): GranularitySettings {
            val overrides = granularities
                .filter { (metric, granularity) -> granularity != metric.defaultGranularityOf(scenario) }
                .mapValues { (_, granularity) -> mapOf(scenario to granularity) }
            return GranularitySettings(overrides)
        }
    }
}

/**
 * **一个窗口的聚合结果**（仲裁出口的一行）。
 *
 * @property metric 数据类。
 * @property sourceId 来源的稳定标识（**聚合绝不跨源** ⇒ 必带）。
 * @property windowStartMs 窗口起点（**墙钟对齐**）。
 * @property windowEndMs 窗口终点（= 起点 + 窗口长度）。
 * @property value 聚合值；**null = 该窗口没有可用值**（绝不写 0 冒充，PRD 红线）。
 * @property min 窗口内最低值（仅 `MEAN` 有意义；其它模式为 null）。
 * @property max 窗口内最高值（仅 `MEAN` 有意义；其它模式为 null）。
 * @property sampleCount 窗口内**参与聚合**的样本条数。
 */
data class AggregatedWindow(
    val metric: MetricClass,
    val sourceId: String,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val value: Double?,
    val min: Double?,
    val max: Double?,
    val sampleCount: Int,
)
