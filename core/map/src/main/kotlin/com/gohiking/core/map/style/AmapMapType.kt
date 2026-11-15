package com.gohiking.core.map.style

import com.amap.api.maps.AMap

/**
 * 「主题 × 用户地图类型」→ 高德 `mapType` 的**唯一映射点**。
 *
 * 背景（PRD 2080）：深色主题下，地图底图必须切成高德的夜间样式，
 * 否则整屏深色 UI 里摊着一张白底地图，非常突兀。此前全仓没有「主题 → 地图样式」的桥接，
 * 主题切深色后地图纹丝不动，就是缺了这一层。
 *
 * 映射语义（就这四条，不额外发明）：
 *
 * | 主题   | 用户地图类型 | 高德 mapType            |
 * |--------|--------------|------------------------|
 * | 浅色   | 标准         | `MAP_TYPE_NORMAL`       |
 * | 浅色   | 卫星         | `MAP_TYPE_SATELLITE`    |
 * | 深色   | 标准         | `MAP_TYPE_NIGHT`        |
 * | 深色   | 卫星         | `MAP_TYPE_NAVI_NIGHT`   |
 *
 * 纯函数，不碰 Android / 高德运行时，可直接跑 JVM 单测。
 *
 * ⚠ `AMap.MAP_TYPE_*` 在高德三合一 SDK（3dmap 10.0.700）里是 `public static final int`
 * 且带 `ConstantValue` 属性（javap -v 实测），**编译期常量**：Kotlin 会内联，
 * 因此本文件与它的单测都不需要在运行时加载 `AMap` 类（无 Android 环境也能断言）。
 */
object AmapMapType {

    /** 深色主题 + 卫星图 → 高德夜间卫星样式（`AMap.MAP_TYPE_NAVI_NIGHT`） */
    const val NIGHT_SATELLITE: Int = AMap.MAP_TYPE_NAVI_NIGHT

    /**
     * 主题 × 用户地图类型 → 高德 mapType。
     *
     * @param dark 当前是否为深色主题
     * @param satellite 用户是否选了卫星底图（设置项 PRD 6.7「地图类型」= satellite）
     */
    fun of(dark: Boolean, satellite: Boolean): Int = when {
        dark && satellite -> AMap.MAP_TYPE_NAVI_NIGHT
        dark -> AMap.MAP_TYPE_NIGHT
        satellite -> AMap.MAP_TYPE_SATELLITE
        else -> AMap.MAP_TYPE_NORMAL
    }
}
