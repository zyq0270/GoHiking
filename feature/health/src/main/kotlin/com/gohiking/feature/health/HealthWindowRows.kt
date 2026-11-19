package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthSample

/**
 * **「窗口行」与「原始行」的判定口径**（健康页的**唯一一份**；PRD `F-WEAR-42` / `F-WEAR-44` ⑨）。
 *
 * ## 库里到底有**两种行**（2026-11-19 真机实测）
 *
 * | 行 | 窗口列 | 值是什么 | 用途 |
 * |---|---|---|---|
 * | **窗口行**（聚合行） | `windowStartMs` / `windowEndMs` / `sampleCount` **非空** | **窗口增量**（可累加量）/ 窗口均值（率值类） | 界面与落库的**同一份口径** |
 * | **原始行**（老版本落下的） | 窗口列**为 NULL** | **会话累计值**（驱动层把表侧每分钟增量累加成累计） | 只作**历史回退** |
 *
 * ## ⚠⚠ 为什么这两种行**不能混算**（所有者 2026-11-19 真机验收反馈：「数值不对」）
 *
 * - 派生量（步数 / 活动距离 / 活动卡路里）在**原始行**里是**会话累计值**
 *   （驱动层 `HuaweiSession` 把表侧的每分钟增量累加成累计 ⇒ 每一行都在往上爬）；
 * - 派生量在**窗口行**里是**窗口增量**（`SUM_DELTA` 的增量之和 ⇒ 一行 = 这一段走了多少）。
 * ⇒ 把两者一起求和 ⇒ 「**累计值之和**」⇒ **完全错**
 *   （用户看到的「不是当天数据、像是把整库数据算进来了」）。
 * ⇒ ⇒ **当天合计只认窗口行**（见 `dayTotalOf`）；**曲线也只认窗口行**（见 `chartRowsOf`）。
 *
 * ## ⚠⚠⚠ 本文件还有第三层口径：**「每个窗口选一行」**（PRD `F-WEAR-44` ⑰；**当前口径**）
 *
 * 落库只存**仲裁后的出口行** ⇒ 一行 = **一个来源的一个窗口**的聚合值
 * ⇒ ⚠ **同一天同一指标可能有多个来源的行**（例：用户把步数改成「多源取中位数」
 * ⇒ 当天更早的行是手表来源、后来的行是**融合源** `FUSED|fused||median`）
 * ⇒ ⇒ 「当天合计」与「当天累计曲线」都要**跨窗口求和**
 * ⇒ ⇒ ⇒ **每个窗口只留一行**（取**最新落库**的那条）⇒ ⇒ **上午的旧来源行照常计入**（**不丢**）
 *   ⇒ ⇒ **同一窗口不重复计数**（**不双倍**）⇒ ⇒ 合计与曲线末点**逐位相等**。
 * ⇒ ⇒ 口径与实现的**唯一出处** = [selectedWindowRowsOf]（见 `HealthWindowSelection.kt`）。
 *
 * ## ⚠ 「生效来源」这套口径**保留、但不再决定合计**（PRD `F-WEAR-44` ⑰ 所有者裁定）
 *
 * ⚠⚠ [effectiveSourceIdOf] / [windowDeltasOfEffective] **已无生产调用点**
 *   （画布层与口径层都改走 [selectedWindowRowsOf]）⇒ 只留给**单测**与**历史口径对照**
 * ⇒ 但它们**不再**是「当天合计」与「累计曲线」的口径
 * ⇒ ⇒ 因为那套口径会把「换策略之前的旧来源行」**整个丢掉**
 *   （真机：步数 **58** 而不是 **116**）⇒ 所有者裁定（2026-11-19）：
 *   「**已经落盘的数据直接读取就行啊**，**按原来的数据来源画图表就行**，**都可以叫汇总**」。
 */

/**
 * 这一行是不是**落库的窗口行**（聚合行）。
 *
 * ⚠ 判定条件 = **窗口起止都在**且**窗口长度为正**
 *   ⇒ 与 [chartStepMsOf] 的统计口径**完全一致**（两处不会各算各的）。
 * ⚠ 窗口长度非正 = 坏数据 ⇒ **不算**窗口行
 *   （否则会算出一个 0 步长 ⇒ 整条曲线画不出来）。
 */
fun HealthSample.isWindowRow(): Boolean = windowLengthMs() != null

/**
 * 这一行的**窗口长度**（毫秒）；不是窗口行（窗口列缺失 / 长度非正）⇒ `null`。
 */
fun HealthSample.windowLengthMs(): Long? {
    val start = windowStartMs ?: return null
    val end = windowEndMs ?: return null
    val length = end - start
    return if (length > 0L) length else null
}

/** 这些样本里的**窗口行**（聚合行）。 */
fun windowRowsOf(samples: List<HealthSample>): List<HealthSample> =
    samples.filter { it.isWindowRow() }

/**
 * 这些样本里的**原始行**（窗口信息不完整的行 —— 老版本落下的原始样本）。
 *
 * ⚠ 落库只存窗口行之后（`F-WEAR-42`）⇒ 原始行**只可能来自旧库**
 *   ⇒ 它是**回退路径**，不是常规路径。
 */
fun rawRowsOf(samples: List<HealthSample>): List<HealthSample> =
    samples.filter { !it.isWindowRow() }

/**
 * **该天该指标的「窗口增量」序列**（时间升序）—— **当天合计**与**累计曲线**的**同一份口径**。
 *
 * ## ⚠⚠ 为什么把它抽成这一份（PRD `F-WEAR-44` ⑩）
 *
 * 「当天合计」和「累计曲线」必须在界面上**显示同一个数**（同一个数在两处出现却不相等
 * ⇒ 用户以为界面自相矛盾）⇒ ⇒ 两处必须**喂同一批行、用同一个求和顺序**
 * ⇒ ⇒ 抽成这一份，两个口径共用。
 *
 * ## 口径
 *
 * - **参与**：**窗口行**（`windowStartMs` / `windowEndMs` 非空）⇒ 它的 `value` 是**窗口增量**；
 * - ⚠⚠ **不参与**：**原始行**（窗口列为 NULL）⇒ 那是**会话累计值**
 *   （驱动层把表侧每分钟增量累加成累计 ⇒ 每一行都在往上爬）
 *   ⇒ 把它们一起求和 = 「**累计值之和**」⇒ **完全错**（真机反馈：「数值不对」）；
 * - ⚠ **值为 null / 非有限的窗口行也剔掉**（null = 设备没上报这个量 ⇒ 不是 0）。
 *
 * ## ⚠ 求和顺序**钉死成时间升序**
 *
 * 真实管线的样本本来就是时间升序（`buildDayGroups` 排过序）⇒ **结果不变**
 * ⇒ 但累计曲线的最后一点与当天合计**逐位相等**（浮点加法不满足结合律 ⇒ 顺序必须一样）。
 *
 * @return (测量时刻, 窗口增量) 列表（**时间升序**）；没有可用的窗口增量 ⇒ 空列表。
 */
internal fun windowDeltasOf(samples: List<HealthSample>): List<Pair<Long, Double>> =
    windowRowsOf(samples)
        .mapNotNull { row ->
            val delta = row.value?.takeIf { it.isFinite() } ?: return@mapNotNull null
            (row.measuredAtMs ?: row.receivedAtMs) to delta
        }
        .sortedBy { it.first }

/**
 * **该天该指标的「生效来源」**（= **最新一条窗口行**的来源标识；纯函数 ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠⚠ 它**不再**决定「当天合计」与「累计曲线」（PRD `F-WEAR-44` ⑰ 所有者裁定）
 *
 * ⚠ 所有者 2026-11-19 原话：
 * > 「**已经落盘的数据直接读取就行啊**，**按原来的数据来源画图表就行**，**都可以叫汇总**。」
 *
 * ⇒ ⇒ **本函数保留**（⚠ **已无生产调用点** ⇒ 只留给**单测**与**历史口径对照**）
 *   ⇒ 但**合计 / 曲线改走 [selectedWindowRowsOf]**
 *   （每个窗口选一行 ⇒ **上午的旧来源行照常计入** ⇒ 真机步数回到 **116** 而不是 **58**）。
 *
 * ## ⚠⚠ 为什么它当初被引入（PRD `F-WEAR-44` ⑫⑤ / `F-WEAR-27`）
 *
 * 落库只存**仲裁后的出口行** ⇒ 一行 = **一个来源的一个窗口**的聚合值
 * ⇒ ⚠ **同一天同一指标可能有多个来源的行**：
 *
 * | 时刻 | 来源 | 说明 |
 * |---|---|---|
 * | 11:00 / 12:30 | `WEARABLE\|huawei-watch\|…\|steps` | 当时仲裁选的是手表 |
 * | 15:00 / 15:30 | `FUSED\|fused\|\|median` | 用户改成「多源取中位数」⇒ 融合源**自成一个来源** |
 *
 * ⇒ 「当天合计」（跨窗口求和）与「当天累计曲线」（跨窗口累加）**都会跨源**
 * ⇒ ⇒ ⚠⚠ **这套「只算生效来源」的口径过严** ⇒ **换策略前的旧来源行被整个丢掉**
 *   ⇒ ⇒ **合计变小**（真机：58 而不是 116）⇒ ⇒ **已改**（见上面的裁定）。
 *
 * ## 口径（**仍然有效**，供**历史口径对照**参考）
 *
 * - **取谁**：该天该指标**最新一条窗口行**的 `sourceId`
 *   （= **最后一次仲裁输出的来源** ⇒ 最贴近「现在生效的那个」）；
 * - ⚠ **只看有值的窗口行**：`value` 为 null / 非有限的行**不参与任何求和**
 *   ⇒ 拿它当「生效来源」会让当天合计直接变成「无数据」（把一整天凭空清空）；
 * - ⚠ **并列时取较晚的那条**（先比测量时刻、再比接收时刻；完全并列 ⇒ 取列表里较后的）
 *   ⇒ 口径**确定** ⇒ 同一份数据永远算出同一个生效来源。
 *
 * ## ⚠⚠ 单来源时 = 现状（**零行为变化**）
 *
 * 库里每个能力今天都只有 1 个来源 ⇒ 生效来源 = 那个来源 ⇒ 过滤后**还是同一批行**
 * ⇒ ⇒ 当天合计与曲线**逐位不变**（见 [windowDeltasOfEffective]）。
 *
 * @param samples 该天该指标的样本（任意顺序）。
 * @return 生效来源的标识；**一个可用的窗口行都没有** ⇒ `null`（⇒ 没有生效来源）。
 */
fun effectiveSourceIdOf(samples: List<HealthSample>): String? {
    var best: HealthSample? = null
    var bestAt = Long.MIN_VALUE
    var bestReceived = Long.MIN_VALUE
    for (row in windowRowsOf(samples)) {
        // ⚠ **值为 null / 非有限的窗口行不参与任何求和** ⇒ 不能拿它当「生效来源」
        //   （否则当天合计会直接变成「无数据」⇒ 把一整天凭空清空）
        val value = row.value ?: continue
        if (!value.isFinite()) continue
        val at = row.measuredAtMs ?: row.receivedAtMs
        val received = row.receivedAtMs
        // ⚠⚠ **取最新**（不是最早）：`at` 更大就换；`at` 并列时比 `received`
        //   ⇒ 完全并列时**列表里较后的那条**赢（= 后落库的那条 ⇒ 更接近「最后一次仲裁输出」）
        if (best == null || at > bestAt || (at == bestAt && received >= bestReceived)) {
            best = row
            bestAt = at
            bestReceived = received
        }
    }
    return best?.sourceId
}

/**
 * **该天该指标的「生效来源」的窗口增量序列**（时间升序）——
 * ⚠⚠ **不再**是「当天合计」与「当天累计曲线」的口径（PRD `F-WEAR-44` ⑰；⚠ **已无生产调用点** ⇒ 只留给**单测**与**历史口径对照**）。（PRD `F-WEAR-44` ⑫⑤）。
 *
 * ## ⚠⚠ 为什么保留它（但**不用于合计**）
 *
 * - 可累加量（步数 / 活动距离 / 活动卡路里）的「当天合计」= **跨窗口求和**；
 * - 而同一天可能**混着多个来源的行**（见 [effectiveSourceIdOf] 的表）
 *   ⇒ ⚠ **只算生效来源 ⇒ 会把「换策略之前的旧来源行」整个丢掉** ⇒ 合计变小
 *   （真机：58 而不是 116）⇒ ⇒ **合计 / 曲线已改走 [selectedWindowRowsOf]**；
 * - ⇒ 本函数**保留**（⚠ **已无生产调用点** ⇒ 只留给**单测**与**历史口径对照**）⇒ 但**不再**决定界面上的合计。
 *
 * ## ⚠⚠ **单来源时逐位相等**（浮点加法**顺序不变**）
 *
 * 过滤**只删行、不改顺序**（[windowDeltasOf] 里的 `sortedBy` 是**稳定**排序
 * ⇒ 同一批行的相对次序不变）⇒ 加法顺序不变 ⇒ 浮点结果**bit 级相等**。
 * ⚠ 今天库里每个能力都只有 1 个来源 ⇒ **零行为变化**。
 *
 * @param samples 该天该指标的样本（任意顺序）。
 * @return 生效来源的 (测量时刻, 窗口增量) 列表（**时间升序**）；没有生效来源 ⇒ 空列表。
 */
internal fun windowDeltasOfEffective(samples: List<HealthSample>): List<Pair<Long, Double>> {
    val sourceId = effectiveSourceIdOf(samples) ?: return emptyList()
    // ⚠⚠ **只删行、不改顺序** ⇒ 单来源时与 [windowDeltasOf] **逐位相等**
    return windowDeltasOf(samples.filter { it.sourceId == sourceId })
}
