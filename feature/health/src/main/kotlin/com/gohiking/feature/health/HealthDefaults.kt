package com.gohiking.feature.health

/**
 * **健康页模块的常量归口**（DEV §1.1「常量｜全部集中在 `core/common/constant/` 或各模块 `XxxDefaults`」）。
 *
 * ## ⚠⚠ 为什么留在本模块（而不是 `core/common`）
 *
 * - ⚠ 这些常量**只服务健康页**（曲线的缩放 / 留白 / 睡眠图的泳道与图例规格）
 *   ⇒ ⇒ 放进 `core/common` 会让**别的模块**也看见一批用不到的常量；
 * - ⇒ ⇒ 按 DEV §1.1 的「**各模块 `XxxDefaults`**」这一档归口（⚠ **不动 `core/common`**）。
 *
 * ## ⚠ 审查修复：STD-5-09 顶层 `const` 归口到模块内 `XxxDefaults`
 *
 * ⚠ 各常量**一个都没有改值**（⚠ 只改落点 ⇒ 行为零变化）。
 */

/**
 * **HealthChartDefaults** —— 健康页的常量归口（⚠ 值一个都没改，只改落点）。
 */
object HealthChartDefaults {
    /**
     * 曲线最少点数（少于它不画曲线 —— 两三个点连成线没有意义，反而误导）。
     *
     * ⚠ 与记录详情「健康数据」区块的 `MIN_CHART_POINTS` 同口径。
     */
    const val MIN_CHART_POINTS: Int = 3

    /**
     * **一条线至少要有几个点才画得出来**（= 2；PRD `F-WEAR-44` ⑪ 规则 A）。
     *
     * ## ⚠⚠ 为什么需要它（Vico 2.1.4 的硬事实）
     *
     * ⚠ **Vico 一个点画不出线** —— 一条只有 1 个点的 `series()` 不构成线段 ⇒ 屏幕上什么也没有。
     * ⇒ ⇒ **只有 1 个点的段在喂给 Vico 之前就要丢掉**（画布层 `chartSourceLinesOf`）。
     * ⇒ ⇒ 且**一段都没达到 2 个点时 ⇒ 整个曲线不画**（[chartDrawDecisionOf]）
     *   ⇒ 宁可空白，**也不给一个画不出东西的空图框**。
     *
     * ⚠ 与 [MIN_CHART_POINTS]（= 3）是**两件事**：
     * - [MIN_CHART_POINTS] = 「**总共**有几个有值的点」⇒ 太少 ⇒ 线没有意义；
     * - 本常量 = 「**每一段**至少几个点」⇒ 太少 ⇒ **画不出来**（物理上画不出线）。
     */
    const val MIN_LINE_POINTS: Int = 2

    /**
     * **曲线步长的兜底值**（毫秒 = 1 分钟）。
     *
     * ⚠ **只用于「没有窗口信息」的样本**（老版本落下的原始行 / 实时缓冲里的原始样本）
     *   —— 它们本身就是分钟级 ⇒ 1 分钟网格才对得上。
     *
     * ⚠⚠ **不能把它当成通用步长**：库里落的是**聚合行**（默认 **30 分钟**窗口）
     *   ⇒ 用 1 分钟网格会把每个窗口行孤立成单点 ⇒ 连不成线（用户看着就是「没图」）
     *   ⇒ 实际步长走 [chartStepMsOf]（**从落库行自带的窗口长度推导** ⇒ 与落库同一份口径）。
     *
     * ⚠ 等「按颗粒度落库」（`F-WEAR-40` / `F-WEAR-42`）接上后，曲线改读**聚合行**
     * ⇒ 步长自动跟随用户在「数据仲裁」页设的颗粒度 ⇒ 这个常量就退役了。
     */
    const val FALLBACK_CHART_STEP_MS: Long = 60_000L

}

/**
 * **HealthCanvasDefaults** —— 健康页的常量归口（⚠ 值一个都没改，只改落点）。
 */
object HealthCanvasDefaults {
    /**
     * **Vico 2.1.4 的「点间距」**（= **一个 x「格」**占多少 dp）。
     *
     * ## ⚠⚠ `javap` 实测（`compose-2.1.4.aar` → `LineCartesianLayerKt.rememberLineCartesianLayer`）
     *
     * 默认值 = **32.0f**（dp）⇒ ⇒ **一格至少占 32dp**。
     *
     * ## ⚠⚠ 为什么「一格 32dp」决定「一屏看不看得全」（2026-11-19 真机症状的根因）
     *
     * Vico 2.x 的横轴**不是**「按域拉伸」，而是「**一格一格铺**」：
     *
     * - **一格** = `xStep` = **所有点 x 差分的最大公约数**（`CartesianLayerModelKt.getXDeltaGcd`）；
     * - **内容宽** = `格数 × 一格的宽`（`CartesianLayerDimensions$DefaultImpls.getScalableContentWidth`）；
     * - **缩放**只能**乘**这一格的宽（`MutableCartesianLayerDimensionsKt.scale`）。
     *
     * ⇒ ⇒ **格数越多 ⇒ 内容越宽 ⇒ 越容易超出屏幕**
     * ⇒ ⇒ 而超出的那部分**只能靠滑动**才看得到（= 所有者说的「还是需要滑动显示后面的时间内容」）。
     */
    const val VICO_POINT_SPACING_DP: Float = 32f

    /**
     * **Vico 2.1.4 的默认最小缩放**（= **1**）。
     *
     * ## ⚠⚠ `javap` 实测（`compose-2.1.4.aar` → `VicoZoomStateKt.rememberVicoZoomState` 的默认值）
     *
     * ```
     * initialZoom = Zoom.fixed(1f)
     * minZoom     = Zoom.max(Zoom.fixed(1f), Zoom.Content)
     * maxZoom     = Zoom.max(Zoom.fixed(10f), Zoom.Content)
     * ```
     *
     * ⇒ ⇒ **缩放值被 `minZoom` 夹在 ≥ 1** ⇒ **缩不下去**
     * ⇒ ⇒ 内容宽 > 屏宽时**必然溢出屏幕**（⇒ 必须滑动才看得到后面的数据）。
     */
    const val VICO_DEFAULT_MIN_ZOOM: Float = 1f

    /**
     * **我们的最小缩放**（⚠ **允许 < 1** ⇒ 长域也能缩进一屏）。
     *
     * ⚠⚠ **不许改回 1**：那正是本次的根因（Vico 默认的 `minZoom = 1` 会把长域卡在屏幕外）。
     *
     * ## ⚠⚠ 为什么留**这么小**（0.001）
     *
     * - ⚠ **实际用的缩放 = `Zoom.Content`**（= 屏宽 ÷ 内容宽）⇒ 心率那种长域 ≈ **0.22**
     *   ⇒ ⇒ **0.001 平时永远用不到**（它只是「下限」⇒ 不生效）；
     * - ⚠⚠ 但下限必须「**足够小**」⇒ 万一哪天内容宽是屏宽的 **1000 倍**
     *   ⇒ `Zoom.Content` ≈ 0.001 ⇒ 下限再高一点就会**卡住缩放** ⇒ 又回到「一屏看不全」；
     * - ⇒ ⇒ **宁小勿大**：下限越小越不会挡住 `Zoom.Content`
     *   ⇒ 代价只是「理论上能缩得比需要更小」（而用户根本缩不动 = `zoomEnabled = false`）。
     */
    const val CHART_MIN_ZOOM: Float = 0.001f

    /** **我们的最大缩放**（= Vico 默认的 `10f`）。 */
    const val CHART_MAX_ZOOM: Float = 10f

    /**
     * **图表的左右留白**（dp；= 页面给图表留的边距）。
     *
     * ⚠ 只用来**估算「一屏多宽」**（诊断日志里的「屏宽dp=…」）
     * ⇒ **必须与页面里那条 `padding` 一致** ⇒ 所以页面那边也用这个常量。
     */
    const val CHART_HORIZONTAL_PADDING_DP: Int = 36

    /**
     * **轴刻度的「安全余量」**（dp；图表右边留的缝）。
     *
     * ## ⚠⚠ 为什么要有它（缩放 < 1 时的副作用）
     *
     * ⚠ Vico 的首/末刻度是**居中**画在域的端点上的 ⇒ 它有一半会**探出**绘图区
     * ⇒ Vico 会给它留 `刻度宽 ÷ 2` 的边距 ⇒ 但**缩放 < 1 时那个边距也被一起缩小**
     * （`MutableCartesianLayerDimensionsKt.scale` 把 5 个值全乘一遍）
     * ⇒ ⇒ 末刻度会**探出画布** ⇒ 被切掉（= 所有者 22:35 截图里的「05:0x 被右缘切掉」）。
     *
     * ## ⚠⚠ 为什么**左右都**留（而不只是右边）（oracle 复审 2026-11-20 · Q5③）
     *
     * ⚠⚠ Vico 的**首刻度**也是**居中**画在域的**左端点**上的 ⇒ 它也有一半会**探出绘图区**
     * ⇒ 而缩放 < 1 时「刻度宽 ÷ 2」那个边距**和右边那个一起被缩小**
     * ⇒ ⇒ **两边都会探出** ⇒ 只补右边 ⇒ **首刻度被裁**（= 与末刻度同样的毛病）。
     * ⇒ ⇒ **左右各留一条同样宽的缝** ⇒ 一共让出 8dp ⇒ 曲线照样铺满整宽（肉眼看不出）。
     *
     * ## ⚠⚠ 为什么只留 **4dp**（而不是「刻度半宽」）
     *
     * 按 Vico 的算式推：缩放后末刻度的右沿**仍在画布内约 12dp**（心率那种长域）
     * ⇒ **留 4dp 就够** ⇒ 曲线照样铺满整宽（少掉的那点宽度肉眼看不见）。
     *
     * ⚠ 宁可少留也别多留：留太多 ⇒ 曲线右边空一截 ⇒ 用户会说「没铺满」。
     */
    const val CHART_RIGHT_INSET_DP: Float = 4f

    /**
     * **图表调色板的长度**（= **6 色**）。
     *
     * ## ⚠⚠ 为什么从 4 色加到 6 色（所有者 2026-11-19 真机反馈）
     *
     * 颜色下标 = `哈希 % 调色板长度` ⇒ 4 色 ⇒ **两个来源有 1/4 的概率撞到同一格**
     * ⇒ ⇒ 调色板越大 ⇒ 撞的概率越低（6 色 ⇒ 1/6）
     * ⇒ ⇒ 再配合 [chartColorAssignmentsOf] 的**确定性避撞** ⇒ 同一页里**不会**再有两个来源同色。
     *
     * ⚠ 单测钉死这个数（`ChartColorSlot.entries.size == WEAR_CHART_PALETTE_SIZE`）
     * ⇒ ⇒ 以后有人加第 7 个角色 ⇒ **测试必须失败** ⇒ 不会悄悄把长度改掉。
     */
    const val WEAR_CHART_PALETTE_SIZE: Int = 6

}

/**
 * **SleepTimelineDefaults** —— 健康页的常量归口（⚠ 值一个都没改，只改落点）。
 */
object SleepTimelineDefaults {
    /** 说明里那个中性色小方块的边长（dp）。 */
    const val SLEEP_NOTE_SWATCH_DP: Int = 10

    /** 说明里小方块与文字之间的间距（dp）。 */
    const val SLEEP_NOTE_SWATCH_GAP_DP: Int = 6

    /** 说明文字的字号（sp）。 */
    const val SLEEP_NOTE_SP: Int = 12

    /**
     * **「不可得」色标的置灰强度**（= 中性色的不透明度）。
     *
     * ⚠⚠ 为什么**不是**那个阶段自己的颜色：
     * - 浅睡那一档**本来就是灰**（`secondary`）⇒ 置灰若也用灰 ⇒ **两档撞在一起**；
     * - ⇒ 置灰用**中性色的淡版**（`onSurfaceVariant` × 30%）⇒ 一眼看出「这一档现在没有」；
     * - ⚠ 加上文案里的「（不可得）」⇒ **形状 + 文字两个信号** ⇒ 不会看成配色问题。
     *
     * ⚠⚠ **同一个值**也用于**图上不可得档的泳道块**（⚠ 同图例置灰色
     * ⇒ ⇒ 图与图例**对得上** ⇒ 不用该阶段自己的颜色（⚠ 否则与浅睡的灰撞）。
     */
    const val SLEEP_UNAVAILABLE_ALPHA: Float = 0.3f

    /** 图表高度（dp）。 */
    const val SLEEP_TIMELINE_HEIGHT_DP: Float = 56f

    /** 阶梯块的圆角（dp）。 */
    const val SLEEP_BLOCK_CORNER_RADIUS_DP: Float = 3f

    /** 阶梯块的**最小宽度**（dp）—— ⚠ 极短的段也要看得见。 */
    const val SLEEP_MIN_BLOCK_WIDTH_DP: Float = 1.5f

    /** 降级形态（无阶段）的中性色的**不透明度**。 */
    const val SLEEP_NEUTRAL_ALPHA: Float = 0.32f

    /** 图表与两端标注之间的间距（dp）。 */
    const val SLEEP_LABEL_GAP_DP: Int = 6

    /** 空态占位里的说明字号（sp）。 */
    const val SLEEP_EMPTY_SP: Int = 12

    /** 两端标注的**日期**字号（sp）。 */
    const val SLEEP_EDGE_DATE_SP: Int = 11

    /** 两端标注的**事件**字号（sp）。 */
    const val SLEEP_EDGE_EVENT_SP: Int = 11

    /** 图例色标的宽（dp；⚠ 同 [HealthChartLegend]）。 */
    const val SLEEP_LEGEND_SWATCH_WIDTH_DP: Int = 14

    /** 图例色标的高（dp；⚠ 同 [HealthChartLegend]）。 */
    const val SLEEP_LEGEND_SWATCH_HEIGHT_DP: Int = 10

    /** 图例色标的圆角（dp；⚠ 同 [HealthChartLegend]）。 */
    const val SLEEP_LEGEND_SWATCH_CORNER_DP: Int = 2

    /** 图例「色标 ↔ 文字」的间距（dp；⚠ 同 [HealthChartLegend]）。 */
    const val SLEEP_LEGEND_SWATCH_GAP_DP: Int = 6

    /** 图例「项 ↔ 项」的间距（dp；⚠ 同 [HealthChartLegend]）。 */
    const val SLEEP_LEGEND_ITEM_SPACING_DP: Int = 14

    /** 图例「行 ↔ 行」的间距（dp；⚠ 同 [HealthChartLegend]）。 */
    const val SLEEP_LEGEND_ROW_SPACING_DP: Int = 4

}

/**
 * **SleepMetricChartDefaults** —— 健康页的常量归口（⚠ 值一个都没改，只改落点）。
 */
object SleepMetricChartDefaults {
    /** 时间轴与图例之间的间距（dp）。 */
    const val SLEEP_LEGEND_GAP_DP: Int = 8

    /** 说明与图 / 图例之间的间距（dp）。 */
    const val SLEEP_NOTE_GAP_DP: Int = 6

}
