package com.gohiking.core.data.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import com.gohiking.core.common.coroutine.ApplicationScope
import com.gohiking.core.common.haptics.GhHaptics
import com.gohiking.core.database.GhDatabase
import com.gohiking.core.database.entity.MarkerEntity
import com.gohiking.core.database.entity.RecordingStateEntity
import com.gohiking.core.database.entity.TrackPointEntity
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.data.alert.AlertEngine
import com.gohiking.core.data.alert.AlertSample
import com.gohiking.core.data.arbitration.HealthArbitrationSession
import com.gohiking.core.data.arbitration.HealthStepSourceWire
import com.gohiking.core.wearable.arbitration.PhoneHealthSources
import com.gohiking.core.data.arbitration.arbitrationConfig
import com.gohiking.core.data.arbitration.deviceHealthSource
import com.gohiking.core.data.arbitration.toHealthSamples
import com.gohiking.core.data.alert.AlertSettings
import com.gohiking.core.data.alert.AlertSettingsProvider
import com.gohiking.core.data.alert.AlertVoice
import com.gohiking.core.data.alert.MarkerDraft
import com.gohiking.core.data.blind.BlindSample
import com.gohiking.core.data.blind.BlindSpokenMarks
import com.gohiking.core.data.blind.BlindVoice
import com.gohiking.core.data.blind.BlindVoiceEngine
import com.gohiking.core.data.blind.BlindVoiceSettings
import com.gohiking.core.data.blind.resolveSpokenMarks
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthResult
import com.gohiking.core.data.stats.CalorieCalculator
import com.gohiking.core.data.stats.TripStatsCalculator
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.location.LocationFix
import com.gohiking.core.location.LocationProvider
import com.gohiking.core.location.altitude.AltitudeFusion
import com.gohiking.core.location.altitude.AltitudeFuserFactory
import com.gohiking.core.location.altitude.RealAltitudeFuserFactory
import com.gohiking.core.location.altitude.ThresholdAccumulator
import com.gohiking.core.location.compass.CompassProvider
import com.gohiking.core.location.compass.CompassProviderFactory
import com.gohiking.core.location.device.DeviceStatus
import com.gohiking.core.location.geo.GeoMath
import com.gohiking.core.location.geo.RouteFollower
import com.gohiking.core.location.geo.RouteReading
import com.gohiking.core.location.sampler.TrackSampler
import com.gohiking.core.location.step.StepSource
import com.gohiking.core.location.step.StepSourceFactory
import com.gohiking.core.location.step.StepWire
import com.gohiking.core.model.LatLngValue
import com.gohiking.core.model.RouteTurn
import com.gohiking.core.wearable.arbitration.ArbitrationOutcome
import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.EffectiveArbitrationConfig
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceCandidate
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.dataSourceRefOf
import com.gohiking.core.wearable.arbitration.resolveArbitrationConfig
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.domain.HealthSample
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import timber.log.Timber

/**
 * 记录会话——记录过程中唯一可变状态源（DEV 冻结决策 12 / §6.1）。
 * Service 只管生命周期与通知；UI 只读 [state] / [samples]。
 *
 * 批量写入（PRD 6.3.7）：每 10 点 / 每 5 秒 flush；recording_state 每 10 秒持久化（F-REC-09）。
 * 暂停语义：anchor 保留（F-ALERT-16），segmentIndex 在 resume 时 +1，暂停期间停止定位。
 */
@Singleton
class RecordingSession @Inject constructor(
    // 公开：盲步页等外部页面要用它把定位流桥到地图「我的位置」图层
    val locationProvider: LocationProvider,
    private val db: GhDatabase,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val alertSettingsProvider: AlertSettingsProvider,
    private val settingsRepository: SettingsRepository,
    // 可穿戴健康设备（DEV §9.3 D-83）：记录期采集健康样本。
    // 只用契约接口（core/data/repository/HealthRepository.kt），不碰厂商驱动 ——
    // 连接的唯一主人在 core/data/impl/health/HealthRepositoryImpl。
    private val healthRepository: HealthRepository,
    // H-3/D10：海拔融合器有逐场状态 → 注入**工厂**，每场 start()/恢复时新建，绝不跨场继承
    private val altitudeFuserFactory: AltitudeFuserFactory = RealAltitudeFuserFactory,
    // 盲步 F-BLIND-06：设备朝向（罗盘）。不用 LocationFix.bearing —— 那是 GPS 航迹方向，
    // 站着不动时无意义，原地转身也不变，用它画箭头会给出错误指引。
    // 用**工厂**而非单例：旋转向量坐标重映射依赖当前屏幕旋转，且传感器监听只在盲步期间存活。
    // ⚠ 不给默认值：Dagger 对 Kotlin 默认参数与 @Provides 绑定的优先级并非本仓可依赖的行为，
    // 去掉默认值可强制走唯一的绑定来源（core/data/di/AppModule.kt#provideCompassProviderFactory）。
    private val compassProviderFactory: CompassProviderFactory,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _saveReceipt = MutableStateFlow<RecordingSaveReceipt?>(null)
    val saveReceipt: StateFlow<RecordingSaveReceipt?> = _saveReceipt.asStateFlow()
    private var saveReceiptSequence = 0L

    /**
     * N-26：「屏幕常亮」（F-REC-18，P0）此前是**死设置** —— 设置页能开关、能存、能随备份
     * 导出导入，但记录页无条件 `addFlags(FLAG_KEEP_SCREEN_ON)`，关掉它屏幕照样常亮，
     * 夜间长线徒步时白白耗电。这里把设置暴露给 UI（session 已持有 repository，无需改 DI）。
     */
    val keepScreenOn: StateFlow<Boolean> = settingsRepository.settings
        .map { it.recordKeepScreenOn }
        .stateIn(scope, SharingStarted.Eagerly, true)

    private val _samples = MutableSharedFlow<TrackSample>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val samples: SharedFlow<TrackSample> = _samples.asSharedFlow()

    private val _speakEvents = MutableSharedFlow<AlertVoice>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 提醒播报事件（M3-B TTS 消费；已按 voiceEnabled 裁剪，F-ALERT-06） */
    val speakEvents: SharedFlow<AlertVoice> = _speakEvents.asSharedFlow()

    // —— 盲步（F-BLIND-08）：语音播报事件 ——
    private val _blindSpeakEvents = MutableSharedFlow<BlindVoice>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 盲步播报事件（剩余距离节点 / 到达 / 方向）；由盲步行走页消费并播报 */
    val blindSpeakEvents: SharedFlow<BlindVoice> = _blindSpeakEvents.asSharedFlow()

    /** 罗盘订阅任务（仅盲步行走期间存在；离开即取消，避免陀螺仪后台空转耗电） */
    private var compassJob: Job? = null
    /** 当前场次的罗盘实例（工厂产出，结束即 close 释放传感器监听） */
    private var compassProvider: CompassProvider? = null
    /** 最新设备朝向（度，正北为 0）；null = 罗盘不可用 */
    @Volatile
    private var deviceHeadingDeg: Double? = null

    // 提醒引擎（DEV §4.9）：海拔打点累加器与统计累加器独立（冻结决策 5）
    private var alertEngine = AlertEngine(alertSettingsProvider.settings.value)

    init {
        // F-ALERT-03：设置即时生效（含记录过程中变更）。
        // 提醒指示位按「设置 masterEnabled AND 会话级开关」合并发布，避免设置流把
        // 记录页 setAlertsEnabled 的临时静默无条件覆盖回 masterEnabled（两处状态打架）。
        scope.launch {
            alertSettingsProvider.settings.collect { s ->
                alertEngine.onSettingsChanged(s)
                publishAlertsEnabled()
            }
        }
    }

    // —— 逐场可变状态（start() 时重建，绝不跨场继承）——
    /**
     * **会话代次**（审查修复）：每场记录 +1，用于挡住**迟到的旧写入**。
     *
     * ⚠ 「开始采集健康样本」在 `startHealthCollection()` 的协程里、且在 `settings.first()`
     *   这个**挂起点之后** ⇒ 用户「开始记录 → 立刻停止」时，`stop()` 先写
     *   `setRecordingActive(false)`，随后那个已越过挂起点的协程才写 `true`
     *   ⇒ 仓库侧此后一直认为「正在记录」⇒ 常态采集被**永久停写**。
     * ⇒ 代次让仓库侧能识别「这是上一场迟到的写入」并丢弃。
     */
    @Volatile
    private var sessionEpoch: Long = 0L
    private var tripId: String? = null
    private var plannedRouteId: String? = null
    private var planName: String? = null // F-PLAN-44：关联计划名（F-REC-08 未命名时采用）
    private var name: String = ""
    private var startedAtMs: Long = 0
    private var currentSegment: Int = 0
    private var lastPausedAtMs: Long? = null
    private var accumulatedPausedMs: Long = 0
    private var movingSecBySegment = mutableMapOf<Int, Long>() // 逐段运动秒数（DEV 决策 14 / §4.12）
    private var lastSampleTsMs: Long? = null
    private var maxSpeedMps: Double? = null

    // —— 盲步（F-BLIND-15）——
    /** 盲步上下文；null = 普通记录 */
    private var blindContext: BlindContext? = null
    /** 是否已到达揭晓 */
    private var revealed = false
    /** 盲步播报基准（剩余距离节点已播报的值；崩溃恢复需回灌） */
    private var blindSpokenMarks: BlindSpokenMarks = BlindSpokenMarks()

    /** 盲步路线跟随（有规划折线时非空；无折线 → 箭头退回指向目标点） */
    private var routeFollower: RouteFollower? = null
    /** 沿路线累计已走（盲步；quality 无关） */
    private var blindWalkedM: Double = 0.0

    /** 盲步播报引擎（纯逻辑，便于单测） */
    private val blindVoiceEngine = BlindVoiceEngine(BlindVoiceSettings(enabled = true))

    /** 盲步语音开关（跟随设置项，随设置变更即时生效；F-BLIND-09） */
    private val blindVoiceEnabled: StateFlow<Boolean> = settingsRepository.settings
        .map { it.blindVoiceEnabled }
        .stateIn(scope, SharingStarted.Eagerly, true)

    /** 省电定位模式（PRD 6.3.7）：开启时采样间隔 3000ms */
    private val powerSaveEnabled: StateFlow<Boolean> = settingsRepository.settings
        .map { it.recordLocationMode == "power_saving" }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * 打点震动开关（F-REC-35，设置项 `alert_vibrate`）。
     * 登顶 / 手动标记 / 提醒打点三处在 [addMarker] / [addAlertMarker] 内统一消费，
     * 不要求各调用点自己判断开关 —— 少一处漏判就少一个「关了还在震」的 bug。
     */
    private val vibrateEnabled: StateFlow<Boolean> = settingsRepository.settings
        .map { it.alertVibrateEnabled }
        .stateIn(scope, SharingStarted.Eagerly, true)

    /** F-REC-62：无气压计说明「只弹一次」的持久位（随备份迁移，见 SettingsBackupMapper） */
    private val barometerHintShown: StateFlow<Boolean> = settingsRepository.settings
        .map { it.barometerHintShown }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** F-REC-10：自动暂停开关（设置项 `record_auto_pause`）；此前该开关无任何读者 */
    private val autoPauseEnabled: StateFlow<Boolean> = settingsRepository.settings
        .map { it.recordAutoPause }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** F-REC-71：自研计步算法提示「只提示一次」的持久位 */
    private val stepWarnAccepted: StateFlow<Boolean> = settingsRepository.settings
        .map { it.stepAlgorithmWarnAccepted }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * 会话级提醒总开关（F-ALERT-04）：记录页 [setAlertsEnabled] 写入，
     * start() / 崩溃恢复时重置为 true（跟随设置 masterEnabled，逐场不继承临时静默）。
     * @Volatile：onSample 在采集协程读、UI 线程写。
     */
    @Volatile
    private var sessionAlertsSwitch: Boolean = true

    /**
     * 低电量信号（PRD 6.3.7）：会话内 startLocationCollection 自读 + UI 经 [setPowerSaving]
     * 传入，共用同一字段，由 RecordingRules.sampleIntervalMs 与「设置省电」OR 合并，
     * 避免「自读」与「外部入口」两处状态各算一套。运行时状态，不落 Room、不进快照。
     */
    @Volatile
    private var lowBattery: Boolean = false

    /**
     * 崩溃恢复竞态仲裁（F-REC-09）：Service 自恢复成功置 true。
     * Activity 的「继续 / 丢弃」对话框据此判断服务是否已在采集，避免误删正在记录的行程。
     */
    private val _recoveredByService = MutableStateFlow(false)
    val recoveredByService: StateFlow<Boolean> = _recoveredByService.asStateFlow()

    /** 等价的同步查询，供接线层非 Flow 场景使用 */
    fun wasRecoveredFromService(): Boolean = _recoveredByService.value

    private var sampler = TrackSampler()
    private var statAccumulator = ThresholdAccumulator(10.0) // 无气压计阈值 10m；有气压计 3m（§4.3.1）
    private var hasBarometer = false
    private var altitudeFuser: AltitudeFusion? = null
    private var stepSource: StepSource? = null
    private var currentSteps = -1
    private var pressureListener: android.hardware.SensorEventListener? = null
    private var stepsCollectJob: Job? = null

    private var lastAcceptedFix: com.gohiking.core.location.LocationFix? = null

    // ---- F-REC-10 自动暂停：最近 2 分钟的有效点窗口 + 自动暂停锚点 ----
    private val motionWindow = ArrayDeque<RecordingRules.MotionPoint>()
    /** true = 当前暂停是自动暂停触发的（恢复时可自动恢复；手动暂停不自动恢复） */
    @Volatile
    private var autoPaused: Boolean = false
    private var autoPauseAnchorLat: Double = 0.0
    private var autoPauseAnchorLng: Double = 0.0
    // N-04：只有 quality==0 的点才能作为下一个距离区间的起点。异常点（quality 1/2）
    // 会把基准置为无效，从而同时跳过「进入」与「离开」两段距离累加（详见 onSample）。
    // 默认 false：恢复/开局后第一个有效点只建立基准，不凭空累计一段距离。
    private var distanceBaseValid: Boolean = false
    private var seqInSegment: Int = 0
    private var pointCount: Int = 0
    private var distanceM: Double = 0.0
    private var maxAltitudeM: Double? = null
    private var minAltitudeM: Double? = null
    private val markers = mutableListOf<MarkerEntity>()
    // DateTimeFormatter 线程安全且不可变，无需 ThreadLocal（K2 起 SimpleDateFormat?.get() 可空告警）
    /** F-REC-10：自动暂停期间的定位探测间隔（ms；比正常 1 s 采样省电，又不至于恢复太慢） */
    private val autoPauseProbeMs = 5_000L

    private val dateTimeFormatter =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
    private var sequenceByType = mutableMapOf<String, Int>()

    private var buffer = mutableListOf<TrackPointEntity>()
    // N-17：buffer 被 collectJob（Dispatchers.Default）、tickJob、以及 pause()/stop()
    // 各自 launch 的 flush 协程并发访问，而 ArrayList 非线程安全。最坏情况是并发结构性
    // 修改抛异常，使 fixes.collect 静默终止——状态仍是 RECORDING、通知仍在跳，但此后
    // 一个点都不再落库，整场轨迹丢失且用户无感知。这里用对象锁而非 Mutex，因为
    // onSample 不是 suspend 函数，无法挂起等待。
    private val bufferLock = Any()
    private val flushMutex = Mutex()
    // markers 被 UI 线程（markSummit/dropMarker）与 Default 线程（addAlertMarker）并发写
    private val markersLock = Any()
    // stop / save / discard 共用同一把终态锁；start 以 tryLock 参与仲裁，
    // 防止旧草稿尚未保存或丢弃时被新会话覆盖。
    private val terminalGate = SessionTerminalGate()
    private var lastFlushAtMs: Long = 0
    private var lastStatePersistAtMs: Long = 0

    /**
     * 健康样本缓冲（可穿戴健康设备落到「运动记录」；DEV §9.3 D-83）。
     *
     * ⚠ **记录期不能直接落库**：`trip` 行在停止时才 insert，而 `health_sample` 的外键指向
     * `trip(id)`（CASCADE）⇒ 记录期写库必然 FOREIGN KEY constraint failed。
     * 所以记录期只进这个内存缓冲（⚠ 审查修复：STD-6-01 / SPC-6-01 —— 缓冲的职责是
     * **按窗口聚合**，产出的每一行都是**窗口行**，不再是「窗口列为 NULL 的原始行」），
     * 停止后随 trip 同事务批量落库。
     */
    @Volatile
    private var healthBuffer = HealthSampleBuffer()

    /**
     * **「运动套」的生效仲裁配置**（PRD `F-WEAR-41` ①：记录进行中用「运动」套）。
     *
     * ⚠ 审查修复：SPC-6-04 —— 记录期**必须**读设置里的「运动套」
     *   （策略 / 优先级 / 滞回 / 冻结 / 融合 / **输出颗粒度**）⇒ 否则用户改了设置也零效果。
     *
     * ⚠ **生效时机**：
     * - **开始记录时**用当时的生效配置初始化（仲裁规则 + 窗口颗粒度）；
     * - **记录进行中**用户改了设置 ⇒ 由下面的「变更监听」立即换规则 / 换颗粒度
     *   ⇒ **下一个落库窗口**即生效（⚠ **不重算历史**：已定稿的窗口行一律不动，
     *   PRD `F-WEAR-41` ④）。
     */
    private val sportArbitrationConfig: StateFlow<EffectiveArbitrationConfig> =
        settingsRepository.arbitrationConfig(GranularityScenario.SPORT)
            .stateIn(scope, SharingStarted.Eagerly, resolveArbitrationConfig(GranularityScenario.SPORT))

    /**
     * 健康采集协程（连接设备 + 订阅样本流）。
     *
     * 停止记录时取消 —— 但**缓冲保留**，由 save / discard 决定去留（D-83）。
     */
    private var healthJob: Job? = null

    // —— 数据仲裁（PRD F-WEAR-22 / §6.11.3）——
    //
    // 手机传感器链（气压计 / 计步器 / GPS）与可穿戴设备**可能同时报同一个量**
    // ⇒ 由仲裁模块**选出对外唯一的值**（必带来源），界面与落库都只消费这个出口。
    //
    // ⚠ **仲裁只选源、不重算**（D-37）：步数怎么计、海拔怎么融合、速度怎么算
    //   **仍由各自的既有链负责**，本会话只把它们的输出当「候选源」送进来。
    //
    // ⚠ **逐场重建**：上一场的冻结源（可累加量必须锁源）绝不能继承到下一场。
    //
    // ⚠ 审查修复：SPC-6-04 —— 规则**来自「运动套」设置**（`HealthArbitrationSession.withConfig`），
    //   不再是固定的缺省规则表 ⇒ 用户改的策略 / 优先级 / 滞回 / 冻结 / 融合**真正生效**。
    @Volatile
    private var arbitration = HealthArbitrationSession.withConfig(sportArbitrationConfig.value)

    /**
     * 「运动套」设置的**变更监听**（审查修复：SPC-6-04）。
     *
     * ⚠ 用户在记录**进行中**改了「运动套」⇒ **下一个落库窗口**即生效：
     * - **仲裁规则**换新（策略 / 优先级 / 滞回 / 冻结 / 融合）—— 不重建会话
     *   ⇒ 已有的仲裁状态（生效源 / 切源时刻 / 冻结源）**保留**（改设置不让曲线乱跳）；
     * - **输出颗粒度**换新 ⇒ 只对**新**窗口生效（⚠ **不重算历史**，PRD `F-WEAR-41` ④）。
     */
    init {
        scope.launch {
            sportArbitrationConfig.collect { config ->
                arbitration.applyRules(config.rules)
                healthBuffer.applySettings(config.toGranularitySettings())
            }
        }
    }

    /** 手机侧候选源（身份固定 ⇒ 每场建一次；显示名本地化 ⇒ 由文案资源给）。 */
    private var phoneBarometerSource: DataSourceRef? = null
    private var phoneStepSource: DataSourceRef? = null
    private var phoneGpsSource: DataSourceRef? = null

    /**
     * 手机侧的**海拔 / 爬升**候选源：有气压计 ⇒ 气压链；没有 ⇒ GPS。
     *
     * ⚠ 派生量**继承输入源**（PRD `F-WEAR-29`）：海拔 / 爬升不另立第二套口径。
     */
    private var phoneAltitudeSource: DataSourceRef? = null

    /**
     * 可累加量（步数）的**会话基准**：把源自己的累计值换算成「本场增量」。
     *
     * ⚠ 手机计步链本身就是**本场增量**（级①/②/③ 都以记录开始为基准）⇒ 基准 ≈ 0；
     *   而设备上报的通常是**累计值**（如「今日步数」）⇒ 必须扣掉会话起点的那个值，
     *   否则行程步数会把开机以来的步数全算进去（一个荒谬的数字）。
     */
    private val stepBaselines = mutableMapOf<String, Double>()

    /**
     * 手机计步链**参选步数仲裁**的时刻（epoch ms）；0 = 随时可参选。
     *
     * ⚠ **让位机制**（见 [STEP_SOURCE_GRACE_MS]）：可累加量一旦选源就锁定 ⇒
     *   设备连接期间手机链**先不参选**，给设备报步数的机会（缺省「设备 > 手机」）。
     */
    private var phoneStepEligibleAtMs = 0L

    /** 让位期间手机计步链的最新读数（窗口到了再提交给仲裁）。 */
    private var pendingPhoneSteps: Int? = null

    /** 设备样本是否落库（`wearSaveEnabled`；关 ⇒ 只参与行程统计，不进健康样本表）。 */
    private var healthPersistEnabled = true

    private var collectJob: Job? = null
    private var tickJob: Job? = null

    val droppedCount: Int get() = locationProvider.droppedCount

    /**
     * 实时定位流（1 Hz，会话 recording 时才有数据）。
     *
     * 盲步行走页用它把定位接到地图「我的位置」图层（蓝点）；会话未开始时流是空的，
     * 图层拿不到点属预期，不是故障。
     */
    val locationFixes: Flow<LocationFix> get() = locationProvider.fixes

    /**
     * 计步权限的真实状态（PRD v1.19 §4.5.3 / F-REC-70）。
     *
     * API 29+ 起 `ACTIVITY_RECOGNITION` 是运行时权限，**必须查真实授权状态**：
     * 此前这里写死 `hasPermission = true`，于是无权限时也会去注册计步传感器 ——
     * 系统不给数据不说，部分 ROM 还会直接抛 SecurityException 把「开始记录」带崩。
     * 无权限不是「没有步数」，而是降级到级③（加速度计自研算法，不需要该权限）。
     */
    private fun hasActivityRecognitionPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true // API 28 及以下：安装即授予
        }

    /** —— 开始记录（F-REC-01/02）—— */
    fun start(name: String, plannedRouteId: String?, blindContext: BlindContext? = null): Boolean {
        if (!terminalGate.tryStart()) return false
        try {
            return startLocked(name, plannedRouteId, blindContext)
        } finally {
            terminalGate.finishStart()
        }
    }

    private fun startLocked(name: String, plannedRouteId: String?, blindContext: BlindContext?): Boolean {
        // ⚠ 第三轮审阅修复（N-DATA-06）：`canStart` 失败时**返回 false**，让调用方能
        //   给用户「上一场还在收尾」的提示 —— 此前静默 return，用户点了「开始记录」没反应。
        if (!RecordingRules.canStart(_state.value)) return false
        // 气压计探测（DEV §4.4）：Sensor.TYPE_PRESSURE 定义在 Sensor 类上，
        // 通过 SensorManager.getDefaultSensor 判断气压计是否可用
        hasBarometer = context.getSystemService(SensorManager::class.java)
            ?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null

        tripId = UUID.randomUUID().toString()
        this.plannedRouteId = plannedRouteId
        this.planName = null
        this.name = name
        this.blindContext = blindContext
        this.revealed = false
        this.blindSpokenMarks = BlindSpokenMarks()
        // 盲步沿路线导航：有规划折线（≥2 点）才建跟随器；否则箭头与「已走」退回旧口径
        routeFollower = blindContext?.pathPoints?.takeIf { it.size >= 2 }?.let { RouteFollower(it) }
        blindWalkedM = 0.0
        startedAtMs = System.currentTimeMillis()
        currentSegment = 0
        lastPausedAtMs = null
        accumulatedPausedMs = 0
        movingSecBySegment = mutableMapOf()
        lastSampleTsMs = null
        maxSpeedMps = null
        seqInSegment = 0
        pointCount = 0
        distanceM = 0.0
        maxAltitudeM = null
        minAltitudeM = null
        synchronized(markersLock) { markers.clear() }
        sequenceByType.clear()
        buffer.clear()
        // 逐场重建健康样本缓冲（D-83）：上一场的样本在 save / discard 时已清空，这里兜底防串场
        // ⚠ 审查修复：SPC-6-04 —— 缓冲按**「运动套」的生效输出颗粒度**建（PRD F-WEAR-41 ①）
        healthBuffer = HealthSampleBuffer(sportArbitrationConfig.value.toGranularitySettings())
        healthJob?.cancel()
        healthJob = null
        // ⚠ 新一场 ⇒ 代次 +1（挡住上一场迟到未执行的 setRecordingActive(true)）
        sessionEpoch += 1L
        // ⚠⚠ 审查修复：`healthPersistEnabled` 必须**逐场重置**。
        //   原实现只在 `startHealthCollection()` 的协程里赋值，且那行位于
        //   `if (!wearCollectEnabled) return@launch` **之后** ⇒ 上一场是 true、本场关掉
        //   主开关（wearCollectEnabled）时，该字段仍为 true ⇒ 手机链的步数窗口照样
        //   写进 healthBuffer 并随行程落库 —— 与「主开关关闭 = 不连、不采、不存」相反。
        //   逐场先置 false（保守：默认不落库），由采集协程在真正需要时再打开。
        healthPersistEnabled = false
        // ⚠ 本场尚未开始采健康样本 ⇒ 仓库侧**不写常态行**（见 HealthRepository.setRecordingActive）
        healthRepository.setRecordingActive(sessionEpoch, false)
        lastFlushAtMs = System.currentTimeMillis()
        lastStatePersistAtMs = lastFlushAtMs
        sampler = TrackSampler()
        statAccumulator = ThresholdAccumulator(if (hasBarometer) 3.0 else 10.0)
        altitudeFuser = altitudeFuserFactory.create(hasBarometer)
        sessionAlertsSwitch = true // 逐场跟随设置 masterEnabled，不跨场继承记录页临时静默
        lowBattery = false // 逐场重建；startLocationCollection 自读 / UI 会刷新
        currentSteps = -1
        // 仲裁会话逐场重建（可累加量的冻结源绝不能跨场继承）
        // ⚠ 审查修复：SPC-6-04 —— 用**「运动套」**的生效规则建（策略 / 优先级 / 滞回 / 冻结 / 融合）
        arbitration = HealthArbitrationSession.withConfig(sportArbitrationConfig.value)
        stepBaselines.clear()
        pendingPhoneSteps = null
        phoneStepEligibleAtMs = 0L
        buildPhoneSources()
        stepSource = StepSourceFactory.create(context, hasActivityRecognitionPermission()).also { src ->
            stepsCollectJob?.cancel()
            stepsCollectJob = scope.launch {
                src.steps.collect { onPhoneSteps(it) }
            }
        }
        if (hasBarometer) registerPressureListener()

        alertEngine = AlertEngine(alertSettingsProvider.settings.value)
        // ⚠ 修复：start() 此前从未把状态从 Idle 切到 Active（UI 无法进入记录页，真机 P0；
        // M1/M2 仅编译/单测验证未真机回归，故未暴露）
        // L-05：且必须在启动采集**之前**置位。反过来的话，第一个定位点会在状态还是
        // Idle/Finished 时被处理：onSample 回写的 distanceM 会被随后的 Active(0.0) 覆盖，
        // 该点触发的提醒标记也会丢。
        _recoveredByService.value = false // 用户主动开新会话 → 清除恢复态
        _state.value = SessionState.Active(
            tripId = requireNotNull(tripId),
            name = name,
            plannedRouteId = plannedRouteId,
            startedAtMs = startedAtMs,
            currentSegment = 0,
            status = "RECORDING",
            distanceM = 0.0,
            ascentM = 0.0,
            descentM = 0.0,
            maxAltitudeM = null,
            minAltitudeM = null,
            accumulatedPausedMs = 0,
            pausedAtMs = null,
            pointCount = 0,
            alertsEnabled = effectiveAlertsActive(),
            markers = emptyList(),
            walkType = if (blindContext != null) "BLIND" else "NORMAL",
            blindContext = blindContext,
            remainingDistanceM = blindContext?.straightDistanceM ?: 0.0,
            routeAvailable = routeFollower != null,
        )
        startLocationCollection()
        startCompassIfBlind()
        startHealthCollection() // 可穿戴健康设备（D-83）：连设备 + 收样本（失败静默降级）
        Timber.i(
            "记录开始 id=%s hasBarometer=%s walkType=%s",
            tripId, hasBarometer, if (blindContext != null) "BLIND" else "NORMAL",
        )
        return true
    }

    /** —— 暂停（F-REC-04）：停止定位省电；anchor 与累加值保留 —— */
    fun pause() {
        val s = _state.value as? SessionState.Active ?: return
        if (!s.isRecording) return
        lastPausedAtMs = System.currentTimeMillis()
        lastSampleTsMs = null // 暂停后的时间差不计入任何段
        // N-04：暂停期间用户可能移动位置（甚至换了地方），恢复后的第一个点不能与暂停前的
        // 点连成一段距离。置为无效后，恢复后的首个有效点只建立基准。
        distanceBaseValid = false
        locationProvider.stop()
        tickJob?.cancel()
        altitudeFuser?.onSessionPause()
        stepSource?.pause()
        unregisterPressureListener()
        stopCompass() // 暂停期间不采方向（省电，且暂停时方向无意义）
        scope.launch { flushBuffer(force = true) }
        scope.launch { persistSessionState() }
        _state.value = s.copy(status = "PAUSED", pausedAtMs = lastPausedAtMs, autoPaused = false)
        Timber.d("记录暂停 segment=%d", currentSegment)
    }

    /** —— 继续（F-REC-05）：segmentIndex + 1，重新开始定位 —— */
    fun resume() {
        autoPaused = false // 用户手动继续（或自动恢复调用）都清掉自动暂停标记
        val s = _state.value as? SessionState.Active ?: return
        if (s.isRecording) return
        val paused = lastPausedAtMs
        if (paused != null) {
            accumulatedPausedMs += System.currentTimeMillis() - paused
            lastPausedAtMs = null
        }
        currentSegment += 1
        seqInSegment = 0
        lastSampleTsMs = null // 新 segment 从第一个点起算
        distanceBaseValid = false // 新段起点只建立基准，不跨段累加
        stepSource?.resume()
        if (hasBarometer) registerPressureListener()
        startLocationCollection()
        startCompassIfBlind()
        _state.value = s.copy(
            status = "RECORDING",
            pausedAtMs = null,
            accumulatedPausedMs = accumulatedPausedMs,
            currentSegment = currentSegment,
            autoPaused = false,
        )
        Timber.d("记录继续 segment=%d", currentSegment)
    }

    /** —— 登顶点标记（F-REC-30）—— */
    fun markSummit(note: String?) = addMarker("SUMMIT", note, extraJson = null)

    // ---- F-REC-62 / F-REC-64 / F-REC-71：记录页的三个「一次/按需」入口 ----

    /** F-REC-62：本机是否有气压计（start() 之后才是真实值；未开始时 false） */
    fun hasBarometerSensor(): Boolean = hasBarometer

    /** F-REC-62：无气压计说明是否已弹过（持久位，跨会话与换机备份都记住） */
    fun barometerHintShownOnce(): Boolean = barometerHintShown.value

    fun markBarometerHintShown() {
        scope.launch { runCatching { settingsRepository.setBarometerHintShown(true) } }
    }

    /** F-REC-71：自研计步算法（③）提示是否已被用户确认过 */
    fun stepWarnAcceptedOnce(): Boolean = stepWarnAccepted.value

    fun markStepWarnAccepted() {
        scope.launch { runCatching { settingsRepository.setStepAlgorithmWarnAccepted(true) } }
    }

    /**
     * F-REC-64 手动海拔校准：用户输入当前已知海拔，偏移作用于**全部后续读数**。
     *
     * 只改 [altitudeFuser] 的参考点，**不追溯修改**已累计的爬升/下降（否则同一条轨迹的
     * 爬升会随时间反复变化）。校准值同时落库，崩溃恢复后仍生效。
     */
    fun calibrateAltitude(knownAltitudeM: Double) {
        altitudeFuser?.calibrateTo(knownAltitudeM)
        scope.launch {
            runCatching { settingsRepository.setManualAltitudeCalibrationM(knownAltitudeM) }
        }
    }

    /** —— 手动打点（F-REC-40）—— */
    fun dropMarker(note: String) = addMarker("MANUAL", note, extraJson = null)

    /** —— 关联计划线路（F-PLAN-44）：记录中可关联/更换/取消；会话期元数据，崩溃不恢复（同 name，D-22）—— */
    fun associatePlan(routeId: String?, planName: String?) {
        val s = _state.value as? SessionState.Active ?: return
        this.plannedRouteId = routeId
        this.planName = planName
        _state.value = s.copy(plannedRouteId = routeId)
        Timber.i("关联计划 routeId=%s", routeId)
    }

    /**
     * 记录过程中切换提醒总开关（F-ALERT-04）：关闭时 AlertEngine 不打点、TTS 不播报。
     * **不影响**轨迹采集 / 距离 / 海拔 / 卡路里统计口径（门禁只包住 onSample 的提醒链）。
     * 会话级开关：逐场重置、不写设置、不进崩溃快照。
     */
    fun setAlertsEnabled(enabled: Boolean) {
        sessionAlertsSwitch = enabled
        publishAlertsEnabled()
        Timber.i("记录提醒总开关 enabled=%s effective=%s", enabled, effectiveAlertsActive())
    }

    /**
     * 记录过程中传入低电量信号（PRD 6.3.7）：UI 用 DeviceStatus.isLowBattery 结果调用，
     * 动态把定位采样间隔切到 3s 档。与「设置省电」OR 合并，任一为真即省电。
     * 不新增 Room 迁移/字段；会话内 startLocationCollection 也会自读一次作初值，两者共用同一字段。
     */
    fun setPowerSaving(enabled: Boolean) {
        if (lowBattery == enabled) return
        lowBattery = enabled
        val intervalMs = currentSampleIntervalMs()
        // 正在采集 → 立即重配采样间隔（SwitchingLocationProvider.start 支持「未 stop 再 start」）
        val s = _state.value as? SessionState.Active
        if (s != null && s.isRecording) {
            locationProvider.start(intervalMs = intervalMs)
        }
        Timber.i("省电/低电量信号 enabled=%s intervalMs=%d", enabled, intervalMs)
    }

    /** 当前采样间隔：设置省电 OR 低电量（纯判定下沉到 RecordingRules） */
    private fun currentSampleIntervalMs(): Long =
        RecordingRules.sampleIntervalMs(lowBattery, powerSaveEnabled.value)

    /** 提醒是否激活：设置 masterEnabled AND 会话级开关 */
    private fun effectiveAlertsActive(): Boolean =
        RecordingRules.alertsActive(
            alertSettingsProvider.settings.value.masterEnabled,
            sessionAlertsSwitch,
        )

    /** 把合并后的提醒开关写回 Active 状态（s.copy 发布路径，供 UI 指示） */
    private fun publishAlertsEnabled() {
        val s = _state.value as? SessionState.Active ?: return
        val effective = effectiveAlertsActive()
        if (s.alertsEnabled != effective) {
            _state.value = s.copy(alertsEnabled = effective)
        }
    }

    /** —— 停止（F-REC-06/07）：产出 TripDraft；save 落库 / discard 丢弃 —— */
    suspend fun stop(): TripDraft? = terminalGate.runTerminal {
        val s = _state.value as? SessionState.Active ?: return@runTerminal null
        // ⚠ 第三轮审阅修复（N-DATA-02）：用户**已明确停止** ⇒ 快照标 `STOP_REQUESTED`。
        //   此前 stop() 到 save() 之间进程被杀 ⇒ 快照仍是 RECORDING ⇒ 服务自恢复把
        //   用户停止过的会话**重新拉起**（未保存草稿也丢）。标记后恢复侧只认 RECORDING/PAUSED。
        //   ⚠ 窗口内被杀 ⇒ 本场行程丢失（点已分批落库、无 trip 行）—— 与「保存中途被杀」
        //     同级；宁可丢一场，也不复活用户已停止的会话。
        try {
            withContext(Dispatchers.IO) {
                db.recordingStateDao().get()?.let { snap ->
                    db.recordingStateDao().save(snap.copy(status = "STOP_REQUESTED"))
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Timber.w(t, "写停止标记失败（仍按可恢复对待）")
        }
        if (s.isRecording) {
            locationProvider.stop()
            tickJob?.cancel()
            flushBuffer(force = true)
        } else {
            accumulatedPausedMs += lastPausedAtMs?.let { System.currentTimeMillis() - it } ?: 0
        }
        flushBuffer(force = true) // 暂停态停止也要把缓冲点落库（卡路里计算依赖全部点）
        val now = System.currentTimeMillis()
        val totalDurationSec = ((now - startedAtMs) / 1000).coerceAtLeast(0)
        // 运动时长：优先用逐段累计（DEV 决策 14）。暂停必然新建 segment、崩溃空窗不属于
        // 任何段，二者都不会被计入运动；无逐段数据时退化为「总时长 − 暂停」。
        val movingDurationSec = if (movingSecBySegment.isEmpty()) {
            (totalDurationSec - accumulatedPausedMs / 1000).coerceAtLeast(0)
        } else {
            movingSecBySegment.values.sum()
        }
        // 盲步上下文取局部快照：blindContext 是可变属性，不能 smart cast
        val blind = blindContext
        // 盲步：页面「已走」用的是沿路线前进量；当整段定位都是 quality=1 时 distanceM 会是 0，
        // 这里取两者较大值，保证页面数字与落库/历史一致（且不会夸大：沿路线前进量是保守下界）。
        val distance = if (blind != null) maxOf(distanceM, blindWalkedM) else distanceM
        // 卡路里与最高速度：保存时算一次落库（DEV §4.12「汇总统计要落库」）。
        // H-02：体重此前写死 65kg，F-SET-06 的输入项完全不生效 —— 改为读设置。
        val allPoints = withContext(Dispatchers.IO) { db.trackPointDao().allOf(s.tripId) }
        val bodyWeightKg = settingsRepository.settings.first().bodyWeightKg
        val kcal = CalorieCalculator.estimate(allPoints, bodyWeightKg = bodyWeightKg)
        val maxSpd = maxSpeedMps
        // F-HIS-33/34：分母用运动时长（不含暂停）；distance < 50m → null（导出写 null）
        val avgSpeedMps = if (distance >= 50 && movingDurationSec > 0) distance / movingDurationSec else null
        val avgPaceSecPerKm = TripStatsCalculator.avgPaceSecPerKm(distance, movingDurationSec)
        // F-REC-08：未命名（空）→ 关联计划线路取计划名，否则日期 + 时间命名（F-PLAN-44）
        // 盲步（F-BLIND-16）：用「盲步 · <地点名>」，未揭晓则「盲步 · 未揭晓」
        val autoName = if (blind != null) {
            blind.targetLabel?.takeIf { it.isNotBlank() }
                ?.let { context.getString(com.gohiking.core.resources.R.string.blind_trip_name, it) }
                ?: context.getString(com.gohiking.core.resources.R.string.blind_trip_name_unrevealed)
        } else {
            planName ?: dateTimeFormatter.format(
                java.time.Instant.ofEpochMilli(startedAtMs).atZone(java.time.ZoneId.systemDefault())
            )
        }
        val trip = TripEntity(
            id = s.tripId,
            name = s.name.ifBlank { autoName },
            note = null,
            plannedRouteId = plannedRouteId,
            startTime = startedAtMs,
            endTime = now,
            durationSec = totalDurationSec,
            movingDurationSec = movingDurationSec,
            pausedDurationSec = (totalDurationSec - movingDurationSec).coerceAtLeast(0),
            distanceM = distance,
            totalAscentM = statAccumulator.ascent,
            totalDescentM = statAccumulator.descent,
            maxAltitudeM = maxAltitudeM,
            minAltitudeM = minAltitudeM,
            avgSpeedMps = avgSpeedMps,
            avgPaceSecPerKm = avgPaceSecPerKm,
            maxSpeedMps = maxSpd,
            steps = currentSteps,
            // ⚠ 步数来源 = **仲裁选中的那个源**（设备赢 ⇒ "WEARABLE"；手机赢 ⇒ 手机链自己的级别）
            stepSource = effectiveStepSourceWire(),
            caloriesKcal = kcal,
            altitudeSource = altitudeFuser?.source?.name ?: "GPS_ONLY",
            hasBarometer = hasBarometer,
            status = "FINISHED",
            createdAt = now,
            walkType = if (blind != null) "BLIND" else "NORMAL",
        )
        // 盲步信息（F-BLIND-16）：与 trip 同事务落库
        val blindEntity = blind?.let { bc ->
            com.gohiking.core.database.entity.BlindWalkEntity(
                tripId = s.tripId,
                targetLat = bc.targetLat,
                targetLng = bc.targetLng,
                targetLabel = bc.targetLabel,
                targetKind = bc.targetKind,
                startLat = bc.startLat,
                startLng = bc.startLng,
                plannedDistM = bc.straightDistanceM,
                plannedPathM = bc.pathDistanceM,
                seed = bc.seed,
                mode = bc.mode,
                createdAt = startedAtMs,
                revealedAt = if (revealed) now else null,
            )
        }
        val finalMarkers = synchronized(markersLock) { markers.toList() }
        val draft = TripDraft(
            trip = trip,
            markers = finalMarkers,
            droppedCount = droppedCount,
            pointCount = pointCount,
            blindWalk = blindEntity,
        )
        collectJob?.cancel()
        collectJob = null
        tickJob?.cancel()
        tickJob = null
        // 健康采集停掉，但**缓冲保留** —— 由 save / discard 决定去留（D-83）
        healthJob?.cancel()
        healthJob = null
        // ⚠ **记录期结束 ⇒ 仓库侧恢复常态落库**（PRD F-WEAR-35「采到就存」）
        //   ⚠ 缓冲里的样本仍会随行程落库 ⇒ 与常态行**不重复**（本场采集期间仓库侧没写过常态行）
        //   ⚠ 带 epoch：本场协程里可能还有一个**迟到未执行**的 `true`（挂起点之后才跑）
        //     ⇒ 仓库侧按代次丢弃它，不会把常态采集永久停写（审查修复）
        healthRepository.setRecordingActive(sessionEpoch, false)
        stepsCollectJob?.cancel()
        stepsCollectJob = null
        releaseStepSource()
        unregisterPressureListener()
        stopCompass()
        tripId = null
        routeFollower = null
        blindWalkedM = 0.0
        _recoveredByService.value = false // 会话结束 → 清除恢复态
        _state.value = SessionState.Finished(draft)
        Timber.i("记录停止 distance=%.1fm points=%d markers=%d", distance, pointCount, finalMarkers.size)
        return@runTerminal draft
    }

    /** 保存：一个大事务 insert trip → insert markers → insert blind_walk → insert health_sample → delete recording_state（DEV §3.4） */
    suspend fun save(draft: TripDraft): Boolean = terminalGate.runTerminal {
        if (!RecordingRules.isCurrentFinishedDraft(_state.value, draft)) {
            Timber.w("忽略过期草稿保存 tripId=%s", draft.trip.id)
            return@runTerminal false
        }
        withContext(Dispatchers.IO) {
            // ⚠⚠ 第三轮审阅修复（N-DATA-01）：**实体转换在事务之外**做。
            //   转换在事务内进行时，事务回滚会把「已取走」的窗口行留在缓冲外，
            //   用户点「重试」时 healthJob 已取消、不会再有新样本 ⇒ 缓冲为空 ⇒ 整场健康数据静默丢弃。
            //   ⇒ 先取走（drain）并实体化，再开事务；失败时把实体**回灌**缓冲（见 catch）。
            val healthEntities = healthBuffer.toEntities(draft.trip.id)
            try {
                db.withTransaction {
                    db.tripDao().insert(draft.trip)
                    if (draft.markers.isNotEmpty()) db.markerDao().insertAll(draft.markers)
                    // 盲步信息与 trip 同事务：半截数据（trip 有、blind_walk 无）会让揭晓页拿不到目标
                    draft.blindWalk?.let { db.blindWalkDao().insert(it) }
                    // 健康样本与 trip 同事务（D-83）：
                    // ⚠ **必须排在 insert(trip) 之后** —— health_sample 的外键指向 trip(id)，
                    // 行程行还没落库就插样本会被外键拒绝（FOREIGN KEY constraint failed）。
                    // ⚠ 审查修复：STD-6-01 / SPC-6-01 —— 缓冲产出的是**窗口行**（窗口五列齐全），
                    //   **原始行不再落库**（PRD F-WEAR-42）。
                    // ⚠ 审查修复：SPC-6-02 —— 批量**原子**写入（`insertWindowRowsIfAbsent`：
                    //   同一窗口第二次来时照样命中 ⇒ 不重复落；且**只认窗口行** ⇒ 老原始行不挡路）。
                    //   整个批次在**同一个事务**里 ⇒ 中途失败不留半截数据。
                    if (healthEntities.isNotEmpty()) {
                        val inserted = db.healthSampleDao().insertWindowRowsIfAbsent(healthEntities)
                        // ⚠ **诊断日志**：被唯一键挡下的行 = 同一窗口已存在（正常：重连重拉）
                        if (inserted.any { it < 0L }) {
                            Timber.i(
                                "健康样本窗口行已存在（跳过）：本轮=%d 行 落库=%d 行",
                                healthEntities.size,
                                inserted.count { it >= 0L },
                            )
                        }
                    }
                    db.recordingStateDao().clear()
                }
                // ⚠ 事务**提交后**才清缓冲；失败路径已在 catch 里把取走的窗口行**回灌**回来
                //   ⇒ 重试保存不会丢健康数据（N-DATA-01）。
                healthBuffer.clear()
                _state.value = SessionState.Idle
                _saveReceipt.value = RecordingSaveReceipt(++saveReceiptSequence, draft.trip.id)
                true
            } catch (t: Throwable) {
                // ⚠ 事务回滚 ⇒ 健康实体**没有**落库 ⇒ 把取走的窗口行**回灌**缓冲。
                //   不回灌的话：重试时缓冲为空、healthJob 已取消 ⇒ 整场健康数据静默丢弃。
                if (healthEntities.isNotEmpty()) healthBuffer.restoreWindows(healthEntities)
                if (t is CancellationException) throw t
                Timber.e(t, "保存失败 tripId=%s", draft.trip.id)
                false
            }
        }
    }

    /** 丢弃：清掉已分批落库的轨迹点与状态快照 */
    suspend fun discard(draft: TripDraft): Boolean = terminalGate.runTerminal {
        if (!RecordingRules.isCurrentFinishedDraft(_state.value, draft)) {
            Timber.w("忽略过期草稿丢弃 tripId=%s", draft.trip.id)
            return@runTerminal false
        }
        try {
            withContext(Dispatchers.IO) {
                db.trackPointDao().deleteOf(draft.trip.id)
                // N-30：标记已即时落库，丢弃行程时必须一起删，否则留下无主标记
                db.markerDao().deleteOf(draft.trip.id)
                db.recordingStateDao().clear()
            }
            // 健康样本只在内存缓冲里（记录期没落库），丢弃即清空（D-83）
            healthBuffer.clear()
            releaseStepSource()
            _state.value = SessionState.Idle
            true
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Timber.e(t, "丢弃失败 tripId=%s", draft.trip.id)
            false
        }
    }

    /** 检测未结束记录（崩溃恢复 F-REC-09）：App 启动时调用 */
    suspend fun hasRecoverableSession(): Boolean = db.recordingStateDao().get() != null

    /** 恢复（F-REC-09）：rebind 同一 tripId，新建 segment；绝不把恢复点与中断点连线 */
    suspend fun restoreFromSnapshot(): Boolean {
        if (_state.value !is SessionState.Idle) return false
        val snap = db.recordingStateDao().get() ?: return false
        // ⚠ 第三轮审阅修复（N-DATA-02）：用户已明确停止（快照 `STOP_REQUESTED`）⇒ **不复活**。
        //   `recording_state.status` 此前从不被读 —— 停止弹窗（Finished 态）打开后、save()
        //   提交前进程被杀 ⇒ 快照仍是 RECORDING ⇒ 服务自恢复把用户停止过的会话重新拉起。
        if (snap.status != "RECORDING" && snap.status != "PAUSED") {
            Timber.i("快照 status=%s（用户已停止）⇒ 不恢复，丢弃该快照", snap.status)
            db.recordingStateDao().clear()
            return false
        }
        alertEngine = AlertEngine(alertSettingsProvider.settings.value)
        // recording_state 无 name / plannedRouteId 列（不新增 Room 迁移）→ 按当前 tripId 从 trip 表读；
        // 崩溃时 trip 尚未落库属常态，查不到就用安全默认值，绝不因此拒绝恢复。
        val tripMeta = try {
            withContext(Dispatchers.IO) { db.tripDao().byId(snap.tripId) }
        } catch (t: Throwable) {
            Timber.w(t, "恢复记录名/关联计划失败，按空值继续")
            null
        }
        tripId = snap.tripId
        name = tripMeta?.name ?: ""
        plannedRouteId = tripMeta?.plannedRouteId
        planName = null
        startedAtMs = snap.startedAt
        currentSegment = snap.currentSegment + 1 // 恢复即新建 segment（DEV §3.1.1：绝不把恢复点与中断点连线）
        seqInSegment = 0
        accumulatedPausedMs = snap.accumulatedPausedMs +
            (snap.lastPausedAt?.let { System.currentTimeMillis() - it } ?: 0) // 崩溃时若在暂停，先结算
        lastPausedAtMs = null
        hasBarometer = snap.hasBarometer
        movingSecBySegment = parseMovingSecBySegment(snap.movingSecBySegmentJson) // 崩溃恢复必须读回（§4.12）
        lastSampleTsMs = null
        distanceM = snap.distanceM
        // ⚠⚠ 审查修复（v13）：汇总极值从快照读回，**不再一律清零**。
        //   原实现把 maxSpeedMps / pointCount / maxAltitudeM / minAltitudeM 全清空，
        //   而 distanceM 是全程值 ⇒ 落库后出现「最高海拔 < 平均海拔」这类自相矛盾的数据。
        // ⚠ 老快照（v12 及以前）没有这些列 ⇒ 值为 null / -1 ⇒ 走下面的**反算**兜底，
        //   而不是冒充 0（0 m 海拔 / 0 个点都是假数据）。
        maxAltitudeM = snap.maxAltitudeM
        minAltitudeM = snap.minAltitudeM
        maxSpeedMps = snap.maxSpeedMps
        pointCount = snap.pointCount
        buffer.clear()
        // N-30：读回崩溃前已打下的标记（此前这里只 clear，标记全丢）。
        // 轨迹点/统计都能从快照恢复，唯独标记是「只增不快照」的数据，必须回库取。
        val restoredMarkers = try {
            withContext(Dispatchers.IO) { db.markerDao().allOf(snap.tripId) }
        } catch (t: Throwable) {
            Timber.e(t, "恢复标记失败，本次继续记录但历史标记丢失")
            emptyList()
        }
        synchronized(markersLock) {
            markers.clear()
            markers.addAll(restoredMarkers)
        }
        sequenceByType.clear()
        restoredMarkers.forEach { m ->
            sequenceByType[m.type] = maxOf(sequenceByType[m.type] ?: 0, m.sequence)
        }
        sampler = TrackSampler()
        sampler.reset() // 恢复点与中断点不连线 → 位移基准重建
        statAccumulator = ThresholdAccumulator(if (snap.hasBarometer) 3.0 else 10.0)
        sessionAlertsSwitch = true // 崩溃恢复：提醒开关跟随设置（运行时态，不进快照）
        lowBattery = false // 崩溃恢复：运行时态，startLocationCollection 自读 / UI 会刷新
        statAccumulator.restore(snap.statAnchorM, snap.ascentAccumM, snap.descentAccumM)
        alertEngine.restore(
            lastDistanceM = snap.lastDistanceMarkM,
            lastAscentM = snap.lastAscentMarkM,
            lastDescentM = snap.lastDescentMarkM,
            elevationAnchor = snap.markAnchorM,
        )
        altitudeFuser = altitudeFuserFactory.create(snap.hasBarometer)
            .also { it.restoreRef(snap.altitudeRefM, snap.pressureRefHpa) }
        // 盲步崩溃恢复（盲步 F-BLIND-17）：目标点不变、播报基准不重复播（A-10）。
        // 解析失败按「普通记录」处理 —— 宁可丢掉盲步上下文，也不能让会话恢复失败。
        val restoredBlind = snap.blindContextJson?.let { raw ->
            runCatching { Json.decodeFromString(BlindContext.serializer(), raw) }.getOrNull()
        }
        blindContext = restoredBlind
        val restoredBlindMarks = snap.blindSpokenMarksJson?.let { raw ->
            runCatching { Json.decodeFromString(BlindSpokenMarks.serializer(), raw) }.getOrNull()
        } ?: BlindSpokenMarks()
        blindSpokenMarks = restoredBlindMarks
        // 揭晓态从持久化快照读回（marks.revealed / spokenArrived），不再硬编码 false
        revealed = RecordingRules.revealedFromMarks(restoredBlindMarks)
        // 盲步沿路线导航（崩溃恢复）：折线随 BlindContext 一起恢复。
        // 沿路线「已走」不归零：快照无该列 → 按 pathPoints + 已存轨迹点重算；重算不出才给 0。
        routeFollower = restoredBlind?.pathPoints?.takeIf { it.size >= 2 }?.let { RouteFollower(it) }
        val restoredWalkedM = if (restoredBlind != null && routeFollower != null) {
            val storedPoints = try {
                withContext(Dispatchers.IO) {
                    db.trackPointDao().allOf(snap.tripId).map { LatLngValue(it.latitude, it.longitude) }
                }
            } catch (t: Throwable) {
                Timber.w(t, "恢复沿路线已走量：读取轨迹点失败，按 0 继续")
                emptyList()
            }
            // 预喂恢复后的跟随器，使其内部累计与重算值对齐 —— 否则首个新定位点会把已走量清零
            storedPoints.forEach { routeFollower?.update(it) }
            RecordingRules.recomputeWalkedAlongRouteM(restoredBlind.pathPoints, storedPoints) ?: 0.0
        } else {
            0.0
        }
        blindWalkedM = restoredWalkedM
        currentSteps = -1
        // ⚠⚠ 审查修复（v13）：**老快照兜底** —— 从 v12 及更早的快照恢复时，
        //   汇总极值四列不存在（null / -1）⇒ 用**已落库的轨迹点反算**。
        //   点就在库里（记录期分批落库），能算准；比「从 0 重算」如实得多。
        //   ⚠ 反算不出（无点 / 读库失败）⇒ 保持 null / -1（**未知**），绝不冒充 0。
        if (snap.pointCount < 0 || snap.maxAltitudeM == null || snap.maxSpeedMps == null) {
            restoreAggregatesFromStoredPoints(snap.tripId)
        }
        // 崩溃恢复 = 新的一场 ⇒ 仲裁会话与基准都重建（不继承上一场的冻结源）
        // ⚠ 审查修复：SPC-6-04 —— 同样按**「运动套」**的生效规则建
        arbitration = HealthArbitrationSession.withConfig(sportArbitrationConfig.value)
        // 崩溃恢复的缓冲是空的（进程被杀 ⇒ 内存缓冲全丢）⇒ 按「运动套」颗粒度重建一份
        healthBuffer = HealthSampleBuffer(sportArbitrationConfig.value.toGranularitySettings())
        // ⚠ 审查修复：逐场重置落库开关（理由见 start()）；恢复后由采集协程按设置再打开。
        healthPersistEnabled = false
        // ⚠ 恢复 = 新的一场 ⇒ 代次 +1（与 start() 同一口径）
        sessionEpoch += 1L
        stepBaselines.clear()
        pendingPhoneSteps = null
        phoneStepEligibleAtMs = 0L
        buildPhoneSources()
        stepSource = StepSourceFactory.create(context, hasActivityRecognitionPermission()).also { src ->
            stepsCollectJob?.cancel()
            stepsCollectJob = scope.launch { src.steps.collect { onPhoneSteps(it) } }
        }
        // L-05：与 start() 同理，先置位 Active 再启动采集
        _state.value = SessionState.Active(
            tripId = snap.tripId,
            name = name,
            plannedRouteId = plannedRouteId,
            startedAtMs = snap.startedAt,
            currentSegment = snap.currentSegment + 1, // 新建 segment
            status = "RECORDING",
            distanceM = snap.distanceM,
            ascentM = snap.ascentAccumM,
            descentM = snap.descentAccumM,
            maxAltitudeM = null,
            minAltitudeM = null,
            // L-04：原本写 snap.accumulatedPausedMs，但上面已把「崩溃时正处于暂停」的那段
            // 时长结算进内部字段。状态里沿用快照值会让 UI 算出的运动时长凭空多出这段暂停。
            accumulatedPausedMs = accumulatedPausedMs,
            pausedAtMs = null,
            pointCount = 0,
            alertsEnabled = effectiveAlertsActive(),
            markers = restoredMarkers, // N-30
            // 盲步崩溃恢复（盲步 F-BLIND-17）：恢复后仍是盲步记录，类型与上下文都要延续
            walkType = if (restoredBlind != null) "BLIND" else "NORMAL",
            blindContext = restoredBlind,
            remainingDistanceM = restoredBlind?.straightDistanceM ?: 0.0,
            routeAvailable = routeFollower != null,
            revealed = revealed,
            walkedAlongRouteM = restoredWalkedM,
            serviceRecovering = true, // 本次会话由 Service 自恢复启动
        )
        _recoveredByService.value = true // 恢复竞态仲裁：服务已自恢复
        startLocationCollection()
        startCompassIfBlind()
        // 崩溃恢复**也继续采**健康数据（D-83）：崩溃前的缓冲在内存里，进程被杀即全丢、**恢复不了**
        // （不假装能恢复）；但恢复后继续采，至少能得到**恢复之后那一段**——
        // 完全不采的话，用户明明又走了一小时却一点数据都没有，比半截曲线更糟。
        // ⚠ 已知代价：曲线只覆盖恢复后的那一段（x 轴是时间轴，用户看得出它从恢复时刻开始）。
        startHealthCollection()
        Timber.w(
            "崩溃恢复 tripId=%s segment=%d markers=%d blind=%s",
            snap.tripId, snap.currentSegment + 1, restoredMarkers.size, restoredBlind != null,
        )
        return true
    }

    // —— 内部 ——

    /**
     * 盲步到达判定（盲步 F-BLIND-10）。
     *
     * 阈值规则：基础半径 20 m；**定位精度比阈值还小时收紧到实际精度**。
     * 精度差（> 20 m）时**不放大**阈值 —— 放大只会导致还没到就揭晓，
     * 且揭晓地点与实际位置严重不符。收紧是唯一安全的选择。
     */
    private fun isBlindArrived(remainingM: Double, accuracyM: Float): Boolean {
        val threshold = if (accuracyM < BLIND_ARRIVE_MIN_RADIUS_M) {
            accuracyM.toDouble()
        } else {
            BLIND_ARRIVE_RADIUS_M
        }
        return remainingM <= threshold
    }

    /** 盲步播报与到达事件派发（盲步 F-BLIND-08） */
    private fun emitBlindVoice(
        remainingM: Double,
        straightRemainingM: Double,
        absoluteBearingDeg: Double,
        fix: com.gohiking.core.location.LocationFix,
        s: SessionState.Active,
    ) {
        val relative = s.relativeBearingDeg
        val voiceOn = blindVoiceEnabled.value
        val result = blindVoiceEngine.onSample(
            BlindSample(
                // 播报用**沿路线剩余**（导航语义：前方 30 米右转后再走 200 米）
                remainingDistanceM = remainingM,
                relativeBearingDeg = relative,
                timestampMs = fix.timestampMs,
            ),
            blindSpokenMarks,
        )
        if (voiceOn) {
            result.events.forEach { _blindSpeakEvents.tryEmit(it) }
        }
        // F-BLIND-09 修正：只在「语音开启且真正产生播报」时推进基准。
        // 关闭语音期间节点不被悄悄消耗，重新打开后仍能补播 200m / 50m 节点。
        blindSpokenMarks = resolveSpokenMarks(voiceOn, blindSpokenMarks, result)

        // 到达：判定一次就锁定（revealed 粘滞），避免定位抖动反复触发。
        // 判定用**直线剩余**（设计文档 §5.3.4：到点即揭晓，不要求走完整条规划路线）。
        if (!revealed && isBlindArrived(straightRemainingM, fix.accuracyM)) {
            revealed = true
            // 揭晓是客观状态：无论语音开关都写进 marks，供崩溃恢复读回（F-REC-09）。
            blindSpokenMarks = blindSpokenMarks.copy(revealed = true)
            val arrived = blindVoiceEngine.onArrived(blindContext?.targetLabel, blindSpokenMarks)
            if (voiceOn) {
                arrived.events.forEach { _blindSpeakEvents.tryEmit(it) }
            }
            blindSpokenMarks = resolveSpokenMarks(voiceOn, blindSpokenMarks, arrived)
            val cur = _state.value as? SessionState.Active
            if (cur != null) _state.value = cur.copy(revealed = true)
            Timber.i("盲步到达 revealed=true remaining=%.1fm", straightRemainingM)
        }
    }

    /**
     * 盲步才订阅罗盘（盲步 F-BLIND-06）。
     *
     * **只在盲步行走时注册**：陀螺仪一直转，普通记录期间挂着纯属浪费电。
     * 暂停时也停 —— 暂停期间定位已停，方向提示没有意义。
     */
    private fun startCompassIfBlind() {
        stopCompass()
        if (blindContext == null) return
        val provider = try {
            compassProviderFactory.create()
        } catch (t: Throwable) {
            Timber.w(t, "罗盘创建失败，降级为绝对方位角")
            null
        }
        if (provider == null || !provider.available) {
            deviceHeadingDeg = null
            provider?.close()
            setCompassAvailable(false)
            return
        }
        compassProvider = provider
        setCompassAvailable(true)
        compassJob = scope.launch {
            try {
                provider.headingDeg.collect { heading ->
                    deviceHeadingDeg = heading
                    // 罗盘变化时刷新相对角（相对角 = 目标方位角 − 设备朝向）
                    val s = _state.value as? SessionState.Active ?: return@collect
                    val relative = if (heading == null) {
                        null
                    } else {
                        GeoMath.normalizeBearingDeg(s.absoluteBearingDeg - heading)
                    }
                    _state.value = s.copy(relativeBearingDeg = relative)
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Timber.w(t, "罗盘订阅失败，降级为绝对方位角")
                setCompassAvailable(false)
            }
        }
    }

    /** 把罗盘可用性写回状态（UI 据此决定「相对箭头」还是「绝对方位角 + 文字」） */
    private fun setCompassAvailable(available: Boolean) {
        val cur = _state.value as? SessionState.Active ?: return
        if (cur.compassAvailable == available) return
        _state.value = cur.copy(compassAvailable = available)
    }

    private fun stopCompass() {
        compassJob?.cancel()
        compassJob = null
        deviceHeadingDeg = null
        // 释放传感器监听：陀螺仪空转耗电严重，离开盲步必须注销
        compassProvider?.close()
        compassProvider = null
    }

    // —— 数据仲裁接线（PRD F-WEAR-22 / §6.11.3）——

    /**
     * 建手机侧候选源（**身份**固定，显示名本地化）。
     *
     * ⚠ `channel` 必须带上：手机的**五条链**（气压计 / 计步器 / GPS / 融合海拔 / 气压爬升）
     *   是**五个不同的源** ⇒ `DataSourceId.wire` 的第四段不同 ⇒ 落库后按来源分组统计不会混算。
     */
    private fun buildPhoneSources() {
        phoneBarometerSource = PhoneHealthSources.barometer(
            context.getString(com.gohiking.core.resources.R.string.wear_source_phone_barometer),
        )
        phoneStepSource = PhoneHealthSources.stepCounter(
            context.getString(com.gohiking.core.resources.R.string.wear_source_phone_step_counter),
        )
        phoneGpsSource = PhoneHealthSources.gps(
            context.getString(com.gohiking.core.resources.R.string.wear_source_phone_gps),
        )
        // 派生量**继承输入源**（PRD F-WEAR-29）：有气压计 ⇒ 气压链；没有 ⇒ GPS
        phoneAltitudeSource = if (hasBarometer) phoneBarometerSource else phoneGpsSource
    }

    /**
     * 手机计步链 → **候选源**（步数）。
     *
     * ⚠ **不重算**：公式仍在 `StepSourcePlan` / `StepSource` 里（四级降级），这里只把它的输出
     *   当成「手机侧候选」送进仲裁（D-37）。
     * ⚠ `-1` = 该链**不可用**（**不是「0 步」**）⇒ 提交空值候选 ⇒ 仲裁输出空（绝不 0 冒充）。
     * ⚠ **让位**：设备会话期间手机链先不参选（[STEP_SOURCE_GRACE_MS]）⇒ 缺省「设备 > 手机」。
     */
    private fun onPhoneSteps(steps: Int) {
        val now = System.currentTimeMillis()
        if (now < phoneStepEligibleAtMs) {
            pendingPhoneSteps = steps // 先记着，窗口到了再提交
            return
        }
        submitPhoneSteps(steps, now)
    }

    /** 手机计步链 → 候选源（真正提交给仲裁）。 */
    private fun submitPhoneSteps(steps: Int, now: Long) {
        val source = phoneStepSource ?: return
        val value = steps.takeIf { it >= 0 }?.toDouble()
        val outcome = arbitration.submit(
            metric = MetricClass.STEPS,
            candidate = SourceCandidate(
                source = source,
                value = value,
                measuredAtMs = null, // 手机链没有设备时钟 ⇒ 落库时间戳用手机接收时间
                receivedAtMs = now,
            ),
            nowMs = now,
        )
        applyArbitrated(MetricClass.STEPS, outcome)
        // 手机链自己说「不可用」（级④ / 设备重启回退）⇒ 步数不可信 ⇒ 行程步数置「不可用」。
        // ⚠ 只在**手机是生效源**时这么做：设备赢了的话，手机链的状态与行程步数无关。
        if (value == null && outcome.values.firstOrNull()?.source?.id == source.id) {
            currentSteps = -1
        }
    }

    /** 提交一个**手机侧候选**并应用仲裁结果。 */
    private fun submitPhone(
        metric: MetricClass,
        source: DataSourceRef,
        value: Double?,
        measuredAtMs: Long? = null,
        receivedAtMs: Long = System.currentTimeMillis(),
    ) {
        val outcome = arbitration.submit(
            metric = metric,
            candidate = SourceCandidate(
                source = source,
                value = value,
                measuredAtMs = measuredAtMs,
                receivedAtMs = receivedAtMs,
            ),
            nowMs = receivedAtMs,
        )
        applyArbitrated(metric, outcome)
    }

    /**
     * 设备样本 → **候选源** → 仲裁 → 缓冲 / 行程统计。
     *
     * ⚠ **能力门槛**：设备只声明它**声称能报**的能力 ⇒ 映射不到数据类的样本直接丢弃
     *   （`UNKNOWN` / 未来能力不猜、不硬塞给某个数据类）。
     */
    private fun onDeviceSample(sample: HealthSample) {
        val metric = sample.capability.toMetricClass() ?: return
        val source = resolveDeviceSource(sample, metric) ?: return
        val outcome = arbitration.submitDeviceSample(sample, source, sample.receivedAtMs) ?: return
        applyArbitrated(metric, outcome)
    }

    /**
     * 设备候选源的身份。
     *
     * ⚠ **优先用样本自带的 wire 串**（`HealthSample.sourceId`）⇒ 保证「落库的来源」与
     *   「仲裁的来源」是**同一个**（`toSampleSource()` 拼出来的串与它逐字相同 ⇒ 不会拆成多组）。
     * ⚠ 解析不出来（老驱动还没写来源）⇒ 回退到**设备登记**信息构造（**绝不编一个假来源**）。
     */
    private fun resolveDeviceSource(sample: HealthSample, metric: MetricClass): DataSourceRef? {
        dataSourceRefOf(sample.sourceId, sample.sourceName)?.let { return it }
        val bound = healthRepository.boundDevice.value ?: return null
        return deviceHealthSource(
            vendorId = bound.vendorId,
            deviceId = bound.deviceId,
            displayName = bound.displayName,
            metric = metric,
        )
    }

    /**
     * 仲裁结果 → **健康样本窗口缓冲** + **行程统计**。
     *
     * - **样本**：仲裁选中的值（带 `sourceId` / `sourceName`）⇒ 落库后能按来源分组统计（PRD F-WEAR-25）；
     * - **行程步数**：**同一个值**（一份口径，D-37）⇒ 不会出现「样本是设备的、行程是手机的」两个步数。
     *
     * ⚠ 值不可用（`null`）⇒ **不产出样本**（绝不写 0 冒充）。
     * ⚠ 审查修复：STD-6-01 / SPC-6-01 —— 这里的样本**只作聚合输入**
     *   （缓冲按窗口聚合成**窗口行**才落库；PRD F-WEAR-42「原始样本只作仲裁输入、不落库」）。
     */
    private fun applyArbitrated(metric: MetricClass, outcome: ArbitrationOutcome) {
        val isSteps = metric == MetricClass.STEPS
        if (healthPersistEnabled) {
            outcome.toHealthSamples { source, value ->
                // 步数：设备报的是**累计值** ⇒ 换算成**本场增量**（与行程统计同一个值 ⇒ 一份口径）
                if (isSteps) sessionRelativeSteps(source, value) else value
            }.forEach { s ->
                healthBuffer.offer(
                    capability = s.capability,
                    value = s.value,
                    measuredAtMs = s.measuredAtMs,
                    receivedAtMs = s.receivedAtMs,
                    sourceId = s.sourceId,
                    sourceName = s.sourceName,
                )
            }
        }
        if (isSteps) {
            val arbitrated = outcome.values.firstOrNull { it.value != null }
            val source = arbitrated?.source
            val raw = arbitrated?.value
            if (raw != null && source != null) {
                currentSteps = sessionRelativeSteps(source, raw).toInt()
            }
        }
    }

    /**
     * 可累加量（步数）的**会话增量**：扣掉本源在本场开始时的基准。
     *
     * ⚠ **手机计步链本身已是本场增量**（级①/②/③ 都以记录开始为基准 —— 既有链的契约）⇒ 原样用；
     *   **设备上报的是累计值**（如「今日步数」）⇒ 必须扣掉会话起点的那个值，
     *   否则行程步数会把开机以来的步数全算进去（一个荒谬的数字）。
     *
     * ⚠⚠ **审查修复：计数器回退 ≠ 负增量**。
     *   原实现直接 `raw - base`，于是设备侧累计值**变小**时（设备重启 / 换手 / 跨天清零 /
     *   **记录期内重连**导致驱动内部累计归零 —— 重连会新建 `HuaweiSession`，其
     *   `stepCumulative` 从 0 重来）会算出**负数** ⇒ `trip.steps` 倒退、
     *   `health_sample` 落进负值窗口行 ⇒ `AVG(value)` 被污染。
     *
     * ⇒ 现在：`raw >= base` ⇒ 正常差值；`raw < base` ⇒ 视为**计数器重置**，
     *   **把基准重设到当前值**（本段增量为 0，下一段从新基准算起），并记一条日志。
     *   与 `SensorCounterStepSource` 的 `regressed` 是同一口径（设备重启不累加，不编数据）。
     */
    private fun sessionRelativeSteps(source: DataSourceRef, raw: Double): Double {
        if (source.kind == SourceKind.PHONE_SENSOR) return raw
        val key = source.id.wire
        val base = stepBaselines.getOrPut(key) { raw }
        if (raw < base) {
            // 计数器重置：不产出负增量，只把基准对齐到新值（`getOrPut` 已写入 = 本段 0 增量）
            Timber.w(
                "步数源计数器回退（source=%s raw=%.0f base=%.0f）⇒ 视为重置，本段增量按 0 计",
                key,
                raw,
                base,
            )
            stepBaselines[key] = raw
            return 0.0
        }
        return raw - base
    }

    /**
     * 行程的**步数来源** wire 值。
     *
     * ⚠ 仲裁选中了**设备**的步数 ⇒ 写 `WEARABLE`（**不是**手机计步链的级别 —— 那会谎报来源）；
     *   手机赢了 ⇒ 照旧写手机链自己的级别（SENSOR_COUNTER / SENSOR_DETECTOR / ACCEL_ALGORITHM / UNAVAILABLE）。
     */
    private fun effectiveStepSourceWire(): String {
        val source = arbitration.activeSource(MetricClass.STEPS)
        return if (source != null && source.kind == SourceKind.WEARABLE) {
            HealthStepSourceWire.WEARABLE
        } else {
            stepSource?.wire ?: StepWire.UNAVAILABLE
        }
    }

    /**
     * 记录期健康采集（可穿戴健康设备落到「运动记录」；DEV §9.3 D-83 / WEARABLE §8.3）。
     *
     * 两个开关是**两个维度**（D-82），不是同一个：
     * - `wearCollectEnabled`（主开关）：连不连设备、采不采 ⇒ 关 ⇒ **不连、不采**；
     * - `wearSaveEnabled`（从属开关）：采到的数据写不写进行程 ⇒ 关 ⇒ **不落库**，
     *   但**采集与选源照旧**（设备步数仍要参与行程步数的仲裁，否则会出现第三个口径）。
     *
     * ⚠ 连接失败**静默降级**：健康设备是加分项，绝不能因此打断记录
     * （徒步中连不上戒指是常态，用户仍要能记轨迹）。
     * ⚠ 连接是 suspend ⇒ 整段安排在协程里：[start] 不是 suspend 函数，且锁内不做挂起调用。
     * ⚠ **先订阅样本流再连接**：`HealthRepository.samples` 是无 replay 的 SharedFlow，
     * 先连后订阅会丢掉刚连上时的前几条样本。
     */
    private fun startHealthCollection() {
        healthJob?.cancel()
        healthJob = scope.launch {
            val settings = settingsRepository.settings.first()
            if (!settings.wearCollectEnabled) {
                Timber.i("健康采集关闭（wearCollectEnabled=false），不连设备")
                // 没有设备 ⇒ 手机计步链随时参选（不必让位）
                phoneStepEligibleAtMs = 0L
                return@launch
            }
            // ⚠ **设备可能在报步数** ⇒ 手机计步链先让位（可累加量一旦选源就锁定 ⇒ 先到者赢）
            phoneStepEligibleAtMs = Long.MAX_VALUE
            // ⚠ **本场开始采健康样本** ⇒ 仓库侧**不写常态行**
            //   （本场样本由本类的缓冲随行程落库 ⇒ 双写会重复计数）
            healthRepository.setRecordingActive(sessionEpoch, true)
            // 设备样本 → 候选源 → 仲裁 → 缓冲（落库开关）/ 行程统计。
            // ⚠ **不直接落库**：记录期还没有 trip 行，外键会拒绝（FOREIGN KEY constraint failed）。
            healthPersistEnabled = settings.wearSaveEnabled
            launch {
                healthRepository.samples.collect { sample -> onDeviceSample(sample) }
            }
            // ⚠ 不用 `boundDevice.value` 预判「有没有绑定」：它是异步填充的 StateFlow，
            // 冷启动紧接着开始记录时可能还没发出 ⇒ 整段行程静默不采（正是本轮要消灭的那类沉默失败）。
            // `connectBound()` 自己会判「没绑定」并返回明确的 `NOT_PAIRED` 原因。
            val result = try {
                healthRepository.connectBound()
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Timber.w(t, "健康设备连接异常，本次记录不采健康数据")
                null
            }
            if (result is HealthResult.Failure) {
                // 静默降级：不打断记录（健康设备只是加分项，不是记录的前提）
                Timber.w("健康设备连接失败 reason=%s，本次记录不采健康数据", result.reason)
                // 没有设备 ⇒ 手机计步链立即参选（不必再等宽限期）
                phoneStepEligibleAtMs = 0L
            } else {
                // 连上了 ⇒ 给设备一个「先报步数」的机会（宽限期过后手机链参选）
                phoneStepEligibleAtMs = System.currentTimeMillis() + STEP_SOURCE_GRACE_MS
            }
        }
    }

    /** 气压采样 → AltitudeFuser（仅 hasBarometer 时注册；暂停期间注销） */
    private fun registerPressureListener() {
        if (pressureListener != null) return
        val sm = context.getSystemService(SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(event: android.hardware.SensorEvent) {
                val hpa = event.values.firstOrNull()?.toDouble() ?: return
                altitudeFuser?.onPressure(hpa)
                // 气压 → 候选源（**只选源、不重算**：读数就是传感器给的，公式在海拔链里）
                phoneBarometerSource?.let { submitPhone(MetricClass.PRESSURE, it, hpa) }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        pressureListener = listener
    }

    private fun unregisterPressureListener() {
        val listener = pressureListener ?: return
        context.getSystemService(SensorManager::class.java)?.unregisterListener(listener)
        pressureListener = null
    }

    /** H-04：注销计步传感器监听，停止记录 / 恢复前都必须调用，避免后台持续采样耗电 */
    private fun releaseStepSource() {
        stepSource?.close()
        stepSource = null
        currentSteps = -1
    }

    /** C-02（F-REC-09 前半）：丢弃快照里已分批落库的轨迹点 */
    suspend fun discardRecoverable(force: Boolean = false) {
        val snap = db.recordingStateDao().get() ?: return
        val active = _state.value as? SessionState.Active
        val isCollecting = active != null && active.isRecording
        // 恢复竞态护栏：服务已自恢复且正在采集时，默认拒绝丢弃（需接线层显式 force = true）。
        if (!RecordingRules.discardGuardAllows(_recoveredByService.value, isCollecting, force)) {
            Timber.w("服务已自恢复且正在采集，拒绝丢弃（需 force=true）；tripId=%s", snap.tripId)
            return
        }
        db.withTransaction {
            db.trackPointDao().deleteOf(snap.tripId)
            db.recordingStateDao().clear()
        }
        _recoveredByService.value = false
        Timber.i("丢弃可恢复快照 tripId=%s force=%s", snap.tripId, force)
    }

    private fun startLocationCollection() {
        // PRD 6.3.7：采样间隔可配置（低电量或省电设置 → 3000ms，否则 1000ms）。
        // 低电量读一次设备状态（runCatching 兜底），失败按非低电量处理，绝不编造。
        // 与 UI 经 setPowerSaving 传入的信号共用同一字段：OR 合并在 sampleIntervalMs 内完成，
        // 避免「会话自读」与「外部入口」两处状态各算一套互相打架。
        lowBattery = try {
            DeviceStatus.snapshot(context, lastAcceptedFix?.timestampMs).isLowBattery
        } catch (t: Throwable) {
            false
        }
        locationProvider.start(intervalMs = currentSampleIntervalMs())
        val id = requireNotNull(tripId)
        collectJob?.cancel()
        collectJob = scope.launch {
            locationProvider.fixes.collect { fix ->
                // N-17：单点处理异常绝不能让整条采集链静默终止——否则状态仍是 RECORDING、
                // 通知仍在跳、UI 仍显示记录中，但此后一个点都不再落库，整场轨迹丢失且
                // 用户完全无感知。这里吞掉单点异常并记日志，保证后续点继续采集。
                try {
                    val sample = sampler.accept(fix) ?: return@collect
                    onSample(id, fix, sample)
                } catch (t: Throwable) {
                    Timber.e(t, "onSample 异常，跳过该定位点")
                }
            }
        }
        tickJob?.cancel()
        tickJob = scope.launch {
            while (true) {
                delay(1_000)
                val now = System.currentTimeMillis()
                // 让位窗口到了 ⇒ 把手机计步链的读数补交给仲裁（设备没报步数时由手机接管）
                if (now >= phoneStepEligibleAtMs) {
                    val pending = pendingPhoneSteps
                    if (pending != null) {
                        pendingPhoneSteps = null
                        submitPhoneSteps(pending, now)
                    }
                }
                if (now - lastFlushAtMs >= 5_000) flushBuffer(force = true) // 每 5 秒（PRD 6.3.7）
                if (now - lastStatePersistAtMs >= 10_000) persistSessionState() // 每 10 秒（F-REC-09）
                bumpStateTick()
            }
        }
    }

    private fun onSample(id: String, fix: com.gohiking.core.location.LocationFix, sample: TrackSampler.Sample) {
        // N-04：文档承诺「quality=1/2 不参与距离统计」，但原实现无条件 `lastAcceptedFix = fix`，
        // 使异常点成为下一段的位移基准——排除只在「进入异常点那一段」生效，离开的那一段
        // 照旧累加（实测单次 300m 跳变可让距离虚增约 600m，且跳变点还成为后续位移门基准）。
        // 这里让只有 quality==0 的点更新基准；异常点把基准置为无效，使「进入」与「离开」
        // 两段都不累加，也不会把跨越异常区间的直线距离误算成实际路程。
        // F-REC-10：自动暂停期间**故意保留低频定位**（否则永远不知道用户什么时候开始走），
        // 但定位点只用于「是否已经移动」判定，绝不参与任何统计——距离、轨迹、海拔、提醒一律跳过。
        if (autoPaused && (_state.value as? SessionState.Active)?.isRecording != true) {
            if (sample.quality == 0 &&
                RecordingRules.shouldAutoResume(autoPauseAnchorLat, autoPauseAnchorLng, fix.lat, fix.lng)
            ) {
                autoPaused = false
                resume()
            }
            return
        }
        // 兜底：暂停态（手动或自动）下来的点一律不计（暂停期间走过的路不算数，PRD 6.3）
        if ((_state.value as? SessionState.Active)?.isRecording != true) return
        // 当前速度：相邻有效点位移 / 时间；算不出 → null（绝不编造）
        var currentSpeed: Double? = null
        if (sample.quality == 0) {
            val last = lastAcceptedFix
            if (distanceBaseValid && last != null) {
                val segDist = GeoMath.distanceMeters(last.lat, last.lng, fix.lat, fix.lng)
                distanceM += segDist
                currentSpeed = RecordingRules.currentSpeedMps(segDist, fix.timestampMs - last.timestampMs)
            }
            lastAcceptedFix = fix
            distanceBaseValid = true
        } else {
            distanceBaseValid = false
        }
        // F-REC-10 自动暂停：只用有效点判定（纯逻辑在 RecordingRules，可 JVM 单测）
        if (sample.quality == 0) maybeAutoPause(fix.lat, fix.lng, fix.timestampMs)
        // 逐段运动时长（DEV 决策 14）：段内相邻点时间差累加。lastSampleTsMs 在暂停/继续/
        // 恢复时清空，跨段间隙与崩溃空窗都不会被误计为运动时长。
        val prevTs = lastSampleTsMs
        if (prevTs != null && fix.timestampMs > prevTs) {
            movingSecBySegment[currentSegment] =
                (movingSecBySegment[currentSegment] ?: 0L) + (fix.timestampMs - prevTs) / 1000
        }
        lastSampleTsMs = fix.timestampMs
        // 最高速度：仅统计有效点（与 PRD 6.5.2 的 quality==0 口径一致）
        if (sample.quality == 0) {
            val sp = sample.fix.speedMps.toDouble()
            // ⚠ 审查修复：STD-4-01 —— `maxSpeedMps` 是 `var` ⇒ 不能 smart cast ⇒ 先取局部值
            val knownMaxSpeed = maxSpeedMps
            if (knownMaxSpeed == null || sp > knownMaxSpeed) maxSpeedMps = sp
        }
        // 海拔融合（DEV §4.3）：每个 fix 都喂给 fuser（精度门控/稳定确认由 fuser 内部处理）
        altitudeFuser?.onGpsFix(fix.altitudeM, fix.verticalAccuracyM?.toDouble(), fix.mslAltitudeM)
        // 爬升统计：低精度点不参与（PRD 6.3.7）；海拔用滤波后的融合值
        val altitude = if (sample.quality == 0) altitudeFuser?.current() else null
        if (altitude != null) {
            statAccumulator.accept(altitude)
            // ⚠ 审查修复：STD-4-01 —— 同上：`var` 属性不能 smart cast ⇒ 取局部值再比
            val knownMaxAltitude = maxAltitudeM
            if (knownMaxAltitude == null || altitude > knownMaxAltitude) maxAltitudeM = altitude
            val knownMinAltitude = minAltitudeM
            if (knownMinAltitude == null || altitude < knownMinAltitude) minAltitudeM = altitude
            // 海拔 / 爬升 → 候选源（派生量**继承输入源**，不另立第二套口径；PRD F-WEAR-29）
            phoneAltitudeSource?.let { src ->
                submitPhone(MetricClass.ALTITUDE, src, altitude, receivedAtMs = fix.timestampMs)
                submitPhone(MetricClass.ASCENT, src, statAccumulator.ascent, receivedAtMs = fix.timestampMs)
            }
        }
        // 提醒引擎（DEV §4.9）：仅有效点参与；打点 + 播报（voiceEnabled 裁剪，F-ALERT-06）。
        // F-ALERT-04 总开关：关闭时连 onSample 都不调用（不打点、不播报）；
        // 上面的距离/海拔统计与下面的 TrackPointEntity 轨迹落点完全不受影响。
        if (sample.quality == 0 && effectiveAlertsActive()) {
            alertEngine.onSample(
                AlertSample(
                    distanceM = distanceM,
                    altitudeM = altitude,
                    latitude = fix.lat,
                    longitude = fix.lng,
                    timestampMs = fix.timestampMs,
                ),
            ).forEach { event ->
                addAlertMarker(event.marker)
                if (alertSettingsProvider.settings.value.voiceEnabled) {
                    _speakEvents.tryEmit(event.voice)
                }
            }
        }
        val point = TrackPointEntity(
            tripId = id,
            segmentIndex = currentSegment,
            seq = seqInSegment,
            timestamp = fix.timestampMs,
            latitude = fix.lat,
            longitude = fix.lng,
            altitude = fix.altitudeM,
            accuracy = fix.accuracyM.toDouble(),
            speedMps = sample.fix.speedMps.toDouble(),
            bearing = fix.bearing.toDouble(),
            quality = sample.quality,
            distanceM = distanceM,
        )
        // N-17：与 flushBuffer 的 toList()/clear() 互斥（见 bufferLock 注释）
        synchronized(bufferLock) { buffer += point }
        seqInSegment += 1
        pointCount += 1
        val s = _state.value as? SessionState.Active
        if (s != null) {
            // —— 盲步：沿路线的剩余距离 / 引导方位 / 已走（F-BLIND-05/06 增补）——
            // 与轨迹点同源（同一个 fix），保证「通知栏 / 行走页 / 揭晓页」三处数值永远一致。
            val blind = blindContext
            // 沿路线的读数（有折线时）；与 quality 无关 —— 户外整段 quality=1 时页面也必须能动
            val reading: RouteReading? =
                if (blind != null) routeFollower?.update(LatLngValue(fix.lat, fix.lng)) else null
            // 「还剩」优先用沿路线剩余（导航口径），无折线退回直线距离
            val remaining = when {
                reading != null -> reading.remainingM
                blind != null -> GeoMath.distanceMeters(fix.lat, fix.lng, blind.targetLat, blind.targetLng)
                else -> s.remainingDistanceM
            }
            // 到达判定仍按**直线距离**（设计文档 §5.3.4：到点即揭晓，不要求走完整条规划路线）
            val straightRemaining = if (blind != null) {
                GeoMath.distanceMeters(fix.lat, fix.lng, blind.targetLat, blind.targetLng)
            } else {
                s.remainingDistanceM
            }
            // 箭头指向路线前方引导点（无折线时退回目标点）
            val absoluteBearing = when {
                reading != null -> reading.lookaheadBearingDeg
                blind != null -> GeoMath.bearingDeg(fix.lat, fix.lng, blind.targetLat, blind.targetLng)
                else -> s.absoluteBearingDeg
            }
            if (reading != null) blindWalkedM = reading.alongRouteM
            // 罗盘可用时同步刷新相对角，避免箭头只随罗盘节拍更新而滞后
            val relative = deviceHeadingDeg?.let { GeoMath.normalizeBearingDeg(absoluteBearing - it) }
                ?: s.relativeBearingDeg
            // 运动时长口径与 stop() 一致：优先逐段累计，无逐段数据时退化用状态 getter
            val movingDurationSec = if (movingSecBySegment.isEmpty()) {
                s.movingDurationSec
            } else {
                movingSecBySegment.values.sum()
            }
            // 速度 / 配速 → 候选源（GPS 链；与轨迹 / 海拔同一坐标系 ⇒ 手机优先，PRD F-WEAR-33）
            phoneGpsSource?.let { gps ->
                submitPhone(MetricClass.SPEED, gps, currentSpeed, receivedAtMs = fix.timestampMs)
                submitPhone(
                    MetricClass.PACE,
                    gps,
                    RecordingRules.avgPaceSecPerKm(distanceM, movingDurationSec),
                    receivedAtMs = fix.timestampMs,
                )
            }
            _state.value = s.copy(
                distanceM = distanceM,
                ascentM = statAccumulator.ascent,
                descentM = statAccumulator.descent,
                maxAltitudeM = maxAltitudeM,
                minAltitudeM = minAltitudeM,
                pointCount = pointCount,
                // N-38：current() 名义是 getter，实际会往 9 点中值窗口推一个值（有副作用）。
                // 同一次 onSample 里上面 :537 已调用过一次，这里再调一次会让窗口只覆盖
                // 4.5 个独立样本（实测噪声放大约 1.34×）。直接复用已算好的 altitude。
                currentAltitudeM = if (sample.quality == 0) altitude else s.currentAltitudeM,
                // ⚠⚠ **审查修复：STD-7-08** —— 海拔来源**如实发布**（数据层算的）
                //   ⇒ ⇒ 界面不再按「有没有气压计」**自己猜**（⚠ 猜 = 来源说谎）
                //   ⚠ null = 还没标定 ⇒ 界面显示「来源未知」（⚠ 不猜）
                altitudeSource = altitudeFuser?.source?.name,
                stepCount = currentSteps,
                stepWire = effectiveStepSourceWire(),
                remainingDistanceM = remaining,
                relativeBearingDeg = relative,
                absoluteBearingDeg = absoluteBearing,
                revealed = revealed || (blind != null && isBlindArrived(straightRemaining, fix.accuracyM)),
                walkedAlongRouteM = if (blind != null) blindWalkedM else 0.0,
                offRoute = reading?.offRoute ?: false,
                offRouteM = reading?.lateralOffsetM ?: 0.0,
                routeTurn = reading?.turn ?: RouteTurn.STRAIGHT,
                distanceToTurnM = reading?.distanceToTurnM ?: 0.0,
                // —— PRD v1.28 F-BLIND-05：主指标仍是 remainingDistanceM（沿路线剩余）；
                //    直线剩余降为副行展示，速度 / 配速算不出一律给 null ——
                straightRemainingDistanceM = if (blind != null) straightRemaining else null,
                currentSpeedMps = currentSpeed,
                avgPaceSecPerKm = RecordingRules.avgPaceSecPerKm(distanceM, movingDurationSec),
            )
            // 盲步播报与到达（F-BLIND-08/10）：低精度点也要走这条链 ——
            // 户外整段 quality=1 时会一次都不触发，到达既不锁存也不播报
            // （只丢弃 quality=2 的异常速度点）。
            if (blind != null && sample.quality != 2) {
                emitBlindVoice(remaining, straightRemaining, absoluteBearing, fix, s)
            }
        }
        // emit 采样事件给地图绘制（失败即丢，不影响记录主链路）
        _samples.tryEmit(
            TrackSample(
                tripId = id, lat = fix.lat, lng = fix.lng, altitudeM = fix.altitudeM,
                quality = sample.quality, segmentIndex = currentSegment, seq = seqInSegment - 1,
                timestampMs = fix.timestampMs,
            ),
        )
        val pending = synchronized(bufferLock) { buffer.size }
        if (pending >= 10) scope.launch { flushBuffer(force = false) } // 每 10 点（PRD 6.3.7）
    }

    /**
     * F-REC-10 自动暂停 / 自动恢复。
     *
     * PRD 判据：连续 60 秒累计位移 < 5 m 且瞬时速度 < 0.5 m/s → 自动暂停；再移动 ≥ 5 m → 自动恢复。
     * **只处理「自动」这条路**：手动暂停期间（autoPaused=false）永不自动恢复，
     * 免得用户手动停下歇着，App 自己把记录又打开了。
     */
    private fun maybeAutoPause(lat: Double, lng: Double, tsMs: Long) {
        val now = System.currentTimeMillis()
        motionWindow.addLast(RecordingRules.MotionPoint(tsMs, lat, lng))
        // 只留最近 2 分钟，避免长距离徒步时无界增长
        while (motionWindow.isNotEmpty() && motionWindow.first().tsMs < now - 120_000L) {
            motionWindow.removeFirst()
        }
        if (!autoPauseEnabled.value) {
            autoPaused = false
            return
        }
        val s = _state.value as? SessionState.Active ?: return
        if (s.status == "RECORDING") {
            if (RecordingRules.shouldAutoPause(motionWindow.toList(), now)) {
                autoPaused = true
                autoPauseAnchorLat = lat
                autoPauseAnchorLng = lng
                enterAutoPause()
            }
        } else if (s.status == "PAUSED" && autoPaused) {
            if (RecordingRules.shouldAutoResume(autoPauseAnchorLat, autoPauseAnchorLng, lat, lng)) {
                autoPaused = false
                resume()
            }
        }
    }

    /**
     * F-REC-10：进入**自动**暂停。
     *
     * 与手动 [pause] 的关键差别：**不停定位**，只把采样间隔降到 [autoPauseProbeMs]。
     * 原因：手动暂停是用户的明确意图，停采最省电；自动暂停必须自己知道「用户又开始走了」，
     * 停了定位就永远恢复不了（初版正是这里踩空：`pause()` 内 `locationProvider.stop()`，
     * 自动恢复成了永远不会执行的死代码）。
     *
     * 探测点不会污染统计：`onSample` 顶部对 `autoPaused` 有专门的早退分支。
     */
    private fun enterAutoPause() {
        val s = _state.value as? SessionState.Active ?: return
        if (!s.isRecording) return
        lastPausedAtMs = System.currentTimeMillis()
        lastSampleTsMs = null
        distanceBaseValid = false // 恢复后首个点只建立基准，不跨暂停段连线
        altitudeFuser?.onSessionPause()
        stepSource?.pause()
        unregisterPressureListener()
        stopCompass()
        scope.launch { flushBuffer(force = true) }
        scope.launch { persistSessionState() }
        _state.value = s.copy(status = "PAUSED", pausedAtMs = lastPausedAtMs, autoPaused = true)
        // 低频探测：5 秒一个点，走出 5 m 后的一两个周期内即可恢复
        locationProvider.start(intervalMs = autoPauseProbeMs)
        Timber.d("自动暂停 segment=%d（保留低频定位用于恢复判定）", currentSegment)
    }

    private fun addMarker(type: String, note: String?, extraJson: String?) {
        val fix = lastAcceptedFix ?: return // 无有效定位时不打点
        val s = _state.value as? SessionState.Active ?: return
        val seq = (sequenceByType[type] ?: 0) + 1
        sequenceByType[type] = seq
        val marker = MarkerEntity(
            id = UUID.randomUUID().toString(),
            tripId = s.tripId,
            type = type,
            timestamp = System.currentTimeMillis(),
            latitude = fix.lat,
            longitude = fix.lng,
            altitude = fix.altitudeM,
            label = null, // 渲染按 type 本地化生成；不在此写展示快照
            note = note,
            sequence = seq,
            extraJson = extraJson,
        )
        // N-17：与 UI 线程的 markSummit/dropMarker 互斥
        synchronized(markersLock) { markers += marker }
        // N-30：标记随打随落库（**登顶点与手动标记同样要走这条**）。
        //   ⚠ 审查修复：此前这里漏了 persistMarker ⇒ 只有提醒标记（addAlertMarker）真正落库，
        //   而 KDoc 声称「登顶点、手动标记、提醒标记全部」都不丢 —— 实际是注释与实现不一致：
        //   进程被系统回收（前台服务被杀 / 崩溃）后，登顶点与手动标记**全部丢失**，
        //   且恢复时 sequenceByType 只从残留的提醒标记重建 ⇒ 新标记序号也会错位。
        persistMarker(marker)
        publishMarkers()
        // F-ALERT-29 / F-REC-35：打点触觉反馈（不看屏也能感知「已经记了一笔」），
        //   登顶两下 / 其余一下；开关取设置项 alert_vibrate。
        //   ⚠ 审查修复：此前先无条件 tap 一次、再按类型 summit/tap 一次 ⇒ 登顶点会震三下。
        if (vibrateEnabled.value) {
            if (type == "SUMMIT") GhHaptics.summit(context) else GhHaptics.tap(context)
        }
    }

    /** 提醒标记（F-ALERT-25/27）：内容来自 AlertEngine.MarkerDraft，序号由引擎按类型维护 */
    private fun addAlertMarker(d: MarkerDraft) {
        val s = _state.value as? SessionState.Active ?: return
        val marker = MarkerEntity(
            id = UUID.randomUUID().toString(),
            tripId = s.tripId,
            type = d.type,
            timestamp = System.currentTimeMillis(),
            latitude = d.latitude,
            longitude = d.longitude,
            altitude = d.altitude,
            label = null,
            note = null,
            sequence = d.sequence,
            extraJson = d.extraJson,
        )
        synchronized(markersLock) { markers += marker }
        persistMarker(marker) // N-30
        publishMarkers()
    }

    /**
     * N-30：标记随打随落库。此前标记只活在内存里、stop() 时才 insertAll，
     * 一旦进程被系统回收（前台服务被杀 / 崩溃），登顶点、手动标记、提醒标记
     * 全部丢失——而崩溃恢复恰恰最容易发生在长时间登山记录中。
     * 用 upsert（REPLACE）：save() 会再写一次同一批主键，默认 ABORT 会炸。
     */
    private fun persistMarker(marker: MarkerEntity) {
        scope.launch(Dispatchers.IO) {
            try {
                db.markerDao().upsert(marker)
            } catch (t: Throwable) {
                Timber.e(t, "标记落库失败 id=%s type=%s", marker.id, marker.type)
            }
        }
    }

    /** 标记快照推送到 state（记录页地图实时渲染，F-ALERT-25/30） */
    private fun publishMarkers() {
        val s = _state.value as? SessionState.Active ?: return
        val snapshot = synchronized(markersLock) { markers.toList() }
        _state.value = s.copy(markers = snapshot)
    }

    private suspend fun flushBuffer(force: Boolean) = flushMutex.withLock {
        // N-17：「取走 + 清空」必须在锁内一次完成。原实现三步（isEmpty 检查 → toList → clear）
        // 无锁，两个并发 flush 可能都读到同一批点并各自 insertBatch，而 track_point 只有
        // 非唯一索引、主键自增，重复行会被静默写入（轨迹点与 trip 距离对不上）。
        val batch = synchronized(bufferLock) {
            if (buffer.isEmpty()) return@withLock
            if (!force && buffer.size < 10) return@withLock
            val b = buffer.toList()
            buffer.clear()
            b
        }
        lastFlushAtMs = System.currentTimeMillis()
        try {
            // 批次已从内存摘下：取消必须等本地事务明确提交，不能留下「调用方以为失败、
            // 下轮重插」或「已提交但缓冲区已清空却报失败」的歧义。
            withContext(Dispatchers.IO + NonCancellable) { db.trackPointDao().insertBatch(batch) }
        } catch (t: Throwable) {
            val restoreBatch = if (t is CancellationException) {
                // DAO/框架仍可能抛出取消（例如事务提交后、协程恢复前）。按自然键核对已落库
                // 点，只回填确实缺失的部分，避免把已提交批次再次插入形成重复轨迹。
                val persistedKeys = try {
                    withContext(Dispatchers.IO + NonCancellable) {
                        db.trackPointDao().allOf(batch.first().tripId)
                            .map { Triple(it.tripId, it.segmentIndex, it.seq) }
                            .toSet()
                    }
                } catch (reconcileError: Throwable) {
                    Timber.e(reconcileError, "核对取消批次是否落库失败 size=%d", batch.size)
                    emptySet()
                }
                batch.filterNot { Triple(it.tripId, it.segmentIndex, it.seq) in persistedKeys }
            } else {
                batch
            }
            if (restoreBatch.isNotEmpty()) {
                synchronized(bufferLock) { buffer.addAll(0, restoreBatch) }
            }
            if (t is CancellationException) throw t
            Timber.e(t, "轨迹点批量写入失败 size=%d", batch.size)
        }
    }

    private suspend fun persistSessionState() {
        val s = _state.value as? SessionState.Active ?: return
        val alertBaselines = alertEngine.markBaselines()
        lastStatePersistAtMs = System.currentTimeMillis()
        try {
            db.recordingStateDao().save(
                RecordingStateEntity(
                    tripId = s.tripId,
                    status = s.status,
                    startedAt = s.startedAtMs,
                    lastPausedAt = s.pausedAtMs,
                    accumulatedPausedMs = s.accumulatedPausedMs,
                    currentSegment = s.currentSegment,
                    distanceM = s.distanceM,
                    ascentAccumM = s.ascentM,
                    descentAccumM = s.descentM,
                    lastDistanceMarkM = alertBaselines.first,
                    lastAscentMarkM = alertBaselines.second,
                    lastDescentMarkM = alertBaselines.third,
                    stepAtStart = -1, // 级①基准由 SensorCounterStepSource 内部维护，会话级恢复用不到
                    stepSourceUsed = effectiveStepSourceWire(),
                    hasBarometer = hasBarometer,
                    altitudeRefM = altitudeFuser?.refSnapshot()?.first,
                    pressureRefHpa = altitudeFuser?.refSnapshot()?.second,
                    statAnchorM = statAccumulator.currentAnchor(),
                    markAnchorM = alertEngine.currentElevationAnchor(),
                    movingSecBySegmentJson = movingSecBySegment.entries
                        .joinToString(",", prefix = "{", postfix = "}") { (k, v) -> "\"$k\":$v" },
                    // 盲步崩溃恢复（盲步 F-BLIND-17）：目标上下文 + 播报基准
                    blindContextJson = blindContext?.let { ctx ->
                        runCatching { Json.encodeToString(BlindContext.serializer(), ctx) }.getOrNull()
                    },
                    blindSpokenMarksJson = blindContext?.let {
                        runCatching {
                            Json.encodeToString(BlindSpokenMarks.serializer(), blindSpokenMarks)
                        }.getOrNull()
                    },
                    // v13 审查修复：汇总极值必须进快照 ⇒ 恢复后与崩溃前一致。
                    // ⚠ 这里的值都是**本地 `var`**（同一次采样里更新），不是从 state 取的
                    //   （state 是给 UI 的快照，可能落后一拍）。
                    maxAltitudeM = maxAltitudeM,
                    minAltitudeM = minAltitudeM,
                    maxSpeedMps = maxSpeedMps,
                    pointCount = pointCount,
                    updatedAt = lastStatePersistAtMs,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Timber.e(t, "recording_state 持久化失败")
        }
    }

    /**
     * **用已落库的轨迹点反算**汇总极值（老快照兜底；v13 审查修复）。
     *
     * 只在「快照缺这些列」（v12 及更早）时调用。点已在库里（记录期每 10 点 / 5 秒分批落库），
     * 能算准 —— 比「从 0 重算」如实得多。
     *
     * ⚠ **算不出就保持「未知」**：无点 / 读库失败时不动现有字段（null / -1），
     *   绝不写入 0（0 m 海拔、0 个点都是假数据）。
     * ⚠ 只覆盖**仍然未知**的字段：快照里已有的值优先（那是崩溃前的真值）。
     */
    private suspend fun restoreAggregatesFromStoredPoints(tripId: String) {
        val points = try {
            withContext(Dispatchers.IO) { db.trackPointDao().allOf(tripId) }
        } catch (t: Throwable) {
            Timber.w(t, "恢复汇总极值：读取轨迹点失败，保持「未知」")
            return
        }
        if (points.isEmpty()) {
            Timber.w("恢复汇总极值：该行程还没有落库的轨迹点，保持「未知」")
            return
        }
        if (pointCount < 0) pointCount = points.size
        // ⚠ 第三轮审阅修复（N-DATA-03）：反算口径与**实时链路**一致 ——
        //   实时极值只统计 `quality == 0` 的有效点（`onSample` 里
        //   `val altitude = if (sample.quality == 0) altitudeFuser?.current() else null`）；
        //   反算若用全量点会把 quality=1/2 的坏点海拔算进极值 ⇒ 恢复后 max/min 高于实时值。
        val validPoints = points.filter { it.quality == 0 }
        if (maxAltitudeM == null) {
            maxAltitudeM = validPoints.mapNotNull { it.altitude }.maxOrNull()
        }
        if (minAltitudeM == null) {
            minAltitudeM = validPoints.mapNotNull { it.altitude }.minOrNull()
        }
        if (maxSpeedMps == null) {
            maxSpeedMps = validPoints.mapNotNull { it.speedMps }.maxOrNull()
        }
        Timber.i(
            "恢复汇总极值（反算）points=%d maxAlt=%s minAlt=%s maxSpeed=%s",
            pointCount,
            maxAltitudeM?.toString() ?: "-",
            minAltitudeM?.toString() ?: "-",
            maxSpeedMps?.toString() ?: "-",
        )
    }

    /** 解析逐段运动秒数 JSON（崩溃恢复）；格式损坏按空处理，绝不因此拒绝恢复 */
    private fun parseMovingSecBySegment(json: String): MutableMap<Int, Long> = try {
        val obj = Json.parseToJsonElement(json).jsonObject
        val out = mutableMapOf<Int, Long>()
        for ((k, v) in obj) {
            out[k.toInt()] = v.jsonPrimitive.long
        }
        out
    } catch (t: Throwable) {
        Timber.w(t, "movingSecBySegmentJson 解析失败，按空处理")
        mutableMapOf()
    }

    private fun bumpStateTick() {
        // Active 状态下每秒 bump 一次，驱动 UI 时长/速度刷新（copy 相同值也触发 collector）；
        // 顺带按「最近一次采样时间」刷新无定位诊断位（DeviceStatus.hasStaleFix 为纯判定）。
        val s = _state.value as? SessionState.Active ?: return
        val noFix = DeviceStatus.hasStaleFix(lastSampleTsMs, System.currentTimeMillis())
        _state.value = s.copy(deviceNoFix = noFix)
    }

    companion object {
        /** 盲步到达基础半径（米；盲步 F-BLIND-10） */
        const val BLIND_ARRIVE_RADIUS_M = 20.0

        /**
         * PRD 6.3.7 采样间隔判定（纯函数，供接线层与 RecordingRules JVM 单测）。
         * 低电量或省电设置开启 → 3000ms，否则 1000ms。
         */
        fun sampleIntervalMs(lowBattery: Boolean, powerSaveEnabled: Boolean): Long =
            RecordingRules.sampleIntervalMs(lowBattery, powerSaveEnabled)

        /** 定位精度优于该值时按实际精度收紧阈值（米） */
        const val BLIND_ARRIVE_MIN_RADIUS_M = 10.0f

        /**
         * **步数让位窗口**：设备连接**有结果之后**，手机计步链再等这么久才参选步数仲裁。
         *
         * ⚠ 为什么需要它（PRD `F-WEAR-33`「缺省：设备 > 手机」）：
         *   可累加量的源在**第一次拿到有效值时就被锁定**（整个记录期不换源）⇒
         *   若手机链在 t=0 就报 0 步，它会永远锁死 —— 哪怕设备随后也报步数，也轮不到设备。
         * ⇒ 给设备一个「先报」的机会：设备报了 ⇒ **设备赢**；设备不报 / 报不了 ⇒ 手机赢（延后提交）。
         */
        const val STEP_SOURCE_GRACE_MS = 10_000L
    }
}
