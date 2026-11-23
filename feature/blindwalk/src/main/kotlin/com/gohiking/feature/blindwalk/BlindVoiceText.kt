package com.gohiking.feature.blindwalk

import android.content.Context
import com.gohiking.core.data.blind.BlindVoice
import com.gohiking.core.resources.R as CoreR

/**
 * 盲步播报文案映射（盲步 F-BLIND-08）。
 *
 * 播报文案与屏幕文案分开（PRD 9.7.2），全部走 `core/resources` 的 `tts_blind_*`，
 * 语言跟随 App 当前语言（TtsSpeaker 每次播报前重设 locale）。
 */
fun blindVoiceText(context: Context, voice: BlindVoice): String = when (voice) {
    is BlindVoice.Remaining -> context.getString(CoreR.string.tts_blind_remaining, voice.meters)

    is BlindVoice.Arrived -> voice.placeName?.takeIf { it.isNotBlank() }
        ?.let { context.getString(CoreR.string.tts_blind_arrived_place, it) }
        ?: context.getString(CoreR.string.tts_blind_arrived)

    is BlindVoice.Direction -> context.getString(directionRes(voice.relativeDeg))
}

/**
 * 相对角 → 八向播报文案。
 *
 * 相对角：0 = 正前方，顺时针增大，范围 -180~+180。
 * 分界取每 45° 的中点（22.5°），与罗盘的八向划分一致。
 *
 * ⚠ **同一份口径**：屏幕阅读器（TalkBack）的无障碍语义也用它 ⇒ 念出来的方向
 * 与语音播报**永远一致**（不再另写一套「前方偏左」之类的措辞）。
 */
internal fun directionRes(relativeDeg: Int): Int {
    val a = ((relativeDeg % 360) + 360) % 360
    return when {
        a < 22.5 || a >= 337.5 -> CoreR.string.tts_blind_direction_front
        a < 67.5 -> CoreR.string.tts_blind_direction_front_right
        a < 112.5 -> CoreR.string.tts_blind_direction_right
        a < 157.5 -> CoreR.string.tts_blind_direction_back_right
        a < 202.5 -> CoreR.string.tts_blind_direction_back
        a < 247.5 -> CoreR.string.tts_blind_direction_back_left
        a < 292.5 -> CoreR.string.tts_blind_direction_left
        else -> CoreR.string.tts_blind_direction_front_left
    }
}
