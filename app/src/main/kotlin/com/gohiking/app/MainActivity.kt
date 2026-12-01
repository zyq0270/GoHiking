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
import android.widget.Toast
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.amap.api.maps.model.LatLng
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.DisplayUnits
import com.gohiking.core.common.map.MapDisplayProvider
import com.gohiking.core.common.map.MapStyle
import com.gohiking.core.common.result.GhResult
import com.gohiking.core.data.io.GeneratorInfo
import com.gohiking.core.data.io.IoRepository
import com.gohiking.core.data.media.MediaRepository
import com.gohiking.core.data.recording.BlindContext
import com.gohiking.core.data.recording.RecordingService
import com.gohiking.core.data.recording.RecordingSession
import com.gohiking.core.data.recording.SessionState
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.datastore.readLanguageBlocking
import com.gohiking.core.database.dao.BlindWalkDao
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.dao.TrackPointDao
import com.gohiking.core.designsystem.theme.GhTheme
import com.gohiking.core.elevation.ElevationRepository
import com.gohiking.core.location.LocationFix
import com.gohiking.core.location.LocationProvider
import com.gohiking.core.map.blind.BlindDestinationGenerator
import com.gohiking.core.map.blind.BlindTargetResolver
import com.gohiking.core.map.route.RouteSearchClient
import com.gohiking.core.map.search.AmapSearchClient
import com.gohiking.core.model.BlindMoveMode
import com.gohiking.core.model.BlindTarget
import com.gohiking.core.resources.R as CoreR
import com.gohiking.feature.blindwalk.BlindDistanceTier
import com.gohiking.feature.blindwalk.BlindStartDialog
import com.gohiking.feature.blindwalk.BlindWalkScreen
import com.gohiking.feature.blindwalk.BlindWalkViewModel
import com.gohiking.feature.health.HealthScreen
import com.gohiking.feature.history.HistoryListScreen
import com.gohiking.feature.history.TripDetailScreen
import com.gohiking.feature.home.MainTabBar
import com.gohiking.feature.home.PermissionGuideScreen
import com.gohiking.feature.home.PrivacyGate
import com.gohiking.feature.home.TabBarHeight
import com.gohiking.feature.plan.PlanDetailScreen
import com.gohiking.feature.plan.PlanListScreen
import com.gohiking.feature.plan.PlanScreen
import com.gohiking.feature.plan.PlanWizardScreen
import com.gohiking.feature.profile.ProfileScreen
import com.gohiking.feature.recording.RecordingScreen
import com.gohiking.feature.settings.AboutScreen
import com.gohiking.feature.settings.IoActions
import com.gohiking.feature.settings.SettingsScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** N-29：首页「再按一次退出」的确认窗口 */
private const val EXIT_CONFIRM_WINDOW_MS = 2_000L

/**
 * v0.7.0 接线壳：只保留 Root 状态机 + 对话框装配。
 * 首页地图已抽到 HomeMapScreen.kt，纯展示组件抽到 feature/home，IO 抽到 IoOverlays.kt，
 * 子页返回栈抽到 AppNavState.kt。
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var session: RecordingSession
    @Inject lateinit var tripRepository: TripRepository
    @Inject lateinit var locationProvider: LocationProvider
    @Inject lateinit var plannedRouteDao: PlannedRouteDao
    @Inject lateinit var elevationRepository: ElevationRepository
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var ioRepository: IoRepository
    @Inject lateinit var mediaRepository: MediaRepository
    @Inject lateinit var blindWalkDao: BlindWalkDao
    @Inject lateinit var trackPointDao: TrackPointDao

    /** F-IO-23：ACTION_SEND 冷/热启动共享的待导入 Uri（消费后清空，防重复导入） */
    private val sharedImportUris = mutableStateListOf<Uri>()

    /** F-I18N-11：语言在 Activity 重建（重启）时经 attachBaseContext 生效 */
    override fun attachBaseContext(newBase: android.content.Context): Unit {
        val lang = readLanguageBlocking(newBase)
        super.attachBaseContext(
            if (lang == AppSettings.LANGUAGE_SYSTEM) {
                newBase
            } else {
                newBase.createConfigurationContext(
                    Configuration(newBase.resources.configuration).apply {
                        setLocale(Locale.forLanguageTag(lang))
                    },
                )
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?): Unit {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 冷启动：仅首次创建时处理 SEND intent（旋转等重建 savedInstanceState != null 不重复导入）
        if (savedInstanceState == null) collectSharedUris(intent)
        setContent {
            // F-SET-10：主题模式（深色 / 浅色 / 跟随系统）。跟随系统时读取系统夜间模式，
            // 且 isSystemInDarkTheme 会随系统切换自动重组。
            val appSettings by settingsRepository.settings.collectAsStateWithLifecycle(AppSettings())
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (appSettings.themeMode) {
                AppSettings.THEME_LIGHT -> false
                AppSettings.THEME_DARK -> true
                else -> systemDark
            }
            // 显式选浅/深时，系统栏（状态栏/导航栏）图标对比度需同步重设：
            // enableEdgeToEdge() 默认按系统夜间模式取，否则浅底深字（或反之）会糊掉。
            // ⚠ WindowInsetsControllerCompat.isAppearanceLight*Bars 的真实语义是
            //   「**底色是浅色**，所以系统要画**深色**图标」（对应平台常量
            //   APPEARANCE_LIGHT_STATUS_BARS / APPEARANCE_LIGHT_NAVIGATION_BARS）。
            //   因此它与「当前是不是深色主题」正好**相反**：深色主题必须给 false，
            //   否则深色底 + 深色图标 = 系统栏上什么都看不见。
            DisposableEffect(darkTheme) {
                val controller = WindowInsetsControllerCompat(window, window.decorView)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
                onDispose { }
            }
            GhTheme(darkTheme = darkTheme) {
                // 应用根铺一层主题底色：窗口底色（android:windowBackground）只跟随
                // **系统**夜间模式，而 App 主题可以「手动强制深色」（与系统无关）——
                // 那种场景下窗口底色仍是浅色，不铺底就会从页面缝隙透出浅色。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    Root(
                        session = session,
                        tripRepository = tripRepository,
                        locationProvider = locationProvider,
                        plannedRouteDao = plannedRouteDao,
                        elevationRepository = elevationRepository,
                        settingsRepository = settingsRepository,
                        ioRepository = ioRepository,
                        mediaRepository = mediaRepository,
                        blindWalkDao = blindWalkDao,
                        trackPointDao = trackPointDao,
                        sharedImportUris = sharedImportUris,
                        onConsumeSharedUris = { sharedImportUris.clear() },
                    )
                }
            }
        }
    }

    /** 热启动（已在前台）收到新的 ACTION_SEND */
    override fun onNewIntent(intent: Intent): Unit {
        super.onNewIntent(intent)
        setIntent(intent)
        collectSharedUris(intent)
    }

    private fun collectSharedUris(intent: Intent?): Unit {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        val found = linkedSetOf<Uri>()
        @Suppress("DEPRECATION")
        val stream = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (stream != null) found += stream
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { found += it }
            }
        }
        if (found.isEmpty()) return
        // 去重：同一 Uri 只入一次，避免冷/热启动或重复回调导致二次导入
        val existing = sharedImportUris.map { it.toString() }.toSet()
        found.filterNot { it.toString() in existing }.forEach { sharedImportUris += it }
    }
}

@Composable
private fun Root(
    session: RecordingSession,
    tripRepository: TripRepository,
    locationProvider: LocationProvider,
    plannedRouteDao: PlannedRouteDao,
    elevationRepository: ElevationRepository,
    settingsRepository: SettingsRepository,
    ioRepository: IoRepository,
    mediaRepository: MediaRepository,
    blindWalkDao: BlindWalkDao,
    trackPointDao: TrackPointDao,
    sharedImportUris: List<Uri>,
    onConsumeSharedUris: () -> Unit,
    modifier: Modifier = Modifier,
): Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val nav = remember { AppNavState() }
    val generator = GeneratorInfo(versionName = BuildConfig.VERSION_NAME, versionCode = BuildConfig.VERSION_CODE)
    val ioBundle = rememberIoOverlays(ioRepository, settingsRepository, generator)
    val io = ioBundle.api

    // ---- 隐私同意（红线：同意前不组合任何地图/定位 SDK）----
    var agreed by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        agreed = settingsRepository.settings.first().privacyAgreed
        // N-01：持久化同意态要同步回进程内内存态，否则冷启动后定位 SDK 会 assertAgreed 崩溃
        if (agreed == true) com.gohiking.core.location.PrivacyConsent.markAgreed()
    }
    // H-02：单位/配速显示设置同步给 core:common 展示层单例
    // v0.7.1：同一条流顺带同步地图显示设置（类型 / 轨迹线宽 / 照片聚合），
    // 此前这三项只写 DataStore、没有任何业务读者 —— 用户改了地图毫无反应。
    LaunchedEffect(Unit) {
        settingsRepository.settings.collect { s ->
            DisplayUnitProvider.update(
                DisplayUnits.fromStrings(s.unitDistance, s.unitAltitude, s.unitPaceDisplay),
            )
            MapDisplayProvider.update(
                MapStyle(
                    mapType = s.mapType,
                    trackWidthDp = MapStyle.trackWidthDpOf(s.mapTrackWidth),
                    showMediaCluster = s.mapShowMediaCluster,
                ),
            )
        }
    }

    // PRD 6.7「后台记录」开关：此前只写 DataStore、无人读取（拨了不起作用）。
    // 语义明确为「允许退到后台继续记录」——关掉时退到后台即暂停采集，
    // 回前台由用户自己点「继续」，绝不静默恢复（否则等于没关）。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                val active = session.state.value as? SessionState.Active
                if (active?.isRecording == true) {
                    scope.launch {
                        val allowBackground = settingsRepository.settings.first().recordBackgroundEnabled
                        if (!allowBackground) session.pause()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // ---- 记录服务启动（H-05：延后到 ON_RESUME 之后）----
    var pendingServiceStart by remember { mutableStateOf(false) }
    var toastRes by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(toastRes) {
        toastRes?.let { Toast.makeText(context, context.getString(it), Toast.LENGTH_SHORT).show() }
        toastRes = null
    }
    LaunchedEffect(pendingServiceStart) {
        if (!pendingServiceStart) return@LaunchedEffect
        pendingServiceStart = false
        if (!RecordingService.startChecked(context)) toastRes = CoreR.string.rec_service_failed
    }
    val sessionState by session.state.collectAsStateWithLifecycle()
    val saveReceipt by session.saveReceipt.collectAsStateWithLifecycle()

    // ---- 盲步（core:map 无 Hilt，高德客户端由调用方构造）----
    val searchClient = remember { AmapSearchClient(context) }
    val routeClient = remember { RouteSearchClient(context) }
    val blindGenerator = remember {
        BlindDestinationGenerator(
            routeSearch = routeClient,
            searchClient = searchClient,
            poiFallbackKeywords = context.resources
                .getStringArray(CoreR.array.blind_poi_fallback_keywords)
                .toList(),
        )
    }
    val blindViewModel: BlindWalkViewModel = viewModel(
        factory = viewModelFactory {
            initializer { BlindWalkViewModel(session, settingsRepository, searchClient, trackPointDao) }
        },
    )
    val hasBarometer = remember {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_BAROMETER)
    }
    val initiallyBlindPage = when (val current = sessionState) {
        is SessionState.Active -> current.blindContext != null
        is SessionState.Finished -> current.draft.blindWalk != null
        SessionState.Idle -> false
    }
    var showBlindWalk by rememberSaveable { mutableStateOf(initiallyBlindPage) }
    var showBlindDialog by rememberSaveable { mutableStateOf(false) }
    var blindRunIndex by rememberSaveable { mutableStateOf(0) }

    // ---- 保存事务的真实回执：后台错过 Finished 态也能正确离开盲步页并进入历史 ----
    var handledSaveSequence by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(saveReceipt, sessionState) {
        val receipt = saveReceipt ?: return@LaunchedEffect
        if (receipt.sequence <= handledSaveSequence) return@LaunchedEffect
        if (session.state.value !is SessionState.Idle) return@LaunchedEffect
        val saved = tripRepository.byId(receipt.tripId) != null
        // 「再走一个」可能在查库期间已启动新会话：此时不能把新盲步页切去历史。
        if (session.state.value !is SessionState.Idle) {
            handledSaveSequence = receipt.sequence
            return@LaunchedEffect
        }
        handledSaveSequence = receipt.sequence
        showBlindWalk = false
        if (saved) {
            nav.clear()
            nav.setTab("history")
            toastRes = CoreR.string.rec_saved
        }
    }
    // 丢弃或旧状态恢复为 Idle 时不能残留盲步空页；真正的 Active / Finished 由下方状态效果恢复。
    LaunchedEffect(sessionState) {
        if (sessionState is SessionState.Idle && showBlindWalk) showBlindWalk = false
    }
    // 服务自恢复采集中：给用户一次可读提示（F-REC / rec_warn_service）
    var serviceRecoverNotified by remember { mutableStateOf(false) }
    LaunchedEffect(sessionState) {
        val active = sessionState as? SessionState.Active
        if (active?.serviceRecovering == true && !serviceRecoverNotified) {
            serviceRecoverNotified = true
            toastRes = CoreR.string.rec_warn_service
        }
        if (active == null) serviceRecoverNotified = false
    }

    // ---- 崩溃恢复仲裁：服务已自恢复且正在采集时丢弃需二次确认（force=true）----
    var restorePrompt by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (session.state.value is SessionState.Idle && session.hasRecoverableSession()) {
            restorePrompt = true
        }
    }
    if (restorePrompt) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text(stringResource(CoreR.string.rec_restore_title)) },
            text = { Text(stringResource(CoreR.string.rec_restore_message)) },
            confirmButton = {
                TextButton(onClick = {
                    restorePrompt = false
                    scope.launch {
                        if (session.restoreFromSnapshot() && !RecordingService.startChecked(context)) {
                            toastRes = CoreR.string.rec_service_failed
                        }
                    }
                }) { Text(stringResource(CoreR.string.rec_restore_continue)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    val active = sessionState as? SessionState.Active
                    val recoveredAndCollecting =
                        session.wasRecoveredFromService() && active != null && active.isRecording
                    if (recoveredAndCollecting) {
                        confirmDiscard = true
                    } else {
                        restorePrompt = false
                        scope.launch { session.discardRecoverable() } // force=false
                    }
                }) { Text(stringResource(CoreR.string.rec_action_discard)) }
            },
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(CoreR.string.rec_restore_title)) },
            text = { Text(stringResource(CoreR.string.rec_warn_service)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    restorePrompt = false
                    scope.launch { session.discardRecoverable(force = true) }
                }) { Text(stringResource(CoreR.string.rec_action_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    // ---- 盲步辅助 ----
    suspend fun resolveBlindLocation(): LocationFix? = try {
        runCatching { locationProvider.start(1000) }
        withTimeoutOrNull(8_000) { locationProvider.fixes.first() }
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        null
    }

    fun startBlindWith(target: BlindTarget): Boolean {
        if (session.state.value !is SessionState.Idle) return false
        // ⚠ 第三轮审阅修复（N-DATA-06）：`start()` 现在会返回 false（终态门被占 /
        //   上一场还在收尾）⇒ 给用户提示，不静默吞掉这次点击。
        if (!session.start(name = "", plannedRouteId = null, blindContext = BlindContext.from(target))) {
            toastRes = CoreR.string.rec_start_busy
            return false
        }
        val started = session.state.value as? SessionState.Active
        if (started?.blindContext == null) return false
        showBlindWalk = true
        pendingServiceStart = true
        blindRunIndex += 1
        return true
    }

    /** 「再走一个」优先沿用本次对话框选择，settings 仅作兜底（F-BLIND-27） */
    suspend fun startAnotherBlindWalk(): Boolean {
        if (session.state.value !is SessionState.Idle) return false
        val fix = resolveBlindLocation() ?: return false
        val selection = blindViewModel.currentSelection.value
        val (range, mode) = if (selection != null) {
            selection.tier.rangeM to selection.mode
        } else {
            val settings = settingsRepository.settings.first()
            val tier = BlindDistanceTier.ofDistance(settings.blindDefaultDistanceM)
            val m = if (settings.blindDefaultMode == AppSettings.BLIND_MODE_BIKE) {
                BlindMoveMode.BIKE
            } else {
                BlindMoveMode.WALK
            }
            tier.rangeM to m
        }
        val seed = BlindTargetResolver.dailySeed(
            fix.lat,
            fix.lng,
            java.time.LocalDate.now().toEpochDay(),
            blindRunIndex,
        )
        return when (val r = blindGenerator.generate(fix.lat, fix.lng, range, mode, seed)) {
            is GhResult.Ok -> startBlindWith(r.value)
            is GhResult.Err -> {
                Timber.w("盲步目标生成失败：再走一个")
                false
            }
        }
    }

    // ---- F-PLAN-47：按计划去走（在 Root 层处理权限，因为发起页不在首页地图组合里）----
    fun locationGranted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    val recordStartPerms = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
        }.toTypedArray()
    }

    fun startRecordingWithPlan(routeId: String): Unit {
        if (session.state.value !is SessionState.Idle) return
        // ⚠ 第三轮审阅修复（N-DATA-06）：start() 失败（终态门被占 / 上一场还在收尾）⇒ 提示，不静默吞点击
        if (!session.start(name = "", plannedRouteId = routeId)) {
            toastRes = CoreR.string.rec_start_busy
            return
        }
        if (session.state.value !is SessionState.Active) return
        showBlindWalk = false
        nav.clear()
        pendingServiceStart = true
        toastRes = CoreR.string.plan_started
    }

    var pendingPlanStartId by remember { mutableStateOf<String?>(null) }
    val planStartPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        val id = pendingPlanStartId
        pendingPlanStartId = null
        if (id != null) {
            if (locationGranted()) startRecordingWithPlan(id)
            else toastRes = CoreR.string.rec_need_permission
        }
    }

    fun onStartWithPlan(routeId: String): Unit {
        if (locationGranted()) {
            startRecordingWithPlan(routeId)
        } else {
            pendingPlanStartId = routeId
            planStartPermLauncher.launch(recordStartPerms)
        }
    }

    // ---- 隐私同意门：同意前直接 return，绝不组合地图/定位 SDK ----
    if (agreed == null) {
        Box(modifier = modifier.fillMaxSize())
        return
    }
    if (agreed != true) {
        PrivacyGate(
            onAgree = {
                agreed = true
                nav.push(AppPage.PermGuide) // P-01：首次同意后展示权限引导
                com.gohiking.core.location.PrivacyConsent.markAgreed()
                scope.launch { settingsRepository.setPrivacyAgreed(true) }
            },
            onDecline = { (context as? Activity)?.finish() },
        )
        return
    }

    // 同意后：当前定位（fixes 是 hot SharedFlow，多订阅不会重启定位 SDK）
    val currentFix by locationProvider.fixes.collectAsStateWithLifecycle(initialValue = null)
    val currentLatLng = currentFix?.let { LatLng(it.lat, it.lng) }

    // ---- F-IO-23：同意后消费分享 Uri（一次性，冷/热启动统一走这里）----
    LaunchedEffect(agreed, sharedImportUris.size) {
        if (agreed == true && sharedImportUris.isNotEmpty()) {
            val uris = sharedImportUris.toList()
            onConsumeSharedUris()
            io.onSharedUris(uris)
        }
    }

    // ---- 返回分发：记录中退到后台，其余走显式子页栈 ----
    var lastBackPressAtMs by remember { mutableStateOf(0L) }
    fun goBack(): Unit {
        if (nav.pop()) return
        if (nav.currentTab != "map") {
            nav.setTab("map")
            return
        }
        // ⚠⚠ 审查修复：这是「再按一次退出」的**标准两段式**，此前实现是坏的：
        //   第一次按**直接 `moveTaskToBack(true)`**（立刻切到桌面），第二次的判据
        //   `now - lastBackPressAtMs < EXIT_CONFIRM_WINDOW_MS` 在语义上**不可达**
        //   （用户已经被切走、Activity 进入 stopped）⇒ `EXIT_CONFIRM_WINDOW_MS` 是死代码，
        //   而且**从来没有提示过用户**「再按一次退出」。
        // ⇒ 现在：第一次只**提示**（不离开前台），第二次（窗口内）才 finish。
        val now = System.currentTimeMillis()
        if (now - lastBackPressAtMs < EXIT_CONFIRM_WINDOW_MS) {
            (context as? Activity)?.finish()
        } else {
            lastBackPressAtMs = now
            // ⚠ 走本页既有的 toast 通道（`LaunchedEffect(toastRes)` 统一弹一次并清空），
            //   不要在这里再直接 `Toast.makeText` —— 那会弹两次。
            toastRes = CoreR.string.common_exit_confirm
        }
    }
    BackHandler {
        if (sessionState !is SessionState.Idle) {
            (context as? Activity)?.moveTaskToBack(true)
        } else {
            goBack()
        }
    }

    // 盲步会话（Active 与 Finished 草稿）都必须回到行走页，而不是普通记录页或空白页。
    LaunchedEffect(sessionState) {
        when (val current = sessionState) {
            is SessionState.Active -> showBlindWalk = current.blindContext != null
            is SessionState.Finished -> showBlindWalk = current.draft.blindWalk != null
            SessionState.Idle -> Unit
        }
    }

    // ---- 盲步入口对话框 ----
    if (showBlindDialog) {
        val blindSettings by settingsRepository.settings.collectAsStateWithLifecycle(AppSettings())
        BlindStartDialog(
            generator = blindGenerator,
            defaultDistanceM = blindSettings.blindDefaultDistanceM,
            defaultMode = if (blindSettings.blindDefaultMode == AppSettings.BLIND_MODE_BIKE) {
                BlindMoveMode.BIKE
            } else {
                BlindMoveMode.WALK
            },
            resolveCurrentLocation = { resolveBlindLocation() },
            seedIndex = blindRunIndex,
            onStart = { target ->
                showBlindDialog = false
                startBlindWith(target)
            },
            onDismiss = { showBlindDialog = false },
            onSelection = { blindViewModel.setSelection(it) },
        )
    }

    // ---- 页面装配：显式返回栈（子页 A → 子页 B → 逐级返回）----
    when {
        nav.current is AppPage.PermGuide -> PermissionGuideScreen(onDone = { nav.pop() })
        showBlindWalk -> BlindWalkScreen(
            session = session,
            viewModel = blindViewModel,
            plannedRouteDao = plannedRouteDao,
            onBack = { (context as? Activity)?.moveTaskToBack(true) },
            onFinished = { showBlindWalk = false },
            onStartAnother = { startAnotherBlindWalk() },
            onChangeTarget = {
                scope.launch {
                    if (!startAnotherBlindWalk()) showBlindWalk = false
                }
            },
            modifier = modifier,
        )
        sessionState !is SessionState.Idle -> RecordingScreen(
            session = session,
            tripRepository = tripRepository,
            plannedRouteDao = plannedRouteDao,
            onToggleAlerts = { enabled -> session.setAlertsEnabled(enabled) },
            modifier = modifier,
        )
        else -> when (val page = nav.current) {
            is AppPage.TripDetail -> TripDetailScreen(
                tripRepository = tripRepository,
                mediaRepository = mediaRepository,
                tripId = page.tripId,
                onBack = { nav.pop() },
                onDeleted = { nav.pop() },
                onExportTrip = { tripId, tripName -> io.onExportTrip(tripId, tripName) },
                onShareTrip = { tripId, name -> io.onShareTrip(tripId, name) },
                onExportGpx = { tripId, name -> io.onExportGpx(tripId, name) },
                blindWalkDao = blindWalkDao,
                plannedRouteDao = plannedRouteDao,
                settingsRepository = settingsRepository,
                modifier = modifier,
            )
            AppPage.Wizard -> PlanWizardScreen(
                routeDao = plannedRouteDao,
                routeClient = routeClient,
                searchClient = searchClient,
                locationProvider = locationProvider,
                elevationRepository = elevationRepository,
                onBack = { nav.pop() },
                onSaved = { nav.setTab("plan"); nav.pop() },
                modifier = modifier,
            )
            is AppPage.PlanDetail -> PlanDetailScreen(
                routeId = page.routeId,
                routeDao = plannedRouteDao,
                routeClient = routeClient,
                elevationRepository = elevationRepository,
                onBack = { nav.pop() },
                onStartWithPlan = { onStartWithPlan(it) },
                currentLatLng = currentLatLng,
                modifier = modifier,
            )
            AppPage.Plan -> PlanScreen(
                searchClient = searchClient,
                routeClient = routeClient,
                locationProvider = locationProvider,
                plannedRouteDao = plannedRouteDao,
                elevationRepository = elevationRepository,
                onBack = { nav.pop() },
                modifier = modifier,
            )
            AppPage.PhotoMap -> com.gohiking.feature.media.PhotoMapScreen(
                mediaRepository = mediaRepository,
                onBack = { nav.pop() },
                modifier = modifier,
            )
            AppPage.About -> AboutScreen(onBack = { nav.pop() }, modifier = modifier)
            AppPage.Settings -> SettingsScreen(
                settingsRepository = settingsRepository,
                hasBarometer = hasBarometer,
                onLanguageChanged = { lang ->
                    Toast.makeText(
                        context,
                        context.getString(CoreR.string.set_language_restart),
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (lang != AppSettings.LANGUAGE_SYSTEM) (context as? Activity)?.recreate()
                },
                ioActions = IoActions(
                    onExportAll = { io.onExportAll() },
                    onBackup = { io.onBackup() },
                    onImport = { io.onImport() },
                ),
                onExportDiagnostics = { io.onExportDiagnostics() },
                onBackupNow = { io.onBackup() },
                modifier = modifier,
            )
            null -> Box(modifier.fillMaxSize()) {
                when (nav.currentTab) {
                    "plan" -> PlanListScreen(
                        plannedRouteDao = plannedRouteDao,
                        onNewRoute = { nav.push(AppPage.Wizard) },
                        onOpenPlan = { nav.push(AppPage.PlanDetail(it)) },
                        onExportRoute = { routeId, routeName -> io.onExportRoute(routeId, routeName) },
                        onStartWithPlan = { onStartWithPlan(it) },
                        extraBottomPadding = TabBarHeight,
                        modifier = Modifier.fillMaxSize(),
                    )
                    "history" -> HistoryListScreen(
                        tripRepository = tripRepository,
                        onOpenTrip = { nav.push(AppPage.TripDetail(it)) },
                        onStartRecording = { nav.setTab("map") },
                        onBatchExport = { ids -> io.onBatchExport(ids) },
                        trackPointDao = trackPointDao,
                        extraBottomPadding = TabBarHeight,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // P-25 / F-WEAR-36：健康板块（第 5 个 Tab）；Repository 由 feature 内部 @EntryPoint 取，壳层不注入
                    "health" -> HealthScreen(
                        extraBottomPadding = TabBarHeight,
                        modifier = Modifier.fillMaxSize(),
                    )
                    "me" -> ProfileScreen(
                        settingsRepository = settingsRepository,
                        tripRepository = tripRepository,
                        onOpenSettings = { nav.push(AppPage.Settings) },
                        onOpenAbout = { nav.push(AppPage.About) },
                        onBackupNow = { io.onBackup() },
                        extraBottomPadding = TabBarHeight,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> MapVerifyScreen(
                        locationProvider = locationProvider,
                        plannedRouteDao = plannedRouteDao,
                        session = session,
                        bottomInset = TabBarHeight,
                        onOpenPlan = { nav.push(AppPage.Wizard) },
                        onOpenPhotoMap = { nav.push(AppPage.PhotoMap) },
                        onRequestServiceStart = { pendingServiceStart = true },
                        onOpenBlindWalk = { showBlindDialog = true },
                        onMapTypeChange = { type -> scope.launch { settingsRepository.setMapType(type) } },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                MainTabBar(
                    current = nav.currentTab,
                    onSelect = { nav.selectTab(it) },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            else -> Box(modifier.fillMaxSize()) // PermGuide（外层已处理）
        }
    }

    ioBundle.overlays()
}
