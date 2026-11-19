package com.gohiking.core.designsystem.component.wear

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.DefaultArbitrationRules
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.SourcePreference

/**
 * 一项指标的**展示条目**（记录页指标卡 / 记录详情健康区块共用）。
 *
 * @property metric 指标（[MetricClass] = 指标全集的一项）。
 * @property value **已格式化**的取值；**null = 该项没有数据** ⇒ 界面默认显示「—」
 *   （绝不显示 0 / 冻结值 / 估算值，PRD §9.0.4）。
 *   「—」只是缺省形态：调用方传 `emptyText` 时改为显示「无数据」这类说明文字
 *   （见 [WearMetricTile] / [WearMetricRow]）。
 * @property unit 单位（可空）。⚠ 海拔 / 爬升 / 配速 / 速度的取值由 `Formatters` 拼好了单位
 *   ⇒ 这几项传 null，否则单位会重复。
 * @property source **已本地化**的来源显示名（可空）⇒ null 时**不显示来源那一行**
 *   （绝不显示「未知来源」这种断言）。
 * @property detail 副信息（统计：平均 / 最高 / 最低）；可空。
 *
 * ⚠ **没有数据（[value] 为 null）⇒ 不显示来源**
 * （来源描述的是「这个数哪来的」；没有数就没有来源）。
 *
 * ⚠ 空态**默认**渲染成「—」（一个占位符，不占宽度）；想让人一眼读出「这项没有数据」，
 * 就调用时传 `emptyText`（[WearMetricTile] / [WearMetricRow] 的 `emptyText` 参数）。
 */
data class WearMetricEntry(
    val metric: MetricClass,
    val value: String?,
    val unit: String? = null,
    val source: String? = null,
    val detail: String? = null,
    /**
     * 来源的**稳定标识**（wire 串，`KIND|vendorId|deviceId|channel`）—— 可空。
     *
     * 用于**选源**：同一项指标可能同时有设备侧与手机侧两个候选 ⇒ 按仲裁的缺省优先级
     * 选出生效的那一条（[pickEffectiveEntry]），显示的那一条的来源即**生效源**。
     */
    val sourceId: String? = null,
) {
    /** 该项**有没有数据**（区分「直接显示」与「收进无数据折叠行」用这个判）。 */
    val hasData: Boolean get() = !value.isNullOrBlank()
}

/**
 * **这一项要显示的单位**（`null` = 不显示）。
 *
 * ## ⚠⚠ **有值才显示单位**（PRD `F-WEAR-36` ⑤）
 *
 * - **有值 ⇒ 必须显示单位**（心率 `bpm` / 步数 `步` / 活动距离 `米` / 活动卡路里 `千卡` …）
 *   —— 单位**只能取资源里那一份**（`MetricClass.unitRes()`）⇒ **不许**在界面里硬编码；
 * - ⚠ **没值 ⇒ 单位也不显示**（「无数据 bpm」是鬼话；说明文字后面也不该缀单位）。
 *
 * ⚠ 只作用于**渲染**：读屏文案（`spoken`）里的单位由调用方自己拼（见 [WearMetricTile] / [WearMetricRow]）。
 *
 * @param entry 指标条目。
 * @return 要显示的单位；没有值 / 单位为空 ⇒ `null`。
 */
internal fun unitOf(entry: WearMetricEntry): String? =
    entry.unit?.takeIf { entry.value != null && it.isNotEmpty() }

/**
 * 在**多个候选源**里选出该项指标**生效**的那一条。
 *
 * ⚠ 选源口径**直接引用仲裁层的缺省规则表**（[DefaultArbitrationRules]），
 * 不在 UI 层另写一套优先级（一份口径，D-37）：
 * - 气压 / 海拔 / 爬升 / 配速 / 速度 ⇒ **手机优先**（手表戴在手腕上会加热气压计 ⇒ 读数偏高）；
 * - 心率 / 血氧 / 体温 / 压力 / 步数 ⇒ **设备优先**；
 * - 睡眠 / 电量 / 设备信息 ⇒ 设备属性族，**不跨设备排序**。
 *
 * ⚠ **只在「有没有数据」上生效**：所有候选都没数据 ⇒ 返回 null（界面显示「—」）。
 * ⚠ **统计绝不混算**：多源并存时 avg/max/min 由数据层按 `GROUP BY capability, sourceId`
 * 分组给出；本函数只用于**单项当前值**的展示。
 */
fun pickEffectiveEntry(
    candidates: List<WearMetricEntry>,
    metric: MetricClass,
): WearMetricEntry? {
    val withData = candidates.filter { it.hasData }
    if (withData.isEmpty()) return null
    val preference = DefaultArbitrationRules.ruleFor(metric).sourcePreference
    val phoneFirst = when (preference) {
        SourcePreference.PHONE_FIRST -> true
        SourcePreference.WEARABLE_FIRST, SourcePreference.WEARABLE_ONLY -> false
        SourcePreference.NONE -> return withData.firstOrNull()
    }
    return withData.minByOrNull { entry ->
        val isPhone = DataSourceId.fromWire(entry.sourceId)?.kind == SourceKind.PHONE_SENSOR
        if (isPhone == phoneFirst) 0 else 1
    }
}

/**
 * **紧凑指标格**（记录页设备指标卡用）。
 *
 * 形态 = 现有指标排版（值 + 标签）的延伸，**不新增视觉语言**（`F-WEAR-09`）：
 * - 第一行：数值（粗）+ 单位（小号，基线对齐）；
 * - 第二行：指标名（左）+ **来源**（右，次要色，可省略）。
 *
 * ⚠ 来源名可能很长（设备名）⇒ 单行 + 省略号；读屏念完整内容。
 *
 * @param emptyText 没有数据时**替代「—」的说明文字**（例：「无数据」）。默认 null ⇒ 仍显示「—」
 *   （老调用点行为不变）。
 *   ⚠ 只作用于**空态**：有数据的项照旧显示数值，绝不拿它顶替。
 */
@Composable
fun WearMetricTile(
    entry: WearMetricEntry,
    modifier: Modifier = Modifier,
    emptyText: String? = null,
) {
    val label = stringResource(entry.metric.labelRes())
    val placeholder = wearPlaceholder()
    val hasValue = entry.value != null
    // 空态有两种读法：「这项没有数据」≠「这项的数是 —」。
    // 调用方声明了 emptyText ⇒ 空态改用文字说明；没声明 ⇒ 保持旧的占位符。
    val emptyLabel = emptyText.takeIf { !hasValue }
    val shown = entry.value ?: emptyLabel ?: placeholder
    // ⚠ **没有数据 ⇒ 不显示来源**：来源描述的是「这个数哪来的」，
    // 没有数就没有来源（不写「未知来源」这种断言）。
    val source = entry.source?.takeIf { entry.hasData }
    val spoken = buildString {
        append(label)
        append(' ')
        if (entry.value == null) {
            append(stringResource(CoreR.string.wear_metric_no_data))
        } else {
            append(entry.value)
            entry.unit?.let {
                append(' ')
                append(it)
            }
        }
        source?.let {
            append(' ')
            append(stringResource(CoreR.string.wear_detail_health_source, it))
        }
    }
    Column(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        horizontalAlignment = Alignment.Start,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = shown,
                // ⚠ 说明文字（「无数据」）要比数值明显弱一档：正常字重 + 小一号 + 次要色 ——
                // 读起来是「这项没有数」，而不是「这项的数是 —」。
                // 也不用错误色 / 警示色：没有数据是**正常状态**，不是故障。
                fontSize = if (emptyLabel != null) 12.sp else 16.sp,
                fontWeight = if (emptyLabel != null) FontWeight.Normal else FontWeight.SemiBold,
                color = if (hasValue) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            // ⚠ **有值才显示单位**（PRD `F-WEAR-36` ⑤）—— 口径只有这一份（见 [unitOf]）
            val unit = unitOf(entry)
            if (unit != null) {
                Spacer(Modifier.width(2.dp))
                Text(
                    text = unit,
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (source != null) {
                Spacer(Modifier.width(4.dp))
                Text(
                    text = source,
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * **来源文字的排版口径**（`WearMetricRow` 标题行用；纯数据 ⇒ 可 JVM 单测）。
 *
 * @property labelWeight 指标名占标题行的宽度份额。
 * @property sourceWeight 来源占标题行的宽度份额（**比指标名宽** ⇒ 长设备名读得全）。
 * @property maxLines 来源最多几行（超出才省略）。
 *
 * ⚠ 之所以抽成**纯数据**：本模块只有 JVM 单测（没有 Robolectric / Compose UI 测试）
 *   ⇒ 渲染层测不了 ⇒ 把「排版口径」变成**可断言的数**（见 `WearSourceLayoutTest`）。
 */
data class WearSourceLayout(
    val labelWeight: Float,
    val sourceWeight: Float,
    val maxLines: Int,
)

/**
 * **来源文字的排版口径**（`WearMetricRow` 用）。
 *
 * ## ⚠⚠ 为什么来源要占**三分之二**、且允许**两行**（所有者 2026-11-19 真机反馈）
 *
 * 真机反馈：「**『数据来源』那一行文字被折叠（截断）**」—— 设备名很长
 * （"HUAWEI WATCH GT 3 Pro"）⇒ 原来来源只占**半行宽**、而且 `maxLines = 1`
 * ⇒ 文字被截掉 ⇒ 用户**看不到这个数是哪来的**（来源是「有值 ⇒ 显示来源」这条红线的落点）。
 *
 * ⇒ ⇒ 来源占 **2/3** 宽（指标名只有 2~5 个字 ⇒ 让出宽度**不亏**）
 *   并允许**两行** ⇒ 长设备名**读得全**（实在放不下才省略号）。
 *
 * ⚠ **不新增视觉语言**（PRD `F-WEAR-09`）：字号 / 颜色 / 位置 / 读屏文案**全都不变**
 *   ⇒ **只放宽宽度与行数**。
 *
 * ⚠ **共享组件**（记录详情页「健康数据」区块也用 [WearMetricRow]）⇒ 这一处改，两处都受益。
 */
internal val WEAR_SOURCE_LAYOUT: WearSourceLayout = WearSourceLayout(
    labelWeight = 1f,
    sourceWeight = 2f,
    maxLines = 2,
)

/**
 * **指标行**（记录详情「健康数据」区块用）。
 *
 * 形态：
 * - 第一行：指标名（左，粗）+ **来源**（右，次要色；拿不到来源 ⇒ 整段不画）；
 * - 第二行：取值（粗）+ **单位**（小号、**基线对齐**；⚠ **没值 ⇒ 不显示单位**）；
 *   无数据 ⇒ 「—」（传 `emptyText` ⇒ 改为「无数据」这类说明文字）；
 * - 第三行：副信息（统计：最高 / 最低），可空。
 *
 * ⚠ **有值 ⇒ 必须显示单位**（PRD `F-WEAR-36` ⑤）—— 单位**只从 `MetricClass.unitRes()` 取**
 *   ⇒ **一处口径**；调用方传了 `unit` 就渲染，没传就不渲染（绝不硬编码单位）。
 *
 * ⚠ 统计**不混算**：多源并存时由数据层按来源分组给出，本组件**只渲染调用方给的那一组**
 * （绝不自己把不同来源的样本平均到一起）。
 *
 * @param emptyText 没有数据时**替代「—」的说明文字**（例：「无数据」）。默认 null ⇒ 仍显示「—」。
 *   ⚠ 只作用于**空态**：有数据的项照旧显示数值。
 */
@Composable
fun WearMetricRow(
    entry: WearMetricEntry,
    modifier: Modifier = Modifier,
    emptyText: String? = null,
) {
    val label = stringResource(entry.metric.labelRes())
    val placeholder = wearPlaceholder()
    val hasValue = entry.value != null
    // 同 WearMetricTile：调用方声明了 emptyText ⇒ 空态显示说明文字，否则保持占位符
    val emptyLabel = emptyText.takeIf { !hasValue }
    // ⚠ **没有数据 ⇒ 不显示来源**（来源描述的是「这个数哪来的」；没有数就没有来源）
    val source = entry.source?.takeIf { entry.hasData }
    val spoken = buildString {
        append(label)
        if (entry.value == null) {
            append(' ')
            append(stringResource(CoreR.string.wear_metric_no_data))
        } else {
            append(' ')
            append(entry.value)
            entry.unit?.let {
                append(' ')
                append(it)
            }
        }
        entry.detail?.let {
            append(' ')
            append(it)
        }
        source?.let {
            append(' ')
            append(stringResource(CoreR.string.wear_detail_health_source, it))
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = spoken },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(WEAR_SOURCE_LAYOUT.labelWeight),
            )
            if (source != null) {
                Text(
                    text = stringResource(CoreR.string.wear_detail_health_source, source),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // ⚠⚠ **来源允许两行 + 占 2/3 宽**（所有者 2026-11-19 真机反馈：
                    //   「数据来源」那一行被折叠（截断）⇒ 长设备名读不全）
                    //   ⇒ **只放宽宽度与行数**，字号 / 颜色 / 位置 / 读屏文案都不变（F-WEAR-09）。
                    maxLines = WEAR_SOURCE_LAYOUT.maxLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(WEAR_SOURCE_LAYOUT.sourceWeight),
                )
            }
        }
        // ⚠⚠ **取值 + 单位同一行**（PRD `F-WEAR-36` ⑤「有值 ⇒ 必须显示单位」）
        //   形态照 [WearMetricTile]：值（粗）+ 单位（小号、**基线对齐**）⇒ 读起来是「73 bpm」而不是「73bpm」。
        //   ⚠ **没值 ⇒ 单位也不显示**（说明文字后面不缀单位）—— 口径只有这一份（见 [unitOf]）。
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = entry.value ?: emptyLabel ?: placeholder,
                // ⚠ 同 WearMetricTile：说明文字弱一档（正常字重 / 小一号 / 次要色），
                // 读作「没有数据」而不是「数值是 —」；不用警示色（没数据是正常状态）。
                fontSize = if (emptyLabel != null) 12.sp else 14.sp,
                fontWeight = if (emptyLabel != null) FontWeight.Normal else FontWeight.SemiBold,
                color = if (hasValue) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            val unit = unitOf(entry)
            if (unit != null) {
                Spacer(Modifier.width(2.dp))
                Text(
                    text = unit,
                    // ⚠ 单位**小一号 + 次要色** ⇒ 数值仍是主角（与紧凑指标格 [WearMetricTile] 同款）
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        if (entry.detail != null) {
            Text(
                text = entry.detail,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * **折叠行**（把「没有数据」的指标收起来；PRD `F-WEAR-16` / `F-WEAR-34`）。
 *
 * 口径（所有者 2026-11-18 定）：
 * - **有数据的项 ⇒ 直接显示**（数值 + 来源）；
 * - **没有数据的项 ⇒ 默认收起**（就是这一行），**可手动展开**；
 * - 展开后逐项列出那些项，并逐项写明**「无数据」**（不是只画一个「—」：
 *   一行「—」读起来像是「数值是 —」，而这里要说的是「这项压根没有数」）；**不是不列**。
 *
 * ⚠ 只有「整个健康链路不可用」（无设备 / 未采集 / 未连接）才让**整块**不出现 ——
 * 「某几项没数据」**不构成**整块消失的理由。
 */
@Composable
fun WearMetricFoldRow(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(CoreR.string.wear_metric_fold_no_data, count)
    val spoken = stringResource(
        if (expanded) CoreR.string.wear_metric_fold_collapse_cd else CoreR.string.wear_metric_fold_expand_cd,
        count,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle, role = Role.Button)
            // ⚠ 用 semantics(mergeDescendants = false) 而不是 clearAndSetSemantics：
            // 后者会把这个节点上 clickable 带来的「可点击」语义一起清掉（TalkBack 就点不动了）。
            .semantics(mergeDescendants = false) { contentDescription = spoken }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 分节标题（指标全集按类别分组时用）。
 */
@Composable
fun WearMetricGroupTitle(
    group: WearMetricGroup,
    modifier: Modifier = Modifier,
) {
    Text(
        text = stringResource(group.titleRes()),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 6.dp, bottom = 2.dp),
    )
}

/**
 * 把指标条目按**分类**分组（保持 [MetricClass] 的声明顺序 = PRD 表格顺序）。
 */
fun List<WearMetricEntry>.groupedByMetricGroup(): List<Pair<WearMetricGroup, List<WearMetricEntry>>> {
    val out = LinkedHashMap<WearMetricGroup, MutableList<WearMetricEntry>>()
    for (entry in this) {
        out.getOrPut(entry.metric.group) { mutableListOf() }.add(entry)
    }
    return out.map { (group, items) -> group to items }
}
