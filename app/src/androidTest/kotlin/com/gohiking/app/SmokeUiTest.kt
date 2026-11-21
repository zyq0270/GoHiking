// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gohiking.core.resources.R as CoreR
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI 冒烟基线（v0.7.0）：同意隐私门 → 关掉首次权限引导 → 底部 Tab 可见。
 * 用当前 locale 下真实 stringResource 文案做断言，故语言切换不影响本用例。
 *
 * ⚠ 本任务按分工**不改 app/build.gradle.kts**。需要集成层补以下依赖后
 * `:app:assembleDebugAndroidTest` 才能编译 / 运行（CI 的 instrumentation job 默认
 * `if: false`，未补依赖不会影响 release / test / lint 三个 job）：
 *
 * ```
 * androidTestImplementation(platform(libs.androidx.compose.bom))
 * androidTestImplementation("androidx.compose.ui:ui-test-junit4")
 * androidTestImplementation("androidx.test.ext:junit:1.2.1")
 * androidTestImplementation(libs.androidx.test.runner)
 * debugImplementation("androidx.compose.ui:ui-test-manifest")
 * ```
 *
 * 用例已写好但**未运行**（需 self-hosted runner + Android emulator）。
 */
@RunWith(AndroidJUnit4::class)
class SmokeUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun afterPrivacyConsent_bottomTabBarIsVisible(): Unit {
        val activity = composeTestRule.activity
        val agreeLabel = activity.getString(CoreR.string.common_privacy_agree)
        val laterLabel = activity.getString(CoreR.string.guide_later)
        val mapTabLabel = activity.getString(CoreR.string.common_tab_map)

        // 隐私门（AlertDialog）：冷启动后从 DataStore 读到未同意
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText(agreeLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(agreeLabel).performClick()

        // P-01 首次权限引导页：点「稍后设置」回到主 Tab 页
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText(laterLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(laterLabel).performClick()

        // 主 Tab 页：底部 Tab 常驻（地图 / 计划 / 记录 / 我的）
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText(mapTabLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(mapTabLabel).assertIsDisplayed()
    }
}
