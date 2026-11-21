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
 * @param sleepDetail 睡眠那一行的**副信息**（「测于 23:44」；⚠ **已本地化**）。
 *   ⚠⚠ **审查修复：SPC-5-02**（PRD §6.11.7 ④「保留『测于 HH:mm』」）：
 *   睡眠也是**快照类数据** ⇒ 必须标**测量时刻**；⚠ 拿不到确切时刻 ⇒ 调用方给**占位「—」**
 *   ⇒ **绝不编造一个时刻**（红线：数据不编造）。
 * @return 长度 = `MetricClass.entries.size` 的条目表，顺序与 [MetricClass.entries] **完全一致**。
 */
fun buildDayEntries(
    group: HealthDayGroup,
    display: MetricDisplay,
    sleepDurationText: String? = null,
    sleepDetail: String? = null,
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
            // —— 血压：**本轮恒无数据** ⇒ 给一条**无数据**条目（不是靠 `else` 蒙混过去）——
            // ⚠⚠ **当前没有任何在用驱动能产出真血压数据**：
            //   华为表**不报**血压；JRing 协议层**已能解析**（`0x23` 开测量 / `0x24` 复合回包
            //   带收缩压与舒张压）但会话层**把血压丢掉了**；LuckRing 有纯函数
            //   （`parseBloodPressure`）但**布局未坐实** ⇒ **零生产调用方**
            //   ⇒ ⇒ ⇒ 「收起」= **取不到数据就收起**（`value = null` ⇒ `hasData = false`
            //   ⇒ **自动落进「N 项无数据」折叠行**；⚠ 绝不编数据、不推算、不用哨兵值）。
            // ⚠⚠ **双值**（收缩压 + 舒张压）⇒ 本轮**不落库**、也**不做双值展示格式**
            //   ⇒ ⇒ 将来产出时按「收缩压 / 舒张压」呈现（如 `120/80`），单位 **mmHg**。
            MetricClass.BLOOD_PRESSURE -> WearMetricEntry(
                metric = metric,
                value = null,
                unit = null,
                source = null,
            )
            // —— 睡眠：值 = **时长**（「8 小时 49 分钟」）⇒ 与其它指标**完全同构** ——
            // ⚠⚠ **时长文案自带量词**（「8 小时 49 分钟」）⇒ **单位不再另加**
            //   （⚠ 否则会变成「8 小时 49 分钟 小时」）。
            // ⚠⚠ **不写来源**（⚠ 健康页有**页级图例** ⇒ 逐项来源既冗余、又不准确
            //   ⇒ 所有者裁定：健康页指标行**不再逐项显示来源**）。
            // ⚠ **没有那一夜 ⇒ null** ⇒ 界面显示「无数据」（⚠ 绝不编一个时长出来）。
            // ⚠⚠ **审查修复：SPC-5-02** 睡眠也要标**测量时刻**（PRD §6.11.7 ④）
            //   ⇒ 「测于 HH:mm」（⚠ 拿不到确切时刻 ⇒ 调用方给占位「—」⇒ **绝不编造**）。
            MetricClass.SLEEP -> WearMetricEntry(
                metric = metric,
                value = sleepDurationText,
                unit = null,
                source = null,
                detail = sleepDetail,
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
 * ⇒ 此前本函数只算「**生效来源**」（= 当天**最新一条**窗口行的来源；⚠ **该口径已随 SPC-5-04 删除**）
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
 * 指标行的**单位与已本地化副信息**（纯函数需要的、唯一来自资源的那部分输入）。
 *
 * 为什么把它单独抽出来而不是让纯函数自己去取资源：
 * 单位（`wear_unit_bpm` …）与副信息（「测于 11:02」）**必须本地化**，
 * 只能在 Compose 侧用 `stringResource` 拿到；而组装逻辑要能被 JVM 单测覆盖
 * ⇒ 把「取文案」留在 UI、把「怎么排、放哪个值」留给纯函数。
 *
 * ⚠ 全部可空：`null` = 没有可显示的文案（**绝不**在纯函数里补一个硬编码中文 / 「未知来源」）。
 *
 * ⚠⚠⚠ **审查修复：SPC-5-03 删掉「来源名」那几个字段**
 *
 * ⚠⚠ 此前这里有 `heartRateSource` … `caloriesSource` 六个字段，**只服务**旁路的
 *   「实时快照口径」函数（⚠ 零生产调用点 ⇒ 已随它一并删掉）
 * ⇒ ⇒ 健康页**只保留 `buildDayEntries` 这一份口径**（DEV D-37「一份口径」）。
 *
 * @property heartRateUnit 心率单位（`bpm`）。
 * @property spo2Unit 血氧单位（`%`）。
 * @property batteryUnit 电量单位（`%`）。
 * @property stepsUnit 步数单位（`步` / `steps`）。
 * @property distanceUnit 活动距离单位（`米` / `m`）。
 * @property caloriesUnit 活动卡路里单位（`千卡` / `kcal`）。
 * @property heartRateDetail 心率的**副信息**（已本地化；通常是「测于 11:02」），null ⇒ 不显示。
 * @property spo2Detail 血氧的副信息（同上）。
 * @property batteryDetail 电量的副信息（同上）。
 * @property stepsDetail 步数的副信息（同上）。
 * @property distanceDetail 活动距离的副信息（同上）。
 * @property caloriesDetail 活动卡路里的副信息（同上）。
 *
 * ⚠⚠ **血压（收缩压 + 舒张压）是双值** ⇒ 本轮**不加**它的单位 / 副信息字段
 *   （血压恒无数据 ⇒ 没有可格式化的值 ⇒ 加了字段也是空的）
 *   ⇒ ⇒ 将来真有产出时，按「**收缩压 / 舒张压**」呈现（如 `120/80`），单位 **mmHg**。
 */
data class MetricDisplay(
    val heartRateUnit: String? = null,
    val spo2Unit: String? = null,
    val batteryUnit: String? = null,
    val stepsUnit: String? = null,
    val distanceUnit: String? = null,
    val caloriesUnit: String? = null,
    val heartRateDetail: String? = null,
    val spo2Detail: String? = null,
    val batteryDetail: String? = null,
    val stepsDetail: String? = null,
    val distanceDetail: String? = null,
    val caloriesDetail: String? = null,
)

