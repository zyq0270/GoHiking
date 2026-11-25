package com.gohiking.feature.history

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
// L-16：LazyListScope 的 items(count) 是成员方法，而带 key 的 items(List) 是扩展 —— 必须导入
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.database.dao.TrackPointDao
import com.gohiking.core.designsystem.theme.GhColors
import com.gohiking.core.model.WalkType
import com.gohiking.core.resources.R as CoreR

/**
 * P-10 记录列表。v0.7 补齐：
 * - 真轨迹缩略图（TrackPointDao 抽稀后 ≤40 点；空轨迹画占位灰线）；
 * - 多选模式（长按行 / 顶部按钮进入）+ 批量导出所选（回调交给 app 层）；
 * - 从其他 App 分享导入的引导文案（纯提示，不接线）。
 */
@Composable
fun HistoryListScreen(
    tripRepository: TripRepository,
    onBack: (() -> Unit)? = null, // Tab 模式无返回（P-10 appbar）
    onOpenTrip: (String) -> Unit = {},
    onStartRecording: (() -> Unit)? = null,
    onBatchExport: (Set<String>) -> Unit = {}, // 选中的 tripId 集合（F-IO-02 / F-HIS-09）
    trackPointDao: TrackPointDao? = null, // 只读 DAO（可选注入：真缩略图）
    extraBottomPadding: Dp = 0.dp, // Tab 模式：底部 tabbar 高度（空态「开始记录」回地图 Tab）
    modifier: Modifier = Modifier,
) {
    val viewModel: HistoryListViewModel = viewModel(
        factory = viewModelFactory {
            initializer { HistoryListViewModel(tripRepository, trackPointDao) }
        },
    )
    HistoryListContent(
        viewModel = viewModel,
        onBack = onBack,
        onOpenTrip = onOpenTrip,
        onStartRecording = onStartRecording,
        onBatchExport = onBatchExport,
        extraBottomPadding = extraBottomPadding,
        modifier = modifier,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryListContent(
    viewModel: HistoryListViewModel,
    onBack: (() -> Unit)? = null, // Tab 模式无返回（P-10 appbar）
    onOpenTrip: (String) -> Unit,
    onStartRecording: (() -> Unit)? = null,
    onBatchExport: (Set<String>) -> Unit,
    extraBottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val emptySelectionHint = stringResource(CoreR.string.hist_empty_selection)
    var deleteTarget by remember { mutableStateOf<TripRowUi?>(null) }

    // v0.7：Open 是真实的一次性导航事件，Screen 收集后交给接线层的 onOpenTrip
    LaunchedEffect(viewModel) {
        viewModel.openTripEvent.collect { onOpenTrip(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.deleteFailures.collect {
            Toast.makeText(context, CoreR.string.error_generic, Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            // N-11：targetSdk 35 强制 edge-to-edge，状态栏会压住顶部的返回按钮与标题
            .statusBarsPadding()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp),
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    // L-15：contentDescription = null 会让 TalkBack 只念「按钮」，无法操作
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(CoreR.string.common_action_back),
                    )
                }
            }
            if (state.selectionMode) {
                Text(
                    text = stringResource(CoreR.string.hist_select_count, state.selectedIds.size),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.onEvent(HistoryListEvent.SelectAll) }) {
                    Text(stringResource(CoreR.string.common_select_all), maxLines = 1)
                }
                TextButton(onClick = { viewModel.onEvent(HistoryListEvent.CancelSelection) }) {
                    Text(stringResource(CoreR.string.common_cancel_selection), maxLines = 1)
                }
            } else {
                Text(
                    text = stringResource(CoreR.string.common_tab_history),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                // 进入多选的「选择」入口。契约未备独立键，暂复用 common_select_all 作入口文案；
                // 建议集成层补 common_select（Select / 选择）——见报告。
                TextButton(onClick = { viewModel.onEvent(HistoryListEvent.EnterSelection()) }) {
                    Text(stringResource(CoreR.string.common_select_all), maxLines = 1)
                }
                FilterChip(
                    selected = state.groupByMonth,
                    onClick = { viewModel.onEvent(HistoryListEvent.ToggleGroupByMonth) },
                    label = { Text(stringResource(CoreR.string.history_group_by_month)) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }

        // P-10 汇总卡：次数 / 总距离 / 总时长 / 总爬升 四列指标
        val summary = state.summary
        if (!state.loading && !state.loadFailed && summary != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    SummaryCell(stringResource(CoreR.string.hist_stat_count), summary.count.toString(),
                        Modifier.weight(1f))
                    SummaryCell(stringResource(CoreR.string.rec_stat_distance), summary.totalDistanceText,
                        Modifier.weight(1f))
                    SummaryCell(stringResource(CoreR.string.rec_stat_duration), summary.totalDurationText,
                        Modifier.weight(1f))
                    SummaryCell(
                        stringResource(CoreR.string.rec_stat_climb),
                        summary.totalAscentText ?: stringResource(CoreR.string.common_stat_unknown),
                        Modifier.weight(1f),
                    )
                }
            }
        }

        OutlinedTextField(
            value = state.query,
            onValueChange = { viewModel.onEvent(HistoryListEvent.Search(it)) },
            placeholder = { Text(stringResource(CoreR.string.history_search_hint)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )

        // 记录类型筛选（盲步 F-BLIND-18）：全部 / 盲步
        // 汇总统计跟随筛选（同一 WHERE 条件），不会出现「列表筛了但汇总没筛」
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = state.walkTypeFilter == null,
                onClick = { viewModel.onEvent(HistoryListEvent.SetWalkTypeFilter(null)) },
                label = { Text(stringResource(CoreR.string.blind_filter_all)) },
            )
            FilterChip(
                selected = state.walkTypeFilter == WalkType.BLIND,
                onClick = { viewModel.onEvent(HistoryListEvent.SetWalkTypeFilter(WalkType.BLIND)) },
                label = { Text(stringResource(CoreR.string.blind_history_filter)) },
            )
        }

        // F-IO-23 从其他 App 分享导入的引导（纯文案，空态与列表底部都可见）
        Text(
            text = stringResource(CoreR.string.hist_import_hint),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        )

        if (state.loading) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }
        if (state.loadFailed) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(CoreR.string.error_generic),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { viewModel.onEvent(HistoryListEvent.RetryLoad) }) {
                    Text(stringResource(CoreR.string.common_action_retry))
                }
            }
            return@Column
        }

        if (state.empty) {
            // P-10 空态：居中图标 + 标题 + 说明 + 开始记录入口
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(36.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Landscape,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    // L-14：有搜索词时显示「无结果」，不骗人说「还没有行程」
                    text = if (state.query.isBlank()) {
                        stringResource(CoreR.string.history_empty)
                    } else {
                        stringResource(CoreR.string.history_no_result, state.query)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                if (state.query.isBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(CoreR.string.history_empty_desc),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (onStartRecording != null) {
                        Spacer(Modifier.height(22.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.error)
                                .clickable(onClick = onStartRecording)
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onError,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(CoreR.string.home_start_record),
                                color = MaterialTheme.colorScheme.onError,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            return@Column
        }

        val grouped: List<ListItem> = remember(state.trips, state.groupByMonth) {
            buildList {
                if (state.groupByMonth) {
                    var lastMonth: String? = null
                    for (trip in state.trips) {
                        if (trip.monthKey != lastMonth) {
                            add(ListItem.Header(trip.monthKey))
                            lastMonth = trip.monthKey
                        }
                        add(ListItem.Trip(trip))
                    }
                } else {
                    state.trips.forEach { add(ListItem.Trip(it)) }
                }
            }
        }

        LazyColumn(
            // weight(1f) 而非 fillMaxSize()：底部批量导出栏需要共享剩余高度
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 12.dp, vertical = 4.dp + extraBottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // L-16：无 key 时列表无法差分，删除一条后行内状态（展开/选中）会错位；
            // 同项目 PlanListScreen 已有正确先例（items(items, key = { it.id })）
            items(
                items = grouped,
                key = { item ->
                    when (item) {
                        is ListItem.Header -> "month:${item.month}"
                        is ListItem.Trip -> "trip:${item.trip.id}"
                    }
                },
            ) { item ->
                when (item) {
                    is ListItem.Header -> Text(
                        text = item.month,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                    )

                    is ListItem.Trip -> {
                        val isSelected = item.trip.id in state.selectedIds
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.surfaceVariant else
                                MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.combinedClickable(
                                    onClick = {
                                        if (state.selectionMode) {
                                            viewModel.onEvent(HistoryListEvent.ToggleSelect(item.trip.id))
                                        } else {
                                            viewModel.onEvent(HistoryListEvent.Open(item.trip.id))
                                        }
                                    },
                                    onLongClick = {
                                        if (!state.selectionMode) {
                                            viewModel.onEvent(HistoryListEvent.EnterSelection(item.trip.id))
                                        }
                                    },
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (state.selectionMode) {
                                    // 多选：勾选指示占据缩略图位置（点击整行切换）
                                    Box(
                                        modifier = Modifier.padding(start = 12.dp).size(52.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (isSelected) {
                                                Icons.Filled.Check
                                            } else {
                                                Icons.Filled.RadioButtonUnchecked
                                            },
                                            contentDescription = null,
                                            tint = if (isSelected) MaterialTheme.colorScheme.primary else
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                            modifier = Modifier.size(26.dp),
                                        )
                                    }
                                } else {
                                    TripThumb(
                                        item.trip.thumbPoints,
                                        modifier = Modifier.padding(start = 12.dp).size(52.dp),
                                    )
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = item.trip.name,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                        // 盲步角标（盲步 F-BLIND-18）
                                        if (item.trip.isBlind) {
                                            Spacer(Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                            ) {
                                                Text(
                                                    text = stringResource(CoreR.string.blind_history_badge),
                                                    fontSize = 9.sp,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = item.trip.dateText,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = listOf(
                                            item.trip.durationText,
                                            item.trip.distanceText,
                                            "+" + (item.trip.ascentText
                                                ?: stringResource(CoreR.string.common_stat_unknown)),
                                            item.trip.paceText ?: stringResource(CoreR.string.common_stat_unknown),
                                        ).joinToString(" · "),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                                if (!state.selectionMode) {
                                    IconButton(onClick = { deleteTarget = item.trip }) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = stringResource(CoreR.string.common_action_delete),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Icon(
                                        Icons.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                        modifier = Modifier.padding(end = 8.dp).size(20.dp),
                                    )
                                } else {
                                    Spacer(Modifier.width(12.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // 底部批量导出所选（F-IO-02 / F-HIS-09）：空选择给出提示，非空交给 onBatchExport
        if (state.selectionMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .navigationBarsPadding(),
            ) {
                Button(
                    onClick = {
                        if (state.selectedIds.isEmpty()) {
                            Toast.makeText(context, emptySelectionHint, Toast.LENGTH_SHORT).show()
                        } else {
                            onBatchExport(state.selectedIds)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(CoreR.string.hist_batch_export))
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            // L-14：弹窗标题原本复用「记录」（底部 tab 名），语义完全不对
            title = { Text(stringResource(CoreR.string.history_delete_title)) },
            text = { Text(stringResource(CoreR.string.history_delete_confirm, target.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.onEvent(HistoryListEvent.Delete(target.id))
                        deleteTarget = null
                    },
                ) { Text(stringResource(CoreR.string.common_action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }
}

/** 列表扁平化元素：月分组头 或 行程行 */
private sealed interface ListItem {
    data class Header(val month: String) : ListItem
    data class Trip(val trip: TripRowUi) : ListItem
}

/** P-10 汇总卡单元（值 + 标签，居中）。 */
@Composable
private fun SummaryCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(text = label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/**
 * P-10 行程真缩略图（v0.7）：用抽稀后的真实轨迹点归一化绘制，
 * 空轨迹画一条明确的占位灰线（不伪装成真实轨迹）。hist_thumb_cd 供 TalkBack。
 */
@Composable
private fun TripThumb(thumbPoints: List<Double>, modifier: Modifier = Modifier) {
    val trackColor = GhColors.Track
    val placeholderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
    val cd = stringResource(CoreR.string.hist_thumb_cd)
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clearAndSetSemantics { contentDescription = cd },
    ) {
        val w = size.width
        val h = size.height
        // thumbPoints = lat,lng,lat,lng…（HistoryLogic.buildThumbPoints 的输出）
        val pts = (0 until thumbPoints.size / 2).map { i ->
            thumbPoints[2 * i] to thumbPoints[2 * i + 1]
        }
        if (pts.size < 2) {
            // 空轨迹：占位灰线，明确不是真实轨迹（不画假折线）
            drawLine(
                color = placeholderColor,
                start = Offset(w * 0.18f, h * 0.72f),
                end = Offset(w * 0.82f, h * 0.28f),
                strokeWidth = 2.dp.toPx(),
            )
        } else {
            val minLat = pts.minOf { it.first }
            val maxLat = pts.maxOf { it.first }
            val minLng = pts.minOf { it.second }
            val maxLng = pts.maxOf { it.second }
            val span = maxOf(maxLat - minLat, maxLng - minLng, 1e-9)
            val scale = (minOf(w, h) * 0.82f) / span.toFloat()
            val offsetX = (w - (maxLng - minLng).toFloat() * scale) / 2f
            val offsetY = (h - (maxLat - minLat).toFloat() * scale) / 2f
            fun map(lat: Double, lng: Double) = Offset(
                offsetX + ((lng - minLng) * scale).toFloat(),
                h - (offsetY + ((lat - minLat) * scale).toFloat()), // 纬度增大 = 画布向上
            )
            val first = map(pts[0].first, pts[0].second)
            drawPath(
                path = Path().apply {
                    moveTo(first.x, first.y)
                    pts.drop(1).forEach { (lat, lng) ->
                        val o = map(lat, lng)
                        lineTo(o.x, o.y)
                    }
                },
                color = trackColor,
                style = Stroke(width = 2.5.dp.toPx()),
            )
        }
    }
}
