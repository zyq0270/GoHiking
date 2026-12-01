// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.plan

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.Polyline
import com.amap.api.maps.model.PolylineOptions
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.designsystem.theme.GhColors
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.elevation.ElevationRepository
import com.gohiking.core.map.route.RouteSearchClient
import com.gohiking.core.resources.R as CoreR

/**
 * 计划详情编辑页（P-07→详情，需求③）：
 * 地图上显示该计划去程（蓝实线）/ 返程（深蓝虚线）与可拖动起终点 marker；
 * 调整后「重新规划去程 / 原路返回 / 重新规划返程」重算；开关添加途经点后
 * 点地图加中间点；保存同事务替换 legs + waypoints（爬升 DEM 重评，H-06 不可用为 null）。
 */
@Composable
fun PlanDetailScreen(
    routeId: String,
    routeDao: PlannedRouteDao,
    routeClient: RouteSearchClient,
    elevationRepository: ElevationRepository,
    onBack: () -> Unit,
    onStartWithPlan: (String) -> Unit = {}, // F-PLAN-47：按此计划去走（app 层启动记录并关联该计划）
    currentLatLng: LatLng? = null, // F-PLAN-45：当前定位（app 层传入；null 时不判偏航）
    modifier: Modifier = Modifier,
): Unit {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewModel: PlanDetailViewModel = viewModel(
        key = routeId,
        factory = viewModelFactory {
            initializer {
                PlanDetailViewModel(
                    routeId = routeId,
                    routeDao = routeDao,
                    routeClient = routeClient,
                    queryElevation = elevationRepository::query,
                )
            }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()

    // “按此计划去走”必须先让当前编辑落库；保存仍在进行或失败时绝不带着旧路线启动。
    var startAfterSave by remember(routeId) { mutableStateOf(false) }
    LaunchedEffect(
        startAfterSave,
        state.saving,
        state.planning,
        state.dirty,
        state.saveFailed,
        state.planFailed,
    ) {
        if (!startAfterSave || state.saving || state.planning) return@LaunchedEffect
        startAfterSave = false
        if (!state.dirty && !state.saveFailed && !state.planFailed) onStartWithPlan(routeId)
    }

    // F-PLAN-45：当前定位到计划线的横向偏离（纯函数 OffRouteCalc，供单测）；currentLatLng 为 null 时不判定
    val offRouteDistance = currentLatLng?.let { here ->
        val planLine = state.outboundPoints + state.returnPoints
        OffRouteCalc.crossTrackDistanceM(
            here.longitude to here.latitude,
            planLine.map { it.longitude to it.latitude },
        )
    }
    val offRoute = offRouteDistance?.let { OffRouteCalc.isOffRoute(it) } ?: false

    // 隐私合规必须早于 MapView 创建（红线，重复调用幂等）
    val trackWidthPx = with(LocalDensity.current) { 8.dp.toPx() }
    val planWidthPx = with(LocalDensity.current) { 6.dp.toPx() }
    var waypointMode by rememberSaveable { mutableStateOf(false) }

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
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // N-19：pause → destroy 顺序（与首页修法一致）
            mapView.onPause()
            mapView.onDestroy()
        }
    }

    // 折线：去程蓝实线 + 返程深蓝虚线（自持引用，不用 aMap.clear() 以免清掉 markers）
    val polylineRefs = remember { mutableListOf<Polyline>() }
    LaunchedEffect(state.outboundPoints, state.returnPoints, trackWidthPx, planWidthPx) {
        val aMap = mapView.map
        polylineRefs.forEach { it.remove() }
        polylineRefs.clear()
        if (state.outboundPoints.size >= 2) {
            polylineRefs += aMap.addPolyline(
                PolylineOptions()
                    .addAll(state.outboundPoints)
                    .width(trackWidthPx)
                    .color(0xFF2F80ED.toInt())
                    .zIndex(5f),
            )
        }
        if (state.returnPoints.size >= 2) {
            polylineRefs += aMap.addPolyline(
                PolylineOptions()
                    .addAll(state.returnPoints)
                    .width(planWidthPx)
                    .color(0xFF1B4F9C.toInt())
                    .setDottedLine(true)
                    // 用户反馈 E1：原路返回时返程虚线与去程实线重合，zIndex 须更高才不被遮盖
                    .zIndex(7f),
            )
        }
    }

    // marker：可拖动起终点（F-PLAN-06）+ 途经点序号；路线变更后重建
    val markerTargets = remember { mutableMapOf<Marker, SelectTarget>() }
    val allMarkers = remember { mutableListOf<Marker>() }
    LaunchedEffect(state.start, state.end, state.waypoints, state.outboundPoints, state.returnPoints) {
        val aMap = mapView.map
        allMarkers.forEach { it.remove() }
        allMarkers.clear()
        markerTargets.clear()
        state.start?.let { p ->
            val m = aMap.addMarker(
                MarkerOptions()
                    .position(p)
                    .title(context.getString(CoreR.string.plan_target_start))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_GREEN))
                    .draggable(true),
            )
            markerTargets[m] = SelectTarget.START
            allMarkers += m
        }
        state.end?.let { p ->
            val m = aMap.addMarker(
                MarkerOptions()
                    .position(p)
                    .title(context.getString(CoreR.string.plan_target_end))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
                    .draggable(true),
            )
            markerTargets[m] = SelectTarget.END
            allMarkers += m
        }
        state.waypoints.forEachIndexed { i, wp ->
            val m = aMap.addMarker(
                MarkerOptions()
                    .position(wp)
                    .title((i + 1).toString())
                    .icon(BitmapDescriptorFactory.fromBitmap(numberedWaypointBitmap(i + 1)))
                    .draggable(false),
            )
            allMarkers += m
        }
        aMap.setOnMarkerDragListener(object : AMap.OnMarkerDragListener {
            override fun onMarkerDragStart(marker: Marker) = Unit
            override fun onMarkerDrag(marker: Marker) = Unit
            override fun onMarkerDragEnd(marker: Marker): Unit {
                markerTargets[marker]?.let { target ->
                    if (target == SelectTarget.START) viewModel.moveStart(marker.position)
                    else viewModel.moveEnd(marker.position)
                }
            }
        })
    }

    // 相机：仅随路线内容变化 fit（拖动 marker 不触发，避免视角跳走）
    LaunchedEffect(state.outboundPoints, state.returnPoints) {
        val pts = state.outboundPoints + state.returnPoints
        if (pts.isNotEmpty()) {
            val builder = LatLngBounds.Builder()
            pts.forEach { builder.include(it) }
            mapView.map.moveCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 120))
        }
    }

    // 地图点击：waypointMode 开启时添加中间点
    LaunchedEffect(waypointMode) {
        mapView.map.setOnMapClickListener { latLng ->
            if (waypointMode) viewModel.addWaypoint(latLng)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // appbar：返回 + 计划名
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(CoreR.string.common_action_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = state.routeName,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (state.dirty && !state.saving) {
                Text(
                    text = stringResource(CoreR.string.plan_detail_unsaved),
                    fontSize = 10.sp,
                    color = GhColors.TagOrangeFg,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(GhColors.TagOrangeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }

        // 地图（需求③：路线 + 可拖动起终点 + 点选加中间点）
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
            if (state.loading) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
            if (waypointMode) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xCC1B1F24),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp),
                ) {
                    Text(
                        text = stringResource(CoreR.string.plan_manual_hint),
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            // F-PLAN-45：横向偏离 > 200m 显示 plan_off_route（纯函数计算，绝不编造）
            if (offRoute && offRouteDistance != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = if (waypointMode) 44.dp else 8.dp),
                ) {
                    Text(
                        text = stringResource(CoreR.string.plan_off_route, Formatters.distanceText(offRouteDistance)),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            if (state.planFailed || state.saveFailed) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = if (waypointMode) 44.dp else 8.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (state.saveFailed) CoreR.string.rec_save_failed else CoreR.string.plan_route_failed,
                        ),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // 底部控制卡
        Surface(
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                // 段概要
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(
                            CoreR.string.plan_leg_out_value_inline,
                            Formatters.distanceText(state.outboundDistM),
                            Formatters.durationText(state.outboundDurS),
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    Text(
                        text = if (state.hasReturn) {
                            stringResource(
                                CoreR.string.plan_leg_ret_value_inline,
                                Formatters.distanceText(state.returnDistM),
                                Formatters.durationText(state.returnDurS),
                            )
                        } else {
                            stringResource(CoreR.string.common_stat_unknown)
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                // 爬升/海拔/耗时/难度均为 DEM 估算（F-PLAN-46 估算标注语义）；不可用显示「—」/ plan_no_elevation，绝不编造
                val unknown = stringResource(CoreR.string.plan_est_unknown)
                DetailSummaryRow(
                    stringResource(CoreR.string.plan_est_ascent),
                    state.estimatedAscentM?.let { Formatters.metersText(it) } ?: unknown,
                )
                DetailSummaryRow(
                    stringResource(CoreR.string.plan_est_peak),
                    state.maxAltitudeM?.let { Formatters.metersText(it) } ?: unknown,
                )
                DetailSummaryRow(
                    stringResource(CoreR.string.plan_est_duration),
                    state.durationSec?.let { Formatters.durationText(it) } ?: unknown,
                )
                DetailSummaryRow(
                    stringResource(CoreR.string.plan_difficulty_label),
                    state.difficulty?.let { detailDifficultyText(it) } ?: unknown,
                )
                if (state.elevationUnavailable) {
                    Text(
                        text = stringResource(CoreR.string.plan_no_elevation),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // F-PLAN-47：按此计划去走（底部主行动作，直达记录）
                Button(
                    onClick = {
                        if (startAfterSave) return@Button
                        startAfterSave = true
                        if (state.dirty) viewModel.save()
                    },
                    enabled = !state.loading && !state.notFound && !state.planning && !state.saving &&
                        !state.planFailed && !state.saveFailed && state.outboundPoints.size >= 2,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(CoreR.string.plan_action_start))
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                Spacer(Modifier.height(8.dp))

                // 规划操作（需求③）
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.replanOutbound() },
                        enabled = !state.planning && !state.saving && state.start != null && state.end != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(CoreR.string.plan_detail_replan_out), maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { viewModel.returnBack() },
                        enabled = !state.planning && !state.saving && state.outboundPoints.size >= 2,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(CoreR.string.plan_detail_return_back), maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { viewModel.replanReturn() },
                        enabled = !state.planning && !state.saving && state.start != null && state.end != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(CoreR.string.plan_detail_replan_ret), maxLines = 1)
                    }
                }

                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                Spacer(Modifier.height(8.dp))

                // 途经点（需求③：手动加中间点）
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(CoreR.string.plan_detail_add_wp),
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(CoreR.string.plan_waypoint_count, state.waypoints.size),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Switch(checked = waypointMode, onCheckedChange = { waypointMode = it })
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    OutlinedButton(
                        onClick = { viewModel.undoWaypoint() },
                        enabled = state.waypoints.isNotEmpty() && !state.saving,
                    ) {
                        Text(stringResource(CoreR.string.plan_manual_undo))
                    }
                    OutlinedButton(
                        onClick = { viewModel.clearWaypoints() },
                        enabled = state.waypoints.isNotEmpty() && !state.saving,
                    ) {
                        Text(stringResource(CoreR.string.plan_manual_clear))
                    }
                    Button(
                        onClick = { viewModel.save() },
                        enabled = state.dirty && !state.planning && !state.saving && state.outboundPoints.size >= 2,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (state.saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(
                                stringResource(
                                    if (state.dirty) CoreR.string.plan_detail_save else CoreR.string.plan_saved,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 段概要 kv 行（标签走资源，值为真实估算或「—」）。 */
@Composable
private fun DetailSummaryRow(label: String, value: String): Unit {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun detailDifficultyText(name: String): String = when (name) {
    "EASY" -> stringResource(CoreR.string.plan_difficulty_easy)
    "MODERATE" -> stringResource(CoreR.string.plan_difficulty_moderate)
    "HARD" -> stringResource(CoreR.string.plan_difficulty_hard)
    "CHALLENGING" -> stringResource(CoreR.string.plan_difficulty_challenging)
    else -> stringResource(CoreR.string.plan_est_unknown)
}

private fun numberedWaypointBitmap(number: Int): android.graphics.Bitmap {
    val size = 64
    val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF9B51E0.toInt()
        style = android.graphics.Paint.Style.FILL
    }
    canvas.drawCircle(size / 2f, size / 2f, size / 2f - 2f, paint)
    paint.color = android.graphics.Color.WHITE
    paint.textSize = size * 0.5f
    paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
    paint.textAlign = android.graphics.Paint.Align.CENTER
    val baseline = size / 2f - (paint.descent() + paint.ascent()) / 2f
    canvas.drawText(number.toString(), size / 2f, baseline, paint)
    return bitmap
}