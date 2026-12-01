package com.gohiking.feature.recording

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.Polyline
import com.amap.api.maps.model.PolylineOptions
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.common.map.MapDisplayProvider
import com.gohiking.core.common.map.MapStyle
import com.gohiking.core.data.repository.BoundHealthDevice
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.location.geo.RouteFollower
import com.gohiking.core.model.LatLngValue
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.common.tts.TtsSpeaker
import com.gohiking.core.map.overlay.PolylineArrowTexture
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.designsystem.theme.GhColors
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.data.alert.AlertVoice
import com.gohiking.core.data.recording.RecordingSession
import com.gohiking.core.data.recording.SessionState
import com.gohiking.core.data.recording.TripDraft
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.location.device.DeviceStatus
import com.gohiking.core.model.AltitudeSource
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * 记录页（M1）：
 * - F-REC-03 地图实时红色轨迹（#E24B4A / 8dp，quality==0 与统计口径一致；暂停即新 segment 不连线）；
 * - F-REC-16 数据每秒刷新（tickJob 驱动 state）；F-REC-17 暂停面板变灰 + 浮层；
 * - F-REC-06/07 停止长按 1.5 秒 → 保存确认弹窗（显示距离/时长/爬升/步数，保存 / 丢弃）；
 * - F-REC-18 屏幕常亮（开关属 F-SET，M3 设置页接入）；
 * - F-REC-15 主指标区点击轮换主位（距离/时长/爬升）；
 * - F-REC-76 8 项实时指标 + 标记上图 + 设备异常状态行 + 电池优化白名单引导；
 * - 状态唯一来源是 [RecordingSession]（DEV 冻结决策 12）。
 */
private const val STOP_HOLD_MS = 1500L
private val TRACK_RED = 0xFFE24B4A.toInt() // PRD F-REC-03 权威色值
private val PLANNED_BLUE = 0xFF2F80ED.toInt() // F-PLAN-44 计划线路蓝（同 PlanScreen 选中色）
private const val BATTERY_PREFS = "gh_rec_prefs"
/** F-PLAN-45：偏离计划阈值（PRD 6.2.6 原文 200 m，超出即高亮） */
private const val PLAN_OFF_ROUTE_M = 200.0
private const val KEY_BATTERY_PROMPT_DONE = "battery_prompt_done"

@Composable
fun RecordingScreen(
    session: RecordingSession,
    tripRepository: TripRepository,
    plannedRouteDao: PlannedRouteDao,
    modifier: Modifier = Modifier,
    /**
     * F-REC-76 提醒开关可操作：接线层传入回调，内部调 core:data 的开关入口翻转
     * masterEnabled。为 null（默认）时标签退化为只读展示，绝不伪造可切换状态。
     * 新参数带默认值，不破坏既有调用点。
     */
    onToggleAlerts: ((Boolean) -> Unit)? = null,
) {
    val state by session.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var pendingDraft by remember { mutableStateOf<TripDraft?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var showMarkerDialog by remember { mutableStateOf(false) }
    var markerNote by remember { mutableStateOf("") }
    var holdingStop by remember { mutableStateOf(false) }
    var showPlanPicker by remember { mutableStateOf(false) }
    // F-REC-62 无气压计说明 / F-REC-64 海拔校准 / F-PLAN-45 计划进度 / F-REC-71 计步估算提示
    var showBarometerHint by rememberSaveable { mutableStateOf(false) }
    var showAltitudeCalibrate by remember { mutableStateOf(false) }
    var altitudeInput by remember { mutableStateOf("") }
    var altitudeInputError by remember { mutableStateOf(false) }
    var planRemainingM by remember { mutableStateOf<Double?>(null) }
    var planOffRouteM by remember { mutableStateOf(0.0) }
    var stepWarnDismissed by remember { mutableStateOf(session.stepWarnAcceptedOnce()) }
    val savedPlans by plannedRouteDao.observeAllWithLegs().collectAsStateWithLifecycle(initialValue = emptyList())
    val ttsSpeaker = remember { TtsSpeaker(context) }

    // F-REC-76 设备诊断：cold Flow 只订阅一次（remember 稳定引用），避免每次重组重新 collect。
    // DeviceStatus.observe 每 5s tick 且与 lastFixAtMs 合并；状态行纯展示，绝不参与采集。
    val initialDeviceSnapshot = remember { DeviceStatus.snapshot(context, null) }
    val deviceStatusFlow = remember { DeviceStatus.observe(context, session.locationProvider.lastFixAtMs) }
    val deviceSnapshot by deviceStatusFlow.collectAsStateWithLifecycle(initialValue = initialDeviceSnapshot)
    val recoveredByService by session.recoveredByService.collectAsStateWithLifecycle()

    // 健康设备（WEARABLE §9.1）：记录页设备指标卡的数据源。
    // ⚠ 取不到契约（无 Hilt / 未装）⇒ wearBound 恒 null ⇒ **不画这张卡**，其余功能照常。
    val wearFeature = rememberWearFeature()
    val wearHealth = wearFeature?.health
    val wearBound by remember(wearHealth) {
        wearHealth?.boundDevice ?: MutableStateFlow<BoundHealthDevice?>(null)
    }.collectAsStateWithLifecycle()
    val wearConnection by remember(wearHealth) {
        wearHealth?.connection ?: MutableStateFlow(HealthConnection(DeviceConnectionState.IDLE))
    }.collectAsStateWithLifecycle()
    val wearSnapshot by remember(wearHealth) {
        wearHealth?.snapshot ?: MutableStateFlow(HealthSnapshot())
    }.collectAsStateWithLifecycle()
    val wearSettingsInitial = remember { AppSettings() }
    val wearSettings by remember(wearFeature) {
        // SettingsRepository.settings 是 Flow（不是 StateFlow）⇒ 用带 initialValue 的重载
        wearFeature?.settings?.settings ?: MutableStateFlow(wearSettingsInitial)
    }.collectAsStateWithLifecycle(initialValue = wearSettingsInitial)
    val showWearCard = wearBound != null && wearSettings.wearCollectEnabled
    val wearDeviceName = wearConnection.deviceName ?: wearBound?.displayName
    // 设备侧的步数（PRD F-WEAR-33：手机没随身带时，步数可能来自手表 / 戒指）
    val deviceStepSample = rememberDeviceStepSample(wearHealth)

    // F-REC-15 主指标轮换（rememberSaveable：旋转后仍记住主位与「提示已读」）。
    var primaryOrdinal by rememberSaveable { mutableStateOf(0) }
    val primaryMetric = PrimaryMetric.values().getOrElse(primaryOrdinal) { PrimaryMetric.DISTANCE }
    val metricsLayout = RecordingDiagnostics.layout(primaryMetric)
    var showSwapHint by rememberSaveable { mutableStateOf(true) }

    // F-REC-54 电池优化白名单引导：用本模块 SharedPreferences 记「已提示过」，不改 core:datastore。
    val batteryPrefs = remember { context.getSharedPreferences(BATTERY_PREFS, Context.MODE_PRIVATE) }
    val batteryPromptDone = rememberSaveable {
        mutableStateOf(batteryPrefs.getBoolean(KEY_BATTERY_PROMPT_DONE, false))
    }
    val showBatteryDialog = rememberSaveable { mutableStateOf(false) }
    fun markBatteryPromptDone() {
        batteryPrefs.edit().putBoolean(KEY_BATTERY_PROMPT_DONE, true).apply()
        batteryPromptDone.value = true
        showBatteryDialog.value = false
    }

    val active = state as? SessionState.Active
    // ⚠⚠ **审查修复：STD-7-08** —— 海拔来源**由数据层如实发布**（`active.altitudeSource`）
    //   ⇒ ⇒ **不再按「本机有没有气压计」自己猜**（⚠ 猜 = **来源说谎**，比数值本身更糟）
    //   ⇒ ⇒ 「手动校准过」也**不用本页记**（⚠ 校准动作会写进 `AltitudeFuser.source`
    //   ⇒ 本页自己那份 `altitudeManuallyCalibrated` 是**第二套口径** ⇒ 已删）
    //   ⚠ **null = 还没标定** ⇒ ⇒ 界面**不显示来源**（⚠ **不猜** ⇒ PRD 4.4 降级链）
    val altitudeSource = altitudeSourceOf(active?.altitudeSource)
    // C-01：draft 优先用显式 pendingDraft，缺失时回落到会话的 Finished 状态，
    // 这样旋转/Activity 重建后确认弹窗仍在，不会出现「state=Finished 但界面空白」的死界面。
    val draftToConfirm = pendingDraft ?: (state as? SessionState.Finished)?.draft

    // F-REC-76 异常状态行：多条按严重度取第一条 + 计数角标。
    val warning = RecordingDiagnostics.select(
        serviceRecovering = recoveredByService || (active?.serviceRecovering == true),
        deviceNoFix = active?.deviceNoFix == true,
        snapshotNoFix = deviceSnapshot.noFix,
        networkAvailable = deviceSnapshot.networkAvailable,
        isLowBattery = deviceSnapshot.isLowBattery,
    )
    val warningText = warning.primary?.let { stringResource(warningLabelRes(it)) }

    // F-REC-54 触发时机：首次开始记录（新 tripId）或 低电量且未忽略电池优化；都只弹一次。
    LaunchedEffect(active?.tripId) {
        if (active != null && !batteryPromptDone.value &&
            !batteryPrefs.getBoolean(KEY_BATTERY_PROMPT_DONE, false)
        ) {
            showBatteryDialog.value = true
        }
    }
    LaunchedEffect(deviceSnapshot.isLowBattery, deviceSnapshot.ignoringBatteryOptimizations) {
        if (active != null && !batteryPromptDone.value &&
            deviceSnapshot.isLowBattery && !deviceSnapshot.ignoringBatteryOptimizations
        ) {
            showBatteryDialog.value = true
        }
    }

    // F-REC-18：记录过程屏幕常亮。
    // N-26：此前无条件 addFlags，设置页的「屏幕常亮」开关（P0）完全不生效。
    // 改为跟随设置；设置变更时即时生效（关掉立刻允许熄屏，省电）。
    val keepScreenOn by session.keepScreenOn.collectAsStateWithLifecycle()
    DisposableEffect(keepScreenOn) {
        val window = (context as? Activity)?.window
        if (keepScreenOn) window?.addFlags(FLAG_KEEP_SCREEN_ON) else window?.clearFlags(FLAG_KEEP_SCREEN_ON)
        onDispose {
            (context as? Activity)?.window?.clearFlags(FLAG_KEEP_SCREEN_ON)
        }
    }

    // F-ALERT-42/43：TTS 播报（引擎不可用静默降级）；离开记录页释放引擎与音频焦点
    DisposableEffect(ttsSpeaker) {
        onDispose { ttsSpeaker.shutdown() }
    }
    // F-ALERT-28/40：播报文案取 strings_tts 模板（与屏幕文案分开，PRD 9.7.2），语言跟随 App
    LaunchedEffect(ttsSpeaker) {
        session.speakEvents.collect { voice ->
            val text = when (voice) {
                is AlertVoice.Distance -> context.getString(CoreR.string.tts_alert_distance, voice.meters)
                is AlertVoice.Ascent -> context.getString(CoreR.string.tts_alert_ascent, voice.meters, voice.altitudeM)
                is AlertVoice.Descent -> context.getString(CoreR.string.tts_alert_descent, voice.meters,
                    voice.altitudeM)
            }
            ttsSpeaker.speak(text)
        }
    }

    // F-REC-03 地图：隐私红线同 M0——updatePrivacy 必须先于 MapView 创建（DEV §1.5）
    // PRD 6.7「轨迹线宽」：thin/medium/thick → 6/8/10 dp（默认 medium = 8 dp，与 F-REC-03 一致）
    val mapStyle by MapDisplayProvider.style.collectAsStateWithLifecycle()
    val trackWidthPx = with(LocalDensity.current) { mapStyle.trackWidthDp.dp.toPx() }
    val mapView = remember {
        MapsInitializer.updatePrivacyShow(context, true, true)
        MapsInitializer.updatePrivacyAgree(context, true)
        MapView(context).apply {
            onCreate(null)
            map.uiSettings.isZoomControlsEnabled = false
        }
    }
    // PRD 6.7「地图类型」：设置项此前只写 DataStore、无人读取（拨了不起作用）。
    // 卫星/标准由接线层同步进 MapDisplayProvider，这里订阅后即时生效。
    // PRD 2080：深色主题下底图要切高德夜间样式 —— 标准→夜间，卫星→夜间卫星。
    val isDark = LocalIsDarkTheme.current
    LaunchedEffect(mapStyle.mapType, isDark) {
        mapView.map.mapType = AmapMapType.of(isDark, mapStyle.mapType == MapStyle.TYPE_SATELLITE)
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
            // N-19：从详情页/其他页返回时 Activity 并未 pause，直接 onDestroy() 会让
            // AMap 内部 GL 资源与监听器释放顺序错乱（地图黑屏/瓦片不刷新/偶发崩溃）。
            // 必须保证 pause → destroy 的调用顺序（与 MainActivity 的修法一致）。
            mapView.onPause()
            mapView.onDestroy()
        }
    }

    val trackRefs = remember { mutableListOf<Polyline>() }
    // 轨迹绘制：先拉历史点（崩溃恢复 / 重进页面 F-REC-09），再订阅实时采样。
    // 只画 quality==0 点——与统计口径一致，避免「画出的线与保存的数据不一样」。
    LaunchedEffect(active?.tripId) {
        val tripId = active?.tripId ?: return@LaunchedEffect
        val aMap = mapView.map
        // 自持轨迹折线引用：不能用 aMap.clear()——会连带清掉 F-PLAN-44 计划蓝线
        trackRefs.forEach { it.remove() }
        trackRefs.clear()
        val polylines = HashMap<Int, Polyline>()
        fun appendPoint(seg: Int, ll: LatLng, follow: Boolean) {
            val existing = polylines[seg]
            if (existing == null) {
                val pl = aMap.addPolyline(
                    PolylineOptions().add(ll).width(trackWidthPx).color(TRACK_RED).zIndex(10f),
                )
                polylines[seg] = pl
                trackRefs += pl
            } else {
                val pts = ArrayList(existing.points)
                pts.add(ll)
                existing.points = pts
            }
            if (follow) aMap.moveCamera(CameraUpdateFactory.newLatLng(ll))
        }
        val history = tripRepository.pointsOf(tripId).filter { it.quality == 0 }
        history.forEach { p -> appendPoint(p.segmentIndex, LatLng(p.latitude, p.longitude), follow = false) }
        history.lastOrNull()?.let { last ->
            aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(last.latitude, last.longitude), 15f))
        }
        session.samples.collect { s ->
            if (s.quality == 0) appendPoint(s.segmentIndex, LatLng(s.lat, s.lng), follow = true)
        }
    }

    // F-PLAN-44：关联计划线路 → 蓝线（6dp）与红线同屏；取消/更换关联即重绘。
    // 不能 aMap.clear()（会清掉红色轨迹），只管理自己的 polyline 引用。
    val planWidthPx = with(LocalDensity.current) { 6.dp.toPx() }
    val planPolylines = remember { mutableListOf<Polyline>() }
    LaunchedEffect(active?.plannedRouteId) {
        val aMap = mapView.map
        planPolylines.forEach { it.remove() }
        planPolylines.clear()
        val routeId = active?.plannedRouteId ?: return@LaunchedEffect
        val withLegs = plannedRouteDao.withLegs(routeId) ?: return@LaunchedEffect
        withLegs.legs.forEach { leg ->
            val pts = PolylineJson.decode(leg.polylineJson).map { LatLng(it.latitude, it.longitude) }
            if (pts.size >= 2) {
                planPolylines += aMap.addPolyline(
                    PolylineOptions().addAll(pts).width(planWidthPx).color(PLANNED_BLUE).zIndex(5f),
                )
                planPolylines += aMap.addPolyline(
                    PolylineOptions().addAll(pts).width(planWidthPx)
                        .setCustomTexture(PolylineArrowTexture.forColor(PLANNED_BLUE)).zIndex(6f),
                )
            }
        }
    }

    // F-PLAN-45 / F-PLAN-48：关联计划后的「沿计划剩余 + 横向偏离」。
    // 复用盲步的 RouteFollower（纯几何、不依赖 SDK）；偏离阈值取 PRD 6.2.6 的 200 m。
    // 与盲步一致只吃 quality==0 的点，避免异常点把剩余距离拽得乱跳。
    LaunchedEffect(active?.plannedRouteId) {
        planRemainingM = null
        planOffRouteM = 0.0
        val routeId = active?.plannedRouteId ?: return@LaunchedEffect
        val withLegs = plannedRouteDao.withLegs(routeId) ?: return@LaunchedEffect
        val path = withLegs.legs.flatMap { leg ->
            PolylineJson.decode(leg.polylineJson).map { LatLngValue(it.latitude, it.longitude) }
        }
        if (path.size < 2) return@LaunchedEffect
        val follower = RouteFollower(path, offRouteThresholdM = PLAN_OFF_ROUTE_M)
        session.samples.collect { s ->
            if (s.quality == 0) {
                follower.update(LatLngValue(s.lat, s.lng))?.let { r ->
                    planRemainingM = r.remainingM
                    planOffRouteM = r.lateralOffsetM
                }
            }
        }
    }

    // F-REC-62：无气压计设备**首次开始记录**时弹一次说明（持久位落 DataStore，只弹一次）
    LaunchedEffect(active?.tripId) {
        if (active != null && !session.hasBarometerSensor() && !session.barometerHintShownOnce()) {
            showBarometerHint = true
        }
    }

    // F-REC-76 标记真的上图（F-REC-42）：
    // 登顶红旗 / 用户标记橙水滴 / 提醒绿上箭头·橙下箭头 / 其余蓝点。
    // 切 tripId 或 markers 变化时先 remove 旧 marker 再 add，绝不用 aMap.clear()（会清掉蓝线/红线）。
    val markerRefs = remember { mutableListOf<Marker>() }
    val summitCd = stringResource(CoreR.string.rec_marker_summit_cd)
    LaunchedEffect(active?.tripId, active?.markers) {
        val aMap = mapView.map
        markerRefs.forEach { it.remove() }
        markerRefs.clear()
        val markers = active?.markers ?: return@LaunchedEffect
        markers.forEach { m ->
            val options = MarkerOptions()
                .position(LatLng(m.latitude, m.longitude))
                .icon(RecordingMarkerIcons.descriptor(m.type))
                .anchor(0.5f, 0.5f)
            // AMap Marker 是原生 View，无 Compose contentDescription；用 title 承载无障碍描述。
            if (m.type == "SUMMIT") options.title(summitCd)
            aMap.addMarker(options)?.let { markerRefs += it }
        }
    }

    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

            // ---- P-08 appbar（浮层）+ F-REC-76 异常状态行（appbar 下方，纯展示不影响采集）----
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 2.dp,
                        modifier = Modifier.weight(1f, fill = false),
                    ) {
                        Text(
                            text = active?.name?.trim()?.ifEmpty { null }
                                ?: stringResource(CoreR.string.rec_start_dialog_title),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (active != null) {
                        // F-REC-76 提醒开关可操作：接线层传入 onToggleAlerts 后即可点击切换；
                        // 未接入时保持只读标签（绝不伪造可切换状态）。
                        val toggle = onToggleAlerts
                        val alertsModifier = if (toggle != null) {
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(
                                    onClickLabel = stringResource(CoreR.string.rec_alert_toggle),
                                    role = Role.Button,
                                ) { toggle(!active.alertsEnabled) }
                        } else {
                            Modifier
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (active.alertsEnabled) MaterialTheme.colorScheme.primaryContainer else
                                MaterialTheme.colorScheme.surfaceVariant,
                            modifier = alertsModifier,
                        ) {
                            Text(
                                // ⚠ 审查修复：改用**带占位符的资源**（原实现用 `+ ": " +` 拼接，
                                //   分隔符是硬编码 ASCII ⇒ 中文该用全角「：」，且翻译改不动这句话）
                                text = stringResource(
                                    CoreR.string.rec_alert_state,
                                    stringResource(CoreR.string.rec_alert_tag),
                                    stringResource(
                                        if (active.alertsEnabled) CoreR.string.rec_alert_on else
                                            CoreR.string.rec_alert_off,
                                    ),
                                ),
                                fontSize = 12.sp,
                                color = if (active.alertsEnabled) MaterialTheme.colorScheme.onPrimaryContainer else
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                if (warningText != null) {
                    StatusBanner(text = warningText, count = warning.count)
                }

                // F-REC-17：暂停浮层（原型：顶部居中深色胶囊）
                if (active != null && !active.isRecording) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xCC1B1F24),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        Text(
                            // F-REC-10：自动暂停要说清「为什么停了、怎么恢复」，否则用户会以为是自己误触
                            text = stringResource(
                                if (active.autoPaused) CoreR.string.rec_status_auto_paused
                                else CoreR.string.rec_status_paused,
                            ),
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        if (active != null) {
            // ---- P-08 recstats：F-REC-76 补成 PRD 6.3.3 的 8 项（主区 2 + 次区 6 宫格）----
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    // F-REC-15：点主指标区轮换主位（距离/时长/爬升），主位强调显示。
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                onClickLabel = stringResource(CoreR.string.rec_swap_hint),
                                role = Role.Button,
                            ) {
                                primaryOrdinal = (primaryOrdinal + 1) % PrimaryMetric.values().size
                                showSwapHint = false
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BigStat(
                            label = stringResource(metricLabelRes(metricsLayout.primary)),
                            value = metricValue(metricsLayout.primary, active),
                            emphasized = true,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            Modifier
                                .width(1.dp)
                                .height(40.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                        BigStat(
                            label = stringResource(metricLabelRes(metricsLayout.companion)),
                            value = metricValue(metricsLayout.companion, active),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // rec_swap_hint 一次提示：用户首次点击主指标区后消失，rememberSaveable 跨旋转保持。
                    if (showSwapHint) {
                        Text(
                            text = stringResource(CoreR.string.rec_swap_hint),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp, modifier =
                        Modifier.padding(vertical = 8.dp))
                    // 次指标：两行三列 6 宫格（可换行，不挤爆）。
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        metricsLayout.secondary.chunked(3).forEach { rowItems ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                rowItems.forEach { m ->
                                    SmallStat(
                                        label = stringResource(metricLabelRes(m)),
                                        value = metricValue(m, active),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ---- 设备指标卡（健康设备 §9.1 / F-WEAR-34）：没有设备 / 采集关闭 ⇒ 整块不画 ----
            if (showWearCard && wearDeviceName != null) {
                WearDeviceCard(
                    connection = wearConnection,
                    snapshot = wearSnapshot,
                    deviceName = wearDeviceName,
                    // 手机侧六项进卡**只为当仲裁候选**（尤其步数：设备优先、手机降级为候选）
                    // ⚠ 审查修复：SPC-7-09 —— **不再隐藏任何一项**（PRD F-WEAR-34：逐项列出全集指标）
                    phoneCandidates = phoneMetricEntries(active, altitudeSource),
                    // 设备侧的步数（可空）：与手机步数一起进仲裁 ⇒ 显示生效源的那一个
                    deviceStepSample = deviceStepSample,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            // F-PLAN-44：关联计划入口 + 采样点数（弱化为一行次要信息）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showPlanPicker = true }) {
                    val linkedText = active.plannedRouteId?.let { id ->
                        val planName = savedPlans.firstOrNull { it.route.id == id }?.route?.name
                        stringResource(
                            CoreR.string.rec_plan_linked,
                            planName?.takeIf { it.isNotEmpty() }
                                ?: stringResource(CoreR.string.plan_unnamed_label),
                        )
                    } ?: stringResource(CoreR.string.rec_plan_associate)
                    Text(
                        text = linkedText,
                        fontSize = 12.sp,
                    )
                }
                // F-REC-64：手动海拔校准入口（输入已知海拔，校正后续读数）
                TextButton(
                    onClick = {
                        altitudeInput = active.currentAltitudeM?.toInt()?.toString() ?: ""
                        altitudeInputError = false
                        showAltitudeCalibrate = true
                    },
                ) {
                    Text(stringResource(CoreR.string.rec_altitude_calibrate), fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    // ⚠ 审查修复：数字走占位符（拼进句子会绕过格式化，RTL 语言读序也会错）
                    text = stringResource(CoreR.string.rec_stat_points_value, active.pointCount),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                )
            }

            // F-PLAN-45：沿计划剩余距离（关联计划时）；横向偏离超 200 m 用警示色高亮
            if (active.plannedRouteId != null && planRemainingM != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(
                            CoreR.string.rec_plan_remaining,
                            Formatters.distanceText(planRemainingM ?: 0.0),
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (planOffRouteM > PLAN_OFF_ROUTE_M) {
                        Text(
                            text = stringResource(
                                CoreR.string.plan_off_route,
                                Formatters.distanceText(planOffRouteM),
                            ),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            // F-REC-71：使用加速度计自研算法（③）时提示「步数为估算、耗电增加」，只提示一次
            if (active.stepWire == "ACCEL_ALGORITHM" && !stepWarnDismissed) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(CoreR.string.rec_step_estimate_hint),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        session.markStepWarnAccepted()
                        stepWarnDismissed = true
                    }) {
                        Text(stringResource(CoreR.string.common_action_ok), fontSize = 12.sp)
                    }
                }
            }

            // ---- P-08 recctrl：标记 / 暂停·继续 / 登顶 / 停止 ----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .graphicsLayer { alpha = if (active.isRecording) 1f else 0.45f }, // F-REC-17
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CtrlButton(
                    icon = Icons.Filled.Edit,
                    label = stringResource(CoreR.string.rec_action_marker),
                    enabled = active.isRecording,
                    container = MaterialTheme.colorScheme.surface,
                    content = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    onClick = { showMarkerDialog = true },
                    modifier = Modifier.weight(1f),
                )
                CtrlButton(
                    icon = if (active.isRecording) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    label = stringResource(
                        if (active.isRecording) CoreR.string.rec_action_pause else CoreR.string.rec_action_resume,
                    ),
                    enabled = true,
                    container = MaterialTheme.colorScheme.primary,
                    content = MaterialTheme.colorScheme.onPrimary,
                    onClick = { if (active.isRecording) session.pause() else session.resume() },
                    modifier = Modifier.weight(1.25f),
                )
                CtrlButton(
                    icon = Icons.Filled.Flag,
                    label = stringResource(CoreR.string.rec_action_summit),
                    enabled = active.isRecording,
                    container = MaterialTheme.colorScheme.surface,
                    content = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    onClick = { session.markSummit(null) },
                    modifier = Modifier.weight(1f),
                )

                // F-REC-06：停止需长按 1.5 秒，避免误触
                val stopLabel = stringResource(CoreR.string.rec_action_stop)
                CtrlButton(
                    icon = Icons.Filled.Stop,
                    label = stringResource(
                        if (holdingStop) CoreR.string.rec_stop_holding else CoreR.string.rec_stop_hold_short,
                    ),
                    enabled = true,
                    container = MaterialTheme.colorScheme.error,
                    content = MaterialTheme.colorScheme.onError,
                    onClick = { /* 长按触发；点击不动作（防误触） */ },
                    modifier = Modifier
                        .weight(1f)
                        // L-15：停止只有「长按 1.5 秒」一条路径，TalkBack 用户完全无法触发。
                        // 补一个无障碍侧的等价动作（双击即停止），触摸行为保持不变。
                        .semantics {
                            role = Role.Button
                            contentDescription = stopLabel
                            onClick {
                                scope.launch { pendingDraft = session.stop() }
                                true
                            }
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                val start = System.currentTimeMillis()
                                var fired = false
                                // L-06：手势协程被取消（组合离开/手势打断）时必须复位，
                                // 否则按钮文案永久卡在「松手停止」
                                try {
                                    holdingStop = true
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (!event.changes.any { it.pressed }) break
                                        if (!fired && System.currentTimeMillis() - start >= STOP_HOLD_MS) {
                                            fired = true
                                            scope.launch { pendingDraft = session.stop() }
                                        }
                                    }
                                } finally {
                                    holdingStop = false
                                }
                            }
                        },
                )
            }
        }
    }

    // F-REC-07：停止后保存确认（P-09：汇总卡 + 名称/备注）
    draftToConfirm?.let { draft ->
        val trip = draft.trip
        var nameInput by remember(trip.id) { mutableStateOf(trip.name) }
        var noteInput by remember(trip.id) { mutableStateOf(trip.note.orEmpty()) }
        AlertDialog(
            onDismissRequest = { },
            title = { Text(stringResource(CoreR.string.rec_stop_confirm)) },
            text = {
                Column {
                    // P-09 汇总卡：2×2 指标
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                            SmallStat(
                                label = stringResource(CoreR.string.rec_stat_distance),
                                value = Formatters.distanceText(trip.distanceM),
                                modifier = Modifier.weight(1f),
                            )
                            SmallStat(
                                label = stringResource(CoreR.string.rec_stat_duration),
                                value = Formatters.durationText(trip.movingDurationSec),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                            SmallStat(
                                label = stringResource(CoreR.string.rec_stat_climb),
                                // ⚠ `metersText` 对 null 返回 null ⇒ 不能直接拼 "+"（会得到 "+null"）
                                value = Formatters.metersText(trip.totalAscentM)
                                    ?.let { "+$it" } ?: stringResource(CoreR.string.common_stat_unknown),
                                modifier = Modifier.weight(1f),
                            )
                            SmallStat(
                                label = stringResource(CoreR.string.rec_stat_steps),
                                value = if (trip.steps >= 0) trip.steps.toString() else
                                    stringResource(CoreR.string.common_stat_unknown),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        placeholder = { Text(stringResource(CoreR.string.rec_start_name_hint)) },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = noteInput,
                        onValueChange = { noteInput = it },
                        placeholder = { Text(stringResource(CoreR.string.plan_note_hint)) },
                        minLines = 2,
                    )
                    // C-01：保存失败时必须让用户看见，否则只会看到按钮悄悄失效
                    if (saveFailed) {
                        Text(
                            text = stringResource(CoreR.string.rec_save_failed),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            saving = true
                            // C-01：save() 失败时不许关弹窗，否则 state 停在 Finished 而 draft 已丢 → 死界面
                            // P-09：名称/备注以 UI 输入为准（空名称回落原名）
                            val edited = draft.copy(
                                trip = trip.copy(
                                    name = nameInput.trim().ifEmpty { trip.name },
                                    note = noteInput.trim().ifEmpty { null },
                                ),
                            )
                            val ok = session.save(edited)
                            saving = false
                            saveFailed = !ok
                            if (ok) pendingDraft = null
                        }
                    },
                    enabled = !saving,
                ) {
                    Text(
                        stringResource(
                            if (saveFailed) CoreR.string.common_action_retry else CoreR.string.common_action_save,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    scope.launch {
                        session.discard(draft)
                        pendingDraft = null
                    }
                }) { Text(stringResource(CoreR.string.rec_action_discard)) }
            },
        )
    }

    // F-PLAN-44：计划线路选择弹窗（关联 / 更换 / 取消关联）
    if (showPlanPicker && active != null) {
        AlertDialog(
            onDismissRequest = { showPlanPicker = false },
            title = { Text(stringResource(CoreR.string.rec_plan_pick_title)) },
            text = {
                if (savedPlans.isEmpty()) {
                    Text(stringResource(CoreR.string.rec_plan_empty))
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        savedPlans.forEach { item ->
                            TextButton(onClick = {
                                session.associatePlan(item.route.id, item.route.name)
                                showPlanPicker = false
                            }) {
                                Text(item.route.name, maxLines = 1)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                Row {
                    if (active.plannedRouteId != null) {
                        TextButton(onClick = {
                            session.associatePlan(null, null)
                            showPlanPicker = false
                        }) { Text(stringResource(CoreR.string.rec_plan_unlink)) }
                    }
                    TextButton(onClick = { showPlanPicker = false }) {
                        Text(stringResource(CoreR.string.common_action_cancel))
                    }
                }
            },
        )
    }

    // F-REC-62：无气压计说明（只弹一次；确认后落库，不再打扰）
    if (showBarometerHint) {
        AlertDialog(
            onDismissRequest = {
                showBarometerHint = false
                session.markBarometerHintShown()
            },
            title = { Text(stringResource(CoreR.string.rec_barometer_hint_title)) },
            text = { Text(stringResource(CoreR.string.rec_barometer_hint_msg)) },
            confirmButton = {
                TextButton(onClick = {
                    showBarometerHint = false
                    session.markBarometerHintShown()
                }) { Text(stringResource(CoreR.string.common_action_ok)) }
            },
        )
    }

    // F-REC-64：手动海拔校准（输入已知海拔 → AltitudeFuser 偏移，作用于后续读数）
    if (showAltitudeCalibrate) {
        AlertDialog(
            onDismissRequest = { showAltitudeCalibrate = false },
            title = { Text(stringResource(CoreR.string.rec_altitude_calibrate)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = altitudeInput,
                        onValueChange = {
                            altitudeInput = it
                            altitudeInputError = false
                        },
                        isError = altitudeInputError,
                        placeholder = { Text(stringResource(CoreR.string.rec_altitude_calibrate_hint)) },
                        singleLine = true,
                    )
                    if (altitudeInputError) {
                        Text(
                            text = stringResource(CoreR.string.rec_altitude_calibrate_invalid),
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = altitudeInput.trim().toDoubleOrNull()
                    if (v == null || v < -500.0 || v > 9000.0) {
                        altitudeInputError = true
                    } else {
                        // ⚠⚠ **审查修复：STD-7-08** —— 校准动作会写进 `AltitudeFuser.source`
                        //   （⇒ 来源变成「手动校准」）⇒ ⇒ **本页不用再记一份**
                        //   （⚠ 两份口径会打架 ⇒ 界面可能显示与数据层不一致的来源）
                        session.calibrateAltitude(v)
                        showAltitudeCalibrate = false
                    }
                }) { Text(stringResource(CoreR.string.common_action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showAltitudeCalibrate = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    // F-REC-40/41：手动打点 + 备注输入（标记以橙色渲染在地图与详情页，F-REC-42）
    if (showMarkerDialog) {
        AlertDialog(
            onDismissRequest = {
                showMarkerDialog = false
                markerNote = ""
            },
            title = { Text(stringResource(CoreR.string.rec_marker_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = markerNote,
                    onValueChange = { markerNote = it },
                    placeholder = { Text(stringResource(CoreR.string.rec_marker_note_hint)) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    session.dropMarker(markerNote.trim())
                    markerNote = ""
                    showMarkerDialog = false
                }) { Text(stringResource(CoreR.string.common_action_save)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showMarkerDialog = false
                    markerNote = ""
                }) { Text(stringResource(CoreR.string.common_action_cancel)) }
            },
        )
    }

    // F-REC-54：电池优化白名单引导（只弹一次，用 ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS；
    // 绝不申请 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 权限）。
    if (showBatteryDialog.value) {
        AlertDialog(
            onDismissRequest = { markBatteryPromptDone() },
            title = { Text(stringResource(CoreR.string.rec_battery_title)) },
            text = { Text(stringResource(CoreR.string.rec_battery_body)) },
            confirmButton = {
                TextButton(onClick = {
                    markBatteryPromptDone()
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }) { Text(stringResource(CoreR.string.rec_battery_go)) }
            },
            dismissButton = {
                TextButton(onClick = { markBatteryPromptDone() }) {
                    Text(stringResource(CoreR.string.rec_battery_later))
                }
            },
        )
    }
}

/** 指标标签资源（文案走 stringResource，禁止中文硬编码）。 */
private fun metricLabelRes(metric: RecMetric): Int = when (metric) {
    RecMetric.DISTANCE -> CoreR.string.rec_stat_distance
    RecMetric.DURATION -> CoreR.string.rec_stat_duration
    RecMetric.ASCENT -> CoreR.string.rec_stat_climb
    RecMetric.DESCENT -> CoreR.string.rec_stat_descent
    RecMetric.SPEED -> CoreR.string.rec_stat_speed
    RecMetric.PACE -> CoreR.string.rec_stat_pace
    RecMetric.ALTITUDE -> CoreR.string.rec_stat_altitude
    RecMetric.STEPS -> CoreR.string.rec_stat_steps
}

/** 异常状态行文案资源。 */
private fun warningLabelRes(w: RecordingWarning): Int = when (w) {
    RecordingWarning.SERVICE -> CoreR.string.rec_warn_service
    RecordingWarning.NO_FIX -> CoreR.string.rec_warn_no_fix
    RecordingWarning.LOW_BATTERY -> CoreR.string.rec_warn_low_battery
    RecordingWarning.OFFLINE -> CoreR.string.rec_warn_offline
}

/** 8 项指标取值；速度走 Formatters.speedText（m/s→km/h），配速走 Formatters.paceText，算不出显示「—」。 */
@Composable
private fun metricValue(metric: RecMetric, active: SessionState.Active): String {
    val unknown = stringResource(CoreR.string.common_stat_unknown)
    return when (metric) {
        RecMetric.DISTANCE -> Formatters.distanceText(active.distanceM)
        RecMetric.DURATION -> Formatters.durationText(active.movingDurationSec)
        // ⚠ `metersText` 对 null 返回 null ⇒ 前缀只在有值时加（否则会显示 "+null"）
        RecMetric.ASCENT -> Formatters.metersText(active.ascentM)?.let { "+$it" } ?: unknown
        RecMetric.DESCENT -> Formatters.metersText(active.descentM)?.let { "-$it" } ?: unknown
        RecMetric.SPEED -> Formatters.speedText(active.currentSpeedMps) ?: unknown
        RecMetric.PACE -> Formatters.paceText(active.avgPaceSecPerKm?.toLong()) ?: unknown
        RecMetric.ALTITUDE -> active.currentAltitudeM?.let { Formatters.metersText(it) } ?: unknown
        RecMetric.STEPS -> if (active.stepCount >= 0) active.stepCount.toString() else unknown
    }
}

/** F-REC-76 异常状态行：严重度最高一条 + 计数角标（纯展示，不得影响采集）。 */
@Composable
private fun StatusBanner(text: String, count: Int) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = GhColors.TagOrangeBg,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.error),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = text,
                fontSize = 12.sp,
                color = GhColors.TagOrangeFg,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (count > 1) {
                Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.error) {
                    Text(
                        text = count.toString(),
                        color = MaterialTheme.colorScheme.onError,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BigStat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false, // F-REC-15 主位强调
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            fontSize = if (emphasized) 32.sp else 24.sp,
            fontWeight = if (emphasized) FontWeight.ExtraBold else FontWeight.Bold,
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SmallStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = label,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** P-08 recctrl 按钮（图标+文案纵排；主键实底、其余描边/红底）。 */
@Composable
private fun CtrlButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    container: Color,
    content: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(if (enabled) container else container.copy(alpha = 0.55f))
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                color = content,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
    }
}

/**
 * **数据层发布的海拔来源（wire 名）→ 界面枚举**（审查修复：**STD-7-08**）。
 *
 * ## ⭐ 为什么**不再按「本机有没有气压计」猜**
 *
 * ⚠⚠ 此前界面**自己**按 `hasBarometer` 推来源 ⇒ ⇒ **来源名可能说谎**
 *   （本仓红线：「**来源说谎了（比数值本身更糟）**」；CONTRIBUTING §2.6「数据不编造」）。
 * ⇒ ⇒ 现在**只读数据层如实发布的** `AltitudeFuser.source`（`SessionState.Active.altitudeSource`）。
 *
 * ## ⚠ 未知值 ⇒ **`null`**（⚠ **不猜**）
 *
 * ⚠ `null` = 「还没标定」⇒ PRD 4.4 降级链（`AltitudeFuser.source` 在标定完成前是 `null`）
 *   ⇒ ⇒ 界面**不显示来源**（⚠ 显示一个猜的来源 = 编数据）。
 *
 * @param wire 数据层发布的 wire 名（`BAROMETER_FUSED` / `GPS_ONLY` / `MANUAL_CALIBRATED`）。
 * @return 对应的界面枚举；**未知 / null ⇒ `null`**。
 */
internal fun altitudeSourceOf(wire: String?): AltitudeSource? =
    wire?.let { name -> AltitudeSource.entries.firstOrNull { it.name == name } }
