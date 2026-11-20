package com.gohiking.feature.health

import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import kotlin.math.roundToInt

/**
 * **某一天的指标条目**（健康页「按天切换」的一页；PRD v1.44）。
 *
 * ## 为什么按天而不是只给「最新值」
 *
 * 手表的分钟块一次能拉回 **6 天**（实测 183 块）⇒ 全画在一张图上，
 * **今天的数据会被压成最右边一条细线**（用户反馈「没有今天的数据」）
 * ⇒ ⇒ 页面**按天分页**：每页 = 某天的指标 + 那天的曲线（可左右滑动切换）。
 *
 * ## ⚠⚠ 不看「设备连没连」（PRD `F-WEAR-44` ⑥；所有者裁定 2026-11-19）
 *
 * 「设备没有连接也应该显示已存储的数据，不用等连接完成」⇒
 * **本函数没有连接状态这一入参**（曾经有 `allowValues`：非 `READY` 就不给值）。
 *
 * ⚠ **为什么撤销那条闸门**：它把「**不显示冻结值**」（PRD §9.0.4，针对*实时快照*）
 *   错用到了「**已经落库的读数**」上 ⇒ 设备没连上时整页「无数据」
 *   ⇒ **库里明明有几百行、页面却是空的**（2026-11-19 真机实测：库里 554 行、页面全空）。
 *   ⇒ 库里存着的行**是已经测出来的读数** ⇒ 断链**不会**让它们失效。
 *
 * ⚠ 「不假装是此刻的」由**测量时刻标注**兜住（`HealthScreen` 的 `measuredAtText`）——
 *   用户看到的是「心率 73（测于 13:34）」，而不是假装这就是此刻的值。
 *
 * ## ⚠⚠⚠ 指标行**不再逐项写来源**（所有者 2026-11-19 裁定）
 *
 * 健康页有**页级图例**（颜色 → 来源名）标识数据来源 ⇒ 指标行后面**不再**出现「来源：xxx」
 * ⇒ ⇒ **本函数产出的条目 `source` 恒为 `null`**（⇒ 行上不显示来源行）。
 *
 * ⚠⚠ **为什么逐项来源本来就不准确**：一个指标当天可能有**多个来源**的行
 * （例：步数当天既有手表行、又有融合源 `FUSED|fused||median` 行）
 * ⇒ **一行一个来源名描述不了那张图** ⇒ **图例才是准确的**。
 *
 * ⚠⚠⚠ **「测于 HH:mm」必须保留** —— 那是**测量时刻**（不是来源）
 * ⇒ 用户才知道「心率 73」是**什么时候**测的（按需查询型设备取到的可能是历史读数）
 * ⇒ ⇒ **只清来源、不清 `detail`**。
 *
 * ⚠ **只改健康页这条路径**：[WearMetricRow] 是**共享组件**（记录详情页的健康区块也在用）
 * ⇒ ⇒ **记录详情页保留逐项来源**（那里**没有图例** ⇒ 去掉就丢信息）
 * ⇒ ⇒ **共享组件本身一个字都没改**。
 *
 * @param group 该天的数据（[HealthDayGroup]）。
 * @param display 单位与**测量时刻**文案（⚠ **来源名不再使用** ⇒ 见上面的说明）。
 * @param sleepDurationText 睡眠那一行的**取值**（「8 小时 49 分钟」；⚠ **已本地化**）。
 *   ⚠ null ⇒ 那天没有睡眠 ⇒ 界面显示「无数据」（⚠ 绝不编一个时长出来）。
 * @return 长度 = `MetricClass.entries.size` 的条目表，顺序与 [MetricClass.entries] **完全一致**。
 */
fun buildDayEntries(
    group: HealthDayGroup,
    display: MetricDisplay,
    sleepDurationText: String? = null,
): List<WearMetricEntry> {
    fun lastValue(capability: HealthCapability): Double? =
        group.lastSampleOf(capability)?.value?.takeIf { it.isFinite() }

    /**
     * **活动量的当天合计**（步数 / 活动距离 / 活动卡路里）。
     *
     * ⚠ **只认窗口行**（口径见 [dayTotalOf]）⇒ 原始行（会话累计值）**一律不参与**。
     */
    fun dayTotal(capability: HealthCapability): Double? =
        dayTotalOf(group.samples[capability].orEmpty())

    val heartRate = lastValue(HealthCapability.HEART_RATE)
    val spo2 = lastValue(HealthCapability.SPO2)
    val steps = dayTotal(HealthCapability.STEPS)
    val distance = dayTotal(HealthCapability.DISTANCE)
    val calories = dayTotal(HealthCapability.CALORIES)

    return MetricClass.entries.map { metric ->
        when (metric) {
            MetricClass.HEART_RATE -> WearMetricEntry(
                metric = metric,
                value = heartRate?.let { it.roundToInt().toString() },
                unit = display.heartRateUnit,
                // ⚠⚠⚠ **不写来源**（健康页有**页级图例** ⇒ 逐项来源既冗余、又不准确）
                source = null,
                detail = display.heartRateDetail.takeIf { heartRate != null },
            )
            MetricClass.SPO2 -> WearMetricEntry(
                metric = metric,
                value = spo2?.let { it.roundToInt().toString() },
                unit = display.spo2Unit,
                // ⚠⚠⚠ 同上（不写来源）
                source = null,
                detail = display.spo2Detail.takeIf { spo2 != null },
            )
            MetricClass.STEPS -> WearMetricEntry(
                metric = metric,
                value = steps?.let { it.roundToInt().toString() },
                unit = display.stepsUnit,
                // ⚠⚠⚠ 同上（不写来源）
                source = null,
                detail = display.stepsDetail.takeIf { steps != null },
            )
            MetricClass.DISTANCE -> WearMetricEntry(
                metric = metric,
                value = distance?.let { it.roundToInt().toString() },
                unit = display.distanceUnit,
                // ⚠⚠⚠ 同上（不写来源）
                source = null,
                detail = display.distanceDetail.takeIf { distance != null },
            )
            MetricClass.CALORIES -> WearMetricEntry(
                metric = metric,
                // ⚠ 卡路里**带一位小数**（千卡）—— 整数会把它抹平（1.4 → 1）
                // ⚠ **必须指定 Locale.ROOT** —— 默认 locale 在中文系统下把小数点打成逗号（`1,4`）
                value = calories?.let { String.format(java.util.Locale.ROOT, "%.1f", it) },
                unit = display.caloriesUnit,
                // ⚠⚠⚠ 同上（不写来源）
                source = null,
                detail = display.caloriesDetail.takeIf { calories != null },
            )
            // —— 睡眠：值 = **时长**（「8 小时 49 分钟」）⇒ 与其它指标**完全同构** ——
            // ⚠⚠ **时长文案自带量词**（「8 小时 49 分钟」）⇒ **单位不再另加**
            //   （⚠ 否则会变成「8 小时 49 分钟 小时」）。
            // ⚠⚠ **不写来源**（⚠ 健康页有**页级图例** ⇒ 逐项来源既冗余、又不准确
            //   ⇒ 所有者裁定：健康页指标行**不再逐项显示来源**）。
            // ⚠ **没有那一夜 ⇒ null** ⇒ 界面显示「无数据」（⚠ 绝不编一个时长出来）。
            MetricClass.SLEEP -> WearMetricEntry(
                metric = metric,
                value = sleepDurationText,
                unit = null,
                source = null,
                detail = null,
            )
            // —— 其余项：当前**没有数据来源** ——
            // 设备侧（体温 / 压力 / 设备信息 / 电量）驱动尚未上报；
            // 手机侧（气压 / 海拔 / 爬升 / 配速 / 速度）的权威口径属于**行程**
            // （`TripEntity` / PRD `F-WEAR-33`）⇒ 健康页不是行程页 ⇒ 这里**不给值**。
            else -> WearMetricEntry(metric = metric, value = null, source = null)
        }
    }
}

/**
 * **可累加量（步数 / 活动距离 / 活动卡路里）的当天合计**（纯函数 ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠ 口径：**每个窗口选一行**（PRD `F-WEAR-44` ⑰；所有者 2026-11-19 裁定）
 *
 * - **参与**：**窗口行**（`windowStartMs` / `windowEndMs` 非空）⇒ 它的 `value` 是
 *   **窗口增量**（`SUM_DELTA` 的增量之和）⇒ 当天总量 = 当天所有窗口增量**相加**；
 * - ⚠⚠ **不参与**：**原始行**（窗口列为 NULL）⇒ 它的 `value` 是**会话累计值**
 *   （驱动层把表侧的每分钟增量累加成累计 ⇒ 每一行都在往上爬）
 *   ⇒ 把两者一起求和 = 「**累计值之和**」⇒ **完全错**
 *   （所有者真机反馈：「数值不对，像是把整库数据算进来了」）；
 * - ⚠⚠⚠ **每个窗口只留一行**（= [selectedWindowRowsOf]；**最新落库**的那条赢）
 *   ⇒ ⇒ **同一窗口不双倍**；
 *   ⇒ ⇒ ⚠⚠ **换策略之前的旧来源行照常计入**（**不丢**）
 *   ⇒ ⇒ **别再只算「生效来源」**（见下面的裁定）。
 * - ⚠ **一个窗口行都没有 ⇒ `null`**（界面显示「无数据」）
 *   ⇒ **宁可空白，也不显示一个错的数**（绝不把累计值当增量显示）。
 *
 * ## ⚠⚠⚠ 为什么**不再**只算「生效来源」（所有者 2026-11-19 原话裁定）
 *
 * > 「**(a) 保持「取最大」。** 但**为什么会不计入已有数据**？**已经落盘的数据直接读取就行啊**，
 * > **按原来的数据来源画图表就行**，**都可以叫汇总**。」
 *
 * ⇒ 此前本函数只算「**生效来源**」（= 当天**最新一条**窗口行的来源；见 [effectiveSourceIdOf]）
 * ⇒ ⇒ 用户把步数策略从「取中位数」改成「取最大值」后，**当天上午那些手表来源的行被整个丢掉**
 * ⇒ ⇒ 合计变小（**真机：步数 58 而不是 116**）⇒ ⇒ **这不对**。
 * ⇒ ⇒ ⇒ **改口径**：每个窗口选一行 ⇒ **上午的旧来源行照常计入** ⇒ 合计回到 **116**。
 *
 * ## ⚠ 为什么**必须求和、不能取最后一条**
 *
 * 最后一条 = 「从会话开始到此刻的累计」⇒ 不是今天走了多少（取它 = 用户看到的又是那个错数）。
 *
 * ## ⚠⚠ 求和的**行与顺序**都跟「累计曲线」共用一份（[selectedWindowRowsOf]）
 *
 * 曲线最后一点必须 = 这个数（PRD `F-WEAR-44` ⑩「界面内部必须自洽」）
 * ⇒ 两处**喂同一批行、用同一个求和顺序** ⇒ 抽成 [selectedWindowRowsOf] 共用。
 * ⚠ 不读系统时钟、不碰 Compose ⇒ 可被 JVM 单测直接覆盖。
 *
 * ## ⚠⚠⚠ 合计 = **所有被选中的窗口之和**，与「图上看得见的段」**不保证一一对应**
 *
 * ⚠⚠ **这个数** = **所有被选中的窗口**的增量之和（[selectedWindowRowsOf]）
 * ⇒ ⇒ 而「图上看得见的段」= **画得出来的段**（⚠ **一个点画不出线** ⇒ **单点段会被丢弃**）
 * ⇒ ⇒ 所以：**合计 ≠ 图上各段末点之和**（那些被丢掉的单点段**照样算在合计里**）
 * ⇒ ⇒ ⚠ **唯一的例外** = 「**只贡献 1 个点**的末位来源」⇒ 它被**豁免**
 *   （见 `chartSourceLinesOf` 的 M1 豁免）⇒ ⇒ **可见曲线末点 = 合计**。
 *
 * @param samples 该天该指标的样本（任意顺序；⚠ **列表顺序 = 落库顺序**是「最新落库」的判据）。
 * @return 当天合计；**没有可用的窗口增量** ⇒ `null`。
 */
fun dayTotalOf(samples: List<HealthSample>): Double? {
    // ⚠ `HealthSample.value` 是**可空**（null = 该源没报这个量）⇒ 已在 [selectedWindowRowsOf] 里剔掉
    // ⚠⚠ **每个窗口只留一行**（最新落库那条赢）⇒ 同一窗口**不双倍**、换策略前的旧来源行**不丢**
    val rows = selectedWindowRowsOf(samples)
    if (rows.isEmpty()) return null
    // ⚠⚠ 求和顺序 = **时间升序**（[selectedWindowRowsOf] 已排好）
    //   ⇒ 与「累计曲线」的累加顺序**完全一样** ⇒ 末点与这个数**逐位相等**
    return rows.sumOf { it.delta }
}

/**
 * 指标行的**单位与已本地化来源名**（纯函数需要的、唯一来自资源的那部分输入）。
 *
 * 为什么把它单独抽出来而不是让纯函数自己去取资源：
 * 单位（`wear_unit_bpm` …）与来源名（「本机气压计」/ 设备自述名）**必须本地化**，
 * 只能在 Compose 侧用 `stringResource` / [com.gohiking.core.designsystem.component.wear.wearSourceLabel]
 * 拿到；而组装逻辑要能被 JVM 单测覆盖 ⇒ 把「取文案」留在 UI、把「怎么排、放哪个值」留给纯函数。
 *
 * ⚠ 全部可空：`null` = 没有可显示的文案（**绝不**在纯函数里补一个硬编码中文 / 「未知来源」）。
 *
 * ⚠⚠⚠ **来源名（`heartRateSource` … `caloriesSource`）在健康页路径上**已经不用了**
 * （所有者 2026-11-19 裁定：健康页有**页级图例** ⇒ 指标行不再逐项写来源；
 * 见 [buildDayEntries] 的 KDoc）⇒ ⇒ 这几个字段现在只服务 [buildWearMetricEntries]
 * （**实时快照**口径，⚠ 记录详情页那条路径**不经过本类** ⇒ 它自己组装条目）。
 *
 * @property heartRateUnit 心率单位（`bpm`）。
 * @property spo2Unit 血氧单位（`%`）。
 * @property batteryUnit 电量单位（`%`）。
 * @property stepsUnit 步数单位（`步` / `steps`）。
 * @property distanceUnit 活动距离单位（`米` / `m`）。
 * @property caloriesUnit 活动卡路里单位（`千卡` / `kcal`）。
 * @property heartRateSource 心率来源显示名（设备名快照 / 「本机…」），null ⇒ 不显示来源。
 *   ⚠⚠ **健康页路径已不再使用**（见上面的说明）。
 * @property spo2Source 血氧来源显示名（⚠ 同上：健康页路径已不再使用）。
 * @property batterySource 电量来源显示名（⚠ 同上：健康页路径已不再使用）。
 * @property stepsSource 步数来源显示名（来自样本流的 `sourceName` 快照；⚠ 同上）。
 * @property distanceSource 活动距离来源显示名（⚠ 同上）。
 * @property caloriesSource 活动卡路里来源显示名（⚠ 同上）。
 * @property heartRateDetail 心率的**副信息**（已本地化；通常是「测于 11:02」），null ⇒ 不显示。
 * @property spo2Detail 血氧的副信息（同上）。
 * @property batteryDetail 电量的副信息（同上）。
 * @property stepsDetail 步数的副信息（同上）。
 * @property distanceDetail 活动距离的副信息（同上）。
 * @property caloriesDetail 活动卡路里的副信息（同上）。
 */
data class MetricDisplay(
    val heartRateUnit: String? = null,
    val spo2Unit: String? = null,
    val batteryUnit: String? = null,
    val stepsUnit: String? = null,
    val distanceUnit: String? = null,
    val caloriesUnit: String? = null,
    val heartRateSource: String? = null,
    val spo2Source: String? = null,
    val batterySource: String? = null,
    val stepsSource: String? = null,
    val distanceSource: String? = null,
    val caloriesSource: String? = null,
    val heartRateDetail: String? = null,
    val spo2Detail: String? = null,
    val batteryDetail: String? = null,
    val stepsDetail: String? = null,
    val distanceDetail: String? = null,
    val caloriesDetail: String? = null,
)

/**
 * 健康页（P-25 / `F-WEAR-36`）的**指标全集**组装：13 项一个不少，逐项带「当前值 + 来源」。
 *
 * ## 列什么
 *
 * 遍历 [MetricClass.entries]（= 指标全集的**唯一口径**，13 项，顺序 = PRD 表格顺序），
 * **不是**「设备这次报了什么」——缺项也要出行，界面用「—」表示无数据（PRD §9.0.4）。
 *
 * ## 值从哪来
 *
 * - [MetricClass.HEART_RATE] / [MetricClass.SPO2] / [MetricClass.BATTERY] ⇒ [HealthSnapshot]
 *   的实时值，来源取快照里各自带的 [com.gohiking.core.wearable.arbitration.SampleSource]
 *   （与落库口径同源，界面上显示的来源与记录详情里对得上）；
 * - [MetricClass.STEPS] ⇒ [latestSamples] 里 `HealthCapability.STEPS` 的**最新一条**
 *   （步数不在快照里，只能从原始样本流收敛）；
 * - 其余 9 项（体温 / 压力 / 睡眠 / 设备信息 / 气压 / 海拔 / 爬升 / 配速 / 速度）**当前没有数据来源**
 *   ⇒ 一律 `value = null`，**不编造数值**（温度 36.5 / 气压 1013 这类「看起来合理」的假数比空白更有害）。
 *
 * ## ⚠ 非 READY ⇒ 所有值一律 null（PRD §9.0.4）
 *
 * 未连接 / 连接中 / 同步时钟 / 断链重连中 / 不可用 —— 这些状态下**设备侧的数都不可信**：
 * 快照里的旧值、样本流里的上一条都是**冻结值**，显示出来就是骗人（§9.0.4「绝不显示冻结值」）。
 * ⇒ 只有 [DeviceConnectionState.READY] 才放行取值；非 READY 连 **value 与 source 一起清空**
 * （来源描述的是「这个数哪来的」，没有数就不该有来源）。
 *
 * ⚠ 本函数**不发命令、不订阅**，只是一个纯映射 ⇒ 可被 JVM 单测直接覆盖（无 Compose / Context）。
 *
 * @param connection 当前连接状态（唯一可信判据）。
 * @param snapshot 实时指标快照（心率 / 血氧 / 电量 + 各自来源）。
 * @param latestSamples 样本流收敛出的「每个能力的最新一条」（可能为空：样本流是 `SharedFlow(replay = 0)`，
 *   页面进入后收到第一条之前就是空 —— 这时步数显示「无数据」）。
 * @param display 单位与已本地化来源名。
 * @return 长度 = `MetricClass.entries.size` 的条目表，顺序与 [MetricClass.entries] **完全一致**。
 */
fun buildWearMetricEntries(
    connection: HealthConnection,
    snapshot: HealthSnapshot,
    latestSamples: Map<HealthCapability, HealthSample>,
    display: MetricDisplay,
): List<WearMetricEntry> {
    // ⚠ PRD §9.0.4：非 READY（未连接 / 连接中 / 同步时钟 / 断链）⇒ 设备侧的值一律不可信。
    // 这是**显式判断**而不是「顺手而为」：快照与样本流在断链后都还留着最后一个值，
    // 直接渲染就是冻结值 —— 界面上看着像实时数据，实际早就不是了。
    val trusted = connection.state == DeviceConnectionState.READY

    val heartRate = if (trusted) snapshot.heartRateBpm?.toMetricValue() else null
    val spo2 = if (trusted) snapshot.spo2Percent?.toMetricValue() else null
    val battery = if (trusted) snapshot.batteryPercent?.toString() else null
    // 步数只来自样本流；负值 / 非有限值视为无效（不猜、不纠正）
    val stepsSample = latestSamples[HealthCapability.STEPS]
    val steps = if (trusted) {
        stepsSample?.value?.takeIf { it.isFinite() && it >= 0 }?.roundToInt()?.toString()
    } else {
        null
    }
    // ⚠ 活动距离 / 活动卡路里同源（样本流）⇒ 同口径的有效性判定
    val distance = if (trusted) {
        latestSamples[HealthCapability.DISTANCE]?.value
            ?.takeIf { it.isFinite() && it >= 0 }?.roundToInt()?.toString()
    } else {
        null
    }
    val calories = if (trusted) {
        latestSamples[HealthCapability.CALORIES]?.value
            ?.takeIf { it.isFinite() && it >= 0 }
            ?.let { String.format(java.util.Locale.ROOT, "%.1f", it) }
    } else {
        null
    }

    return MetricClass.entries.map { metric ->
        when (metric) {
            MetricClass.HEART_RATE -> WearMetricEntry(
                metric = metric,
                value = heartRate,
                unit = display.heartRateUnit,
                source = display.heartRateSource.takeIf { heartRate != null },
                detail = display.heartRateDetail.takeIf { heartRate != null },
            )
            MetricClass.SPO2 -> WearMetricEntry(
                metric = metric,
                value = spo2,
                unit = display.spo2Unit,
                source = display.spo2Source.takeIf { spo2 != null },
                detail = display.spo2Detail.takeIf { spo2 != null },
            )
            MetricClass.BATTERY -> WearMetricEntry(
                metric = metric,
                value = battery,
                unit = display.batteryUnit,
                source = display.batterySource.takeIf { battery != null },
                detail = display.batteryDetail.takeIf { battery != null },
            )
            MetricClass.STEPS -> WearMetricEntry(
                metric = metric,
                value = steps,
                unit = display.stepsUnit,
                source = display.stepsSource.takeIf { steps != null },
                detail = display.stepsDetail.takeIf { steps != null },
            )
            MetricClass.DISTANCE -> WearMetricEntry(
                metric = metric,
                value = distance,
                unit = display.distanceUnit,
                source = display.distanceSource.takeIf { distance != null },
                detail = display.distanceDetail.takeIf { distance != null },
            )
            MetricClass.CALORIES -> WearMetricEntry(
                metric = metric,
                value = calories,
                unit = display.caloriesUnit,
                source = display.caloriesSource.takeIf { calories != null },
                detail = display.caloriesDetail.takeIf { calories != null },
            )
            // —— 以下 9 项：当前**没有数据来源** ——
            // 设备侧（体温 / 压力 / 睡眠 / 设备信息）驱动尚未上报到快照；
            // 手机侧（气压 / 海拔 / 爬升 / 配速 / 速度）的权威口径属于**行程**（`TripEntity` / PRD `F-WEAR-33`），
            // 健康页不是行程页，没有行程上下文 ⇒ 这里**不给值**，交给记录详情去算（同一指标不做第二份口径）。
            MetricClass.TEMPERATURE,
            MetricClass.STRESS,
            MetricClass.SLEEP,
            MetricClass.DEVICE_INFO,
            MetricClass.PRESSURE,
            MetricClass.ALTITUDE,
            MetricClass.ASCENT,
            MetricClass.PACE,
            MetricClass.SPEED,
            -> WearMetricEntry(metric = metric, value = null, source = null)
        }
    }
}

/** 小数指标（心率 / 血氧）取整显示：72.6 → 73，避免把 6 位小数丢给用户。 */
private fun Double.toMetricValue(): String = roundToInt().toString()
