// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.common.logging

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [stableTag] 的 JVM 单测（纯逻辑，**零 Android 依赖**）。
 *
 * 只测纯函数，不实例化 [GhTimberTree]：后者继承 `Timber.DebugTree`，
 * 其 `log()` 会打到 Android 框架日志 —— 在本地 JVM 单测里会抛 "not mocked"。
 * tag 的计算逻辑已全部下沉到 [stableTag]，所以这里覆盖到位。
 *
 * 覆盖：合成 lambda 类名（`$` 后缀）、无 `$` 的普通类名、多层 `$`、带包名的全限定类名、边界。
 */
class GhTimberTreeTest {

    @Test
    fun `stableTag - 合成 lambda 类名去掉美元符之后的部分`() {
        assertEquals("HuaweiHealthDriver", stableTag("HuaweiHealthDriver\$connect"))
        assertEquals("HuaweiSession", stableTag("HuaweiSession\$samples"))
        assertEquals("HuaweiSession", stableTag("HuaweiSession\$awaitResponseOrNull"))
        assertEquals("HuaweiRfcommChannel", stableTag("HuaweiRfcommChannel\$1"))
        assertEquals("HealthRepositoryImpl", stableTag("HealthRepositoryImpl\$persistAmbientSample"))
    }

    @Test
    fun `stableTag - 本来就是外层类名则原样返回`() {
        assertEquals("HuaweiHealthDriver", stableTag("HuaweiHealthDriver"))
        assertEquals("HuaweiRfcommChannel", stableTag("HuaweiRfcommChannel"))
    }

    @Test
    fun `stableTag - 只去掉第一个美元符之后的全部`() {
        assertEquals("Some", stableTag("Some\$Outer\$1"))
        assertEquals("Some", stableTag("Some\$Outer"))
        assertEquals("Some", stableTag("Some\$1"))
    }

    @Test
    fun `stableTag - 全限定类名先去掉包名再取外层类名`() {
        assertEquals(
            "HuaweiSession",
            stableTag("com.gohiking.core.wearable.driver.huawei.HuaweiSession\$samples"),
        )
        assertEquals(
            "HuaweiSession",
            stableTag("com.gohiking.core.wearable.driver.huawei.HuaweiSession"),
        )
    }

    @Test
    fun `stableTag - 边界输入不崩且结果稳定`() {
        assertEquals("", stableTag(""))
        assertEquals("", stableTag("\$1"))
        assertEquals("gohiking", stableTag("com.gohiking")) // 只取最后一段
    }
}
