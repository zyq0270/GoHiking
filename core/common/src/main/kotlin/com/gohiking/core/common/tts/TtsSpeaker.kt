// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.common.tts

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * TTS 引擎状态（`onInit` 是异步回调，UI 据此显示「初始化中」而不是让用户对着没反应的按钮）。
 *
 * - INITIALIZING：引擎连接中（首次创建 TextToSpeech 到 onInit 之间）；
 * - READY：可用；
 * - UNAVAILABLE：初始化失败（设备未装 TTS 引擎 / 引擎服务异常）。
 */
enum class TtsEngineState { INITIALIZING, READY, UNAVAILABLE }

/**
 * 播放生命周期状态（与 [TtsEngineState] 正交：引擎可以是 READY，但此刻没在播）。
 *
 * - IDLE：没有正在进行的播报；
 * - PLAYING：已入队、正在播。
 *
 * 存在的理由：[TtsSpeakOutcome.SPOKEN] 只表示「已交给引擎」，**不表示播完了** ——
 * 拿它当「正在播放」的依据，提示就会永远挂着（2026-11-11 真机反馈）。
 */
enum class TtsPlaybackState { IDLE, PLAYING }

/**
 * 单次播报的结果。
 *
 * **提醒链路忽略该返回值** → 行为与旧版一致：引擎不可用时静默降级，只打点不报错（F-ALERT-43）。
 * **试听链路（设置页「测试语音播报」）消费该返回值** → 必须给用户可见反馈，
 * 否则「点了没反应」会被误判为功能坏了。
 */
enum class TtsSpeakOutcome {
    /** 已交给引擎播放 */
    SPOKEN,

    /** 引擎尚未初始化完成（UI 应提示稍后重试） */
    ENGINE_NOT_READY,

    /** 当前语言不可用（语言包缺失 / 引擎不支持该语言） */
    LANGUAGE_UNAVAILABLE,

    /** 指定音色不可用（引擎返回 ERROR） */
    VOICE_UNAVAILABLE,

    /** 播报请求被引擎拒绝（speak 返回 ERROR） */
    FAILED,
}

/**
 * 音色信息（`android.speech.tts.Voice` 的平台无关视图）。
 *
 * 音色集合**因设备而异**：取决于设备装了哪些 TTS 引擎、引擎里下了哪些语言包。
 * 因此只在运行时枚举，不做持久化语义（详见 [TtsStyle] 注释）。
 *
 * ## ⚠ [name] **不保证唯一** —— 必须用 [id] 做标识
 * 2026-11-11 真机：某引擎（按「语言包」划分音色的那类）返回的四个音色里，
 * **三个的 `name` 都是 `zh`**，只有 locale 不同（zh-Hans / zh / zh-Hant）。
 * 引擎把「名称」和「语言」当两个维度，而**名称维度会重复**。
 * 早期实现拿 `name` 当唯一键 → 面板上三个音色**同时被选中**（用户实机发现）。
 * 故一律用 [id]（name + locale 复合）做标识。
 */
data class TtsVoiceInfo(
    /** 引擎给的音色名（**可能重复**，不可单独当标识） */
    val name: String,
    /** 音色所属语言（如 zh-CN） */
    val locale: String,
    /** 音质等级（对应 `Voice.QUALITY_*`：-2 很低 / -1 低 / 0 普通 / 1 高 / 2 很高） */
    val quality: Int,
    /** 是否需要联网合成（离线不可用 → 登山场景要提示） */
    val requiresNetwork: Boolean,
) {
    /** **唯一标识** = 音色名 + 语言（两者合起来才唯一，见 KDoc 的真机案例） */
    val id: String get() = "$name|$locale"
}

/**
 * 语音引擎信息（平台无关视图）。
 *
 * **引擎集合因设备而异**：取决于设备装了哪些 TTS 引擎（Google TTS / 讯飞 / ROM 自带引擎…）。
 * 这些引擎都是**别的 App 提供的服务**，因此 Android 11+（API 30）起，
 * **必须在 manifest 声明 `<queries>` 的 `TTS_SERVICE`** —— 否则既查不到引擎，
 * 也绑不上引擎（绑定被静默拦截 → `onInit` 回调 ERROR → 表现为「本机没有可用的语音引擎」）。
 */
data class TtsEngineInfo(
    /** 引擎包名（如 `com.google.android.tts`），回传给 `TextToSpeech(ctx, listener, engine)` */
    val name: String,
    /** 引擎显示名（来自引擎自身的 label） */
    val label: String,
    /** 是否是系统当前设置的默认引擎（`Settings.Secure.TTS_DEFAULT_SYNTH`） */
    val isDefault: Boolean,
)

/**
 * TTS 播报器（F-ALERT-40~44，DEV §4.9）：
 * - Android `TextToSpeech`，播报语言跟随 App 当前语言（F-ALERT-40，取 configuration 首个 locale，
 *   每次播报前重设——App 内语言切换后自然跟随）；
 * - 播报时对音乐「压声」：AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK（F-ALERT-42），播完立即放弃焦点；
 *   来电 / 其他 App 抢占音频（AUDIOFOCUS_LOSS / LOSS_TRANSIENT）时立即停止播报、清空队列并归还焦点，
 *   AUDIOFOCUS_GAIN 后恢复可用（焦点回调全程 try/catch，不会因它崩溃）；
 * - 引擎不可用 / 初始化失败 → 静默降级不播报不报错（F-ALERT-43）；
 * - 独立系统服务，不触碰 GPS 采集链路（F-ALERT-44）。
 * 非线程安全：仅主线程（记录页组合内）使用；[shutdown] 必须在离开组合时调用。
 *
 * 2026-11-10 由 `feature/recording` 上移至 `core/common`（盲步 F-BLIND-08 前置改造 PRE-1）：
 * DEV §2.1 规定「`:feature:*` 之间不得互相依赖」，而 `:feature:blindwalk` 同样需要语音播报。
 * 上移后 feature/recording 与 feature/blindwalk 都从 core 依赖，feature 之间保持零依赖。
 * 本类只依赖 Android framework 类，不引入任何 Gradle 依赖、不引入 UI 框架。
 *
 * 2026-11-11 增补「试听」能力（语音播报测试，F-SET-07）：
 * - [speak] 增加可选音调/语速（[TtsStyle]）与音色（[TtsVoiceInfo]）；
 * - [availableVoices] 枚举当前语言下引擎提供的音色；
 * - [engineState] 暴露引擎就绪状态；
 * - [speak] 改为返回 [TtsSpeakOutcome]：提醒链路忽略返回值 → 静默降级语义不变；
 *   试听链路据此给出可见反馈。
 *
 * 2026-11-11 增补「引擎可诊断 / 可切换」（D-51）：
 * - 构造参数 [engineName]：指定引擎包名时直接绑定该引擎（null = 系统默认引擎）——
 *   用于「默认引擎坏了但本机还有别的引擎可用」的场景；
 * - [discoverEngines]：枚举本机已安装的引擎 —— **独立于初始化是否成功**，
 *   因为引擎初始化失败时 `TextToSpeech.getEngines()`（实例方法，返回初始化时缓存的列表）
 *   会是空的，只能靠 `PackageManager` 直接查。
 */
class TtsSpeaker(
    context: Context,
    /**
     * 指定要绑定的引擎包名（如 `com.iflytek.tts`）；**null = 系统默认引擎**。
     * 用指定引擎时走三参构造器直接绑定，不受「默认引擎被禁用 / 未安装」影响。
     */
    private val engineName: String? = null,
) {

    private val appContext = context.applicationContext

    /**
     * 播报语言的来源（F-ALERT-40）。
     *
     * 用**构造入参 context**（组合内 = Activity 级，已应用 App 内语言覆盖）而不是
     * [appContext]：App 内语言切换只作用在 Activity 上（`MainActivity.attachBaseContext`），
     * Application 上下文始终是系统语言 → 用 appContext 会导致「App 选中文 / 系统英文」时播英文。
     */
    private val localeContext: Context = context

    /**
     * ⚠️ **字段声明顺序不可调整：以下状态必须全部早于 [tts]**。
     *
     * `TextToSpeech` 的构造函数**可能同步回调 `onInit`**（本进程内 TTS 服务已绑定时，
     * AOSP 走 legacy init 路径直接在 `<init>` 里 `dispatchOnInit`）——
     * 此刻 `tts` 属性尚未赋值，`onInit` 触达的每一个字段都**还没被初始化**。
     *
     * 2026-11-11 真机崩溃即此：`_engineState` 声明在 `tts` 之后 → 同步回调时它是 `null`
     * → `onInit` 里 `_engineState.value = ...` 抛 NPE（栈：`TextToSpeech.<init>` → `onInit`）。
     * 旧实现只写原始类型 `ready`，未初始化也只是 `false`，故此前从未暴露此问题。
     *
     * 同理 `ready` 也必须在此声明：否则 `onInit` 同步写入的 `true` 会被随后执行的
     * 字段初始化 `= false` **覆盖掉**（Kotlin 初始化顺序）→ 引擎明明就绪却判为未就绪。
     */
    private val _engineState = MutableStateFlow(TtsEngineState.INITIALIZING)

    /**
     * 当前是否正在播放。
     *
     * [TtsSpeakOutcome.SPOKEN] 只说明「**已交给引擎**」，不代表「播完了」——
     * 试听面板若拿它当「正在播放」的依据，播完后那句提示会永远挂着
     * （2026-11-11 真机反馈：「语音播放完成后，界面下方的『正在播放…』没有清除掉」）。
     * 故单独用一个状态表示**播放生命周期**：
     * `speak()` 成功入队 → PLAYING；引擎回调 `onDone` / `onError` / `onStop` → IDLE。
     *
     * ⚠ 回调里**必须按 utteranceId 判定**：播报用 `QUEUE_FLUSH`，新播报会把上一条顶掉，
     * 而引擎把被顶掉那条的 `onStop` 回调发给**当前**的监听器 —— 不判 id 会把新播报误置为 IDLE。
     */
    private val _playbackState = MutableStateFlow(TtsPlaybackState.IDLE)

    /** 引擎就绪（`onInit` 同步回调时必须已初始化） */
    private var ready = false

    private var languageSet = false

    /**
     * 当前是否持有可用音频焦点（音频焦点可用性快照）。
     *
     * 来电 / 其他 App 抢占音频时 `AUDIOFOCUS_LOSS` / `AUDIOFOCUS_LOSS_TRANSIENT`
     * 会把它置 false 并停止播报；`AUDIOFOCUS_GAIN`（及 TRANSIENT 变体）恢复为 true。
     * `speak` 每次成功申请到焦点后置 true —— 这样「失焦后用户再次触发播报」能重新拿回焦点并恢复。
     * 仅作内部状态记录，不改变 `speak` 的准入（保持 F-ALERT-43 静默降级语义）。
     */
    private var audioFocusGranted = true

    /** 已施加的音调/语速（用于在恢复「正常风格」时把引擎参数复位） */
    private var styleApplied = false

    /** 已选定的音色（用于在切回「默认音色」时复位） */
    private var voiceApplied = false

    /** 引擎实例（**最后**创建：其构造函数可能同步回调 `onInit`） */
    private var tts: TextToSpeech? = createEngineInstance(engineName)

    /** 引擎状态（[TtsEngineState]，供 UI 显示「初始化中 / 不可用」） */
    val engineState: StateFlow<TtsEngineState> = _engineState.asStateFlow()

    /** 播放状态（IDLE = 没在播；PLAYING = 正在播）——UI 据此收起「正在播放…」提示 */
    val playbackState: StateFlow<TtsPlaybackState> = _playbackState.asStateFlow()

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /**
     * 音频焦点变更监听（来电 / 导航 / 音乐等抢占音频时触发）。
     *
     * 旧实现是空 lambda：其他 App 抢走焦点后我们仍在播、且不归还焦点，
     * 用户后台音乐会被持续压声。现在真正处理：
     * - `AUDIOFOCUS_LOSS` / `AUDIOFOCUS_LOSS_TRANSIENT`：停播、清队列、状态复位、归还焦点、标记不可用；
     * - `AUDIOFOCUS_GAIN` 及 TRANSIENT 变体：恢复可用标记；
     * - `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`：本就请求了 MAY_DUCK，允许继续压声，不干预。
     *
     * 全程 try/catch：焦点回调在系统线程触发，任何异常都不得让它把进程带崩。
     */
    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        try {
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onFocusLost()
                AudioManager.AUDIOFOCUS_GAIN,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> onFocusGained()
                else -> Unit // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK 等：保持压声，不干预
            }
        } catch (t: Throwable) {
            Timber.w(t, "音频焦点回调处理异常，已忽略 focusChange=%d", focusChange)
        }
    }

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setOnAudioFocusChangeListener(focusListener)
        .build()

    private fun onInit(status: Int): Unit {
        ready = status == TextToSpeech.SUCCESS
        _engineState.value = if (ready) TtsEngineState.READY else TtsEngineState.UNAVAILABLE
    }

    /**
     * 失去音频焦点：停止当前播报并清场。
     *
     * `TextToSpeech.stop()` 会中断当前语句并清空引擎队列；播放状态复位为 IDLE，
     * 避免「正在播放…」提示悬挂；归还焦点让被压声的后台音频恢复。
     * 每个框架调用单独 runCatching，任一失败都不影响其余清理动作。
     */
    private fun onFocusLost(): Unit {
        audioFocusGranted = false
        runCatching { tts?.stop() }
        _playbackState.value = TtsPlaybackState.IDLE
        runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
        Timber.d("音频焦点丢失：已停止播报并归还焦点")
    }

    /** 重新获得音频焦点：恢复可用标记（下次 `speak` 可正常申请焦点）。 */
    private fun onFocusGained(): Unit {
        audioFocusGranted = true
        Timber.d("音频焦点恢复：播报可用")
    }

    /**
     * 创建引擎实例。
     *
     * 指定 [engineName] 时用三参构造器直接绑定该引擎；否则用两参构造器绑系统默认引擎。
     *
     * **必须 try/catch**：引擎包不存在 / 被禁用时，个别 ROM 会直接抛异常 ——
     * 设置页是个「试听面板」，绝不能因为一个坏引擎把页面搞崩。
     */
    private fun createEngineInstance(engine: String?): TextToSpeech? = try {
        if (engine != null) {
            TextToSpeech(appContext, this::onInit, engine)
        } else {
            TextToSpeech(appContext, this::onInit)
        }
    } catch (t: Throwable) {
        Timber.e(t, "TTS 引擎创建失败 engine=%s", engine ?: "system-default")
        null
    }

    /**
     * 播报一条文案；QUEUE_FLUSH：连续触发时新提醒顶掉未播完的旧提醒。
     *
     * @param style 音调/语速；**null = 不施加任何调整**，沿用引擎（= 系统）默认语速与音调，
     *   与改动前行为完全一致（提醒链路即用此形态）。非 null 时施加并在后续「无风格」播报前复位。
     * @param voiceId 音色唯一标识（[TtsVoiceInfo.id]）；null = 引擎默认音色。
     * @return 播报结果。**提醒链路忽略它**（引擎不可用时静默降级，F-ALERT-43）；
     *   试听链路用它给出可见反馈。
     */
    fun speak(
        text: String,
        style: TtsStyle? = null,
        voiceId: String? = null,
    ): TtsSpeakOutcome {
        val engine = tts ?: return TtsSpeakOutcome.ENGINE_NOT_READY
        if (!ready) return TtsSpeakOutcome.ENGINE_NOT_READY // F-ALERT-43 静默降级
        val focusResult = audioManager?.requestAudioFocus(focusRequest)
        // 成功申请到焦点即视为「可用」（失焦后用户再次触发播报能在此恢复）；
        // audioManager 为空（理论上不会）时保持可用，不改变既有播报行为。
        audioFocusGranted = focusResult == null ||
            focusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        // F-ALERT-40：语言跟随 App 当前语言
        val result = engine.setLanguage(currentLocale())
        languageSet = result !in setOf(TextToSpeech.LANG_MISSING_DATA, TextToSpeech.LANG_NOT_SUPPORTED)
        // N-31：语言不可用时语音根本不会开始，UtteranceProgressListener 也就不会有任何回调
        // → 音频焦点永久被占用（用户的后台音乐/导航被持续压声）。这里直接归还焦点并返回。
        if (!languageSet) {
            audioManager?.abandonAudioFocusRequest(focusRequest)
            return TtsSpeakOutcome.LANGUAGE_UNAVAILABLE
        }
        // 顺序固定：setLanguage 会重置音色 → 必须先设语言，再设音色，最后设音调/语速
        if (voiceId != null) {
            // 按**复合 id**（音色名 + 语言）匹配，不按 name 单字段 ——
            // 部分引擎的多个音色同名（2026-11-11 真机：三个音色 name 都是 "zh"），
            // 按 name 匹配会命中第一个，界面上还会出现多个同时选中。
            val voice = engine.voices?.firstOrNull {
                voiceId(it.name, it.locale?.toLanguageTag().orEmpty()) == voiceId
            }
            if (voice == null || engine.setVoice(voice) == TextToSpeech.ERROR) {
                audioManager?.abandonAudioFocusRequest(focusRequest)
                return TtsSpeakOutcome.VOICE_UNAVAILABLE
            }
            voiceApplied = true
        } else if (voiceApplied) {
            // 切回「默认音色」：setVoice(null) 复位到该语言的默认音色。
            // 不依赖「setLanguage 会顺带重置音色」这一引擎行为（各家引擎实现不一致）。
            engine.setVoice(null)
            voiceApplied = false
        }
        applyStyle(engine, style)
        val id = "gohiking-alert-${System.currentTimeMillis()}"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            // 终态回调 → 播报结束。**必须判 utteranceId**：QUEUE_FLUSH 顶掉上一条时，
            // 引擎把被顶掉那条的 onStop 发给**当前**监听器，不判 id 会把新播报误置为 IDLE。
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?): Unit {
                if (utteranceId == id) _playbackState.value = TtsPlaybackState.IDLE
                audioManager?.abandonAudioFocusRequest(focusRequest)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?): Unit {
                if (utteranceId == id) _playbackState.value = TtsPlaybackState.IDLE
                audioManager?.abandonAudioFocusRequest(focusRequest)
            }

            // N-31：QUEUE_FLUSH 会顶掉上一条未播完的语音，那条语音的终态回调是 onStop。
            // 不覆写它 → 被顶掉的那次永远不归还焦点。
            override fun onStop(utteranceId: String?, interrupted: Boolean): Unit {
                if (utteranceId == id) _playbackState.value = TtsPlaybackState.IDLE
                audioManager?.abandonAudioFocusRequest(focusRequest)
            }
        })
        // N-31：speak 返回 ERROR 时同样不会有终态回调，必须就地归还焦点
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            audioManager?.abandonAudioFocusRequest(focusRequest)
            _playbackState.value = TtsPlaybackState.IDLE
            return TtsSpeakOutcome.FAILED
        }
        _playbackState.value = TtsPlaybackState.PLAYING
        return TtsSpeakOutcome.SPOKEN
    }

    /**
     * 施加音调 / 语速。
     *
     * `setPitch` / `setSpeechRate` 是**引擎级粘滞参数**（一次设置后持续生效），
     * 所以：
     * - style == null 且此前未施加过风格 → 什么都不做 → 保留系统/引擎默认语速（不覆盖用户偏好）；
     * - style == null 且此前施加过风格 → 复位到 1.0/1.0（试听页切回「正常」时能真正还原）；
     * - style != null → 施加（越界值先夹到平台可用区间）。
     */
    private fun applyStyle(engine: TextToSpeech, style: TtsStyle?): Unit {
        if (style == null) {
            if (!styleApplied) return
            engine.setPitch(TtsStyle.PITCH_NORMAL)
            engine.setSpeechRate(TtsStyle.RATE_NORMAL)
            styleApplied = false
            return
        }
        val s = style.clamped()
        engine.setPitch(s.pitch)
        engine.setSpeechRate(s.speechRate)
        styleApplied = true
    }

    /**
     * 枚举当前语言下引擎提供的音色。
     *
     * `getVoices()` **只返回当前语言下的音色**，且必须在 `setLanguage()` 之后调用；
     * 引擎未就绪时返回空列表。
     */
    fun availableVoices(): List<TtsVoiceInfo> {
        val engine = tts ?: return emptyList()
        if (!ready) return emptyList()
        engine.setLanguage(currentLocale())
        return engine.voices.orEmpty()
            .map { voice ->
                TtsVoiceInfo(
                    name = voice.name,
                    locale = voice.locale?.toLanguageTag().orEmpty(),
                    quality = voice.quality,
                    requiresNetwork = voice.isNetworkConnectionRequired,
                )
            }
            .sortedWith(compareByDescending<TtsVoiceInfo> { it.quality }.thenBy { it.name })
    }

    /** App 当前语言（F-ALERT-40 / F-I18N-30） */
    private fun currentLocale(): Locale = localeContext.resources.configuration.locales[0]

    fun shutdown(): Unit {
        audioManager?.abandonAudioFocusRequest(focusRequest)
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
        audioFocusGranted = false
        _playbackState.value = TtsPlaybackState.IDLE
        _engineState.value = TtsEngineState.UNAVAILABLE
    }

    /** 当前请求绑定的引擎包名（null = 系统默认引擎） */
    val boundEngineName: String? get() = engineName

    companion object {
        /**
         * 音色的**唯一标识** = 音色名 + 语言。
         *
         * 为什么不能只用音色名：部分引擎（按「语言包」划分音色的那类）会返回
         * **多个同名音色** —— 2026-11-11 真机上是三个 `name` 都是 `zh`、
         * locale 分别为 zh-Hans / zh / zh-Hant。只拿名字当键 → 面板上三个同时选中。
         */
        fun voiceId(name: String, locale: String): String = "$name|$locale"

        /**
         * 枚举本机已安装的 TTS 引擎。
         *
         * 走 `PackageManager.queryIntentServices(TTS_SERVICE)` —— 与框架自己查找引擎的方式一致。
         *
         * **为什么不用 `TextToSpeech.getEngines()`**：那是**实例方法**，返回的是
         * **初始化时缓存**的引擎列表 —— 引擎初始化失败时它就是空的，
         * 恰好在最需要诊断的时候给不出任何信息。这里不依赖引擎实例，
         * **无论初始化成功与否都能列出本机的引擎**。
         *
         * **前提**：Android 11+（API 30）起必须在 manifest 声明
         * `<queries><intent><action android:name="android.intent.action.TTS_SERVICE" /></intent></queries>`，
         * 否则包可见性过滤会让这里返回空列表（见 [TtsEngineInfo] 的说明）。
         */
        fun discoverEngines(context: Context): List<TtsEngineInfo> {
            val pm = context.packageManager
            val defaultEngine = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.TTS_DEFAULT_SYNTH)
            }.getOrNull()
            val resolved = runCatching {
                pm.queryIntentServices(
                    Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),
                    PackageManager.GET_META_DATA,
                )
            }.getOrNull().orEmpty()
            return resolved.mapNotNull { info ->
                val service = info.serviceInfo ?: return@mapNotNull null
                TtsEngineInfo(
                    name = service.packageName,
                    label = runCatching { service.loadLabel(pm).toString() }.getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: service.packageName,
                    isDefault = service.packageName == defaultEngine,
                )
            }.sortedWith(
                compareByDescending<TtsEngineInfo> { it.isDefault }.thenBy { it.label },
            )
        }
    }
}
