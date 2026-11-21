// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.common.haptics

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import timber.log.Timber

/**
 * 打点触觉反馈（F-REC-35）。
 *
 * 三种强度刻意区分，让用户不看屏也能分辨发生了什么：
 * - [tap]：手动标记 / 提醒打点 —— 一下短震（20 ms）；
 * - [doubleTap]：登顶点 —— 两下短震（18 ms + 90 ms 间隔 + 18 ms），与普通打点区分开。
 *
 * 约定：
 * - **不做任何权限假设**：调用方负责「用户是否关闭了震动开关」（设置项 `alert_vibrate`），
 *   本类只负责「怎么震」；
 * - **失败静默**：部分设备无马达 / 系统禁用了触觉反馈 / 省电模式屏蔽震动，一律 `runCatching`
 *   吞掉并记日志 —— 打点是主功能，不能因为震不出来就崩或阻断。
 */
object GhHaptics {

    private const val TAP_MS = 20L
    private const val SUMMIT_MS = 18L
    private const val SUMMIT_GAP_MS = 90L
    private const val BEEP_MS = 90
    private const val TONE_VOLUME = 70

    /** 一下短震：手动标记 / 距离·海拔提醒打点 */
    fun tap(context: Context) = vibrate(context, longArrayOf(0, TAP_MS))

    /** 两下短震：登顶点（与普通打点区分） */
    fun doubleTap(context: Context) =
        vibrate(context, longArrayOf(0, SUMMIT_MS, SUMMIT_GAP_MS, SUMMIT_MS))

    /**
     * 登顶点完整反馈（F-REC-35 原文「震动反馈 **+ 短提示音**」）：两下短震 + 一声提示音。
     *
     * 提示音走 [ToneGenerator]（无音频资源、不打断正在播放的语音播报）；
     * 铃声通道被静音时自然无声，属预期行为，不做规避。
     */
    fun summit(context: Context): Unit {
        doubleTap(context)
        beep()
    }

    /** 短提示音（90 ms）；ToneGenerator 进程内复用，创建失败则永久静默 */
    private val tone: ToneGenerator? by lazy {
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, TONE_VOLUME) }.getOrNull()
    }

    private fun beep(): Unit {
        runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, BEEP_MS) }
            .onFailure { Timber.w(it, "提示音失败（忽略）") }
    }

    private fun vibrate(context: Context, pattern: LongArray): Unit {
        if (!hasVibrator(context)) return
        runCatching {
            val effect = VibrationEffect.createWaveform(pattern, -1)
            vibrator(context)?.vibrate(effect)
        }.onFailure { Timber.w(it, "震动失败（忽略，不影响打点）") }
    }

    private fun hasVibrator(context: Context): Boolean = runCatching {
        vibrator(context)?.hasVibrator() == true
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
}
