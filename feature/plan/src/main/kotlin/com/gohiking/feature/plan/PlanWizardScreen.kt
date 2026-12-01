// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.plan

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.elevation.ElevationRepository
import com.gohiking.core.location.LocationProvider
import com.gohiking.core.map.route.RouteSearchClient
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.model.Difficulty
import com.gohiking.core.resources.R as CoreR

/**
 * 新建计划向导（docs/archive/新建计划-交互设计.md）：五步（起点/终点/去程/返程/保存）
 * 步骤条可任意往返；草稿态不落库，步骤⑤统一保存；起终点变更触发失效联动。
 */
@Composable
fun PlanWizardScreen(
    routeDao: PlannedRouteDao,
    routeClient: RouteSearchClient,
    searchClient: com.gohiking.core.map.search.AmapSearchClient,
    locationProvider: LocationProvider,
    elevationRepository: ElevationRepository,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    modifier: Modifier = Modifier,
): Unit {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewModel: PlanWizardViewModel = viewModel(
        key = "wizard",
        factory = viewModelFactory {
            initializer {
                PlanWizardViewModel(
                    routeDao = routeDao,
                    routeClient = routeClient,
                    searchClient = searchClient,
                    locationProvider = locationProvider,
                    queryElevation = elevationRepository::query,
                    appContext = context.applicationContext,
                    elevationUnavailableReason = elevationRepository.lastUnavailableReason,
                )
            }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // 用户反馈 ⑤：每次**进入**向导都是全新草稿（放弃/保存后不再带出旧起终点）。
    //
    // ⚠⚠ 审查修复：原实现是 `LaunchedEffect(Unit) { resetDraft() }` —— 它会在
    //   **每次进入新组合**时执行，而 `viewModel(key = "wizard")` 刻意让 VM 跨配置变更存活
    //   ⇒ 旋转屏幕 / 系统回收后重建 / 多窗口切换都会把用户已选好的起终点、候选线路、
    //   返程模式**全部抹掉**，且没有任何提示。
    //   ⇒ 用 `rememberSaveable` 记住「本 VM 实例已经初始化过」：配置变更后重建时不再清空，
    //     而真正**重新进入**向导（VM 被销毁后重建）时会重新走一次 reset。
    var draftInitialized by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!draftInitialized) {
            viewModel.resetDraft()
            draftInitialized = true
        }
    }
    var showDiscard by remember { mutableStateOf(false) }
    var deleteWpIndex by remember { mutableStateOf<Int?>(null) }

    val trackWidthPx = with(LocalDensity.current) { 8.dp.toPx() }
    val candWidthPx = with(LocalDensity.current) { 4.dp.toPx() }

    val mapView = remember {
        MapsInitializer.updatePrivacyShow(context, true, true)
        MapsInitializer.updatePrivacyAgree(context, true)
        MapView(context).apply {
            onCreate(null)
            map.uiSettings.isZoomControlsEnabled = false
        }
    }
    // PRD 2080：深色主题下底图切高德夜间样式（向导页原本只有标准底图，satellite 恒为 false）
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
            mapView.onPause()
            mapView.onDestroy()
        }
    }

    val currentState = rememberUpdatedState(state)
    val markerRefs = remember { mutableListOf<Marker>() }
    val markerTarget = remember { mutableStateOf<MutableMap<Marker, SelectTarget>>(mutableMapOf()) }
    val markerWpIndex = remember { mutableStateOf<MutableMap<Marker, Int>>(mutableMapOf()) }
    val polylineRefs = remember { mutableListOf<Polyline>() }

    // 单一渲染 effect：clear 后同帧重建全部折线与 marker（消除两 effect 互相 clear 的竞态）
    LaunchedEffect(
        state.start, state.end, state.manualWaypoints, state.returnWaypoints,
        state.candidates, state.chosenIndex, state.manualSegments, state.smartMode,
        state.outboundPoints, state.outboundStale, state.outboundReady,
        state.returnPoints, state.returnStale,
        state.returnCandidates, state.returnChosenIndex,
        trackWidthPx, candWidthPx,
    ) {
        val aMap = mapView.map
        polylineRefs.forEach { it.remove() }
        polylineRefs.clear()
        markerRefs.forEach { it.remove() }
        markerRefs.clear()
        markerTarget.value = mutableMapOf()
        markerWpIndex.value = mutableMapOf()
        // 智能候选三色同屏（浅蓝 / 中蓝 / 青绿），选中统一深蓝粗线高亮（F-PLAN-10~16）
        if (!state.outboundReady) {
            state.candidates.forEachIndexed { i, c ->
                if (c.path.points.size >= 2) {
                    val selected = i == state.chosenIndex
                    val lineColor = if (selected) 0xFF1B4F9C.toInt()
                    else WIZARD_CANDIDATE_COLORS[i % WIZARD_CANDIDATE_COLORS.size]
                    polylineRefs += aMap.addPolyline(
                        PolylineOptions()
                            .addAll(c.path.points)
                            .width(if (selected) trackWidthPx else candWidthPx)
                            .color(lineColor)
                            .zIndex(if (selected) 6f else 3f),
                    )
                }
            }
        }
        // 手动段（吸附实线蓝 / 直线虚线灰蓝）
        state.manualSegments.forEach { seg ->
            if (seg.points.size >= 2) {
                polylineRefs += aMap.addPolyline(
                    PolylineOptions()
                        .addAll(seg.points)
                        .width(candWidthPx)
                        .color(if (seg.snapped) 0xFF2F80ED.toInt() else 0xFF7FA6D9.toInt())
                        .setDottedLine(!seg.snapped)
                        .zIndex(4f),
                )
            }
        }
        // 定稿去程（蓝实线；失效半透明）
        if (state.outboundPoints.size >= 2 && state.outboundReady) {
            polylineRefs += aMap.addPolyline(
                PolylineOptions()
                    .addAll(state.outboundPoints)
                    .width(trackWidthPx)
                    .color(if (state.outboundStale) 0x662F80ED.toInt() else 0xFF2F80ED.toInt())
                    .zIndex(5f),
            )
        }
        // 返程（深蓝虚线；失效半透明）
        if (state.returnPoints.size >= 2) {
            polylineRefs += aMap.addPolyline(
                PolylineOptions()
                    .addAll(state.returnPoints)
                    .width(candWidthPx * 1.5f)
                    .color(if (state.returnStale) 0x661B4F9C.toInt() else 0xFF1B4F9C.toInt())
                    .setDottedLine(true)
                    // 用户反馈 E1/E2：原路返回时返程线与去程几何重合，zIndex 须高于去程实线(5)才不被遮盖
                    .zIndex(7f),
            )
        }
        // 返程候选预览（虚线；选中深蓝粗）
        if (!state.returnReady) {
            state.returnCandidates.forEachIndexed { i, c ->
                if (c.path.points.size >= 2) {
                    val selected = i == state.returnChosenIndex
                    polylineRefs += aMap.addPolyline(
                        PolylineOptions()
                            .addAll(c.path.points)
                            .width(if (selected) candWidthPx * 1.5f else candWidthPx)
                            .color(if (selected) 0xFF1B4F9C.toInt() else 0x995FB6F5.toInt())
                            .setDottedLine(true)
                            .zIndex(if (selected) 6f else 3f),
                    )
                }
            }
        }
        // markers：起点绿 / 终点红（可拖）；途经点紫序号（可拖/点击删除）
        state.start?.let { p ->
            val mk = aMap.addMarker(
                MarkerOptions().position(p.latLng)
                    .title(context.getString(CoreR.string.plan_target_start))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_GREEN))
                    .draggable(true),
            )
            markerRefs += mk
            markerTarget.value[mk] = SelectTarget.START
        }
        state.end?.let { p ->
            val mk = aMap.addMarker(
                MarkerOptions().position(p.latLng)
                    .title(context.getString(CoreR.string.plan_target_end))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
                    .draggable(true),
            )
            markerRefs += mk
            markerTarget.value[mk] = SelectTarget.END
        }
        state.manualWaypoints.forEachIndexed { i, wp ->
            val mk = aMap.addMarker(
                MarkerOptions().position(wp.latLng).title((i + 1).toString())
                    .icon(BitmapDescriptorFactory.fromBitmap(numberedWizardBitmap(i + 1)))
                    .draggable(true),
            )
            markerRefs += mk
            markerWpIndex.value[mk] = i
        }
        // 相机：包含全部兴趣点
        val pts = state.candidates.flatMap { it.path.points } +
            state.manualSegments.flatMap { it.points } +
            state.outboundPoints + state.returnPoints +
            listOfNotNull(state.start?.latLng, state.end?.latLng) +
            state.manualWaypoints.map { it.latLng } + state.returnWaypoints.map { it.latLng }
        if (pts.isNotEmpty()) {
            val builder = LatLngBounds.Builder()
            pts.forEach { builder.include(it) }
            aMap.moveCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 120))
        }
    }

    // 交互监听：注册一次，经 rememberUpdatedState 读取最新状态（避免闭包过期）
    DisposableEffect(Unit) {
        val aMap = mapView.map
        aMap.setOnMapClickListener { latLng ->
            val s = currentState.value
            when (s.step) {
                WizardStep.START -> viewModel.pickStart(PlanPoint(null, latLng))
                WizardStep.END -> viewModel.pickEnd(PlanPoint(null, latLng))
                WizardStep.OUTBOUND -> if (!s.smartMode) viewModel.addWaypoint(latLng)
                WizardStep.RETURN -> if (s.returnMode == WizardReturnMode.MANUAL) viewModel.addReturnWaypoint(latLng)
                else -> Unit
            }
        }
        aMap.setOnMarkerDragListener(object : AMap.OnMarkerDragListener {
            override fun onMarkerDragStart(marker: Marker) = Unit
            override fun onMarkerDrag(marker: Marker) = Unit
            override fun onMarkerDragEnd(marker: Marker): Unit {
                when (markerTarget.value[marker]) {
                    SelectTarget.START -> viewModel.pickStart(PlanPoint(null, marker.position))
                    SelectTarget.END -> viewModel.pickEnd(PlanPoint(null, marker.position))
                    else -> markerWpIndex.value[marker]?.let { idx -> viewModel.moveWaypoint(idx, marker.position) }
                }
            }
        })
        aMap.setOnMarkerClickListener { marker ->
            if (markerWpIndex.value.containsKey(marker)) {
                deleteWpIndex = markerWpIndex.value[marker]
                true
            } else {
                false
            }
        }
        // 需求（用户反馈 B1/B2）：点底图白色标签（POI）→ 直接带名称选中起点/终点；
        // POI 点击会同时触发地图点击回调，600ms 内忽略地图点击避免覆盖名称
        var lastPoiAt = 0L
        aMap.setOnPOIClickListener { poi ->
            lastPoiAt = System.currentTimeMillis()
            val s = currentState.value
            val name = poi.name?.takeIf { it.isNotBlank() } ?: return@setOnPOIClickListener
            val ll = poi.coordinate ?: return@setOnPOIClickListener
            when (s.step) {
                WizardStep.START -> viewModel.pickStart(PlanPoint(name, ll))
                WizardStep.END -> viewModel.pickEnd(PlanPoint(name, ll))
                else -> Unit
            }
        }
        aMap.setOnMapClickListener { latLng ->
            if (System.currentTimeMillis() - lastPoiAt < 600) return@setOnMapClickListener
            val s = currentState.value
            when (s.step) {
                WizardStep.START -> viewModel.pickStart(PlanPoint(null, latLng))
                WizardStep.END -> viewModel.pickEnd(PlanPoint(null, latLng))
                WizardStep.OUTBOUND -> if (!s.smartMode) viewModel.addWaypoint(latLng)
                WizardStep.RETURN -> if (s.returnMode == WizardReturnMode.MANUAL) viewModel.addReturnWaypoint(latLng)
                else -> Unit
            }
        }
        onDispose {
            aMap.setOnMapClickListener(null)
            aMap.setOnMarkerDragListener(null)
            aMap.setOnMarkerClickListener(null)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable { if (state.savedRouteId == null) showDiscard = true else onBack() },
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
                text = stringResource(CoreR.string.wizard_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (state.savedRouteId == null) {
                TextButton(onClick = {
                    viewModel.completeCheck()?.let { missing -> viewModel.setStep(missing) }
                        ?: viewModel.setStep(WizardStep.SAVE)
                }) {
                    Text(stringResource(CoreR.string.wizard_finish), fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WizardStep.entries.forEachIndexed { index, step ->
                val done = isStepDone(state, step)
                val current = state.step == step
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                current -> MaterialTheme.colorScheme.primary
                                done -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            },
                        )
                        .clickable { viewModel.setStep(step) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = (index + 1).toString(),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = when {
                            current -> MaterialTheme.colorScheme.onPrimary
                            done -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        },
                    )
                }
                if (index < WizardStep.entries.size - 1) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(2.dp)
                            .background(MaterialTheme.colorScheme.outline),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
            if (state.planning) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xCC1B1F24),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(CoreR.string.plan_planning), color = Color.White, fontSize = 12.sp)
                    }
                }
            }
            if (state.outboundStale || state.returnStale) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                ) {
                    Text(
                        text = stringResource(CoreR.string.wizard_stale),
                        fontSize = 11.sp,
                        color = Color(0xFF5A616B),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .navigationBarsPadding(),
            ) {
                when (state.step) {
                    WizardStep.START -> PointPickPanel(
                        step = state.step,
                        selected = state.start,
                        query = state.query,
                        suggestions = state.suggestions,
                        searching = state.searching,
                        searchHint = state.searchHint,
                        locating = state.locating,
                        onSearchInput = viewModel::onSearchInput,
                        onPick = viewModel::pickSuggestion,
                        onUseCurrent = viewModel::useCurrentLocation,
                        extraAction = null,
                    )

                    WizardStep.END -> PointPickPanel(
                        step = state.step,
                        selected = state.end,
                        query = state.query,
                        suggestions = state.suggestions,
                        searching = state.searching,
                        searchHint = state.searchHint,
                        locating = state.locating,
                        onSearchInput = viewModel::onSearchInput,
                        onPick = viewModel::pickSuggestion,
                        onUseCurrent = viewModel::useCurrentLocation,
                        extraAction = if (state.start != null) {
                            stringResource(CoreR.string.wizard_same_as_start)
                        } else {
                            null
                        },
                        onExtra = { viewModel.copyStartToEnd() },
                    )

                    WizardStep.OUTBOUND -> OutboundPanel(state, viewModel)
                    WizardStep.RETURN -> ReturnPanel(state, viewModel)
                    WizardStep.SAVE -> SavePanel(state, viewModel, onSaved)
                }
            }
        }
    }

    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text(stringResource(CoreR.string.wizard_discard)) },
            confirmButton = {
                TextButton(onClick = {
                    showDiscard = false
                    onBack()
                }) { Text(stringResource(CoreR.string.wizard_discard_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { showDiscard = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    deleteWpIndex?.let { idx ->
        AlertDialog(
            onDismissRequest = { deleteWpIndex = null },
            title = { Text(stringResource(CoreR.string.plan_manual_delete_waypoint)) },
            text = { Text(stringResource(CoreR.string.plan_wp_label, idx + 1)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeWaypoint(idx)
                    deleteWpIndex = null
                }) { Text(stringResource(CoreR.string.common_action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteWpIndex = null }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }
}

private fun isStepDone(state: WizardUiState, step: WizardStep): Boolean = when (step) {
    WizardStep.START -> state.start != null
    WizardStep.END -> state.end != null
    WizardStep.OUTBOUND -> state.outboundReady
    WizardStep.RETURN -> state.returnReady || state.returnMode == WizardReturnMode.SKIPPED
    WizardStep.SAVE -> state.savedRouteId != null
}
/** 步骤①/② 面板：搜索 + 联想 + 当前位置 +（终点）与起点相同 */
@Composable
private fun PointPickPanel(
    step: WizardStep,
    selected: PlanPoint?,
    query: String,
    suggestions: List<com.gohiking.core.map.search.Suggestion>,
    searching: Boolean,
    searchHint: String?,
    locating: Boolean,
    onSearchInput: (String) -> Unit,
    onPick: (Int) -> Unit,
    onUseCurrent: () -> Unit,
    extraAction: String?,
    onExtra: (() -> Unit)? = null,
): Unit {
    Column {
        Text(
            text = stringResource(
                CoreR.string.plan_target_active_pick,
                stringResource(
                    if (step == WizardStep.START) CoreR.string.plan_target_start else CoreR.string.plan_target_end,
                ),
                selected?.let { p ->
                    p.name ?: String.format(
                        java.util.Locale.ROOT,
                        "%.5f, %.5f",
                        p.latLng.latitude,
                        p.latLng.longitude,
                    )
                } ?: stringResource(CoreR.string.plan_point_unset),
            ),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = query,
            onValueChange = onSearchInput,
            placeholder = { Text(stringResource(CoreR.string.plan_search_hint)) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            trailingIcon = {
                if (searching) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (searchHint != null) {
            Text(
                text = searchHint,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (suggestions.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .heightIn(max = 180.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                suggestions.forEachIndexed { i, s ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(i) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                            if (s.district.isNotBlank()) {
                                Text(
                                    s.district,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 8.dp),
        ) {
            OutlinedButton(onClick = onUseCurrent, enabled = !locating) {
                if (locating) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(CoreR.string.wizard_use_current), maxLines = 1)
                }
            }
            if (extraAction != null && onExtra != null) {
                OutlinedButton(onClick = onExtra) {
                    Text(extraAction, maxLines = 1)
                }
            }
        }
    }
}

/** 步骤③ 面板：智能（chips）/ 手动（吸附-直线 + n/50 + 撤销/清空）+ 完成 */
@Composable
private fun OutboundPanel(state: WizardUiState, viewModel: PlanWizardViewModel): Unit {
    Column {
        if (state.outboundStale) {
            Text(
                text = stringResource(CoreR.string.wizard_stale),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(4.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.smartMode,
                onClick = { viewModel.setOutboundSmart(true) },
                label = { Text(stringResource(CoreR.string.wizard_smart)) },
            )
            FilterChip(
                selected = !state.smartMode,
                onClick = { viewModel.setOutboundSmart(false) },
                label = { Text(stringResource(CoreR.string.wizard_manual)) },
            )
        }
        Spacer(Modifier.height(8.dp))
        if (state.smartMode) {
            Button(
                onClick = { viewModel.planSmart() },
                enabled = !state.planning && state.start != null && state.end != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(
                        if (state.candidates.isEmpty()) CoreR.string.wizard_plan_now else CoreR.string.plan_replan,
                    ),
                )
            }
            if (state.candidates.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreR.string.wizard_candidates),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.candidates.size < 3) {
                    Text(
                        text = stringResource(CoreR.string.plan_candidate_count, state.candidates.size),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                // 方案名按候选数 + 距离/爬升排序打标（纯函数，杜绝硬编码「方案 A」中文常量）
                val tags = assignCandidateTags(
                    state.candidates.map {
                        CandidateRankInfo(it.path.distanceM.toDouble(), it.metrics?.estimatedAscentM)
                    },
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    items(state.candidates.size) { i ->
                        val chosen = i == state.chosenIndex
                        CandidateCompareCard(
                            candidate = state.candidates[i],
                            label = candidateTagText(tags[i]),
                            highlighted = chosen,
                            dimmed = state.candidates.size > 1 && !chosen,
                            onClick = { viewModel.chooseCandidate(i) },
                        )
                    }
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = state.manualConnect == ManualConnect.SNAP,
                    onClick = { viewModel.setManualConnect(ManualConnect.SNAP) },
                    label = { Text(stringResource(CoreR.string.plan_manual_connect_snap)) },
                )
                FilterChip(
                    selected = state.manualConnect == ManualConnect.STRAIGHT,
                    onClick = { viewModel.setManualConnect(ManualConnect.STRAIGHT) },
                    label = { Text(stringResource(CoreR.string.plan_manual_connect_straight)) },
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(CoreR.string.plan_waypoint_count, state.manualWaypoints.size),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(CoreR.string.plan_manual_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                OutlinedButton(
                    onClick = { viewModel.undoWaypoint() },
                    enabled = state.manualWaypoints.isNotEmpty(),
                ) {
                    Text(stringResource(CoreR.string.plan_manual_undo))
                }
                OutlinedButton(
                    onClick = { viewModel.clearWaypoints() },
                    enabled = state.manualWaypoints.isNotEmpty(),
                ) {
                    Text(stringResource(CoreR.string.plan_manual_clear))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val ready = if (state.smartMode) {
            state.chosenIndex >= 0
        } else {
            state.manualWaypoints.isNotEmpty() || state.outboundPoints.isNotEmpty()
        }
        Button(
            onClick = { viewModel.finishOutbound() },
            enabled = ready && !state.planning,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(CoreR.string.wizard_finish_outbound))
        }
    }
}

/** 步骤④ 面板：原路返回 / 智能 / 手动 / 单程 */
@Composable
private fun ReturnPanel(state: WizardUiState, viewModel: PlanWizardViewModel): Unit {
    Column {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            FilterChip(
                selected = state.returnMode == WizardReturnMode.BACK,
                onClick = { viewModel.setReturnMode(WizardReturnMode.BACK) },
                label = { Text(stringResource(CoreR.string.wizard_return_back), fontSize = 12.sp) },
            )
            FilterChip(
                selected = state.returnMode == WizardReturnMode.SMART,
                onClick = { viewModel.setReturnMode(WizardReturnMode.SMART) },
                label = { Text(stringResource(CoreR.string.wizard_return_smart), fontSize = 12.sp) },
            )
            FilterChip(
                selected = state.returnMode == WizardReturnMode.MANUAL,
                onClick = { viewModel.setReturnMode(WizardReturnMode.MANUAL) },
                label = { Text(stringResource(CoreR.string.wizard_return_manual), fontSize = 12.sp) },
            )
            FilterChip(
                selected = state.returnMode == WizardReturnMode.SKIPPED,
                onClick = { viewModel.setReturnMode(WizardReturnMode.SKIPPED) },
                label = { Text(stringResource(CoreR.string.wizard_return_skip), fontSize = 12.sp) },
            )
        }
        Spacer(Modifier.height(8.dp))
        when (state.returnMode) {
            WizardReturnMode.BACK -> Text(
                text = stringResource(
                    CoreR.string.wizard_return_ready_value,
                    Formatters.distanceText(state.returnDistM),
                    Formatters.durationText(state.returnDurS),
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WizardReturnMode.SKIPPED -> Text(
                text = stringResource(CoreR.string.wizard_return_skipped),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WizardReturnMode.SMART -> {
                Button(
                    onClick = { viewModel.planReturnSmart() },
                    enabled = !state.planning,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            if (state.returnCandidates.isEmpty()) {
                                CoreR.string.wizard_plan_now
                            } else {
                                CoreR.string.plan_replan
                            },
                        ),
                    )
                }
                if (state.returnCandidates.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(CoreR.string.wizard_candidates),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        items(state.returnCandidates.size) { i ->
                            val chosen = i == state.returnChosenIndex
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (chosen) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                    )
                                    .clickable { viewModel.chooseReturnCandidate(i) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = candidateLabelOf(i),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (chosen) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                Text(
                                    text = Formatters.distanceText(state.returnCandidates[i].path.distanceM.toDouble()),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            WizardReturnMode.MANUAL -> {
                Text(
                    text = stringResource(
                        CoreR.string.plan_manual_hint_value,
                        stringResource(CoreR.string.plan_manual_hint),
                        stringResource(CoreR.string.plan_waypoint_count, state.returnWaypoints.size),
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    OutlinedButton(
                        onClick = { viewModel.undoReturnWaypoint() },
                        enabled = state.returnWaypoints.isNotEmpty(),
                    ) {
                        Text(stringResource(CoreR.string.plan_manual_undo))
                    }
                    OutlinedButton(
                        onClick = { viewModel.clearReturnWaypoints() },
                        enabled = state.returnWaypoints.isNotEmpty(),
                    ) {
                        Text(stringResource(CoreR.string.plan_manual_clear))
                    }
                }
            }
            null -> Text(
                text = stringResource(CoreR.string.wizard_return_pick),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.returnMode == WizardReturnMode.SMART || state.returnMode == WizardReturnMode.MANUAL) {
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    if (state.returnMode == WizardReturnMode.SMART) {
                        viewModel.finishReturnSmart()
                    } else {
                        viewModel.finishReturn()
                    }
                },
                enabled = !state.planning &&
                    (state.returnMode != WizardReturnMode.SMART || state.returnCandidates.isNotEmpty()),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(CoreR.string.wizard_finish_return))
            }
        }
    }
}

/** 步骤⑤ 面板：命名 + 备注 + 汇总 + 保存 */
@Composable
private fun SavePanel(state: WizardUiState, viewModel: PlanWizardViewModel, onSaved: () -> Unit): Unit {
    if (state.savedRouteId != null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(CoreR.string.wizard_saved),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.tertiary,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onSaved, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(CoreR.string.wizard_back_to_list))
            }
        }
        return
    }
    Column {
        Text(
            text = stringResource(CoreR.string.wizard_summary),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(
                CoreR.string.plan_leg_out_value_inline,
                Formatters.distanceText(state.outboundDistM),
                Formatters.durationText(state.outboundDurS),
            ),
            fontSize = 12.sp,
        )
        if (state.hasReturn) {
            Text(
                text = stringResource(
                    CoreR.string.plan_leg_ret_value_inline,
                    Formatters.distanceText(state.returnDistM),
                    Formatters.durationText(state.returnDurS),
                ),
                fontSize = 12.sp,
            )
        }
        // 爬升/海拔/耗时/难度均为 DEM 估算（F-PLAN-46 估算标注语义）；不可用显示「—」/ plan_no_elevation，绝不编造
        val unknown = stringResource(CoreR.string.plan_est_unknown)
        SummaryRow(
            stringResource(CoreR.string.plan_est_ascent),
            state.estimatedAscentM?.let { Formatters.metersText(it) } ?: unknown,
        )
        SummaryRow(
            stringResource(CoreR.string.plan_est_peak),
            state.maxAltitudeM?.let { Formatters.metersText(it) } ?: unknown,
        )
        SummaryRow(
            stringResource(CoreR.string.plan_est_duration),
            state.durationSec?.let { Formatters.durationText(it) } ?: unknown,
        )
        SummaryRow(
            stringResource(CoreR.string.plan_difficulty_label),
            state.difficulty?.let { difficultyNameText(it) } ?: unknown,
        )
        if (state.elevationUnavailable) {
            Text(
                text = stringResource(CoreR.string.plan_no_elevation),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.name,
            onValueChange = viewModel::setName,
            placeholder = { Text(stringResource(CoreR.string.plan_manual_name_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = state.note,
            onValueChange = viewModel::setNote,
            placeholder = { Text(stringResource(CoreR.string.plan_note_hint)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { viewModel.save() },
            enabled = !state.saving && state.outboundReady,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.saving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(stringResource(CoreR.string.plan_detail_save))
            }
        }
    }
}

/** 向导候选三色（浅蓝 / 中蓝 / 青绿），选中统一深蓝粗线（F-PLAN-10~16）。 */
private val WIZARD_CANDIDATE_COLORS = intArrayOf(
    0x995FB6F5.toInt(), 0xCC2F80ED.toInt(), 0xCC27AE60.toInt(),
)

/** 返程候选方案名（去程用 assignCandidateTags 打标；此处按序给语义标签，杜绝硬编码中文）。 */
@Composable
private fun candidateLabelOf(index: Int): String = when (index) {
    0 -> stringResource(CoreR.string.plan_candidate_best)
    1 -> stringResource(CoreR.string.plan_candidate_shortest)
    else -> stringResource(CoreR.string.plan_candidate_alt)
}

@Composable
private fun candidateTagText(tag: CandidateTag): String = when (tag) {
    CandidateTag.BEST -> stringResource(CoreR.string.plan_candidate_best)
    CandidateTag.SHORTEST -> stringResource(CoreR.string.plan_candidate_shortest)
    CandidateTag.GENTLE -> stringResource(CoreR.string.plan_candidate_gentle)
    CandidateTag.ALT -> stringResource(CoreR.string.plan_candidate_alt)
}

/** 完整候选对比卡：方案名 + 距离 + 预计耗时 + 累计爬升（估算）+ 难度（F-PLAN-10~16）。 */
@Composable
private fun CandidateCompareCard(
    candidate: RouteCandidate,
    label: String,
    highlighted: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
): Unit {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = if (highlighted) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .width(168.dp)
            .alpha(if (dimmed) 0.45f else 1f) // 点击高亮、其余淡出
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (highlighted) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                Text(
                    text = Formatters.distanceText(candidate.path.distanceM.toDouble()),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            CandidateStatRow(
                stringResource(CoreR.string.plan_est_duration),
                Formatters.durationText(candidate.path.durationS),
            )
            CandidateStatRow(
                stringResource(CoreR.string.plan_est_ascent),
                candidate.metrics?.estimatedAscentM?.let { Formatters.metersText(it) }
                    ?: stringResource(CoreR.string.plan_est_unknown),
            )
            CandidateStatRow(
                stringResource(CoreR.string.plan_difficulty_label),
                candidateDifficultyText(candidate.difficulty),
            )
        }
    }
}

@Composable
private fun CandidateStatRow(label: String, value: String): Unit {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun candidateDifficultyText(d: Difficulty?): String = when (d) {
    Difficulty.EASY -> stringResource(CoreR.string.plan_difficulty_easy)
    Difficulty.MODERATE -> stringResource(CoreR.string.plan_difficulty_moderate)
    Difficulty.HARD -> stringResource(CoreR.string.plan_difficulty_hard)
    Difficulty.CHALLENGING -> stringResource(CoreR.string.plan_difficulty_challenging)
    null -> stringResource(CoreR.string.plan_est_unknown)
}

/** 第⑤步汇总 kv 行（标签走资源，值为真实估算或「—」）。 */
@Composable
private fun SummaryRow(label: String, value: String): Unit {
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
private fun difficultyNameText(name: String): String = when (name) {
    "EASY" -> stringResource(CoreR.string.plan_difficulty_easy)
    "MODERATE" -> stringResource(CoreR.string.plan_difficulty_moderate)
    "HARD" -> stringResource(CoreR.string.plan_difficulty_hard)
    "CHALLENGING" -> stringResource(CoreR.string.plan_difficulty_challenging)
    else -> stringResource(CoreR.string.plan_est_unknown)
}

/** 途经点序号 marker（紫色，与 PlanScreen 同款） */
private fun numberedWizardBitmap(number: Int): android.graphics.Bitmap {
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