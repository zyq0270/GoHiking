package com.gohiking.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gohiking.core.common.tts.TtsEngineInfo
import com.gohiking.core.common.tts.TtsEngineState
import com.gohiking.core.common.tts.TtsPlaybackState
import com.gohiking.core.common.tts.TtsSpeakOutcome
import com.gohiking.core.common.tts.TtsSpeaker
import com.gohiking.core.common.tts.TtsStylePreset
import com.gohiking.core.common.tts.TtsVoiceInfo
import com.gohiking.core.resources.R as CoreR
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * 语音播报测试面板（F-SET-07）。
 *
 * ## 定位
 * 这是**设置页里的一个测试入口**，不是设置项：
 * - 用户在这里试听一段固定文案，确认「设备 TTS 引擎可用 / 音量正常 / 播报语言正确」；
 * - 同时横向对比**不同语音风格**（音调 / 语速预设）与**设备可用音色**，
 *   为「是否要把风格做成正式设置项」提供依据（DEV §9.3 D-46）。
 *
 * ## 为什么必须给可见反馈
 * 提醒链路按 F-ALERT-43 静默降级（引擎不可用只打点不报错）——那是**后台场景**的正确取舍。
 * 但这里是用户**主动点击**的测试按钮：静默无反应会被直接判定为「功能坏了」。
 * 所以本面板消费 [TtsSpeakOutcome]，把「引擎未就绪 / 语言不可用 / 音色不可用 / 播报失败」
 * 逐条显示出来（对应用户反馈习惯：控件不得有「点了没反应」的路径）。
 *
 * ## 引擎不可用时怎么办（D-51）
 * 2026-11-11 真机：面板提示「本机没有可用的语音引擎」，但设备上的引擎其实好着呢 ——
 * 根因是 App **没在 manifest 声明 `<queries>` 的 `TTS_SERVICE`**，
 * Android 11+ 的包可见性过滤把引擎服务**静默拦截**了（已修，见 manifest）。
 *
 * 即便如此，**设备侧仍可能真的没有可用引擎**（没装 / 被禁用 / 默认引擎坏了）。
 * 所以本面板在引擎不可用时必须**给出可操作的出路**，而不是只丢一句「不可用」：
 * 1. 列出**本机已安装的引擎**（独立于初始化成败，见 [TtsSpeaker.discoverEngines]）；
 * 2. 允许**改选引擎**（默认引擎坏了但别的能用 → 立刻能出声）；
 * 3. 提供**跳转系统语音设置**的入口（让用户去装 / 启用引擎）。
 *
 * ## 面板自身的三个要点（D-52，2026-11-11 真机反馈订正）
 * 1. **音色标识必须是复合的**：引擎给的音色**名会重复**（真机：三个音色 name 都是 `zh`，
 *    只有 locale 不同）→ 选中与匹配一律用 `TtsVoiceInfo.id`（名 + 语言），
 *    否则会出现「多个音色同时选中」、且实际播放的不是用户点的那一个。
 * 2. **风格差异必须听得出来**：音调 / 语速的幅度要足够大（±20~25%），
 *    且面板上**显示实际参数值** + **始终显示当前引擎名** + 注明「部分引擎会忽略」——
 *    否则用户无法分辨「引擎不支持调参」与「App 没调」。
 * 3. **播放提示要有生命周期**：「正在播放…」由 `TtsPlaybackState` 驱动，播完即清除；
 *    拿「已交给引擎」当「正在播放」会让提示永远挂着。
 *
 * ## 生命周期
 * 引擎实例只在**面板打开期间**存在（打开时创建、关闭时 shutdown）——
 * 设置页常驻着一个绑定的 TTS 引擎没有意义，还会在用户离开设置页后继续占用音频焦点。
 */
@Composable
fun VoiceTestDialog(
    onDismiss: () -> Unit,
) {
    val context: Context = LocalContext.current
    // 引擎改选：null = 系统默认引擎；选中某引擎后重建 TtsSpeaker 实例绑定它
    var engineOverride by remember { mutableStateOf<String?>(null) }
    // 本机已安装的引擎 —— 与引擎初始化成败无关（初始化失败时框架的 getEngines() 是空的）
    // ON_RESUME 时重新枚举：用户可能刚去系统设置装 / 启用了引擎，回来后列表要立刻反映出来
    var engines by remember { mutableStateOf(TtsSpeaker.discoverEngines(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        engines = TtsSpeaker.discoverEngines(context)
    }
    // 系统当前设置的默认引擎包名（未改选引擎时就是它）
    val defaultEngineName = engines.firstOrNull { it.isDefault }?.name
    val speaker = remember(engineOverride) { TtsSpeaker(context, engineOverride) }
    // 面板关闭 → 释放引擎（否则 TTS 服务绑定与音频焦点悬着）
    DisposableEffect(speaker) { onDispose { speaker.shutdown() } }

    val engineState by speaker.engineState.collectAsStateWithLifecycle()
    val playbackState by speaker.playbackState.collectAsStateWithLifecycle()
    var preset by remember { mutableStateOf(TtsStylePreset.NORMAL) }
    // 选中的音色用**复合 id**（音色名 + 语言）—— 引擎的音色名会重复
    // （2026-11-11 真机：三个音色 name 都是 "zh"），用 name 会导致多个同时选中
    var voiceId by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<TtsSpeakOutcome?>(null) }
    val voices = remember(engineState) {
        if (engineState == TtsEngineState.READY) speaker.availableVoices() else emptyList()
    }

    // 兜底：引擎若因异常没回调终态（onDone/onError/onStop），别把「正在播放…」永远挂着
    var playbackWatchdog by remember { mutableStateOf(false) }
    LaunchedEffect(playbackState) {
        if (playbackState == TtsPlaybackState.PLAYING) {
            playbackWatchdog = false
            delay(30_000)
            playbackWatchdog = true
        } else {
            playbackWatchdog = false
        }
    }
    // 「正在播放…」只在**真的在播**时显示；播完即清除（2026-11-11 真机反馈）
    val showPlaying = outcome == TtsSpeakOutcome.SPOKEN &&
        playbackState == TtsPlaybackState.PLAYING &&
        !playbackWatchdog

    val sampleText = stringResource(CoreR.string.tts_test_sample)
    val locale = context.resources.configuration.locales[0]

    AlertDialog(
        onDismissRequest = onDismiss,
        // 容器色跟随主题（M3 默认即 surfaceContainerHigh，这里显式写死以免将来改默认值时脱节）
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(stringResource(CoreR.string.set_voice_test_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 引擎状态：用户点之前就能看出「这台设备有没有 TTS」
                Text(
                    text = stringResource(
                        when (engineState) {
                            TtsEngineState.INITIALIZING -> CoreR.string.set_voice_test_engine_initializing
                            TtsEngineState.READY -> CoreR.string.set_voice_test_engine_ready
                            TtsEngineState.UNAVAILABLE -> CoreR.string.set_voice_test_engine_unavailable
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (engineState == TtsEngineState.UNAVAILABLE) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )

                // 引擎不可用 → 给出可操作的出路（详见本文件 KDoc「引擎不可用时怎么办」）
                if (engineState == TtsEngineState.UNAVAILABLE) {
                    Text(
                        text = stringResource(
                            if (engines.isEmpty()) {
                                CoreR.string.set_voice_test_engine_none_installed
                            } else {
                                CoreR.string.set_voice_test_engine_init_failed
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (engines.isNotEmpty()) {
                        Text(
                            text = stringResource(CoreR.string.set_voice_test_engine_list_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        engines.forEach { engine ->
                            ChoiceRow(
                                title = engineLabel(engine),
                                selected = engineOverride == engine.name,
                                onClick = { engineOverride = engine.name },
                            )
                        }
                    }
                    Text(
                        text = stringResource(CoreR.string.set_voice_test_engine_settings_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(
                        onClick = { openTtsSettings(context) },
                        modifier = Modifier.padding(top = 2.dp),
                    ) { Text(stringResource(CoreR.string.set_voice_test_open_tts_settings)) }
                } else if (engineState == TtsEngineState.READY) {
                    // 始终告诉用户当前用的是哪个引擎 —— 音调/语速是否生效取决于引擎实现，
                    // 看到引擎名才知道「风格没变化」是引擎不支持还是 App 的问题
                    val currentEngineLabel = engines
                        .firstOrNull { it.name == (engineOverride ?: defaultEngineName) }
                        ?.label
                        ?: engineOverride
                        ?: stringResource(CoreR.string.set_voice_test_engine_default_engine)
                    Text(
                        text = stringResource(CoreR.string.set_voice_test_engine_current, currentEngineLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // 待播报的固定文案（让用户知道会听到什么）
                Text(
                    text = stringResource(CoreR.string.set_voice_test_sample_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = sampleText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                // 风格预设 —— 附带**实际音调/语速数值**：
                // 试听对比的前提是「听得见差别」，光看名字无法判断引擎是否真的调了参数
                Text(
                    text = stringResource(CoreR.string.set_voice_test_style_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                TtsStylePreset.entries.forEach { option ->
                    ChoiceRow(
                        title = stringResource(option.labelRes()),
                        selected = preset == option,
                        onClick = { preset = option },
                        subtitle = option.style?.let { style ->
                            stringResource(
                                CoreR.string.set_voice_test_style_params,
                                formatFactor(style.pitch, locale),
                                formatFactor(style.speechRate, locale),
                            )
                        } ?: stringResource(CoreR.string.set_voice_test_style_default_hint),
                    )
                }
                Text(
                    text = stringResource(CoreR.string.set_voice_test_style_engine_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )

                // 设备可用音色（数量因设备而异；只有 1 个时不显示选择器）
                if (voices.size > 1) {
                    Text(
                        text = stringResource(CoreR.string.set_voice_test_voice_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    voices.forEach { voice ->
                        ChoiceRow(
                            title = voiceLabel(voice),
                            selected = voiceId == voice.id,
                            onClick = { voiceId = voice.id },
                        )
                    }
                    Text(
                        text = stringResource(CoreR.string.set_voice_test_voice_count_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }

                // 播报结果反馈（可见反馈，见 KDoc）。
                // 「正在播放…」**只在真的在播时显示**，播完即清除
                // （2026-11-11 真机反馈：播完后这句提示一直挂着不消失）。
                if (showPlaying) {
                    Text(
                        text = stringResource(CoreR.string.set_voice_test_playing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                } else if (outcome != null && outcome != TtsSpeakOutcome.SPOKEN) {
                    Text(
                        text = stringResource(requireNotNull(outcome).messageRes()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    outcome = speaker.speak(
                        text = sampleText,
                        style = preset.style,
                        voiceId = voiceId,
                    )
                },
                enabled = engineState == TtsEngineState.READY,
            ) { Text(stringResource(CoreR.string.set_voice_test_play)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(CoreR.string.common_action_close)) }
        },
    )
}

/**
 * 打开系统的「文字转语音输出」设置页。
 *
 * `Settings.ACTION_TTS_SETTINGS` **不是公开 API**（android.jar 里查不到），
 * 因此这里用字面量 action，并按候选顺序逐个尝试 —— 各家 ROM 的 action 字符串不统一，
 * 试不通就退回系统设置总页；再不行给用户一个明确提示（不能点了没反应）。
 */
private fun openTtsSettings(context: Context) {
    val candidates = listOf(
        "com.android.settings.TTS_SETTINGS",
        "android.settings.TTS_SETTINGS",
    )
    for (action in candidates) {
        try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: ActivityNotFoundException) {
            // 该 ROM 没有这个页面 → 试下一个
        }
    }
    try {
        context.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, CoreR.string.set_voice_test_open_settings_failed, Toast.LENGTH_SHORT).show()
    }
}

/** 引擎显示名：引擎名 + 包名（包名是排查问题时唯一可靠的信息），系统默认的加角标 */
@Composable
private fun engineLabel(engine: TtsEngineInfo): String {
    val badge = if (engine.isDefault) {
        " · " + stringResource(CoreR.string.set_voice_test_engine_default_badge)
    } else {
        ""
    }
    return "${engine.label} [${engine.name}]$badge"
}

/** 风格预设的本地化标签（枚举值不翻译，标签走 resources —— DEV §3.3 约定） */
@Composable
private fun TtsStylePreset.labelRes(): Int = when (this) {
    TtsStylePreset.NORMAL -> CoreR.string.set_voice_style_normal
    TtsStylePreset.CALM -> CoreR.string.set_voice_style_calm
    TtsStylePreset.BRIGHT -> CoreR.string.set_voice_style_bright
}

/** 播报结果的本地化文案 */
@Composable
private fun TtsSpeakOutcome.messageRes(): Int = when (this) {
    TtsSpeakOutcome.SPOKEN -> CoreR.string.set_voice_test_playing
    TtsSpeakOutcome.ENGINE_NOT_READY -> CoreR.string.set_voice_test_err_not_ready
    TtsSpeakOutcome.LANGUAGE_UNAVAILABLE -> CoreR.string.set_voice_test_err_language
    TtsSpeakOutcome.VOICE_UNAVAILABLE -> CoreR.string.set_voice_test_err_voice
    TtsSpeakOutcome.FAILED -> CoreR.string.set_voice_test_err_failed
}

/**
 * 音色显示名。
 *
 * 引擎给的音色名往往带后缀（`zh-CN-x-iaa#female_1-local`）→ 只展示可读部分；
 * 但**有些引擎的音色名就是语言代码**（真机：三个音色 name 都是 `zh`，
 * 只有 locale 不同）→ 此时只显示 locale，否则会出现「zh (zh)」这种没信息量的标签，
 * 而且**分不清是哪一条**。故：可读名与语言重复时只显示语言。
 */
@Composable
private fun voiceLabel(voice: TtsVoiceInfo): String {
    val readable = voice.name.substringAfterLast('#').substringBefore('#').ifBlank { voice.name }
    val base = if (readable.isBlank() || readable.equals(voice.locale, ignoreCase = true)) {
        voice.locale
    } else {
        "$readable (${voice.locale})"
    }
    return if (voice.requiresNetwork) {
        stringResource(CoreR.string.set_voice_test_voice_item_network, base)
    } else {
        stringResource(CoreR.string.set_voice_test_voice_item, base)
    }
}

/** 单选行（与设置页其他对话框的单选样式一致）；[subtitle] 为可选的补充说明（如实际参数值） */
@Composable
private fun ChoiceRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.padding(start = 4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 音调 / 语速倍率的显示格式（按当前语言格式化，小数点本地化） */
private fun formatFactor(value: Float, locale: Locale): String =
    String.format(locale, "%.2f", value)
