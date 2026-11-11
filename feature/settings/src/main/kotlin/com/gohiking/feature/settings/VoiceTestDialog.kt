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
import com.gohiking.core.common.tts.TtsSpeakOutcome
import com.gohiking.core.common.tts.TtsSpeaker
import com.gohiking.core.common.tts.TtsStylePreset
import com.gohiking.core.common.tts.TtsVoiceInfo
import com.gohiking.core.designsystem.theme.GhColors
import com.gohiking.core.resources.R as CoreR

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
    val speaker = remember(engineOverride) { TtsSpeaker(context, engineOverride) }
    // 面板关闭 → 释放引擎（否则 TTS 服务绑定与音频焦点悬着）
    DisposableEffect(speaker) { onDispose { speaker.shutdown() } }

    val engineState by speaker.engineState.collectAsStateWithLifecycle()
    var preset by remember { mutableStateOf(TtsStylePreset.NORMAL) }
    var voiceName by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<TtsSpeakOutcome?>(null) }
    val voices = remember(engineState) {
        if (engineState == TtsEngineState.READY) speaker.availableVoices() else emptyList()
    }

    val sampleText = stringResource(CoreR.string.tts_test_sample)

    AlertDialog(
        onDismissRequest = onDismiss,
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
                        GhColors.TextSecondary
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
                            color = GhColors.TextSecondary,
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
                        color = GhColors.TextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(
                        onClick = { openTtsSettings(context) },
                        modifier = Modifier.padding(top = 2.dp),
                    ) { Text(stringResource(CoreR.string.set_voice_test_open_tts_settings)) }
                } else if (engineState == TtsEngineState.READY && engineOverride != null) {
                    // 改选了引擎 → 告诉用户当前用的是哪个
                    val current = engines.firstOrNull { it.name == engineOverride }
                    Text(
                        text = stringResource(
                            CoreR.string.set_voice_test_engine_current,
                            current?.label ?: engineOverride.orEmpty(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = GhColors.TextSecondary,
                    )
                }

                // 待播报的固定文案（让用户知道会听到什么）
                Text(
                    text = stringResource(CoreR.string.set_voice_test_sample_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = GhColors.TextSecondary,
                )
                Text(
                    text = sampleText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = GhColors.TextPrimary,
                )

                // 风格预设
                Text(
                    text = stringResource(CoreR.string.set_voice_test_style_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = GhColors.TextSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                TtsStylePreset.entries.forEach { option ->
                    ChoiceRow(
                        title = stringResource(option.labelRes()),
                        selected = preset == option,
                        onClick = { preset = option },
                    )
                }

                // 设备可用音色（数量因设备而异；只有 1 个时不显示选择器）
                if (voices.size > 1) {
                    Text(
                        text = stringResource(CoreR.string.set_voice_test_voice_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = GhColors.TextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    voices.forEach { voice ->
                        ChoiceRow(
                            title = voiceLabel(voice),
                            selected = voiceName == voice.name,
                            onClick = { voiceName = voice.name },
                        )
                    }
                }

                // 播报结果反馈（可见反馈，见 KDoc）
                outcome?.let { result ->
                    Text(
                        text = stringResource(result.messageRes()),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result == TtsSpeakOutcome.SPOKEN) {
                            GhColors.TextSecondary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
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
                        voiceName = voiceName,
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

/** 音色显示名：引擎给的标识往往很长（`zh-CN-x-iaa#female_1-local`）→ 只展示可读部分 + 联网标记 */
@Composable
private fun voiceLabel(voice: TtsVoiceInfo): String {
    val readable = voice.name.substringAfterLast('#').substringBefore('#').ifBlank { voice.name }
    return if (voice.requiresNetwork) {
        stringResource(CoreR.string.set_voice_test_voice_item_network, readable, voice.locale)
    } else {
        stringResource(CoreR.string.set_voice_test_voice_item, readable, voice.locale)
    }
}

/** 单选行（与设置页其他对话框的单选样式一致） */
@Composable
private fun ChoiceRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}
