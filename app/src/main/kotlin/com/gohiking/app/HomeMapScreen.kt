// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import timber.log.Timber
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.MyLocationStyle
import com.amap.api.maps.model.LatLng
import com.gohiking.core.data.io.BackupBuilder
import com.gohiking.core.data.io.ConflictPolicy
import com.gohiking.core.data.io.FileNamer
import com.gohiking.core.data.io.GeneratorInfo
import com.gohiking.core.data.io.ImportWarning
import com.gohiking.core.data.io.IoRepository
import com.gohiking.core.data.io.ParsedFile
import com.gohiking.core.data.io.RoomImportSink
import com.gohiking.core.data.media.MediaRepository
import com.gohiking.core.data.recording.RecordingService
import com.gohiking.core.data.recording.RecordingSession
import com.gohiking.core.data.recording.SessionState
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.common.format.DisplayUnits
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.datastore.readLanguageBlocking
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.elevation.ElevationRepository
import com.gohiking.core.designsystem.theme.GhTheme
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.location.LocationProvider
import com.gohiking.core.common.map.MapDisplayProvider
import com.gohiking.core.common.map.MapStyle
import com.gohiking.core.location.LocationFix
import com.gohiking.core.common.result.GhResult
import com.gohiking.core.data.recording.BlindContext
import com.gohiking.core.map.blind.BlindDestinationGenerator
import com.gohiking.core.map.blind.BlindTargetResolver
import com.gohiking.core.map.location.ProviderLocationSource
import com.gohiking.core.map.route.RouteSearchClient
import com.gohiking.core.map.search.AmapSearchClient
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.model.BlindMoveMode
import com.gohiking.core.model.BlindTarget
import com.gohiking.core.resources.R as CoreR
import com.gohiking.feature.blindwalk.BlindDistanceTier
import com.gohiking.feature.blindwalk.BlindStartDialog
import com.gohiking.feature.blindwalk.BlindWalkScreen
import com.gohiking.feature.blindwalk.BlindWalkViewModel
import com.gohiking.feature.io.ImportPreviewDialog
import com.gohiking.feature.io.ImportReportDialog
import com.gohiking.feature.io.IoProgressDialog
import com.gohiking.feature.plan.PlanDetailScreen
import com.gohiking.feature.plan.PlanWizardScreen
import com.gohiking.feature.plan.PlanListScreen
import com.gohiking.feature.plan.PlanScreen
import com.gohiking.feature.profile.ProfileScreen
import com.gohiking.feature.recording.RecordingScreen
import com.gohiking.feature.settings.IoActions
import com.gohiking.feature.settings.AboutScreen
import com.gohiking.feature.settings.SettingsScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import com.amap.api.maps.model.Polyline
import com.amap.api.maps.model.PolylineOptions
import com.gohiking.feature.home.GhPillButton
import com.gohiking.feature.home.MapButton
import com.gohiking.feature.home.PlanPickRow
import com.gohiking.feature.home.nearestDistanceMeters

@Composable
fun MapVerifyScreen(
    session: RecordingSession,
    modifier: Modifier = Modifier,
    onOpenPlan: () -> Unit = {},
    onOpenPhotoMap: () -> Unit = {}, // P-12 照片地图（M4-B2）
    locationProvider: LocationProvider, // P-02 定位按钮/蓝点：复用全局 SwitchingLocationProvider
    plannedRouteDao: PlannedRouteDao, // 开始记录弹窗：计划列表 + 最近推荐
    /** 请求启动前台服务（H-05：延后到 ON_RESUME 之后；标志位在 Root，避免本页面离开组合后失效） */
    onRequestServiceStart: () -> Unit = {},
    /** 盲步（盲步 F-BLIND-01）：打开入口对话框 */
    onOpenBlindWalk: () -> Unit = {},
    bottomInset: Dp = 0.dp, // Tab 模式：底部 tabbar 高度（homebar/chip 抬升）
    /** PRD 6.7 地图类型落库回调（普通/卫星）；默认空实现，不破坏既有调用点 */
    onMapTypeChange: (String) -> Unit = {},
): Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    // F-MAP-08：首页地图叠加已有计划线（蓝色，去/返程用深浅区分）。
    // 只取最近 5 条，避免 polyline 过多拖慢地图；zIndex 不抬高，定位蓝点是独立图层不会被遮挡。
    val savedPlans by plannedRouteDao.observeAllWithLegs()
        .collectAsStateWithLifecycle(initialValue = emptyList())

    // P-02：左下角提示 chip 复用为最近一条地图事件（保留 M0 点击冲突回归观测点）
    var lastEvent by remember { mutableStateOf<String?>(null) }
    // PRD 6.7「地图类型」：此前只是本地 remember（退出即丢、设置页改了也不生效）。
    // 现在初值取 MapDisplayProvider（由 settings 同步），选普通/卫星时回写设置；
    // 夜间/导航是本次查看的临时视图，不落库（设置枚举只有 normal/satellite）。
    //
    // PRD 2080：底图样式 = **主题 × 用户地图类型** —— 深色主题下换成高德夜间样式。
    // 拆成三个状态，各司其职：
    //  - providerStyle：设置里的地图类型（标准/卫星）—— 唯一事实源，落盘；
    //  - userSatellite：本页当前用的底图（标准=false / 卫星=true），点图层菜单即刻生效；
    //  - mapTypeOverride：「夜间 / 导航」的**临时覆盖**（本次查看，不落盘）；
    //    null = 跟随主题派生，下次进页面回到主题派生。
    val providerStyle by MapDisplayProvider.style.collectAsStateWithLifecycle()
    var userSatellite by remember { mutableStateOf(providerStyle.mapType == MapStyle.TYPE_SATELLITE) }
    var mapTypeOverride by remember { mutableStateOf<Int?>(null) }
    // 设置页改了「地图类型」→ 同步回本页（设置改了，地图必须跟着变）
    LaunchedEffect(providerStyle.mapType) {
        userSatellite = providerStyle.mapType == MapStyle.TYPE_SATELLITE
    }
    var showLayerMenu by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    // 需求 1：启动即定位——蓝点常显 + 最新位置缓存（开始记录弹窗直接复用，无需等待）
    var lastFix by remember { mutableStateOf<com.gohiking.core.location.LocationFix?>(null) }
    var centeredOnce by remember { mutableStateOf(false) } // 首个定位自动居中一次
    var myLocOn by remember { mutableStateOf(false) } // 蓝点图层开关（定位授权后常显）
    var lastPoiAtMs by remember { mutableLongStateOf(0L) }
    var lastMapClickAtMs by remember { mutableLongStateOf(0L) }
    var showStartDialog by rememberSaveable { mutableStateOf(false) } // F-REC-02：开始前可选命名
    var startName by rememberSaveable { mutableStateOf("") }
    // 盲步：权限授权完成后才打开入口对话框（盲步 F-BLIND-01）
    var pendingBlindStart by remember { mutableStateOf(false) }

    // L-28：权限状态为局部变量（每次授权回调只触发一次重组）
    //
    // ⚠ **只有「精确位置」才算定位就绪**（PRD v1.19 F-REC-53）：
    // Android 12+ 的定位弹窗是「精确 / 大致」二选一。只授「大致位置」时，
    // 高德 Hight_Accuracy 模式取不到可用定位（错误码 12）→ 切 GMS 备源 →
    // 国产 ROM 没有 GMS → 记录期间一条轨迹都出不来，界面却显示「正在记录」。
    // 所以 `ACCESS_COARSE_LOCATION` 单独持有**不算**定位已授权。
    fun locationGranted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** 只授了「大致位置」：不算就绪，但引导文案与「完全没授」不同 */
    fun onlyCoarseGranted(): Boolean =
        !locationGranted() &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** 跳到本应用的系统设置页（用户改「大致 → 精确」只能在那里改） */
    fun openAppSettings(): Unit {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { Timber.w(it, "打开应用设置失败") }
    }

    var showPermissionHint by remember { mutableStateOf(false) }

    fun log(text: String): Unit {
        lastEvent = text
    }

    // 隐私合规必须【早于 MapView 创建】调用（3D SDK ≥9.1.0 强制，否则白屏不渲染瓦片）。
    // 放在 remember 里恰好保证：①先于地图创建；②进程内只调一次。
    val mapView = remember {
        MapsInitializer.updatePrivacyShow(context, true, true)
        MapsInitializer.updatePrivacyAgree(context, true)
        MapView(context).apply {
            onCreate(null)
            // 需求 1：当前位置蓝点（高德 App 同款：蓝点 + 白边 + 淡蓝精度圈 + 方向旋转），
            // 定位源接全局 LocationProvider，避免另起一条 AMap 定位链（合规/省电双重考虑）。
            // ProviderLocationSource 是 core:map 的共享实现（盲步行走页同款），
            // 它**不**管定位源启停 —— 启停由本页的 startFixCache/stopFixCache 负责。
            map.setLocationSource(ProviderLocationSource(locationProvider, scope))
            map.myLocationStyle = MyLocationStyle().apply {
                myLocationType(MyLocationStyle.LOCATION_TYPE_LOCATION_ROTATE_NO_CENTER) // 蓝点常显+方向，不自动挪图
                radiusFillColor(android.graphics.Color.argb(18, 47, 128, 237))
                strokeColor(android.graphics.Color.argb(70, 47, 128, 237))
                strokeWidth(2f)
            }
            map.uiSettings.isZoomControlsEnabled = false // P-02：缩放由右侧地图按钮承担
            // 默认视角：中国全域；定位到当前位置由「蓝点接入」后处理
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(35.86, 104.19), 3.8f))

            // M0 实测①：POI 点击时 OnMapClickListener 是否同触发（已真机通过 2026-09-20，保留供回归）
            map.setOnMapClickListener { latLng ->
                lastMapClickAtMs = System.currentTimeMillis()
                log(
                    context.getString(
                        CoreR.string.map_test_log_map,
                        latLng.latitude.toString(),
                        latLng.longitude.toString(),
                    ),
                )
            }
            map.setOnPOIClickListener { poi ->
                lastPoiAtMs = System.currentTimeMillis()
                log(
                    context.getString(
                        CoreR.string.map_test_log_poi,
                        poi.name ?: context.getString(CoreR.string.plan_poi_unnamed),
                    ),
                )
                if (lastMapClickAtMs > 0 && kotlin.math.abs(lastPoiAtMs - lastMapClickAtMs) < 600) {
                    log(context.getString(CoreR.string.map_test_log_both))
                }
            }
        }
    }

    // PRD 2080：主题深浅 / 用户底图类型一变，就换高德底图样式。
    // 深色主题 → 夜间样式（标准=夜间，卫星=夜间卫星）；浅色主题 → 原来的标准/卫星。
    // 「夜间 / 导航」临时覆盖优先级最高（它就是本次查看的临时视图，不落盘）。
    val isDark = LocalIsDarkTheme.current
    LaunchedEffect(isDark, userSatellite, mapTypeOverride) {
        mapView.map.mapType = mapTypeOverride ?: AmapMapType.of(isDark, userSatellite)
    }

    // 地图上的 chip 配色跟随主题：
    // 浅色主题**保持现状**（半透明白底 + 固定深灰字），深色主题改成暗底 + 浅字，
    // 否则深色底图上会浮着一块刺眼的亮白斑。
    // 两个 chip 的底色透明度原本就不一样（0.92 / 0.86），浅色主题下分别原样保留。
    val chipContainer = if (isDark) {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f)
    } else {
        Color.White.copy(alpha = 0.92f)
    }
    val chipContainerSoft = if (isDark) {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f)
    } else {
        Color.White.copy(alpha = 0.86f)
    }
    val chipContent = if (isDark) {
        MaterialTheme.colorScheme.onSurface
    } else {
        Color(0xFF5A616B)
    }
    // 深色主题下 chip 压在暗底图上，加一道描边才看得出边界；浅色主题不加（零变化）
    val chipBorder: BorderStroke? = if (isDark) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    } else {
        null
    }

    // 计划线句柄：只在高德地图对象上增删，不需要触发重组
    val planPolylines = remember { mutableListOf<Polyline>() }
    LaunchedEffect(savedPlans) {
        planPolylines.forEach { runCatching { it.remove() } }
        planPolylines.clear()
        savedPlans.take(5).forEach { plan ->
            plan.legs.forEach { leg ->
                val pts = runCatching { PolylineJson.decode(leg.polylineJson) }
                    .getOrDefault(emptyList())
                    .map { LatLng(it.latitude, it.longitude) }
                if (pts.size >= 2) {
                    val outbound = leg.legType.equals("OUTBOUND", ignoreCase = true)
                    val opts = PolylineOptions()
                        .addAll(pts)
                        .color(if (outbound) 0xFF2F80ED.toInt() else 0xFF8FB6F0.toInt())
                        .width(6f)
                        .zIndex(1f) // 低于定位蓝点图层，绝不遮挡当前位置
                    runCatching { planPolylines += mapView.map.addPolyline(opts) }
                }
            }
        }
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
            // M-01：从详情页返回时 Activity 并未 pause，必须保证 pause→destroy 的调用顺序
            planPolylines.forEach { runCatching { it.remove() } }
            mapView.onPause()
            mapView.onDestroy()
        }
    }
    // 蓝点图层随页面存亡（已授权才开；记录页覆盖首页时自动随 dispose 关闭，定位让给会话）
    // 需求 1：启动即自动定位——蓝点常显 + 持续缓存最新位置 + 首个定位自动居中一次（随时知道人在哪）
    var fixCacheJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun startFixCache(): Unit {
        if (fixCacheJob?.isActive == true) return
        fixCacheJob = scope.launch {
            runCatching { locationProvider.start(1000) }
            locationProvider.fixes.collect { fix ->
                lastFix = fix
                if (!centeredOnce) {
                    centeredOnce = true
                    mapView.map.moveCamera(
                        CameraUpdateFactory.newLatLngZoom(LatLng(fix.lat, fix.lng), 15f),
                    )
                }
            }
        }
    }
    fun stopFixCache(): Unit {
        fixCacheJob?.cancel()
        fixCacheJob = null
        runCatching { locationProvider.stop() }
    }
    /** 开蓝点 + 开始缓存定位（定位权限就绪后统一走这一处） */
    fun enableMyLocation(): Unit {
        runCatching { mapView.map.isMyLocationEnabled = true }
            .onFailure { Timber.w(it, "isMyLocationEnabled 失败") }
        myLocOn = true
        startFixCache()
    }
    DisposableEffect(Unit) {
        if (locationGranted()) enableMyLocation()
        onDispose {
            runCatching { mapView.map.isMyLocationEnabled = false }
            myLocOn = false
            stopFixCache()
        }
    }

    // 定位权限（F-REC-53：申请**精确位置**；只授「大致位置」等同未授）
    // 需求 1：纯定位权限请求（授权即开蓝点 + 自动居中，不启动记录）
    val locationOnlyPerms = remember {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    val locationOnlyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        // 只看真实授权状态，不看 grants 回调：回调里 COARSE 也算 granted，
        // 「大致位置」会被误当成定位可用（F-REC-53）。
        if (locationGranted()) enableMyLocation()
    }

    var pendingPlanId by rememberSaveable { mutableStateOf<String?>(null) } // null = 随意记录
    var pendingStartName by rememberSaveable { mutableStateOf("") }

    fun doStart(): Unit {
        // ⚠ 第三轮审阅修复（N-DATA-06）：start() 失败（终态门被占 / 上一场还在收尾）⇒ 提示，不静默吞点击
        if (!session.start(pendingStartName.trim(), plannedRouteId = pendingPlanId)) { // 空名 → stop() 日期时间命名（F-REC-08）
            Toast.makeText(context, context.getString(CoreR.string.rec_start_busy), Toast.LENGTH_SHORT).show()
            return
        }
        pendingPlanId = null
        pendingStartName = ""
        onRequestServiceStart() // H-05：延到 ON_RESUME 之后
    }

    /**
     * 权限被拒后补授权成功时，要接着做完的那件事（开始记录）。
     * 用户被拒 → 点「去授权」→ 授权成功，应该直接开始记录，而不是让用户再点一次
     * 「开始记录」（交互可发现性：控件不能有「点了没反应」的路径）。
     */
    var pendingStartAfterPermission by remember { mutableStateOf(false) }

    /** 开始记录 / 盲步入口要申请的一组权限：精确定位 + 通知 + 计步 */
    val recordStartPerms = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            // N-28：API 29+ 起 ACTIVITY_RECOGNITION 是运行时权限，未授权时计步降级到加速度算法
            if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        // 同上：判定只看精确定位是否真的拿到（F-REC-53）
        if (locationGranted()) {
            enableMyLocation()
            when {
                pendingBlindStart -> {
                    // 盲步入口：权限到位后直接打开盲步入口对话框
                    pendingBlindStart = false
                    onOpenBlindWalk()
                }
                pendingStartAfterPermission -> {
                    // 补授权成功：把被拒前那次「开始记录」接着做完
                    pendingStartAfterPermission = false
                    doStart()
                }
            }
        } else {
            showPermissionHint = true
        }
    }

    fun launchStart(planId: String?, name: String): Unit {
        pendingPlanId = planId
        pendingStartName = name
        if (locationGranted()) {
            doStart()
        } else {
            // 被拒 → 补授权成功后要把这次「开始记录」接着做完
            pendingStartAfterPermission = true
            permissionLauncher.launch(recordStartPerms)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        // ---- P-02 顶部：搜索条（点击进入选点页 P-03） + 照片地图入口 ----
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable(onClick = onOpenPlan)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(CoreR.string.home_search_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    fontSize = 14.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(10.dp))
            MapButton(
                icon = Icons.Filled.Image,
                contentDescriptionRes = CoreR.string.photo_map_title,
                onClick = onOpenPhotoMap,
            )
        }

        // ---- P-02 右侧：图层 / 放大 / 定位 ----
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 62.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box {
                MapButton(icon = Icons.Filled.Layers, contentDescriptionRes = CoreR.string.common_layer) {
                    showLayerMenu = true
                }
                DropdownMenu(expanded = showLayerMenu, onDismissRequest = { showLayerMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(CoreR.string.map_layer_normal)) },
                        onClick = {
                            // 标准：走**主题派生**映射（深色主题下 = 夜间标准底图），并落盘
                            userSatellite = false
                            mapTypeOverride = null
                            onMapTypeChange(MapStyle.TYPE_NORMAL)
                            showLayerMenu = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(CoreR.string.map_layer_satellite)) },
                        onClick = {
                            // 卫星：走**主题派生**映射（深色主题下 = 夜间卫星底图），并落盘
                            userSatellite = true
                            mapTypeOverride = null
                            onMapTypeChange(MapStyle.TYPE_SATELLITE)
                            showLayerMenu = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(CoreR.string.map_layer_night)) },
                        onClick = {
                            // 夜间：**本次查看的临时覆盖**，直接压过主题派生值；不落盘
                            mapTypeOverride = AMap.MAP_TYPE_NIGHT
                            showLayerMenu = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(CoreR.string.map_layer_navi)) },
                        onClick = {
                            // 导航：同上，临时覆盖；下次进页面仍回到主题派生
                            mapTypeOverride = AMap.MAP_TYPE_NAVI
                            showLayerMenu = false
                        },
                    )
                }
            }
            MapButton(icon = Icons.Filled.Add, contentDescriptionRes = CoreR.string.common_zoom_in) {
                mapView.map.moveCamera(CameraUpdateFactory.zoomIn())
            }
            MapButton(icon = Icons.Filled.MyLocation, contentDescriptionRes = CoreR.string.common_locate) {
                if (!locationGranted()) {
                    // 用户此刻只是想定位，不是要开始记录 —— 清掉待办动作，
                    // 免得补授权后擅自开始一次记录
                    pendingStartAfterPermission = false
                    pendingBlindStart = false
                    showPermissionHint = true
                } else if (!locating) {
                    // P-02：定位按钮 = 居中到当前位置（蓝点常显；蓝点未开时临时起一次定位）
                    locating = true
                    Toast.makeText(context, context.getString(CoreR.string.home_locating), Toast.LENGTH_SHORT).show()
                    scope.launch {
                        val fix = try {
                            if (!myLocOn) locationProvider.start(1000)
                            withTimeoutOrNull(8_000) { locationProvider.fixes.first() }
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            null
                        }
                        if (!myLocOn) runCatching { locationProvider.stop() }
                        locating = false
                        if (fix != null) {
                            mapView.map.moveCamera(
                                CameraUpdateFactory.newLatLngZoom(LatLng(fix.lat, fix.lng), 15f),
                            )
                        } else {
                            Toast.makeText(
                                context,
                                context.getString(CoreR.string.home_locate_failed),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            }
        }

        // ---- 需求 1：未授权时的定位引导 chip（点击请求纯定位权限，不启动记录）----
        if (!locationGranted()) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = chipContainer,
                border = chipBorder,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 84.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { locationOnlyLauncher.launch(locationOnlyPerms) },
            ) {
                Text(
                    text = stringResource(CoreR.string.home_enable_location),
                    fontSize = 12.sp,
                    // chip 底跟随主题（浅色=半透明白，深色=暗底），文字跟着底色走，两态都可读
                    color = chipContent,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        // ---- P-02 左下：提示 chip（有事件时显示最近事件）----
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 12.dp, bottom = 72.dp + bottomInset)
                .clip(RoundedCornerShape(6.dp))
                .background(chipContainerSoft)
                .then(if (chipBorder != null) Modifier.border(chipBorder) else Modifier)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(
                text = lastEvent ?: stringResource(CoreR.string.home_map_hint),
                fontSize = 10.sp,
                color = chipContent,
                maxLines = 1,
            )
        }

        // ---- P-02 底部：盲步（蓝）/ 开始记录（红）----
        // 「计划线路」按钮已移除（F-MAP-09）：底部 Tab 已有「计划」入口，首页不再重复。
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp + bottomInset),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 盲步入口（盲步 F-BLIND-01）：与「开始记录」并列
            GhPillButton(
                text = stringResource(CoreR.string.blind_entry),
                icon = Icons.Filled.Explore,
                container = MaterialTheme.colorScheme.primary,
                content = MaterialTheme.colorScheme.onPrimary,
                onClick = {
                    if (locationGranted()) {
                        onOpenBlindWalk()
                    } else {
                        // 定位权限未授予：先申请，授权后自动打开入口对话框（不崩溃，§8.2）
                        pendingBlindStart = true
                        pendingStartAfterPermission = false
                        permissionLauncher.launch(recordStartPerms)
                    }
                },
                modifier = Modifier.weight(0.9f),
            )
            GhPillButton(
                text = stringResource(CoreR.string.home_start_record),
                icon = Icons.Filled.PlayArrow,
                container = MaterialTheme.colorScheme.error,
                content = MaterialTheme.colorScheme.onError,
                onClick = { showStartDialog = true }, // F-REC-02：先弹可选命名，不阻塞
                modifier = Modifier.weight(1f),
            )
        }
    }

    // 需求 2：开始记录 = 列出计划（按定位推荐最近）或随意记录（F-REC-02 命名保留）
    if (showStartDialog) {
        var selectedPlanId by rememberSaveable { mutableStateOf<String?>(null) } // null = 随意记录
        var defaultPlanId by rememberSaveable { mutableStateOf<String?>(null) }
        var nameInput by rememberSaveable { mutableStateOf("") }
        var planDistances by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
        var locatingPlan by remember { mutableStateOf(false) }
        // 自动选中只执行一次（用户手动改选后不被覆盖）；打开弹窗时重置
        var autoSelected by remember { mutableStateOf(false) }
        LaunchedEffect(showStartDialog) {
            if (showStartDialog) autoSelected = false
        }

        // 需求 2：已缓存位置（启动即定位的蓝点流）→ 打开弹窗立即算距离并自动选中最近计划；
        // 无缓存才异步取一次定位兜底
        LaunchedEffect(showStartDialog, savedPlans.size, lastFix) {
            if (!showStartDialog || savedPlans.isEmpty() || !locationGranted()) return@LaunchedEffect
            var fix = lastFix
            if (fix == null) {
                if (locatingPlan) return@LaunchedEffect
                locatingPlan = true
                fix = try {
                    if (!myLocOn) locationProvider.start(1000)
                    withTimeoutOrNull(6_000) { locationProvider.fixes.first() }
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    null
                }
                if (!myLocOn) runCatching { locationProvider.stop() } // 蓝点没开时回收临时定位
                locatingPlan = false
            }
            if (fix != null) {
                val dists = savedPlans.associate { plan ->
                    plan.route.id to nearestDistanceMeters(fix, plan)
                }
                planDistances = dists
                if (!autoSelected) {
                    autoSelected = true
                    defaultPlanId = dists.minByOrNull { it.value }?.key
                    selectedPlanId = defaultPlanId
                    defaultPlanId?.let { pid ->
                        savedPlans.firstOrNull { it.route.id == pid }?.let { nameInput = it.route.name }
                    }
                }
            }
        }

        AlertDialog(
            onDismissRequest = { showStartDialog = false },
            title = { Text(stringResource(CoreR.string.rec_start_dialog_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = stringResource(CoreR.string.rec_start_pick_plan),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    if (savedPlans.isEmpty()) {
                        Text(
                            text = stringResource(CoreR.string.rec_start_plans_empty),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        if (locatingPlan) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(CoreR.string.rec_start_locating_plan),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        PlanPickRow(
                            title = stringResource(CoreR.string.rec_start_free),
                            subtitle = null,
                            badge = null,
                            selected = selectedPlanId == null,
                            onClick = {
                                selectedPlanId = null
                                nameInput = ""
                            },
                        )
                        savedPlans.forEach { plan ->
                            val dist = planDistances[plan.route.id]
                            PlanPickRow(
                                title = plan.route.name,
                                subtitle = Formatters.distanceText(plan.route.totalDistanceM),
                                badge = when {
                                    plan.route.id == defaultPlanId -> stringResource(CoreR.string.rec_start_nearest)
                                    dist != null -> stringResource(
                                        CoreR.string.rec_start_distance,
                                        Formatters.distanceText(dist.toDouble()),
                                    )
                                    else -> null
                                },
                                selected = selectedPlanId == plan.route.id,
                                onClick = {
                                    selectedPlanId = plan.route.id
                                    nameInput = plan.route.name // 关联计划默认以计划命名（可改）
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        placeholder = { Text(stringResource(CoreR.string.rec_start_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showStartDialog = false
                    launchStart(selectedPlanId, nameInput)
                }) { Text(stringResource(CoreR.string.common_action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showStartDialog = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    if (showPermissionHint) {
        // 「只授了大致位置」与「完全没授」要给不同的入口：
        // 前者只能去系统设置改成精确，后者可以再弹一次系统授权框（F-REC-53）
        val coarseOnly = onlyCoarseGranted()
        AlertDialog(
            onDismissRequest = { showPermissionHint = false },
            title = { Text(stringResource(CoreR.string.rec_need_permission_title)) },
            text = {
                Text(
                    stringResource(
                        if (coarseOnly) CoreR.string.rec_need_fine_location
                        else CoreR.string.rec_need_permission
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPermissionHint = false
                        if (coarseOnly) {
                            openAppSettings()
                        } else {
                            // 补授权：重新申请这一组权限，授权成功后接着做完待办动作
                            permissionLauncher.launch(recordStartPerms)
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (coarseOnly) CoreR.string.common_action_settings
                            else CoreR.string.common_action_grant
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showPermissionHint = false
                        openAppSettings()
                    }
                ) {
                    Text(stringResource(CoreR.string.common_action_settings))
                }
            },
        )
    }
}
