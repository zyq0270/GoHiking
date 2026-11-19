package com.gohiking.feature.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.gohiking.core.data.repository.HealthRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 健康页取健康数据契约的入口（DEV §2.1：**feature 只依赖 Repository 接口**）。
 *
 * 与 `feature:history` / `feature:settings` 同款：feature 模块不参与 Dagger 图的构造，
 * 只在组合期通过 `@EntryPoint` 从 `SingletonComponent` 里**取**已绑定的实现。
 * 这样 `:core:data` 换实现、`HealthRepositoryImpl` 内部改连接编排，本模块都不用动。
 *
 * ⚠ 取不到时返回 null（Hilt 不可用 / 非 App 环境，如 Compose Preview）⇒ 页面显示
 * 「健康数据暂不可用」，**不崩、也不伪造一个空仓库**（假的空仓库会让页面看起来「一切正常但没数据」）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface HealthFeatureEntryPoint {
    fun healthRepository(): HealthRepository
}

/** 取健康数据契约；Hilt 不可用时返回 null。 */
@Composable
internal fun rememberHealthRepository(): HealthRepository? {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                HealthFeatureEntryPoint::class.java,
            ).healthRepository()
        }.getOrNull()
    }
}
