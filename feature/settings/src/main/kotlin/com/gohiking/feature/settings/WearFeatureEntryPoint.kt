package com.gohiking.feature.settings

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
 * 设置页取健康设备契约的入口（DEV §2.1：**feature 只依赖 Repository 接口**）。
 *
 * `app/` 是别人的写域 ⇒ 健康设备契约由本模块自己用 `@EntryPoint` 取**接口**，
 * 取不到时返回 null（调用方优雅降级：隐藏「健康设备」入口，其余设置照常）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WearFeatureEntryPoint {
    fun healthRepository(): HealthRepository
    fun settingsRepository(): SettingsRepository
}

/** 设置页要用的两个契约。 */
internal data class WearFeature(
    val health: HealthRepository,
    val settings: SettingsRepository,
)

/** 取健康设备契约；Hilt 不可用时返回 null。 */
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
