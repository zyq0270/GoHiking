package com.gohiking.feature.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.datastore.SettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 记录页取健康设备契约的入口（DEV §2.1：**feature 只依赖 Repository 接口**，不碰厂商驱动）。
 *
 * 为什么用 `@EntryPoint` 而不是让 app 层传参：
 * `app/` 是别人的写域（接线层不能改），而健康设备契约已经由 Hilt 绑在 `SingletonComponent` 上
 * ⇒ feature 侧自己用 `@EntryPoint` 取**接口**是最省事、且不新增 app 依赖的做法。
 *
 * 取不到时返回 null（调用方**优雅降级**：不画设备卡，其余功能照常）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WearFeatureEntryPoint {
    fun healthRepository(): HealthRepository
    fun settingsRepository(): SettingsRepository
}

/** 记录页要用的两个契约（健康设备 + 设置）。 */
internal data class WearFeature(
    val health: HealthRepository,
    val settings: SettingsRepository,
)

/** 取健康设备契约；Hilt 不可用时返回 null ⇒ 记录页不画设备卡（绝不崩溃）。 */
@Composable
internal fun rememberWearFeature(): WearFeature? {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val ep = EntryPointAccessors.fromApplication(
                context.applicationContext,
                WearFeatureEntryPoint::class.java,
            )
            WearFeature(ep.healthRepository(), ep.settingsRepository())
        }.getOrNull()
    }
}
