package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthSample

/**
 * **「每个窗口选一行」的选取口径**（PRD `F-WEAR-44` ⑰）。
 *
 * ## ⚠⚠ 为什么改口径（所有者 2026-11-19 原话裁定）
 *
 * > 「**(a) 保持「取最大」。** 但**为什么会不计入已有数据**？**已经落盘的数据直接读取就行啊**，
 * > **按原来的数据来源画图表就行**，**都可以叫汇总**。」
 *
 * ⇒ 此前「当天合计」与「累计曲线」都只算「**生效来源**」（= 当天**最新一条**窗口行的来源；
 *   见 [effectiveSourceIdOf] / [windowDeltasOfEffective]）
 * ⇒ ⇒ **用户把步数策略从「取中位数」改成「取最大值」后，当天上午那些「手表来源」的行被整个丢掉**
 *   ⇒ 合计变小（真机：步数 **58** 而不是 **116**）⇒ ⇒ **这不对**。
 *
 * ## ⇒ 新口径（三条，缺一不可）
 *
 * 1. **每个窗口（同一 `windowStartMs`）只取一行** ⇒ 取**最新落库**的那条
 *    ⇒ **换策略后落下的新行赢** ⇒ ⇒ **上午的旧来源行照常计入**（**不丢**）
 *    ⇒ ⇒ **同一窗口不重复计数**（**不双倍**）；
 * 2. **当天合计** = Σ 这些**被选中**的行（**一天一个数**）
 *    ⇒ ⇒ **与累计曲线末点逐位相等**（界面内部自洽）；
 * 3. **累计曲线仍是一条线**，但**每一点带着它那一段的来源**
 *    ⇒ 后续由**画布层**按「来源切换处切段、每段用该来源色」来画
 *    ⇒ ⇒ 本文件只负责**把「每点的来源」算准、暴露出来**。
 *
 * ## ⚠⚠ 率值类（心率 / 血氧）**不受影响**
 *
 * 它们本来就**每源各画一条窗口均值线**，**不做跨窗口求和** ⇒ ⇒ 本口径**不许**渗到率值类
 * （见 [chartRowsOf] / `buildChartBundle` 的率值分支）。
 */

/**
 * **某个窗口被选中的那一行**（增量 + 来源）。
 *
 * @property windowStartMs **窗口起点**（= 去重键；同一窗口只留一行）。
 * @property atMs **测量时刻**（画点用；= `measuredAtMs ?: receivedAtMs`）。
 * @property delta **窗口增量**（= 该行的 `value`；⚠ **不是**会话累计值）。
 * @property sourceId 该行的**来源标识**（wire 串；画布层按它分段着色）。
 * @property sourceName 该行的**来源显示名快照**（可为 null ⇒ 界面不显示名字）。
 */
data class SelectedWindowRow(
    val windowStartMs: Long,
    val atMs: Long,
    val delta: Double,
    val sourceId: String,
    val sourceName: String?,
)

/**
 * **每个窗口选一行（最新落库那条）⇒ 时间升序**（PRD `F-WEAR-44` ⑰；纯函数 ⇒ 可 JVM 单测）。
 *
 * ## ⚠ 参与 / 不参与
 *
 * - **参与** = **窗口行**（`windowStartMs` / `windowEndMs` 非空且**窗口长度为正**；
 *   见 [isWindowRow] / [windowLengthMs]）⇒ 它的 `value` = **窗口增量**；
 * - ⚠⚠ **原始行**（窗口列为 NULL ⇒ `value` 是**会话累计值**）**一律不参与**（既有红线，别动）；
 * - ⚠ **值为 null / 非有限的行不参与**（null = 设备没报这个量 ⇒ **不是 0**）
 *   ⇒ ⇒ 一个窗口里若只有一行没值 ⇒ **那个窗口整个不计入**（不会凭空多出一个 0）。
 *
 * ## ⚠⚠ 「最新落库」到底用什么信号判定（2026-11-19 查库结论）
 *
 * ⚠⚠ **窗口行上没有任何「落库时刻」信号** ⇒ 只能靠**列表顺序**：
 *
 * | 字段 | 窗口行上的真实值 | 能不能当「落库时刻」 |
 * |---|---|---|
 * | `receivedAtMs` | ⚠ **= 窗口起点**（仲裁出口 `toOutputValue`：`receivedAtMs = windowStartMs`；<br>库里 `receivedAtMs = entity.timestamp`，而 `timestamp = windowStart`） | ❌ **不能**（它恒等于窗口起点） |
 * | `measuredAtMs` | 窗口起点（同上） | ❌ **不能**（与 `receivedAtMs` 恒等） |
 * | 库里有没有 `id`（插入序号） | ⚠ **有**（`HealthSampleEntity.id`，自增主键）但 **领域模型 `HealthSample` 不带它**<br>⇒ ⚠ **但 DAO 已经用它当第二排序键** ⇒ 取数顺序**完全确定** | ❌ 取不到（`core:wearable` 不依赖 `core:database`） |
 * | **列表顺序** | 库的取数顺序 = `(timestamp ASC, id ASC)`（`id` = 自增主键 = **插入顺序** = **落库顺序**）<br>⇒ **同窗口并列 = 后落库的那条在后面** ⇒ **列表里较后的那条 = 较晚落库的那条** | ✅ **就是它** |
 *
 * ⇒ ⇒ **口径 = 「列表里较后的那条赢」**（= 后落库的那条赢）
 * ⇒ ⇒ 这与 [mergeHistory] 的「**后到的覆盖先到的**」是**同一套规则** ⇒ 两处永不打架。
 *
 * ## ⚠⚠ tie-break（**必须确定** ⇒ 同一份数据永远选出同一行）
 *
 * 1. **先比接收 / 落库时刻**（`receivedAtMs`）⇒ **较晚的赢**；
 * 2. **再比测量时刻**（`measuredAtMs`）⇒ **较晚的赢**；
 * 3. ⚠ **仍并列 ⇒ 取列表里较后的那条**（= 后落库的赢）。
 *
 * ⚠ ①②在**真实数据**上恒等（窗口行的 `receivedAtMs ≡ measuredAtMs ≡ 窗口起点`）
 * ⇒ ⇒ 真正起作用的是 **③**（列表顺序）⇒ **与 [mergeHistory] 口径一致**。
 *
 * ## ⚠⚠ 输出**时间升序**（= 累计的累加顺序）
 *
 * ⚠ 浮点加法**不满足结合律** ⇒ **求和顺序必须钉死**
 * ⇒ ⇒ 输出按 (`atMs`, `windowStartMs`) 升序 ⇒ 「当天合计」与「累计曲线末点」**逐位相等**。
 * ⚠ 与旧的 [windowDeltasOf]（按 `measuredAtMs ?: receivedAtMs` 升序）**同序**
 * ⇒ ⇒ **单来源时逐位不变**（**零行为变化**）。
 *
 * @param samples 该天该指标的样本（任意顺序；⚠ **列表顺序 = 落库顺序**是「最新落库」的判据）。
 * @return 被选中的窗口行（**时间升序**；没有可用的窗口行 ⇒ 空列表）。
 */
fun selectedWindowRowsOf(samples: List<HealthSample>): List<SelectedWindowRow> {
    val picked = LinkedHashMap<Long, WindowCandidate>()
    samples.forEachIndexed { index, sample ->
        // ⚠⚠ **原始行一律不参与**（窗口列为 NULL ⇒ `value` 是会话累计值 ⇒ 参与求和就完全错）
        if (!sample.isWindowRow()) return@forEachIndexed
        val windowStart = sample.windowStartMs ?: return@forEachIndexed
        // ⚠ **值为 null / 非有限的窗口行不参与**（null = 设备没报这个量 ⇒ 不是 0）
        //   ⇒ 一个窗口里若只有一行没值 ⇒ 那个窗口**整个不计入**（不凭空多出一个 0）
        val delta = sample.value?.takeIf { it.isFinite() } ?: return@forEachIndexed
        val measured = sample.measuredAtMs ?: sample.receivedAtMs
        val candidate = WindowCandidate(
            row = SelectedWindowRow(
                windowStartMs = windowStart,
                atMs = measured,
                delta = delta,
                sourceId = sample.sourceId,
                sourceName = sample.sourceName,
            ),
            // ⚠⚠ **窗口行上 `receivedAtMs` 恒等于窗口起点**（= 落库顺序的代理信号，见 KDoc 的表）
            receivedAtMs = sample.receivedAtMs,
            measuredAtMs = measured,
            index = index,
        )
        val current = picked[windowStart]
        // ⚠ **只有更晚落库的那条才替换**（⇒ 同一窗口**永远只有一行** ⇒ 不双倍）
        picked[windowStart] = if (current == null || candidate.isLaterThan(current)) candidate else current
    }
    // ⚠⚠ 输出**时间升序**（= 累计的累加顺序 ⇒ 合计与曲线末点**逐位相等**）
    return picked.values
        .sortedWith(compareBy({ it.row.atMs }, { it.row.windowStartMs }))
        .map { it.row }
}

/**
 * **候选行 + 它的 tie-break 依据**（内部用；把「比较用的三个信号」与「产出的那一行」绑在一起
 * ⇒ 不会出现「拿 A 行的信号比 B 行」这种错位）。
 */
private class WindowCandidate(
    val row: SelectedWindowRow,
    /** 接收 / 落库时刻（⚠ 窗口行上 = 窗口起点）。 */
    val receivedAtMs: Long,
    /** 测量时刻（⚠ 窗口行上 = 窗口起点）。 */
    val measuredAtMs: Long,
    /** 列表下标（⚠ **真正起作用的那个**：列表里较后的那条 = 后落库的那条）。 */
    val index: Int,
) {
    /**
     * 我是不是**更晚落库**的那条（= 我赢）。
     *
     * ⚠ 顺序**钉死**：接收时刻 → 测量时刻 → 列表下标（**较晚的赢**）
     * ⇒ ⇒ 完全并列时**列表里较后的那条**赢 ⇒ 口径**确定**。
     */
    fun isLaterThan(other: WindowCandidate): Boolean {
        if (receivedAtMs != other.receivedAtMs) return receivedAtMs > other.receivedAtMs
        if (measuredAtMs != other.measuredAtMs) return measuredAtMs > other.measuredAtMs
        return index > other.index
    }
}
