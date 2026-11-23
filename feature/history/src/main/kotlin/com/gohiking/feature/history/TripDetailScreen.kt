package com.gohiking.feature.history

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.collect // N-56：收集一次性删除事件
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.videoFrameMillis
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.common.map.MapDisplayProvider
import com.gohiking.core.data.media.MediaRepository
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.database.dao.BlindWalkDao
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.entity.MarkerEntity
import com.gohiking.core.database.entity.MediaIndexEntity
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.data.stats.LegSummary
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.resources.R as CoreR
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 行程详情页（P-11 的 M1 最小切片）：
 * - F-HIS-20 顶部名称（可编辑）+ 日期；天气项可选，暂不做；
 * - F-HIS-21 地图区：红色轨迹（按 segment 分段）+ 关联计划蓝线 + 全部标记；
 * - F-HIS-22 概览区 12 项 + 关联计划名 / 盲步目标信息；
 * - F-HIS-26 上山/下山分段；F-HIS-27 标记列表（点击地图定位）；
 * - F-HIS-30 操作栏：重命名 / 编辑备注 / 删除 / 单条导出 / 分享 / 导出 GPX。
 *
 * v0.7：分享 / GPX / 批量导出由回调交给 app 层接线（SAF / ACTION_SEND），本模块
 * 只负责触发与文案；DAO / Settings 由可选参数注入，不传时对应能力优雅降级。
 */
@Composable
fun TripDetailScreen(
    tripRepository: TripRepository,
    mediaRepository: MediaRepository, // F-HIS-28 照片条（M4-B1）
    tripId: String,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    onExportTrip: ((tripId: String, tripName: String) -> Unit)? = null, // F-IO-01/F-HIS-30（M4 接线）
    onShareTrip: (String, String) -> Unit = { _, _ -> }, // (tripId, name)：app 层 ACTION_SEND
    onExportGpx: (String, String) -> Unit = { _, _ -> }, // (tripId, name)：app 层 SAF 写 GPX
    blindWalkDao: BlindWalkDao? = null, // 只读 DAO（可选注入）
    plannedRouteDao: PlannedRouteDao? = null, // 只读 DAO（可选注入）
    settingsRepository: SettingsRepository? = null, // GPX 开关（可选注入，缺省默认显示）
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current.applicationContext
    // 健康数据（WEARABLE §9.5）：契约取不到 ⇒ 该行程没有健康样本 ⇒ 区块整块不出现。
    val healthRepository = rememberHealthRepository()
    val viewModel: TripDetailViewModel = viewModel(
        key = tripId,
        factory = viewModelFactory {
            initializer {
                TripDetailViewModel(
                    tripRepository,
                    mediaRepository,
                    tripId,
                    appContext,
                    blindWalkDao,
                    plannedRouteDao,
                    settingsRepository,
                    healthRepository,
                )
            }
        },
    )
    TripDetailContent(
        viewModel = viewModel,
        onBack = onBack,
        onDeleted = onDeleted,
        onExportTrip = onExportTrip,
        onShareTrip = onShareTrip,
        onExportGpx = onExportGpx,
        modifier = modifier,
    )
}

@Composable
private fun TripDetailContent(
    viewModel: TripDetailViewModel,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    onExportTrip: ((tripId: String, tripName: String) -> Unit)?,
    onShareTrip: (String, String) -> Unit,
    onExportGpx: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val gpxNote = stringResource(CoreR.string.hist_gpx_note)
    var focusMarker by remember { mutableStateOf<MarkerEntity?>(null) }
    var showRename by remember { mutableStateOf(false) }
    var showNote by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    // N-56：删除完成是一次性事件，不是粘性状态 —— 用 SharedFlow 收集，
    // 复用同一个 ViewModel 实例（同一个 tripId 再次进入）时不会被历史事件重放触发秒退。
    LaunchedEffect(viewModel) {
        viewModel.deletedEvent.collect { onDeleted() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            // N-11：targetSdk 35 强制 edge-to-edge，状态栏会压住顶部的返回按钮与标题
            .statusBarsPadding()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // F-HIS-20 顶部：返回 + 名称 + 日期（重命名/改备注后 trip Flow 自动刷新）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp),
        ) {
            IconButton(onClick = onBack) {
                // L-15：TalkBack 需要一个可读名称
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(CoreR.string.common_action_back),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.trip?.name ?: stringResource(CoreR.string.hist_detail_loading),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                )
                state.trip?.let { trip ->
                    Text(
                        text = formatEpoch(trip.startTime, DATE_FORMAT),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // N-33：记录不存在时重命名无意义
            if (state.trip != null) {
                IconButton(onClick = { showRename = true }) {
                    Icon(Icons.Filled.Edit, contentDescription = stringResource(CoreR.string.hist_detail_action_rename))
                }
            }
        }

        if (state.loading && state.trip == null) {
            Text(
                text = stringResource(CoreR.string.hist_detail_loading),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(24.dp),
            )
            return@Column
        }

        // N-33：行程不存在（例如被删除后从通知/深链重新进入）时，原实现是
        // `val trip = state.trip ?: return@Column`——标题栏下方完全空白，用户既看不到
        // 原因也没有出路，只能靠系统返回键。这里补一个明确的终态 + 返回按钮。
        if (state.trip == null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(CoreR.string.hist_detail_not_found),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedButton(onClick = onBack) {
                    Text(text = stringResource(CoreR.string.hist_detail_back))
                }
            }
            return@Column
        }
        // ⚠ 审查修复：STD-4-01 —— 禁 `!!`；上面已判过 null ⇒ 这里显式断言
        val trip = requireNotNull(state.trip) { "行程还没加载出来" }

        // F-HIS-21 地图区（P-11 原型：固定高度，切 Tab 时保持可见，标记点击定位 F-HIS-27）
        TripMap(
            segments = state.segments,
            plannedSegments = state.plannedSegments,
            markers = state.markers,
            focus = focusMarker,
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .padding(horizontal = 12.dp),
        )

        // P-11 tabs：概览 / 图表 / 分段 / 标记 / 照片（原型 .tabs，seg 风格）
        var tab by rememberSaveable { mutableStateOf(DetailTab.OVERVIEW) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(3.dp),
        ) {
            DetailTab.entries.forEach { t ->
                DetailTabItem(
                    label = stringResource(detailTabLabel(t)),
                    selected = tab == t,
                    onClick = { tab = t },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Tab 内容（每页独立滚动）
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                DetailTab.OVERVIEW -> {
                    // F-HIS-22 概览 12 项 + F-HIS-26 上山/下山（原型 ov 含去程/返程）
                    item { OverviewGrid(trip) }
                    // 健康数据（WEARABLE §9.5 / F-WEAR-34）：**没有样本 ⇒ 整块不出现**（不留空壳、不显示「—」）
                    // 区块内按「指标全集」逐项列出（缺项显示「—」），每项标注来源。
                    state.healthSummary?.let { summary ->
                        // ⚠⚠ **审查修复：SPC-7-04** —— 把「**按来源分组**」的统计传进去
                        //   （PRD `F-WEAR-25`）⇒ ⇒ 多源并存时**每个来源各自的**统计都能显示
                        //   ⇒ ⇒ **绝不混算**成用户没测过的平均值。
                        item {
                            HealthDataBlock(
                                summary = summary,
                                bySource = state.healthSummaryBySource,
                                trip = trip,
                            )
                        }
                    }
                    // 关联计划 / 盲步目标（v0.7）：两者都没有时不占空 item
                    if (state.plannedRouteName != null || state.hasBlindWalk) {
                        item { LinkedInfoBlock(state) }
                    }
                    item { SectionTitle(stringResource(CoreR.string.hist_detail_section_legs)) }
                    item {
                        val legs = state.legs
                        if (legs == null) {
                            Text(
                                text = stringResource(CoreR.string.hist_legs_none),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) {
                                LegCard(
                                    title = stringResource(CoreR.string.hist_leg_up),
                                    leg = legs.uphill,
                                    modifier = Modifier.weight(1f),
                                )
                                LegCard(
                                    title = stringResource(CoreR.string.hist_leg_down),
                                    leg = legs.downhill,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                DetailTab.CHARTS -> {
                    // F-HIS-23/24 图表（M4-A：海拔曲线 + 每公里配速）
                    item { AltitudeChartCard(state.altitudeSeries) }
                    item { PaceChartCard(state.kmSplits) }
                }

                DetailTab.SPLITS -> {
                    // F-HIS-25 分段表
                    if (state.kmSplits.isEmpty() && state.gainSplits.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(CoreR.string.hist_splits_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                    if (state.kmSplits.isNotEmpty()) item { KmSplitsTable(state.kmSplits) }
                    if (state.gainSplits.isNotEmpty()) item { GainSplitsTable(state.gainSplits) }
                }

                DetailTab.MARKERS -> {
                    // F-HIS-27 标记列表（点击 → 地图定位）
                    if (state.markers.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(CoreR.string.hist_markers_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                    items(state.markers, key = { it.id }) { marker ->
                        MarkerRow(marker = marker, onClick = { focusMarker = marker })
                    }
                }

                DetailTab.PHOTOS -> {
                    // F-HIS-28 / F-MEDIA-40 照片（±30min / 轨迹 500m 匹配）
                    val photos = state.photos
                    if (photos == null) {
                        item {
                            Text(
                                text = stringResource(CoreR.string.hist_photos_no_permission),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    } else if (photos.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(CoreR.string.hist_photos_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    } else {
                        item { SectionTitle(stringResource(CoreR.string.hist_media_section)) }
                        item { MediaStrip(photos) }
                    }
                }
            }
        }

        // F-HIS-30 操作栏（常驻底部，任意 Tab 可用）
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            OutlinedButton(onClick = { showNote = true }, modifier = Modifier.weight(1f)) {
                Text(stringResource(CoreR.string.hist_detail_action_note), maxLines = 1)
            }
            OutlinedButton(onClick = { showDelete = true }, modifier = Modifier.weight(1f)) {
                Text(stringResource(CoreR.string.common_action_delete), maxLines = 1)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .navigationBarsPadding(),
        ) {
            // F-IO-01 单条导出（M4 接线）
            OutlinedButton(
                enabled = onExportTrip != null,
                onClick = { onExportTrip?.invoke(trip.id, trip.name) },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(CoreR.string.hist_detail_action_export), maxLines = 1)
            }
            // 分享按钮复活（v0.7）：app 层负责 ACTION_SEND
            OutlinedButton(
                onClick = { onShareTrip(trip.id, trip.name) },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(CoreR.string.hist_detail_action_share), maxLines = 1)
            }
            // 导出 GPX（F-IO-04 / F-IO-16）：开关仅由设置 ioExtraFormats 决定；
            // 触发后用 Toast 提示 GPX 丢弃项说明，写入由 app 层 SAF 接线。
            if (state.gpxEnabled) {
                OutlinedButton(
                    onClick = {
                        onExportGpx(trip.id, trip.name)
                        Toast.makeText(context, gpxNote, Toast.LENGTH_LONG).show()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(CoreR.string.common_export_gpx), maxLines = 1)
                }
            }
        }
    }

    if (showRename) {
        var nameInput by remember { mutableStateOf(state.trip?.name ?: "") }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text(stringResource(CoreR.string.hist_detail_action_rename)) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    placeholder = { Text(stringResource(CoreR.string.hist_detail_rename_hint)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.rename(nameInput)
                    showRename = false
                }) { Text(stringResource(CoreR.string.common_action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    if (showNote) {
        var noteInput by remember { mutableStateOf(state.trip?.note ?: "") }
        AlertDialog(
            onDismissRequest = { showNote = false },
            title = { Text(stringResource(CoreR.string.hist_detail_action_note)) },
            text = {
                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    placeholder = { Text(stringResource(CoreR.string.hist_detail_note_hint)) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateNote(noteInput)
                    showNote = false
                }) { Text(stringResource(CoreR.string.common_action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showNote = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    if (showDelete) {
        val tripName = state.trip?.name ?: ""
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(CoreR.string.common_action_delete)) },
            text = { Text(stringResource(CoreR.string.hist_detail_delete_confirm, tripName)) },
            confirmButton = {
                TextButton(onClick = {
                    showDelete = false
                    viewModel.delete()
                }) { Text(stringResource(CoreR.string.common_action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }
}

/** 关联计划名 + 盲步目标/坐标（v0.7）；两者皆无时由调用方不渲染本块。 */
@Composable
private fun LinkedInfoBlock(state: TripDetailUiState) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        state.plannedRouteName?.let { name ->
            Text(
                text = stringResource(CoreR.string.hist_plan_linked, name),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (state.hasBlindWalk) {
            val target = state.blindTargetLabel?.takeIf { it.isNotBlank() }
                ?: stringResource(CoreR.string.hist_blind_unknown)
            Text(
                text = stringResource(CoreR.string.hist_blind_target, target),
                style = MaterialTheme.typography.bodyMedium,
            )
            val lat = state.blindTargetLat
            val lng = state.blindTargetLng
            if (lat != null && lng != null) {
                // 坐标是数值而非文案，直接按 GCJ-02 小数度格式化显示
                Text(
                    text = String.format(Locale.ROOT, "%.5f, %.5f", lat, lng),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** F-HIS-28 / F-MEDIA-40 照片缩略图条（横向滑动）；视频首帧 + 播放角标 + 时长（F-MEDIA-22）。 */
@Composable
private fun MediaStrip(photos: List<MediaIndexEntity>, modifier: Modifier = Modifier) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(photos, key = { it.uri }) { m ->
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                val ctx = LocalContext.current
                val model = remember(m.uri) {
                    ImageRequest.Builder(ctx)
                        .data(m.uri)
                        .apply { if (m.mediaType == "VIDEO") videoFrameMillis(0) }
                        .crossfade(true)
                        .build()
                }
                AsyncImage(
                    model = model,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (m.mediaType == "VIDEO") {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(28.dp),
                    )
                    m.durationMs?.let { d ->
                        Text(
                            text = Formatters.durationText(d / 1000),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 地图（F-HIS-21）：红色轨迹按 segment 分段绘制（跨段不连线），关联计划画蓝色 Polyline，标记按类型着色。 */
@Composable
private fun TripMap(
    segments: List<List<com.gohiking.core.model.LatLngValue>>,
    plannedSegments: List<List<com.gohiking.core.model.LatLngValue>>,
    markers: List<MarkerEntity>,
    focus: MarkerEntity?,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // PRD 6.7「轨迹线宽」：thin/medium/thick → 6/8/10dp（默认 8dp，同 F-REC-03）
    val mapStyle by MapDisplayProvider.style.collectAsStateWithLifecycle()
    val trackWidthPx = with(LocalDensity.current) { mapStyle.trackWidthDp.dp.toPx() }

    // 隐私合规：进入本页前 Root 层 PrivacyGate 已同意；此处调用幂等（DEV §1.5 红线）
    val mapView = remember {
        MapsInitializer.updatePrivacyShow(context, true, true)
        MapsInitializer.updatePrivacyAgree(context, true)
        MapView(context).apply {
            onCreate(null)
            map.uiSettings.isZoomControlsEnabled = false
        }
    }
    // PRD 2080：深色主题下底图切高德夜间样式（详情页原本只有标准底图，satellite 恒为 false）
    val isDark = LocalIsDarkTheme.current
    LaunchedEffect(isDark) {
        mapView.map.mapType = AmapMapType.of(isDark, satellite = false)
    }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> mapView.onResume()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // N-19：从上一页返回时 Activity 并未 pause，直接 onDestroy() 会让 AMap
            // 内部 GL 资源与监听器释放顺序错乱（地图黑屏/瓦片不刷新/偶发崩溃）。
            // 必须保证 pause → destroy 的调用顺序（与 MainActivity 的修法一致）。
            mapView.onPause()
            mapView.onDestroy()
        }
    }

    // 数据就绪后重建 overlay（每次都全量重建，量级 = 抽稀后点数 + 标记数，无性能问题）
    LaunchedEffect(segments, plannedSegments, markers) {
        val aMap = mapView.map
        aMap.clear()
        val all = ArrayList<LatLng>()
        for (seg in segments) {
            val latLngs = seg.map { LatLng(it.latitude, it.longitude) }
            all.addAll(latLngs)
            if (latLngs.size >= 2) {
                aMap.addPolyline(
                    PolylineOptions()
                        .addAll(latLngs)
                        .width(trackWidthPx)
                        .color(TRACK_RED), // 红色轨迹 #E24B4A（F-REC-03 / F-HIS-21）
                )
            }
        }
        // v0.7：关联计划蓝线（解码 planned_leg.polylineJson），与红轨迹同屏、同 bounds
        for (seg in plannedSegments) {
            val latLngs = seg.map { LatLng(it.latitude, it.longitude) }
            all.addAll(latLngs)
            if (latLngs.size >= 2) {
                aMap.addPolyline(
                    PolylineOptions()
                        .addAll(latLngs)
                        .width(trackWidthPx)
                        .color(PLAN_BLUE),
                )
            }
        }
        for (m in markers) {
            // F-REC-42：手动标记橙色；登顶红旗 M1 用红色 marker 表达（自定义图标 M4 打磨）
            val hue = when (m.type) {
                "SUMMIT" -> BitmapDescriptorFactory.HUE_RED
                "MANUAL" -> BitmapDescriptorFactory.HUE_ORANGE
                else -> BitmapDescriptorFactory.HUE_AZURE
            }
            aMap.addMarker(
                MarkerOptions()
                    .position(LatLng(m.latitude, m.longitude))
                    .icon(BitmapDescriptorFactory.defaultMarker(hue)),
            )
        }
        if (all.isNotEmpty()) {
            val builder = LatLngBounds.Builder()
            all.forEach { builder.include(it) }
            aMap.moveCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 80))
        }
    }

    // 标记列表点击定位（F-HIS-27）
    LaunchedEffect(focus) {
        focus?.let { m ->
            mapView.map.moveCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(m.latitude, m.longitude), 16f),
            )
        }
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

/** F-HIS-22 概览 12 项，两列排布。 */
@Composable
private fun OverviewGrid(trip: TripEntity) {
    val unknown = stringResource(CoreR.string.common_stat_unknown)
    val cells = listOf(
        stringResource(CoreR.string.rec_stat_distance) to Formatters.distanceText(trip.distanceM),
        stringResource(CoreR.string.hist_overview_total_duration) to Formatters.durationText(trip.durationSec),
        stringResource(CoreR.string.rec_stat_duration) to Formatters.durationText(trip.movingDurationSec),
        stringResource(CoreR.string.hist_overview_paused) to Formatters.durationText(trip.pausedDurationSec),
        // ⚠ `metersText` 对 null 返回 null ⇒ 统一走 `unknown`（不再把「没测到」显示成 0 m）
        stringResource(CoreR.string.rec_stat_climb) to (Formatters.metersText(trip.totalAscentM) ?: unknown),
        stringResource(CoreR.string.hist_overview_descent) to (Formatters.metersText(trip.totalDescentM) ?: unknown),
        stringResource(CoreR.string.hist_overview_max_alt) to (trip.maxAltitudeM?.let { Formatters.metersText(it) } ?:
            unknown),
        stringResource(CoreR.string.hist_overview_min_alt) to (trip.minAltitudeM?.let { Formatters.metersText(it) } ?:
            unknown),
        stringResource(CoreR.string.hist_overview_avg_speed) to (Formatters.speedText(trip.avgSpeedMps) ?: unknown),
        stringResource(CoreR.string.hist_overview_avg_pace) to (Formatters.paceText(trip.avgPaceSecPerKm) ?: unknown),
        stringResource(CoreR.string.rec_stat_steps) to (if (trip.steps >= 0) trip.steps.toString() else unknown),
        stringResource(CoreR.string.hist_overview_calories) to (Formatters.kcalText(trip.caloriesKcal) ?: unknown),
    )
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            cells.chunked(2).forEach { row ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    row.forEach { (label, value) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = value,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LegCard(title: String, leg: LegSummary, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = Formatters.distanceText(leg.distanceM),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = Formatters.durationText(leg.movingSec),
                style = MaterialTheme.typography.bodySmall,
            )
            // ⚠ 审查修复：`metersText` 对 null 返回 null ⇒ 直接拼接会得到 "↑null"。
            //   两段各自「有值才显示」，都没有就整行不画。
            val legParts = listOfNotNull(
                Formatters.metersText(leg.ascentM)?.let { "↑$it" },
                Formatters.metersText(leg.descentM)?.let { "↓$it" },
            )
            if (legParts.isNotEmpty()) {
                Text(
                    text = legParts.joinToString(" "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** F-HIS-27 标记行：类型徽章（本地化生成，PRD 7.1 禁用 label 快照）+ 时间 + 备注 + 海拔。 */
@Composable
private fun MarkerRow(marker: MarkerEntity, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(markerTypeLabel(marker.type)),
                    style = MaterialTheme.typography.labelMedium,
                    color = markerTypeColor(marker.type),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = formatEpoch(marker.timestamp, MARKER_TIME_FORMAT),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // ⚠ 只有**确实有海拔**时才画这一行（`marker.altitude == null` ⇒ 不显示，
                //   而不是显示一个占位符 —— 这一行本身就是可选的）
                marker.altitude?.let { alt ->
                    Formatters.metersText(alt)?.let { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                } ?: Spacer(Modifier.weight(1f))
            }
            marker.note?.takeIf { it.isNotBlank() }?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}

/** 标记类型 → 本地化文案（PRD 7.1：展示必须按 type 结构化生成本地化文案） */
private fun markerTypeLabel(type: String): Int = when (type) {
    "SUMMIT" -> CoreR.string.hist_marker_type_summit
    "MANUAL" -> CoreR.string.hist_marker_type_manual
    "ALERT_DISTANCE" -> CoreR.string.hist_marker_type_alert_distance
    "ALERT_ASCENT" -> CoreR.string.hist_marker_type_alert_ascent
    "ALERT_DESCENT" -> CoreR.string.hist_marker_type_alert_descent
    else -> CoreR.string.hist_marker_type_unknown
}

private fun markerTypeColor(type: String) = when (type) {
    "SUMMIT" -> androidx.compose.ui.graphics.Color(0xFFE53935)
    "MANUAL" -> androidx.compose.ui.graphics.Color(0xFFF57C00)
    else -> androidx.compose.ui.graphics.Color(0xFF1E88E5)
}

private val TRACK_RED = 0xFFE24B4A.toInt() // PRD F-REC-03 权威色值
private val PLAN_BLUE = 0xFF1E88E5.toInt() // 关联计划线（v0.7，与红轨迹同屏）

// DateTimeFormatter 线程安全且不可变，无需 ThreadLocal（K2 起 SimpleDateFormat?.get() 可空告警）
private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
private val MARKER_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

/** epoch millis → 本地时区格式化（DateTimeFormatter 线程安全） */
private fun formatEpoch(ms: Long, fmt: DateTimeFormatter): String =
    fmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/** P-11 详情页 5-Tab（原型 .tabs：概览/图表/分段/标记/照片）。 */
private enum class DetailTab { OVERVIEW, CHARTS, SPLITS, MARKERS, PHOTOS }

@Composable
private fun detailTabLabel(tab: DetailTab): Int = when (tab) {
    DetailTab.OVERVIEW -> CoreR.string.hist_detail_section_overview
    DetailTab.CHARTS -> CoreR.string.hist_detail_section_charts
    DetailTab.SPLITS -> CoreR.string.hist_detail_section_splits
    DetailTab.MARKERS -> CoreR.string.hist_detail_section_markers
    DetailTab.PHOTOS -> CoreR.string.hist_media_section
}

/** P-11 Tab 单元（Surface2 底、选中白底浮起，与 P-03/P-05 seg 同款）。 */
@Composable
private fun DetailTabItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
