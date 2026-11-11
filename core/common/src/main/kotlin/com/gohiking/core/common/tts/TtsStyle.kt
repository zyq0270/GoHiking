package com.gohiking.core.common.tts

/**
 * 语音风格（音调 + 语速）——纯 Kotlin 数据，无 Android 依赖，可 JVM 单测。
 *
 * ## 平台能力边界（已用 android-35 SDK 的 `javap` 逐个核实）
 * - `TextToSpeech.setPitch(float)` / `setSpeechRate(float)`：API 21+；
 *   框架侧对越界值做**静默截断**（不抛异常），故本层显式 clamp 到 [PITCH_MIN, PITCH_MAX]。
 * - 区间取 0.5–2.0：Google TTS / AOSP TTS 的实测可用范围；超出后部分引擎会失真或直接不出声。
 * - `TextToSpeech.getVoices()` / `setVoice(Voice)`：API 21+，**必须先 `setLanguage()`**
 *   （引擎只返回当前语言下的音色），且 `setLanguage()` 会重置已选音色 → 调用顺序固定为
 *   `setLanguage → setVoice → setPitch/setSpeechRate → speak`。
 *
 * ## 为什么音色（Voice）不写进本层
 * 音色是**设备相关**的：装了什么 TTS 引擎、引擎里下了哪些语言包，决定了可用音色集合，
 * 换台手机 / 换个 ROM 结果就不同，且需要联网下载。故音色只在运行时枚举（见 [TtsVoiceInfo]），
 * 不参与本层的持久化语义；本层只管**与设备无关**的音调与语速。
 */
data class TtsStyle(
    /** 音调：1.0 = 原始；越小越低沉，越大越尖亮。 */
    val pitch: Float = PITCH_NORMAL,
    /** 语速：1.0 = 原始；越小越慢，越大越快。 */
    val speechRate: Float = RATE_NORMAL,
) {
    /** 夹到平台可用区间（越界值框架会静默截断，这里显式夹住，避免行为不可预期）。 */
    fun clamped(): TtsStyle = TtsStyle(
        pitch = pitch.coerceIn(PITCH_MIN, PITCH_MAX),
        speechRate = speechRate.coerceIn(RATE_MIN, RATE_MAX),
    )

    companion object {
        const val PITCH_MIN = 0.5f
        const val PITCH_MAX = 2.0f
        const val PITCH_NORMAL = 1.0f
        const val RATE_MIN = 0.5f
        const val RATE_MAX = 2.0f
        const val RATE_NORMAL = 1.0f
    }
}

/**
 * 预设语音风格（设置页「语音风格」下拉的选项）。
 *
 * 命名面向**登山播报**场景，而不是通用 TTS 参数：
 * - NORMAL 正常播报：**不施加任何音调/语速调整**，沿用引擎（= 系统）默认，
 *   与提醒链路实际播报效果完全一致 → 作为对比基准；
 * - CALM  沉稳播报：降音调 + 慢语速，适合长距离报点（不惊扰、不抢注意力）；
 * - BRIGHT 轻快播报：高音调 + 快语速，适合短促的方向 / 到达提示（嘈杂环境更易被注意到）。
 *
 * 三档只动音调与语速（平台保证可用），不动音色（设备相关，见 [TtsStyle] 注释）。
 *
 * ## ⚠ 参数幅度必须**明显可辨**（2026-11-11 真机反馈订正）
 * 原值 CALM 0.88/0.92、BRIGHT 1.15/1.08 相对基准 1.0 只有 **±8~15%** 的偏差，
 * 在「一句短文案」上人耳基本分辨不出 → 用户真机反馈「**选择哪个风格，播放出的风格都一样**」。
 * 现改为 **±20~25%**（音调与语速同时拉开），差异一眼可辨；
 * `TtsStyleTest` 加了一条断言把这个下限**锁住**，防止将来又被调回「听不出来」的值。
 */
enum class TtsStylePreset(
    /** 稳定标识（用于持久化 / 传输；枚举值不翻译，标签走 resources）。 */
    val id: String,
    /**
     * 该预设的音调语速参数。
     * **null = 不施加任何调整**，沿用引擎默认（与提醒链路一致，作为对比基准）。
     */
    val style: TtsStyle?,
) {
    NORMAL("normal", null),
    CALM("calm", TtsStyle(pitch = 0.78f, speechRate = 0.80f)),
    BRIGHT("bright", TtsStyle(pitch = 1.25f, speechRate = 1.22f)),
    ;

    companion object {
        /** 按 id 解析；未知 id 降级为 [NORMAL]（未知枚举值一律降级，DEV §3.3 约定）。 */
        fun fromId(id: String?): TtsStylePreset =
            entries.firstOrNull { it.id == id } ?: NORMAL
    }
}
