// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.sampler

import com.gohiking.core.location.LocationFix
import com.gohiking.core.location.geo.GeoMath

/**
 * 轨迹采样器（PRD 6.3.7）：
 * - 最小位移过滤：与上一入库点位移 < 3m 不入库（静止时不产生海量重复点）
 * - accuracy > 50m 标记低质量（quality=1），参与绘制但**不参与距离与爬升统计**
 * - 速度 > 30 km/h 标记异常（quality=2），**不参与距离统计**
 * - SDK speed 优先，为 0 或缺失时用差分值（DEV §4.2）
 */
class TrackSampler(
    private val minDisplacementM: Double = 3.0,
    private val lowAccuracyThresholdM: Float = 50f,
    private val abnormalSpeedMps: Double = 30.0 * 1000 / 3600,
) {
    /** 打完质量标记的入库点 */
    data class Sample(val fix: LocationFix, val quality: Int) // 0=正常 1=低精度 2=异常速度

    private var lastAccepted: LocationFix? = null

    /** @return null = 不入库（位移过小） */
    fun accept(fix: LocationFix): Sample? {
        val last = lastAccepted
        val displacement = last?.let {
            GeoMath.distanceMeters(it.lat, it.lng, fix.lat, fix.lng)
        } ?: Double.MAX_VALUE
        if (displacement < minDisplacementM) return null

        val speed = if (last == null || fix.speedMps > 0f) {
            fix.speedMps.toDouble()
        } else {
            val dtMs = (fix.timestampMs - last.timestampMs).coerceAtLeast(0)
            GeoMath.speedMps(displacement, dtMs)
        }

        val quality = when {
            fix.accuracyM > lowAccuracyThresholdM -> 1
            speed > abnormalSpeedMps -> 2
            else -> 0
        }
        val tagged = fix.copy(speedMps = speed.toFloat())
        // ⚠⚠ 审查修复：**低精度点不得成为位移基准**。
        //   原实现无条件 `lastAccepted = tagged` ⇒ quality=1（accuracy > 50 m）的点成了
        //   下一个 3 m 门限的基准：
        //   ① 坏点离真实位置几十上百米 ⇒ 随后的好点「看起来移动了一大段」并参与统计；
        //   ② 坏点若正好落在用户当前位置 3 m 内 ⇒ 随后所有好点都被门限丢弃。
        //   ⇒ 基准只由 quality==0 的点维护（坏点**仍然入库**，只是不当基准）。
        if (quality == 0) lastAccepted = tagged
        return Sample(tagged, quality)
    }

    /** 崩溃恢复时重置位移基准（不把恢复点与中断点连线） */
    fun reset(): Unit {
        lastAccepted = null
    }
}
