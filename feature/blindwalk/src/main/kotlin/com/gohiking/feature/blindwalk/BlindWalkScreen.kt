// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.blindwalk

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorManager
import android.view.MotionEvent
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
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
import com.amap.api.maps.model.MyLocationStyle
import com.amap.api.maps.model.Polyline
import com.amap.api.maps.model.PolylineOptions
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.common.tts.TtsSpeaker
import com.gohiking.core.data.recording.RecordingSession
import com.gohiking.core.data.recording.RecordingRules
import com.gohiking.core.data.recording.SessionState
import com.gohiking.core.data.recording.TripDraft
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.common.map.MapDisplayProvider
import com.gohiking.core.location.LocationFix
import com.gohiking.core.location.compass.CompassAvailability
import com.gohiking.core.location.compass.CompassCardinal
import com.gohiking.core.map.location.ProviderLocationSource
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.model.RouteTurn
import com.gohiking.core.resources.R as CoreR
import java.time.LocalTime
import kotlinx.coroutines.launch
import timber.log.Timber

/** 草稿处理完成后的后续动作；用 saveable 保存，Activity 重建不丢「换目标」意图。 */
private enum class BlindDraftFollowUp { NONE, CHANGE_TARGET }

/** 停止需长按 1.5 秒（与记录页 F-REC-06 同款口径，避免误触） */
private const val STOP_HOLD_MS = 1500L

/** 按住超过这个时长才把按钮文案切成「继续按住…」，避免轻点时文字闪一下 */
private const val HOLD_SHOW_MS = 300L

/** 轨迹色（PRD F-REC-03 权威色值 #E24B4A） */
internal const val BLIND_TRACK_RED = 0xFFE24B4A.toInt()

/**
 * 已走轨迹折线的层级：**刻意压到 1**。
 *
 * 高德「我的位置」图层（蓝点）的绘制层级**不由 App 控制** —— 它实现在 native `.so` 里，
 * 静态无法验证它压在业务覆盖物的上面还是下面。把业务折线的 zIndex 压低，
 * 可以保证原生蓝点不会被轨迹红线整段盖住。
 * 本页除轨迹外没有其它业务覆盖物，压低没有副作用。
 */
private const val TRACK_Z = 1f

/** 跟随相机的缩放级别：固定 17 级，比例尺稳定，蓝点与已走轨迹始终留在视野内 */
private const val TRACK_FOLLOW_ZOOM = 17f

/**
 * 用户手动碰过地图后，自动跟随暂停多久（毫秒）。
 *
 * 自动跟随每秒都在把视角拉回当前位置；用户正在拖动/缩放时再去抢视角会让人**按不住地图**。
 * 这里让用户赢一会儿：碰过地图后暂停跟随 [FOLLOW_PAUSE_AFTER_TOUCH_MS] 毫秒，
 * 之后若用户不再操作，跟随自动恢复。
 */
private const val FOLLOW_PAUSE_AFTER_TOUCH_MS = 8_000L

/** 到转向点不足这个距离（米）时只显示转向词，不出现「前方 0 米」这类废话 */
private const val TURN_DISTANCE_MIN_M = 10.0

/**
 * 相机跟随的「用户接管」状态。
 *
 * 只有地图的触摸回调与跟随协程读写它，不参与重组 —— 因此用普通对象而不是 Compose state，
 * 免得用户拖一下地图就触发整页重组。
 */
private class FollowControl {
    /** 用户是否手动操作过地图（拖动/缩放）—— 手动操作过就不再强行居中 */
    var userTookOver = false

    /** 自动跟随暂停到什么时候（毫秒时间戳）；0 = 没在暂停 */
    var pausedUntilMs = 0L
}

/**
 * 「最近一次定位」的缓存。
 *
 * 「手动定位」按钮要读它，好把相机拉回我的位置；定位是 1 Hz 的 ——
 * 用普通字段而不是 Compose state，否则每秒都会重组整页（和 [FollowControl] 同一个理由）。
 */
private class LatestFixHolder {
    /** 最近一个定位点；null = 还没拿到过定位 */
    var fix: LocationFix? = null
}

/**
 * 盲步行走页（P-19，盲步设计文档 §6.2）。
 *
 * ## 「不剧透」硬规则（§6.4）
 * - 行走页**默认不显示底图**（`blind_show_map` 默认关闭）：底图会同时暴露
 *   「当前位置」和「已走轨迹」，开了就不算盲步了；
 * - 行走页**不画目标点标记**；
 * - 行走页**不画规划路径**；
 * - **不显示目标名**；
 * - 通知栏只显示已走距离（见 `RecordingService`）。
 *
 * 目标坐标只存在于 `BlindContext`（内存）与 `blind_walk` 表（本地），不进入任何 `AMap` 覆盖物。
 */
@Composable
fun BlindWalkScreen(
    session: RecordingSession,
    viewModel: BlindWalkViewModel,
    plannedRouteDao: PlannedRouteDao,
    /** 返回：盲步仍在后台记录，退到后台而不是退出页面（与 P-08 同款） */
    onBack: () -> Unit,
    /** 盲步结束（保存或丢弃后）退出盲步页 */
    onFinished: () -> Unit,
    /** 「再走一个」：由调用方生成新目标并启动新一场盲步；返回 false 表示生成失败 */
    onStartAnother: suspend () -> Boolean,
    modifier: Modifier = Modifier,
    /** 「走不到 / 换个目标」（F-BLIND-27）：由 app 层重新生成目标并保持在行走页；默认空实现，向后兼容 */
    onChangeTarget: () -> Unit = {},
): Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val walkedPath by viewModel.walkedPath.collectAsStateWithLifecycle()
    val sessionState by session.state.collectAsStateWithLifecycle()
    // Finished(draft) 是会话层唯一真实草稿；不再依赖 recreation 会丢失的 remember 副本。
    val finishedDraft = (sessionState as? SessionState.Finished)?.draft
    val finishedRevealed = RecordingRules.isRevealedBlindDraft(finishedDraft)
    val revealVisible = (sessionState as? SessionState.Active)?.revealed == true || finishedRevealed
    val walkedPathSegments by viewModel.walkedPathSegments.collectAsStateWithLifecycle()
    val revealPlaceName by viewModel.revealPlaceName.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    // 罗盘三级可用性（F-BLIND-06）：等价于 `CompassProvider.availability` 的静态解析
    // （RotationVectorCompassProvider 构造时用的就是 `CompassAvailability.of(三种传感器是否存在)`）。
    // 设备传感器能力在页面存活期间不变，故 remember 一次；不另起罗盘监听、不耗电。
    val compassAvailability = remember {
        val sm = context.getSystemService(SensorManager::class.java)
        if (sm == null) {
            CompassAvailability.UNAVAILABLE
        } else {
            CompassAvailability.of(
                hasRotationVector = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null,
                hasAccelerometer = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
                hasMagnetometer = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null,
            )
        }
    }
    // 夜间安全提示（F-BLIND-23）：22:00–06:00，判定抽成纯函数 isNight(hour, minute)
    val nightHint = remember {
        val now = LocalTime.now()
        isNight(now.hour, now.minute)
    }

    var draftFollowUp by rememberSaveable { mutableStateOf(BlindDraftFollowUp.NONE) }
    var saving by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var holdingStop by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val terminalBusy = busy || saving || discarding

    LaunchedEffect(finishedDraft?.trip?.id) {
        saveFailed = false
        if (finishedDraft == null) draftFollowUp = BlindDraftFollowUp.NONE
    }

    fun completeDraftFollowUp(followUp: BlindDraftFollowUp) {
        draftFollowUp = BlindDraftFollowUp.NONE
        if (followUp == BlindDraftFollowUp.CHANGE_TARGET) onChangeTarget() else onFinished()
    }

    fun stopForDraft(followUp: BlindDraftFollowUp) {
        if (terminalBusy) return
        scope.launch {
            busy = true
            try {
                val draft = finishedDraft ?: viewModel.stop()
                if (draft != null) draftFollowUp = followUp
            } finally {
                busy = false
            }
        }
    }

    suspend fun saveThenStartAnother(draft: TripDraft?): Boolean {
        if (draft == null) return false
        saveFailed = false
        if (!viewModel.save(draft)) {
            saveFailed = true
            return false
        }
        return onStartAnother()
    }

    // F-REC-18：屏幕常亮跟随设置
    val keepScreenOn by session.keepScreenOn.collectAsStateWithLifecycle()
    DisposableEffect(keepScreenOn) {
        val window = (context as? Activity)?.window
        if (keepScreenOn) window?.addFlags(FLAG_KEEP_SCREEN_ON) else window?.clearFlags(FLAG_KEEP_SCREEN_ON)
        onDispose { (context as? Activity)?.window?.clearFlags(FLAG_KEEP_SCREEN_ON) }
    }

    // 盲步语音播报（F-BLIND-08）：事件由 RecordingSession 决策，本页只负责播报
    val ttsSpeaker = remember { TtsSpeaker(context) }
    DisposableEffect(ttsSpeaker) { onDispose { ttsSpeaker.shutdown() } }
    LaunchedEffect(ttsSpeaker) {
        session.blindSpeakEvents.collect { voice ->
            ttsSpeaker.speak(blindVoiceText(context, voice))
        }
    }

    // 相机跟随的「用户接管」状态。普通对象而不是 Compose state：
    // 它只被地图回调（触摸）与协程（跟随）读写，不参与重组，也就不需要触发重组。
    // 按 showMap 分代：底图重新打开时是新地图，用户接管状态也要从头算 ——
    // 否则上一张地图的「用户拖过」会让新地图永远不居中（开图后看到的是空白世界图）。
    val followControl = remember(state.showMap) { FollowControl() }

    // 相机是否真的跟着人。只给「手动定位」按钮的视觉状态用：
    // 跟着 = 白底蓝图标（平静）；被拖走过了 = 实心蓝底白图标（提醒点一下回到自己身上）。
    var cameraFollowing by remember { mutableStateOf(false) }

    // 「最近一次定位」的缓存：「手动定位」按钮用它把相机拉回我的位置
    val latestFix = remember { LatestFixHolder() }

    // 蓝点定位源：把全局定位流桥给高德「我的位置」图层（core:map 的共享实现，首页在用）。
    // ⚠ 它**不管理 provider 生命周期**（activate 不 start、deactivate 不 stop）：
    // 盲步记录期间同一个 LocationProvider 由 RecordingSession 负责启停，
    // 若地图这边 stop，会把正在进行的采样、落库与语音播报一起冻住。
    val locationSource = remember(state.showMap) {
        if (state.showMap) ProviderLocationSource(session.locationProvider, scope) else null
    }

    // 底图（blind_show_map 关闭时不创建 MapView —— 省内存与 GPU，§9 耗电要求）
    val mapView = remember(state.showMap) {
        if (!state.showMap) {
            null
        } else {
            MapsInitializer.updatePrivacyShow(context, true, true)
            MapsInitializer.updatePrivacyAgree(context, true)
            MapView(context).apply {
                onCreate(null)
                map.uiSettings.isZoomControlsEnabled = false
                // —— 当前位置蓝点（高德原生「我的位置」图层，与首页 MainActivity 完全同款）——
                // 蓝点 + 白边 + 淡蓝精度圈 + 方向旋转，且**不自动挪图**（LOCATION_TYPE_LOCATION_ROTATE_NO_CENTER）：
                // 相机由本页自己控制（见下方「相机跟随」），不能和高德内置的跟随抢视角。
                // 定位源接全局 LocationProvider，避免另起一条 AMap 定位链（合规/省电双重考虑）。
                map.setLocationSource(requireNotNull(locationSource))
                map.myLocationStyle = MyLocationStyle().apply {
                    myLocationType(MyLocationStyle.LOCATION_TYPE_LOCATION_ROTATE_NO_CENTER)
                    radiusFillColor(android.graphics.Color.argb(18, 47, 128, 237))
                    strokeColor(android.graphics.Color.argb(70, 47, 128, 237))
                    strokeWidth(2f)
                }
                // ⚠ 图层开关**不在这里开**：`MapView.apply{}` 阶段视图还没挂到窗口，
                // 高德的定位图层开不起来（上一版就是这么写的，真机上整层没出现）。
                // 开启时机见下方「开启定位图层」的 LaunchedEffect —— 与首页一致：组合完成后才开。
                // 用户手动拖动/缩放地图 → 暂停自动跟随若干秒，把视角先交给用户
                // （AMap.OnMapTouchListener.onTouch 是 void 回调，返回值无意义；
                //  事件仍由高德自己处理，我们只是旁听）
                map.setOnMapTouchListener { event ->
                    val action = event.actionMasked
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                        followControl.userTookOver = true
                        followControl.pausedUntilMs = System.currentTimeMillis() + FOLLOW_PAUSE_AFTER_TOUCH_MS
                        // 视角已经不在我身上了 → 定位按钮切到「未跟随」样式
                        cameraFollowing = false
                    }
                }
            }
        }
    }

    // —— 开启高德原生「我的位置」图层（蓝点）——
    //
    // ⚠ **这一段的时机是整件事的关键**：
    // `isMyLocationEnabled = true` 必须在**视图挂到窗口之后**执行。
    // 写在 `MapView.apply{}` 里时视图还没 attach，整层开不起来 —— 上一版真机上的
    // 「没有蓝点」就是这么来的。首页（MainActivity）是在组合完成之后才开的，
    // 这里用 `LaunchedEffect` 对齐：它在组合 apply 之后才执行，比首页的 `DisposableEffect`
    // 还晚一帧，视图一定已经 attach。
    //
    // 定位权限缺失时高德会记一条错误日志，不该把行走页带崩 → 兜底，
    // 但**不能静默吞掉**：失败必须留下日志，否则又变成「什么都没发生也不知道为什么」。
    LaunchedEffect(mapView) {
        val view = mapView ?: return@LaunchedEffect
        runCatching { view.map.isMyLocationEnabled = true }
            .onFailure { Timber.w(it, "盲步底图开启定位图层失败") }
    }

    // PRD 2080：深色主题下底图切高德夜间样式（行走页原本只有标准底图，satellite 恒为 false）。
    // key 带 mapView：底图是按 state.showMap 分代重建的，换代后要把新样式再设一次。
    val isDark = LocalIsDarkTheme.current
    LaunchedEffect(mapView, isDark) {
        val view = mapView ?: return@LaunchedEffect
        runCatching { view.map.mapType = AmapMapType.of(isDark, satellite = false) }
            .onFailure { Timber.w(it, "盲步底图切换夜间样式失败") }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // 关掉「我的位置」图层（**只关图层**）：定位源的启停归 RecordingSession，
            // 在这里 stop provider 会把正在进行的记录采样、落库与语音播报一起冻住。
            runCatching { mapView?.map?.isMyLocationEnabled = false }
                .onFailure { Timber.w(it, "盲步底图关闭定位图层失败") }
            // 定位源随底图一起释放（只取消订阅，**不停 provider**）：
            // 不显式 deactivate 的话，上一张底图的定位订阅会一直挂在 provider 的流上。
            runCatching { locationSource?.deactivate() }
                .onFailure { Timber.w(it, "盲步底图释放定位源失败") }
            // 必须保证 pause → destroy 的顺序（与 RecordingScreen / MainActivity 同款修法）
            mapView?.onPause()
            mapView?.onDestroy()
        }
    }

    // 已走轨迹绘制：**只画已走轨迹**，绝不画目标点与规划路径（§6.4 不剧透硬规则）
    //
    // 数据源是 viewModel.walkedPathSegments —— 页面一进来就在累积，
    // 因此**包含开底图之前走过的路**（此前用 session.samples 现画，开图那一刻只有一个点）。
    // 分段画：一段一条 Polyline，暂停/继续之间不连线（与 RecordingScreen 同款分段规则）。
    // PRD 6.7「轨迹线宽」：与记录页/详情页同源，避免同一条轨迹三种粗细
    val mapStyle by MapDisplayProvider.style.collectAsStateWithLifecycle()
    val trackWidthPx = with(LocalDensity.current) { mapStyle.trackWidthDp.dp.toPx() }
    // 折线引用按 mapView 分代：底图重建（上/下底图）时旧 Polyline 随旧地图一起销毁
    val trackRefs = remember(mapView) { mutableListOf<Polyline>() }
    LaunchedEffect(mapView, walkedPathSegments) {
        val aMap = mapView?.map ?: return@LaunchedEffect
        val segments = walkedPathSegments
        // 段数变少 = 换场（轨迹被清空）→ 旧折线全部拆掉重来，否则会留着上一场的路
        if (trackRefs.size > segments.size) {
            trackRefs.forEach { runCatching { it.remove() } }
            trackRefs.clear()
        }
        // 新增段 → 新建折线；已有段 → 就地更新点集（不重建，避免整条线闪一下）
        while (trackRefs.size < segments.size) {
            val seg = segments[trackRefs.size]
            trackRefs += aMap.addPolyline(
                PolylineOptions()
                    .addAll(seg.map { LatLng(it.latitude, it.longitude) })
                    .width(trackWidthPx).color(BLIND_TRACK_RED).zIndex(TRACK_Z),
            )
        }
        segments.forEachIndexed { i, seg ->
            val polyline = trackRefs[i]
            // 点集就地更新：同一条 Polyline 只是变长，不会「闪一下」
            polyline.points = seg.map { LatLng(it.latitude, it.longitude) }
        }
    }

    // —— 相机跟随：跟「实时定位」而不是跟「采样点」——
    //
    // 为什么换数据源：TrackSampler 有「位移 < 3 m 不采样」过滤，站着不动时没有任何新采样点，
    // 地图自然不挪 —— 用户看到的就是「没有实时定位，只有一个点」。
    // session.locationFixes 是 1 Hz 的原始定位流，站着不动也每秒给一个点。
    //
    // 跟随规则：第一次定位用 newLatLngZoom（固定 17 级，比例尺稳定），之后只用 newLatLng ——
    // 每秒重置缩放会把用户自己缩放的视角一次次按回去。
    //
    // ⚠ 蓝点（高德「我的位置」图层）走的是另一条链：ProviderLocationSource 自己订阅
    // 同一个 provider 流。本页这里**顺便存一份最新定位**给「手动定位」按钮用 ——
    // 不另开第二条订阅，两条订阅各自 collect 同一个 SharedFlow，任何一条慢一步
    // 都会让「点」和「视角」对不上。
    val followActive by rememberUpdatedState(state.active)
    LaunchedEffect(mapView) {
        val aMap = mapView?.map ?: return@LaunchedEffect
        var centered = false
        session.locationFixes.collect { fix ->
            // 最新定位：给「手动定位」按钮用（普通字段，不进 Compose state）
            latestFix.fix = fix

            val ll = LatLng(fix.lat, fix.lng)
            val userPaused = System.currentTimeMillis() < followControl.pausedUntilMs
            // 相机是不是真的在跟人（给「手动定位」按钮的样式用）
            cameraFollowing = followActive && !userPaused

            if (!centered) {
                centered = true
                // 首次定位：把地图拉到当前位置并定住比例尺。
                // 若用户已经手动拖过地图，则尊重用户的视角，不再强行居中。
                if (!followControl.userTookOver) {
                    aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(ll, TRACK_FOLLOW_ZOOM))
                }
                return@collect
            }
            // 只在行走中跟随；暂停或结束后把视角交还给用户（现有行为）
            if (!followActive) return@collect
            // 用户刚拖过地图 → 这几秒别和用户抢视角
            if (userPaused) return@collect
            aMap.moveCamera(CameraUpdateFactory.newLatLng(ll))
        }
    }

    Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (mapView != null) {
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        }

        // ---- 顶部：返回 / 暂停·继续 / 语音开关 ----
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onBack() }) {
                Icon(
                    Icons.Filled.ArrowBack,
                    contentDescription = stringResource(CoreR.string.common_action_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { viewModel.onToggleVoice() }) {
                Icon(
                    if (state.voiceEnabled) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                    contentDescription = stringResource(
                        if (state.voiceEnabled) CoreR.string.blind_voice_on else CoreR.string.blind_voice_off,
                    ),
                    tint = if (state.voiceEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    },
                )
            }
            IconButton(onClick = { viewModel.onTogglePause() }, enabled = state.active) {
                Icon(
                    if (state.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                    contentDescription = stringResource(
                        if (state.paused) CoreR.string.rec_action_resume else CoreR.string.rec_action_pause,
                    ),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // ---- 中部：大方向箭头 + 剩余距离 + 已走距离 ----
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 方向区：按罗盘三级可用性（F-BLIND-06）渲染，分支判定抽成纯函数 compassRenderMode
            when (compassRenderMode(compassAvailability, state.relativeBearingDeg)) {
                CompassRenderMode.RELATIVE_ARROW -> {
                    // ① 相对箭头：旋转到「目标相对设备朝向」的角度（纯函数保证此分支角度非 null）
                    //
                    // ⚠⚠ 审查修复：**这是全页最核心的信息，此前对屏幕阅读器完全不可见**。
                    //   分支里只有一张 96dp 箭头 + 一个 Spacer、`contentDescription = null`
                    //   ⇒ 打开 TalkBack 时这一屏**什么都不念**（而这是面向盲人用户的页面）。
                    //   ⇒ 给容器挂语义（方向文案复用 TTS 的八向映射 ⇒ 念出来与实际播报一致）。
                    val relativeDeg = state.relativeBearingDeg
                    val headingText = relativeDeg?.let {
                        stringResource(directionRes(it.toInt()))
                    }.orEmpty()
                    Icon(
                        Icons.Filled.Navigation,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(96.dp)
                            // ⚠ 仍保留 requireNotNull 的语义（该分支角度必然非 null），
                            //   但改成「为 null 就不画」以免组合期抛异常打崩盲步页。
                            .then(
                                if (relativeDeg != null) {
                                    Modifier.rotate(relativeDeg.toFloat())
                                } else {
                                    Modifier
                                },
                            )
                            .semantics { contentDescription = headingText },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                CompassRenderMode.ABSOLUTE_BEARING -> {
                    // ② 绝对方位角 + 文字方向（无相对朝向传感器时的降级）
                    Text(
                        text = absoluteBearingText(state.absoluteBearingDeg),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(16.dp))
                }
                CompassRenderMode.DISTANCE_ONLY -> {
                    // ③ 完全不可用：只显示距离，隐藏箭头与方位角文字（不静默失败）
                    if (state.active) {
                        Text(
                            text = stringResource(CoreR.string.blind_compass_none),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }

            // 沿规划路线的转向提示（F-BLIND-05）：上面的大箭头指向「路线前方引导点」，
            // 这里补一句「往哪转、还有多远」。只在有规划路线时出现 —— 没有路线就留白，
            // 塞占位文案反而会让盲步页看起来像功能坏了。
            if (state.active && state.routeAvailable) {
                BlindTurnHint(turn = state.routeTurn, distanceToTurnM = state.distanceToTurnM)
                Spacer(Modifier.height(10.dp))
            }

            Text(
                text = if (state.active) {
                    state.remainingDistanceText.ifEmpty { stringResource(CoreR.string.common_stat_unknown) }
                } else {
                    stringResource(CoreR.string.common_stat_unknown)
                },
                fontSize = 48.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
            Text(
                text = stringResource(CoreR.string.blind_remaining),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 副行：直线剩余距离（PRD v1.28 F-BLIND-05 新增副指标；null → 「—」，单位跟随设置）
            Text(
                text = stringResource(
                    CoreR.string.blind_straight_value,
                    state.straightRemainingDistanceText,
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(
                    CoreR.string.blind_walked_value,
                    state.walkedDistanceText.ifEmpty { stringResource(CoreR.string.common_stat_unknown) },
                    state.elapsedText,
                ),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // 偏离提示：贴在已走/时长下方，既不会被箭头挡住也不压到底部按钮；
            // 只在真正偏离时出现，回到路线上就自然消失（不保留「已恢复」残留）
            if (state.active && state.offRoute) {
                Spacer(Modifier.height(10.dp))
                BlindOffRouteHint(offRouteM = state.offRouteM)
            }

            // 无底图时的说明行：让「看不到地图」读起来是刻意的盲行模式，而不是功能缺失
            if (!state.showMap && state.active) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreR.string.blind_map_hidden_note),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                )
            }

            // 定位丢失（行走期）：显示可读提示，不空转（生成期 8s 超时仍走 BlindStartDialog 的可读失败原因）
            if (state.gpsSearching && state.active) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreR.string.blind_gps_searching),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                )
            }

            // 夜间安全提示（F-BLIND-23）：22:00–06:00
            if (nightHint && state.active) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreR.string.blind_night_hint),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                )
            }

            // 运动方式差异可见：BIKE 模式下距离档位已按骑行调整（core:map 让 mode 真实参与生成）
            if (state.bikeMode && state.active) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreR.string.blind_bike_hint),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                )
            }
        }

        // ---- 底部：结束本次（点击走确认弹窗 / 长按 1.5 秒直接结束） / 再走一个 ----
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BlindCtrlButton(
                label = stringResource(
                    if (holdingStop) CoreR.string.rec_stop_holding else CoreR.string.blind_action_end,
                ),
                container = MaterialTheme.colorScheme.error,
                content = MaterialTheme.colorScheme.onError,
                enabled = state.active && !busy,
                modifier = Modifier.weight(1f),
                semanticsLabel = stringResource(CoreR.string.rec_action_stop),
                onHoldingChange = { holdingStop = it },
                // 点击 = 弹「保存 / 丢弃」确认框（与记录页 F-REC-07 同款）
                onClick = { stopForDraft(BlindDraftFollowUp.NONE) },
                // 长按 1.5 秒 = 跳过确认，直接结束
                onLongPress = { stopForDraft(BlindDraftFollowUp.NONE) },
            )
            BlindCtrlButton(
                label = stringResource(CoreR.string.blind_reveal_again),
                container = MaterialTheme.colorScheme.surface,
                content = MaterialTheme.colorScheme.onSurface,
                enabled = state.active && !busy,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                onClick = {
                    scope.launch {
                        if (terminalBusy) return@launch
                        busy = true
                        try {
                            // 保存失败时保留 Finished(draft)，绝不启动下一场覆盖旧草稿。
                            val draft = finishedDraft ?: viewModel.stop()
                            val ok = saveThenStartAnother(draft)
                            if (ok && session.state.value is SessionState.Idle) onFinished()
                        } finally {
                            busy = false
                        }
                    }
                },
            )
        }

        // ---- 右下角：手动定位按钮（只在底图开启时出现）----
        //
        // 位置：贴在右下角，但**整体抬到底部操作栏之上**（底部栏 = 系统导航条 + 16dp 外边距 +
        // 至少 56dp 按钮高 ≈ 88dp，这里留 100dp 就有 12dp 以上的余量，不会被压住）。
        if (mapView != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 12.dp, bottom = 100.dp),
            ) {
                BlindLocateButton(
                    following = cameraFollowing,
                    onClick = {
                        val fix = latestFix.fix
                        val aMap = mapView.map
                        if (fix == null) {
                            // 还没有任何定位点：给一句能看懂的话，而不是「点了没反应」
                            Toast.makeText(
                                context,
                                context.getString(CoreR.string.home_locate_failed),
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            // ① 相机回到当前已知位置（缩放级别与自动跟随一致，比例尺不跳）
                            aMap.moveCamera(
                                CameraUpdateFactory.newLatLngZoom(
                                    LatLng(fix.lat, fix.lng),
                                    TRACK_FOLLOW_ZOOM,
                                ),
                            )
                            // ② 恢复自动跟随：清掉「用户接管」状态，之后相机继续跟人
                            followControl.userTookOver = false
                            followControl.pausedUntilMs = 0L
                            cameraFollowing = state.active
                        }
                    },
                )
            }
        }

        // ---- 暂停浮层 ----
        if (state.paused) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xCC1B1F24),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 64.dp),
            ) {
                Text(
                    text = stringResource(CoreR.string.rec_status_paused),
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }

    // ---- 到达揭晓面板（P-20）；Finished 草稿也按真实 revealedAt 恢复 ----
    if (revealVisible) {
        BlindRevealSheet(
            placeName = revealPlaceName,
            targetLat = state.targetLat,
            targetLng = state.targetLng,
            walkedPath = walkedPath,
            distanceText = state.walkedDistanceText,
            elapsedText = state.elapsedText,
            ascentText = state.ascentText,
            avgPaceText = state.avgPaceText,
            plannedRouteDao = plannedRouteDao,
            planPathPoints = state.planPathPoints,
            startLat = state.startLat,
            startLng = state.startLng,
            busy = terminalBusy,
            saveFailed = saveFailed,
            onAgain = {
                scope.launch {
                    if (terminalBusy) return@launch
                    busy = true
                    try {
                        val draft = finishedDraft ?: viewModel.stop()
                        val ok = saveThenStartAnother(draft)
                        if (ok && session.state.value is SessionState.Idle) onFinished()
                    } finally {
                        busy = false
                    }
                }
            },
            onFinish = {
                scope.launch {
                    if (terminalBusy) return@launch
                    busy = true
                    try {
                        val draft = finishedDraft ?: viewModel.stop()
                        val saved = draft != null && viewModel.save(draft)
                        saveFailed = draft != null && !saved
                        if (saved && session.state.value is SessionState.Idle) onFinished()
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }

    // ---- 停止确认（未到达时手动结束）；Activity 重建后从 Finished 恢复 ----
    finishedDraft?.takeUnless { finishedRevealed }?.let { draft ->
        AlertDialog(
            onDismissRequest = { },
            title = { Text(stringResource(CoreR.string.rec_stop_confirm)) },
            text = {
                Column {
                    Text(
                        text = stringResource(
                            CoreR.string.rec_stat_distance_value,
                            Formatters.distanceText(draft.trip.distanceM),
                        ),
                        fontSize = 13.sp,
                    )
                    Text(
                        text = stringResource(
                            CoreR.string.rec_stat_duration_value,
                            Formatters.durationText(draft.trip.movingDurationSec),
                        ),
                        fontSize = 13.sp,
                    )
                    if (saveFailed) {
                        Text(
                            text = stringResource(CoreR.string.rec_save_failed),
                            color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                            fontSize = 12.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val followUp = draftFollowUp
                            saving = true
                            val ok = try {
                                viewModel.save(draft)
                            } finally {
                                saving = false
                            }
                            saveFailed = !ok
                            if (ok) completeDraftFollowUp(followUp)
                        }
                    },
                    enabled = !terminalBusy,
                ) {
                    Text(
                        stringResource(
                            if (saveFailed) CoreR.string.common_action_retry else CoreR.string.common_action_save,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val followUp = draftFollowUp
                            discarding = true
                            val ok = try {
                                viewModel.discard(draft)
                            } finally {
                                discarding = false
                            }
                            if (ok) completeDraftFollowUp(followUp)
                        }
                    },
                    enabled = !terminalBusy,
                ) { Text(stringResource(CoreR.string.rec_action_discard)) }
            },
        )
    }

    // ---- 走不到 / 换目标（F-BLIND-27）：只弹建议，绝不自动结束 / 自动换目标 ----
    if (state.unreachable && state.active && !revealVisible) {
        AlertDialog(
            onDismissRequest = { /* 必须做出选择，不随手划掉 */ },
            title = { Text(stringResource(CoreR.string.blind_unreachable_title)) },
            text = { Text(stringResource(CoreR.string.blind_unreachable_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.dismissUnreachable()
                        // 先结束旧会话并保留真实草稿；保存 / 丢弃成功后才由完成回调换目标。
                        stopForDraft(BlindDraftFollowUp.CHANGE_TARGET)
                    },
                    enabled = !terminalBusy,
                ) { Text(stringResource(CoreR.string.blind_change_target)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.dismissUnreachable()
                        // 结束 → 走现有「保存 / 丢弃」确认流程（与底部「结束本次」点击同款）
                        stopForDraft(BlindDraftFollowUp.NONE)
                    },
                    enabled = !terminalBusy,
                ) { Text(stringResource(CoreR.string.blind_off_route_action)) }
            },
        )
    }
}

/** 绝对方位角文案：「东北 45°」（方位词走 strings 数组本地化，§7.3） */
@Composable
private fun absoluteBearingText(bearingDeg: Double): String {
    val cardinals = stringArrayResource(CoreR.array.blind_cardinals)
    val name = cardinals.getOrElse(CompassCardinal.index(bearingDeg)) { cardinals.firstOrNull() ?: "" }
    val deg = Math.round(bearingDeg) % 360
    return "$name $deg°"
}

/**
 * 底图右下角的「手动定位」浮动按钮。
 *
 * 视觉上分两种状态（这是它区别于首页普通地图按钮的地方 —— 它要回答「相机现在跟着我吗」）：
 * - **跟随中**（白底 + 蓝色图标）：相机就压在我身上，按钮是安静的；
 * - **视角被拖走过**（实心蓝底 + 白色图标）：视角已经不在我身上，按钮在提醒「点一下回到我身上」。
 *
 * 尺寸取 48dp（比首页的 44dp 大一档）：它要压在底图上，还要和底部操作栏区分开。
 */
@Composable
private fun BlindLocateButton(following: Boolean, onClick: () -> Unit): Unit {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (following) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primary,
        shadowElevation = 6.dp,
        modifier = Modifier.size(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.MyLocation,
                contentDescription = stringResource(CoreR.string.common_locate),
                tint = if (following) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/** 转向词 → 文案资源；`when` 覆盖全部枚举值，新增枚举时编译器会直接报错提醒补文案 */
@Composable
private fun turnLabel(turn: RouteTurn): String = stringResource(
    when (turn) {
        RouteTurn.STRAIGHT -> CoreR.string.blind_turn_straight
        RouteTurn.SLIGHT_LEFT -> CoreR.string.blind_turn_slight_left
        RouteTurn.LEFT -> CoreR.string.blind_turn_left
        RouteTurn.SHARP_LEFT -> CoreR.string.blind_turn_sharp_left
        RouteTurn.SLIGHT_RIGHT -> CoreR.string.blind_turn_slight_right
        RouteTurn.RIGHT -> CoreR.string.blind_turn_right
        RouteTurn.SHARP_RIGHT -> CoreR.string.blind_turn_sharp_right
        RouteTurn.UTURN -> CoreR.string.blind_turn_uturn
    },
)

/**
 * 转向提示胶囊：「右转 · 前方 40 米」。
 *
 * - 一个 [Text] 装 AnnotatedString，而不是 Row 里两个 Text：15sp 的转向词和 13sp 的距离
 *   共用同一条基线，居中时不会上下错位；
 * - **固定 30dp 行高**：距离每秒都在变（"40 米" ↔ "1.2 公里"），容器高度一抖整列就会跳；
 * - 刻意不做卡片：这一屏的主数字是 48sp 的剩余距离，转向只是辅助读数。
 */
@Composable
private fun BlindTurnHint(turn: RouteTurn, distanceToTurnM: Double): Unit {
    val label = turnLabel(turn)
    // 已到转向点（或数据还没给距离）时只说转向词，避免「前方 0 米」
    val ahead = if (distanceToTurnM >= TURN_DISTANCE_MIN_M) {
        stringResource(CoreR.string.blind_turn_ahead, Formatters.distanceText(distanceToTurnM))
    } else {
        null
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 1.dp,
    ) {
        Box(
            modifier = Modifier.height(30.dp).padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                        ),
                    ) { append(label) }
                    if (ahead != null) {
                        withStyle(
                            SpanStyle(
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                fontSize = 15.sp,
                            ),
                        ) { append("  ·  ") }
                        withStyle(
                            SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp),
                        ) { append(ahead) }
                    }
                },
                maxLines = 1,
            )
        }
    }
}

/**
 * 偏离路线警示行：「已偏离路线 60 米」。
 *
 * 用标签色系的红底红字，而不是整块 [MaterialTheme.colorScheme.error] 实心：偏离可能持续几十秒，
 * 实心大红块会长期压过剩余距离；这里要「一眼看到」，但不必一直喊。
 * 前面的小圆点给低视力用户一个颜色之外的位置锚点。
 */
@Composable
private fun BlindOffRouteHint(offRouteM: Double): Unit {
    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.errorContainer) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.error, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(CoreR.string.blind_off_route, Formatters.distanceText(offRouteM)),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
                maxLines = 1,
            )
        }
    }
}

/**
 * 底部按钮。
 *
 * - 传入 [onLongPress] 时**同时**支持点击与长按：
 *   - 抬起时未达长按阈值 → 触发 [onClick]（走确认弹窗）；
 *   - 按住 ≥1.5 秒 → 触发 [onLongPress]（跳过确认直接结束）。
 *   两者必须共用同一套手势判定：若同时挂 `clickable` 与 `pointerInput`，
 *   长按抬手会**再触发一次点击**，导致结束流程跑两遍。
 * - 未传入 [onLongPress] 时退化为普通 `clickable` 按钮。
 * - **按钮内不再放长按提示行**：两个按钮并排时，一个两行一个一行会让底边不齐
 *   （2026-11-10 用户反馈）。长按仍是快捷路径，但不再占用按钮高度。
 */
@Composable
private fun BlindCtrlButton(
    label: String,
    container: Color,
    content: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onLongPress: (() -> Unit)? = null,
    onHoldingChange: (Boolean) -> Unit = {},
    border: BorderStroke? = null,
    semanticsLabel: String? = null,
): Unit {
    val shape = RoundedCornerShape(14.dp)
    // 单独取一个别名：semantics 块里的 `onClick` 语义动作与本参数同名，
    // 直接写 `onClick()` 会与语义动作名撞名，取别名后无歧义。
    val clickAction = onClick
    Box(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(if (enabled) container else container.copy(alpha = 0.55f))
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .then(
                if (onLongPress == null) {
                    Modifier.clickable(enabled = enabled, onClick = onClick)
                } else {
                    Modifier.pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            val start = System.currentTimeMillis()
                            var fired = false
                            var holdingShown = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val elapsed = System.currentTimeMillis() - start
                                    if (!event.changes.any { it.pressed }) {
                                        // 抬手：未达长按阈值 → 视为点击
                                        if (!fired && elapsed < STOP_HOLD_MS) onClick()
                                        break
                                    }
                                    // 按住超过提示阈值才把文案切成「继续按住…」，
                                    // 避免轻点时按钮文字闪一下
                                    if (!holdingShown && elapsed >= HOLD_SHOW_MS) {
                                        holdingShown = true
                                        onHoldingChange(true)
                                    }
                                    if (!fired && elapsed >= STOP_HOLD_MS) {
                                        fired = true
                                        onLongPress()
                                    }
                                }
                            } finally {
                                // 手势协程被取消（组合离开/手势打断）时必须复位，
                                // 否则按钮文案永久卡在「松手结束」
                                onHoldingChange(false)
                            }
                        }
                    }
                },
            )
            .then(
                if (semanticsLabel == null) {
                    Modifier
                } else {
                    // L-15：长按是唯一触发路径时，TalkBack 用户无法触发 →
                    // 补一个无障碍侧的等价动作（双击即触发），触摸行为保持不变。
                    Modifier.semantics {
                        role = Role.Button
                        contentDescription = semanticsLabel
                        onClick {
                            if (enabled) {
                                clickAction()
                                true
                            } else {
                                false
                            }
                        }
                    }
                },
            )
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = content, fontSize = 13.sp, maxLines = 1)
    }
}
