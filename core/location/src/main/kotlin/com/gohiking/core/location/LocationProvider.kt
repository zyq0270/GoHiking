// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location

/** 定位修复（DEV §6.2）。坐标统一 GCJ-02：高德源不转，Fused 源必须先转 */
data class LocationFix(
    val lat: Double,
    val lng: Double,
    val altitudeM: Double?,
    val verticalAccuracyM: Float?,
    val mslAltitudeM: Double?, // API 34+ getMslAltitudeMeters（PRD 4.4.2 防线⑤）
    val accuracyM: Float,
    val speedMps: Float,
    val bearing: Float,
    val timestampMs: Long,
)

/**
 * 定位源接口（DEV §6.2）。fixes 用 SharedFlow：多消费者（会话 + 地图蓝点）可同时订阅。
 * 采样间隔：高精度 1000ms / 省电 3000ms（PRD 6.3.7）。
 */
interface LocationProvider {
    val fixes: kotlinx.coroutines.flow.Flow<LocationFix>
    val droppedCount: Int // 回调 Channel 丢点计数（DROP_OLDEST），会话结束 diagnostics 可见

    /**
     * 最近一次**有效定位**的墙钟时间（毫秒）；无有效定位时为 null。
     *
     * 带默认实现（恒 null），因此**不破坏任何既有实现**；主备切换源
     * SwitchingLocationProvider 会覆盖为主/备源任一出点的真实时间。
     * 供 UI `collectAsState` 及设备诊断 `DeviceStatus.observe` 订阅，判断「是否已出点 / 定位是否过期」。
     */
    val lastFixAtMs: kotlinx.coroutines.flow.StateFlow<Long?> get() = NO_FIX_FLOW

    fun start(intervalMs: Long): Unit
    fun stop(): Unit

    companion object {
        /** 恒 null 的默认流：不单独采集定位时间的实现共享此单一实例兜底 */
        val NO_FIX_FLOW: kotlinx.coroutines.flow.StateFlow<Long?> =
            kotlinx.coroutines.flow.MutableStateFlow(null)
    }
}
