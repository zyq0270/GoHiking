package com.gohiking.feature.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.gohiking.core.data.repository.HealthRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 记录详情页取健康数据契约的入口（DEV §2.1：**feature 只依赖 Repository 接口**）。
 *
 * 取不到时返回 null ⇒ 记录详情的「健康数据」区块**整块不出现**（WEARABLE §9.5）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WearFeatureEntryPoint {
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
                WearFeatureEntryPoint::class.java,
            ).healthRepository()
        }.getOrNull()
    }
}
