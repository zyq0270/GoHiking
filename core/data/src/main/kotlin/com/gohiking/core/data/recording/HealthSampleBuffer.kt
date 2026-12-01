package com.gohiking.core.data.recording

import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.wearable.arbitration.AggregatedWindow
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.GranularitySettings
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.WindowAggregator
import com.gohiking.core.wearable.arbitration.toHealthCapability
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import com.gohiking.core.wearable.session.HealthSamplingPolicy

/**
 * 记录期的**健康样本窗口缓冲**（可穿戴健康设备落到「运动记录」；DEV §9.3 D-83 /
 * docs/WEARABLE-HEALTH-DEVICE.md §8.1 / §8.3）。
 *
 * ## 为什么需要它（不是"绕一圈"）
 *
 * 记录进行中 **trip 行还不存在** —— [RecordingSession.save] 是**停止时**才 `insert(trip)`；
 * 而 `health_sample` 的外键指向 `trip(id)`（ON DELETE CASCADE）⇒ 记录期直接写这张表必然
 * `FOREIGN KEY constraint failed`（Room 会自动开 `PRAGMA foreign_keys`）。
 * 所以：**记录期只进内存缓冲，停止后随 trip 同事务批量落库**（D-83 的落库时机）。
 *
 * ## ⭐ 它的职责 = **按窗口聚合**（不是「每 10 秒留一条」）
 *
 * 审查修复：STD-6-01 / SPC-6-01。
 *
 * PRD `F-WEAR-42`（所有者裁定）：**落库只存聚合行** —— 每行 = **一个窗口的聚合结果**
 * （指标 + 聚合值 + 来源 + **窗口起止**）⇒ ⚠ **原始样本只作仲裁输入、不落库**；
 * 同条 ② 进一步写明：「现有的『10 秒降采样缓冲』（`HealthSampleBuffer`）**职责改为
 * 『按窗口聚合』**，不再是『每 10 秒留一条』」。
 *
 * ⇒ 本类**不再**产出「窗口列为 NULL 的原始行」：
 * - 收进来的样本**立刻**喂给 [WindowAggregator]（`:core:wearable` 的**唯一**窗口聚合实现）
 *   ⇒ 窗口对齐 = `floor(时刻 / 窗口) × 窗口`（**墙钟对齐**）；
 * - 窗口**定稿**（来了更晚窗口的样本）⇒ 产出一行**窗口行**（窗口五列齐全）；
 * - 停止记录时 [toEntities] 把**进行中**的窗口一并定稿 ⇒ 最后一段数据也不丢。
 *
 * ## ⚠ 口径与 `core:wearable` 的 [WindowAggregator] **完全一致**（不另造一套）
 *
 * - **先选源、再聚合**：聚合**绝不跨源**（PRD `F-WEAR-27`）⇒ 聚合桶 = (指标 × 来源)；
 * - **窗口内怎么聚合**按数据类分（PRD `F-WEAR-40`）：率值类取**均值**（并保留最高 / 最低）、
 *   可累加类（步数）取**增量之和**、`SUM_DELTA` 的基线**跨窗口延续**；
 * - **窗口大小 = 「运动套」的生效输出颗粒度**（PRD `F-WEAR-41` ①）⇒ 由构造参数 [settings] 给出。
 *
 * ## 口径
 *
 * - **只收健康指标**（白名单，见 [PERSISTABLE_CAPABILITIES]）：心率 / 血氧 / 体温 / 压力 / 步数。
 *   电量、型号等**设备状态**不落库（记录页的设备卡片实时显示即可，F-WEAR-09）——
 *   健康样本表的语义收敛为「健康指标」，否则导出的 health 段会出现用户看不到、也不解释的行。
 * - ⚠⚠ **睡眠不在白名单里**（红线）：睡眠走**独立通道**（`sleep_night` / `sleep_segment` 两表
 *   + `SleepRepository`）⇒ ⇒ `health_sample` 的形状是「能力 + 窗口 + 标量值」，
 *   **装不下「一夜多段」**（睡眠一夜多段、每段各有区间）⇒ ⇒ 睡眠样本一律不落这张表。
 * - **值不可信不收**：null = 设备没上报（≠ 值是 0，WEARABLE §2 教训 6）、NaN / ±Inf 一律不收；
 * - **两个钟各司其职**（关键）：
 *   - **落库时间戳用设备时间轴**（`measuredAtMs`，无设备时钟时退回 `receivedAtMs`）——
 *     设备时间轴用于**展示与排序**（§6.1 时钟同步）；
 *   - **窗口对齐也用设备时间轴**（同一口径 ⇒ 窗口边界与那一行代表的时间段一致）；
 * - ⭐ **每条样本带数据来源**（PRD F-WEAR-25）：同一个量（心率 / 血氧…）可能同时来自
 *   手机传感器链和某台设备 ⇒ 缓冲里必须把 `sourceId` / `sourceName` **一起带下来**，
 *   否则落库后无法按来源分组统计（多源并存时汇总会**混算** ⇒ 伪数据）。
 *
 * 纯逻辑（不依赖 Android）⇒ 可 JVM 单测。
 *
 * @param settings **运动套**的生效颗粒度设置（PRD `F-WEAR-41` ①：记录进行中用「运动」套）。
 *   缺省 = 该场景的缺省表（共享量 1 分钟）。
 */
class HealthSampleBuffer(
    settings: GranularitySettings = GranularitySettings(),
) {

    /**
     * **窗口聚合器**（`:core:wearable` 的唯一实现 ⇒ 记录期与常态链**同一套**窗口口径）。
     *
     * ⚠ 场景固定 = [GranularityScenario.SPORT]（记录进行中 ⇒ 运动套）。
     */
    private val aggregator = WindowAggregator(settings, GranularityScenario.SPORT)

    /** **已定稿**的窗口（来了更晚窗口的样本时产出；⇒ 这些行就是要落库的窗口行）。 */
    private val finalizedWindows = mutableListOf<AggregatedWindow>()

    /** 各窗口的**来源显示名快照**（key = 指标 × 来源 × 窗口起点）。 */
    private val windowSourceNames = mutableMapOf<WindowKey, String?>()

    /**
     * 缓冲锁：采集协程（后台线程写）与保存协程（IO 线程读）可能并发 ⇒ 统一在这里串行化。
     * 用对象锁而非 Mutex —— [offer] 不是 suspend 函数，无法挂起等待。
     */
    private val lock = Any()

    /**
     * 收一条样本（**只作聚合输入** ⇒ 原始行不落库；PRD `F-WEAR-42`）。
     *
     * @param capability 能力；**不在白名单**（电量 / 设备信息 / 未知）⇒ 不收。
     * @param value 数值；null（设备没上报）或非有限 ⇒ 不收。
     * @param measuredAtMs 设备侧时间（已同步）；null = 设备无时钟 ⇒ 落库时间戳用 [receivedAtMs]。
     * @param receivedAtMs 手机侧接收时间；设备无时钟时**同时**用作落库时间戳。
     * @param sourceId 数据来源的**稳定标识**（PRD F-WEAR-25）；缺省 = "unknown"（无来源）。
     * @param sourceName 来源显示名的**快照**（可空）：解绑 / 改名不影响已写入的样本（F-WEAR-19）。
     * @return 是否真的收了（能力不在白名单 / 值不可信 / **迟到样本被丢弃**时返回 false）。
     */
    fun offer(
        capability: HealthCapability,
        value: Double?,
        measuredAtMs: Long?,
        receivedAtMs: Long,
        sourceId: String = UNKNOWN_SOURCE_ID,
        sourceName: String? = null,
    ): Boolean {
        // 白名单（唯一一处定义）：只有心率 / 血氧是「运动指标」⇒ 落库。
        // 电量 / 设备信息是**设备状态**（记录页实时显示即可，F-WEAR-09），UNKNOWN 无可解释口径 ⇒ 都不收。
        if (capability !in PERSISTABLE_CAPABILITIES) return false
        // 值不可信不进库：null = 设备没上报（≠ 0）、NaN / ±Inf 都是噪声（WEARABLE §8.3）
        if (!HealthSamplingPolicy.isPersistable(value)) return false
        // isPersistable 已保证非 null 且有限；Kotlin 不跨函数 smart cast，这里显式取值
        val v = value ?: return false
        // 能力 → 数据类（**唯一映射**）：窗口聚合按数据类决定聚合语义与颗粒度
        val metric = capability.toMetricClass() ?: return false
        // 落库时间戳 = 设备时间轴（设备无时钟时退回手机接收时间）
        val timestamp = measuredAtMs ?: receivedAtMs
        // 来源标识不能为空串（空串会被误当成「某个匿名来源」）⇒ 空白一律归一成 "unknown"
        val source = sourceId.takeIf { it.isNotBlank() } ?: UNKNOWN_SOURCE_ID
        // 审查修复：STD-6-01 / SPC-6-01 —— 显式 `return`（块体函数的隐式返回在
        //   `synchronized` 的 inline lambda 上不可靠 ⇒ 直接写成显式返回，语义不变）。
        return synchronized(lock) {
            // 审查修复：STD-6-01 / SPC-6-01 样本只作**仲裁输入** ⇒ 立刻按窗口聚合，
            //   **不产生「窗口列为 NULL 的原始行」**（PRD F-WEAR-42）。
            val droppedBefore = aggregator.droppedLateSamples
            val finalized = aggregator.accept(
                metric = metric,
                sourceId = source,
                value = v,
                timestampMs = timestamp,
            )
            finalizedWindows += finalized
            // ⚠ **迟到样本**（时刻落在已开过的窗口之前 ⇒ 例如设备时钟回拨）⇒ 聚合器丢弃它
            //   ⇒ 这条**不算收了**（与旧口径「收不进来就返回 false」一致）。
            val accepted = aggregator.droppedLateSamples == droppedBefore
            // ⚠ 来源显示名**按窗口**存快照（换名不影响已写入的行，F-WEAR-19）
            if (accepted) {
                val windowStart = aggregator.granularityOf(metric).windowStartOf(timestamp)
                windowSourceNames[WindowKey(metric, source, windowStart)] = sourceName?.takeIf { it.isNotBlank() }
            }
            accepted
        }
    }

    /**
     * 导出成可落库的**窗口行**（[HealthSampleEntity]）。
     *
     * ⚠⚠ **每一行都是「一个窗口的聚合结果」**（PRD `F-WEAR-42`）：窗口五列齐全
     *   （`windowStartMs` / `windowEndMs` / `minValue` / `maxValue` / `sampleCount`）。
     * ⚠ **进行中的窗口也在这里定稿** ⇒ 停止记录时最后一段数据**不丢**
     *   （窗口还没结束 ⇒ 但记录已经结束 ⇒ 它就是最后一段的真实聚合结果）。
     *
     * @param tripId 归属行程 id（外键指向 `trip(id)` ⇒ 必须先有 trip 行）；
     *   **null = 常态采集样本**（不挂行程；PRD `F-WEAR-35`「采到就存」）——
     *   可空列**不参与外键检查** ⇒ 删行程不会动到它。
     * @return 按时间戳（= 窗口起点）升序的窗口行列表；缓冲为空时返回空列表。
     */
    fun toEntities(tripId: String?): List<HealthSampleEntity> =
        drainedWindows().mapNotNull { it.toEntity(tripId) }.sortedBy { it.timestamp }

    /**
     * **取走**缓冲里的全部已定稿窗口（**不做实体转换**）。
     *
     * ⚠⚠ 第三轮审阅修复（N-DATA-01）：实体转换必须由调用方在**事务之外**做 ——
     *   转换在事务内进行时，事务回滚会把「已取走」的窗口行**留在缓冲外**，
     *   重试时缓冲为空 ⇒ 整场健康数据静默丢弃。
     *   ⇒ 本方法只负责「取走」，实体化交给调用方；失败时调用方用 [restoreWindows] 回灌。
     */
    fun drainedWindows(): List<AggregatedWindow> = synchronized(lock) {
        // ⚠⚠ 审查修复：**必须取走**（drain）而不是只读。
        //   原实现用 `aggregator.finalizeAll()`（纯读、窗口不移除）+ 不清 `finalizedWindows`
        //   ⇒ `toEntities()` 第二次调用（「保存失败 → 重试」这条 UI 路径）会产出**同一批行**，
        //     正确性只能靠数据库唯一索引兜底。现在「取一次 = 定稿一次」。
        val drained = finalizedWindows + aggregator.drainFinalized()
        finalizedWindows.clear()
        drained
    }

    /**
     * **回灌**一批实体对应的窗口（第三轮审阅 N-DATA-01：保存失败时把取走的窗口还回去）。
     *
     * ⚠ 只在调用方确认「这批实体**没有**写入数据库」时调用（事务回滚 / 写入失败）；
     *   绝不能对「已提交」的批次回灌（会重复落库）。
     * ⚠ 回灌**按时间升序插到队头**（`addAll(0, …)`）—— 与 [drainedWindows] 的排序口径一致，
     *   保证重试时 `toEntities()` 的输出顺序不变。
     */
    fun restoreWindows(entities: List<HealthSampleEntity>) = synchronized(lock) {
        finalizedWindows.addAll(0, entities.mapNotNull { it.toWindow() })
    }

    /** 当前缓冲的**窗口行**条数（已定稿 + 进行中；各指标 × 各来源之和）。 */
    val size: Int get() = synchronized(lock) { finalizedWindows.size + aggregator.currentWindowCount() }

    /**
     * **换输出颗粒度**（用户改了「运动套」的颗粒度 ⇒ 对**新**窗口生效）。
     *
     * ⚠ **不重算历史**：已定稿的窗口行**一律不动**（PRD `F-WEAR-41` ④）；
     * ⚠ 颗粒度变了 ⇒ **进行中**的窗口边界是按旧颗粒度算的 ⇒ **丢弃**
     *   （它还没落库，丢了不丢历史）—— 这是 [WindowAggregator.applySettings] 的既定口径。
     */
    fun applySettings(newSettings: GranularitySettings) = synchronized(lock) {
        aggregator.applySettings(newSettings)
    }

    /**
     * 累计被丢弃的**迟到样本**数（诊断用）。
     *
     * ⚠ 迟到样本 = 时刻落在**已经开过的窗口之前** ⇒ 聚合器丢弃它（不混进当前窗口）。
     * ⚠ 这个计数必须被露出来 —— 静默丢 = 数据看起来完整、其实是假的。
     */
    val droppedLateSamples: Int get() = aggregator.droppedLateSamples

    /**
     * 累计**计数器回退**次数（`SUM_DELTA` 指标的上报值小于上一次 ⇒ 视为计数器重置）。
     *
     * ⚠ 回退时聚合器**不计增量、绝不写负数**（否则窗口行会出现「−490 步」这类伪数据）；
     *   这个计数让「这段本来就没走」与「设备把累计值清零了」可以被区分。
     */
    val counterResets: Int get() = aggregator.counterResets

    /** 清空缓冲（逐场重建 / 保存成功 / 丢弃时调用） */
    fun clear() {
        synchronized(lock) {
            finalizedWindows.clear()
            windowSourceNames.clear()
            // ⚠ 基线也要清：跨场继承基线 ⇒ 上一场最后一个累计值会让本场第一段增量算错
            aggregator.reset()
        }
    }

    /**
     * 一个窗口 ⇒ **一行落库记录**。
     *
     * ⚠ **值不可用（null）⇒ 不产出这一行**（**绝不写 0 冒充**，PRD 红线）。
     */
    private fun AggregatedWindow.toEntity(tripId: String?): HealthSampleEntity? {
        val windowValue = value ?: return null
        val capability = metric.toHealthCapability() ?: return null
        return HealthSampleEntity(
            id = 0, // 自增主键由 Room 生成
            tripId = tripId,
            capability = capability.wire(), // 枚举即协议：落库存 wire 值
            // ⚠ **时间戳 = 窗口起点**（窗口内的值代表整段 ⇒ 与常态链 / 按天分组同一口径）
            timestamp = windowStartMs,
            value = windowValue,
            // ⭐ 数据来源随样本一起落库（PRD F-WEAR-25）：多源并存时才能按来源分组统计
            sourceId = sourceId,
            sourceName = windowSourceNames[WindowKey(metric, sourceId, windowStartMs)],
            // ⚠⚠ **窗口五列齐全**（这就是「只存聚合行」的形状；PRD F-WEAR-42）
            windowStartMs = windowStartMs,
            windowEndMs = windowEndMs,
            // ⚠ 最高 / 最低**只对均值窗口有意义**（其它口径为 null —— 不是缺测）
            minValue = min,
            maxValue = max,
            sampleCount = sampleCount,
        )
    }

    /** 实体 ⇒ 窗口行的逆转换（仅用于 [restoreWindows] 的失败回灌）。 */
    private fun HealthSampleEntity.toWindow(): AggregatedWindow? {
        // ⚠ 老原始行（窗口列为 NULL）不在回灌范围 —— 它本来就不该出现在这条路径上
        val windowStart = windowStartMs ?: return null
        // ⚠ 第三轮审阅（N-DATA-01）：wire 串解码（`toEntity` 的逆转换）；
        //   认不出的能力（UNKNOWN）不出现在回灌范围
        val metric = HealthCapability.fromWire(capability).toMetricClass() ?: return null
        return AggregatedWindow(
            metric = metric,
            sourceId = sourceId,
            windowStartMs = timestamp,
            windowEndMs = windowStart,
            value = value,
            min = minValue,
            max = maxValue,
            sampleCount = sampleCount ?: 0,
        )
    }

    /** 窗口行的键（指标 × 来源 × 窗口起点）—— 用来挂该窗口的来源显示名快照。 */
    private data class WindowKey(
        val metric: MetricClass,
        val sourceId: String,
        val windowStartMs: Long,
    )

    private companion object {
        /**
         * **落库白名单**（唯一一处定义；避免出现第二份口径，D-37）。
         *
         * 进 `health_sample` 的是**健康指标**（PRD `F-WEAR-25` / `F-WEAR-35`「采到就存」）：
         * - [HealthCapability.HEART_RATE] / [HealthCapability.SPO2] / [HealthCapability.TEMPERATURE] /
         *   [HealthCapability.STRESS] / [HealthCapability.STEPS]
         *   —— 记录详情页「健康数据」区块与后续的「健康」板块要展示的就是这些；
         * - ⚠⚠ [HealthCapability.SLEEP] **故意不在这里** —— 睡眠走**独立通道**
         *   （`sleep_night` / `sleep_segment` 两表 + `SleepRepository`）：
         *   `health_sample` 的形状是「能力 + 窗口 + 标量值」，**装不下「一夜多段」**
         *   （睡眠是一夜多段、每段各有自己的区间）⇒ ⇒ 硬塞进来只会退化成「一堆无主的标量」
         *   ⇒ ⇒ **睡眠样本一律不落 `health_sample`**（红线：数据要落在能解释它的那个形状上）；
         * - [HealthCapability.BATTERY] / [HealthCapability.DEVICE_INFO] 是**设备状态**，
         *   不是行程数据 ⇒ **不落库**（电量仍由记录页的设备卡片实时显示，F-WEAR-09）；
         * - [HealthCapability.UNKNOWN]：无可解释口径 ⇒ 不落库。
         *
         * ⚠ 手机侧派生量（气压 / 海拔 / 爬升 / 配速 / 速度）**不在这里**：
         *   它们没有对应的 `HealthCapability`，且各有既有的权威落点（轨迹点 / 行程统计）⇒
         *   不另立第二份口径（D-37）。
         */
        val PERSISTABLE_CAPABILITIES: Set<HealthCapability> = setOf(
            HealthCapability.HEART_RATE,
            HealthCapability.SPO2,
            HealthCapability.TEMPERATURE,
            HealthCapability.STRESS,
            HealthCapability.STEPS,
        )
    }
}
