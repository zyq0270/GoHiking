package com.gohiking.core.location.compass

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 罗盘三级可用性纯判定的 JVM 单测（DEV §5.3.3 降级链）。
 * 覆盖：相对朝向 / 绝对方位角 / 完全不可用，以及旋转矢量优先级。
 */
class CompassAvailabilityTest {

    @Test
    fun `有旋转矢量_相对朝向`() {
        assertEquals(
            CompassAvailability.RELATIVE_HEADING,
            CompassAvailability.of(hasRotationVector = true, hasAccelerometer = false, hasMagnetometer = false),
        )
    }

    @Test
    fun `旋转矢量优先于加速度与磁力计`() {
        assertEquals(
            CompassAvailability.RELATIVE_HEADING,
            CompassAvailability.of(hasRotationVector = true, hasAccelerometer = true, hasMagnetometer = true),
        )
    }

    @Test
    fun `无旋转矢量但加速度加磁力计齐备_绝对方位角`() {
        assertEquals(
            CompassAvailability.ABSOLUTE_BEARING,
            CompassAvailability.of(hasRotationVector = false, hasAccelerometer = true, hasMagnetometer = true),
        )
    }

    @Test
    fun `仅加速度或仅磁力计_完全不可用`() {
        assertEquals(
            CompassAvailability.UNAVAILABLE,
            CompassAvailability.of(hasRotationVector = false, hasAccelerometer = true, hasMagnetometer = false),
        )
        assertEquals(
            CompassAvailability.UNAVAILABLE,
            CompassAvailability.of(hasRotationVector = false, hasAccelerometer = false, hasMagnetometer = true),
        )
    }

    @Test
    fun `三种传感器皆无_完全不可用`() {
        assertEquals(
            CompassAvailability.UNAVAILABLE,
            CompassAvailability.of(hasRotationVector = false, hasAccelerometer = false, hasMagnetometer = false),
        )
    }

    @Test
    fun `枚举恰好三级`() {
        assertEquals(3, CompassAvailability.values().size)
    }
}
