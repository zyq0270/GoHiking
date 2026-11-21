// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.map.style

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [AmapMapType] 的四种主题 × 地图类型组合断言。
 *
 * 期望值直接写 int，来源是高德三合一 SDK（3dmap 10.0.700）的编译期常量
 * （javap -v 实测带 `ConstantValue` 属性）：
 * `MAP_TYPE_NORMAL=1` / `MAP_TYPE_SATELLITE=2` / `MAP_TYPE_NIGHT=3` / `MAP_TYPE_NAVI_NIGHT=6`。
 * 因为是编译期常量，Kotlin 侧会内联，本单测**不需要 Android 环境**、也不会加载 `AMap` 类。
 */
class AmapMapTypeTest {

    /** 浅色主题 + 标准底图 → 标准底图 */
    @Test
    fun 浅色主题_标准底图_映射为MAP_TYPE_NORMAL(): Unit {
        assertEquals(1, AmapMapType.of(dark = false, satellite = false))
    }

    /** 浅色主题 + 卫星底图 → 卫星底图 */
    @Test
    fun 浅色主题_卫星底图_映射为MAP_TYPE_SATELLITE(): Unit {
        assertEquals(2, AmapMapType.of(dark = false, satellite = true))
    }

    /** 深色主题 + 标准底图 → 夜间底图 */
    @Test
    fun 深色主题_标准底图_映射为MAP_TYPE_NIGHT(): Unit {
        assertEquals(3, AmapMapType.of(dark = true, satellite = false))
    }

    /** 深色主题 + 卫星底图 → 夜间卫星底图 */
    @Test
    fun 深色主题_卫星底图_映射为MAP_TYPE_NAVI_NIGHT(): Unit {
        assertEquals(6, AmapMapType.of(dark = true, satellite = true))
    }

    /** 常量 NIGHT_SATELLITE 与「深色 + 卫星」的映射结果一致 */
    @Test
    fun NIGHT_SATELLITE常量与映射结果一致(): Unit {
        assertEquals(AmapMapType.of(dark = true, satellite = true), AmapMapType.NIGHT_SATELLITE)
        assertEquals(6, AmapMapType.NIGHT_SATELLITE)
    }
}
