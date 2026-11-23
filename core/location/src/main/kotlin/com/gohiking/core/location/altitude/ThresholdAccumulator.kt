// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.altitude

/**
 * 阈值法累加器（DEV §4.3.1）：只有相对上一次确认点的变化超过阈值才计入，并重置锚点。
 *
 * ⚠ 统计累加器（3m/10m）与打点累加器（默认 100m，无气压计下限 30m）是【两个独立实例】
 * （DEV 冻结决策 5）——不要合成一个。anchor 在暂停/继续时保留，恢复后不把中断段位移计入。
 */
class ThresholdAccumulator(private val thresholdM: Double) {
    private var anchor: Double? = null
    var ascent = 0.0
        private set
    var descent = 0.0
        private set

    /**
     * @return 是否发生了计入（用于触发打点判断）。
     *
     * ## ⚠ 为什么**没有**加回差（hysteresis）—— 复核结论（2026-11-23）
     *
     * 曾怀疑「`anchor` 直接取当前极值 ⇒ 没有回差 ⇒ 阈值附近抖动能反复虚增累计爬升」。
     * 但按**完整上游链路**实测（9 点中值滤波 + GPS_ONLY 的 10 m 精度门限 + 10 秒稳定确认
     * + 本类的阈值），静止 30 分钟在 σ=4/8/15 m 的垂直噪声下**伪爬升均为 0**。
     *
     * 而且「103→100→103」这类序列在物理上**确实**是爬了 3 m、降了 3 m ——
     * 计入它不是 bug。反过来，若给锚点加回退（`anchor = a - k·threshold`）
     * 或把累加改成 `ascent += delta - threshold`，会让**每次真实爬升都少算**
     * （1 公里上升 10 段 ⇒ 少算 10 × threshold 米），那是更严重的数据错误。
     *
     * ⇒ 保持「`ascent += delta`、`anchor` 取当前值」这一标准阈值累加器语义。
     *   ⚠ 如果将来真机数据表明存在阈值抖动型虚增，正确做法是**提高阈值**或
     *   **加强上游滤波**，而不是在这里引入会系统性少算的回差。
     */
    fun accept(altitudeM: Double): Boolean {
        val a = anchor ?: run { anchor = altitudeM; return false }
        val delta = altitudeM - a
        return when {
            delta >= thresholdM -> { ascent += delta; anchor = altitudeM; true }
            delta <= -thresholdM -> { descent += -delta; anchor = altitudeM; true }
            else -> false
        }
    }

    /** 崩溃恢复回灌锚点与已累计值（recording_state.statAnchorM 等） */
    fun restore(restoredAnchor: Double?, restoredAscent: Double, restoredDescent: Double): Unit {
        anchor = restoredAnchor
        ascent = restoredAscent
        descent = restoredDescent
    }

    fun currentAnchor(): Double? = anchor

}
