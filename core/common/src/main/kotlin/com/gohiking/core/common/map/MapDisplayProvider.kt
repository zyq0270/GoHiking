// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.common.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 地图显示设置（PRD 6.7「地图」分组三项）的进程内单例。
 *
 * **背景**：`map_type` / `map_track_width` / `map_show_media_cluster` 三项在 v0.7.0 前
 * 只写 DataStore、**没有任何业务读者** —— 用户在设置里改了，地图纹丝不动（拨了个寂寞）。
 * 这里把三项收敛成一处可观察状态，由接线层（`MainActivity`）在 settings 变化时同步，
 * 各地图页订阅 [style] 即可即时生效（同 `DisplayUnitProvider` 的做法）。
 *
 * 约定：
 * - **枚举值不翻译**（DEV 决策 8）：`"normal"` / `"satellite"` / `"thin"` / `"medium"` / `"thick"`
 *   是协议值，展示文案在 `core:resources`；
 * - 线宽取 **6 / 8 / 10 dp**，默认 medium = 8 dp，与 PRD F-REC-03 的「轨迹线宽 8dp」一致，
 *   所以「没改过设置」的用户看到的就是原来的粗细（零视觉回归）。
 */
data class MapStyle(
    val mapType: String = TYPE_NORMAL,
    val trackWidthDp: Float = 8f,
    val showMediaCluster: Boolean = true,
) {
    companion object {
        const val TYPE_NORMAL = "normal"
        const val TYPE_SATELLITE = "satellite"

        /** 设置里的线宽档位 → 实际 dp（默认 medium = 8dp，对齐 F-REC-03） */
        fun trackWidthDpOf(name: String): Float = when (name) {
            "thin" -> 6f
            "thick" -> 10f
            else -> 8f
        }
    }
}

object MapDisplayProvider {

    private val _style = MutableStateFlow(MapStyle())

    /** 可观察的地图显示设置；地图页 `collectAsStateWithLifecycle()` 订阅后改设置即时生效 */
    val style: StateFlow<MapStyle> = _style.asStateFlow()

    /** 同步读取（非组合环境，如 MapView 初始化回调） */
    val current: MapStyle get() = _style.value

    fun update(style: MapStyle): Unit {
        _style.value = style
    }

    /** 仅供测试 */
    fun reset(): Unit {
        _style.value = MapStyle()
    }
}
