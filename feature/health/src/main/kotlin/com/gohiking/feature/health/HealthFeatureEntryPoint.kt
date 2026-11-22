package com.gohiking.feature.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.SleepRepository
import com.gohiking.core.datastore.SettingsRepository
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

/**
 * 健康页取**睡眠仓储**的入口（⚠ **单独一个 `@EntryPoint`** ⇒ 与健康仓储**互不牵连**）。
 *
 * ## ⚠⚠ 为什么必须单独一个入口
 *
 * Dagger 的 `@EntryPoint` 实现是**整体构造**的 ⇒ 若把睡眠放进 [HealthFeatureEntryPoint]
 * ⇒ 一旦睡眠没被绑定 ⇒ **整个健康仓储也取不到** ⇒ 健康页会退化成「暂不可用」
 * ⇒ ⇒ 睡眠这条路**单独失败、单独降级**（⚠ 睡眠没有 ⇒ 只是那一行显示「无数据」）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface SleepFeatureEntryPoint {
    fun sleepRepository(): SleepRepository
}

/**
 * 健康页取**设置**的入口（⚠ 审查整改：**D-151** —— 睡眠阶段优先级）。
 *
 * ⚠ **为什么单独一个入口**：与睡眠仓储同理 ⇒ 设置没绑定 ⇒ **只影响阶段优先级**
 *   （退回缺省顺序）⇒ ⇒ 睡眠数据**照常读**（⚠ 不牵连）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface HealthSettingsEntryPoint {
    fun settingsRepository(): SettingsRepository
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

/**
 * 取睡眠仓储；Hilt 不可用 / 没绑定时返回 null。
 *
 * ⚠ null ⇒ 健康页睡眠那一行显示「无数据」+ 图显示空态占位（⚠ **不崩、也不假装有数据**）。
 */
@Composable
internal fun rememberSleepRepository(): SleepRepository? {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                SleepFeatureEntryPoint::class.java,
            ).sleepRepository()
        }.getOrNull()
    }
}

/**
 * 取设置仓储（⚠ 睡眠阶段优先级）；Hilt 不可用 / 没绑定时返回 null。
 *
 * ⚠ null ⇒ 睡眠阶段优先级**退回缺省**（深睡 > 浅睡 > 快速眼动 > 清醒）⇒ **不崩、也不乱排**。
 */
@Composable
internal fun rememberSettingsRepository(): SettingsRepository? {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                HealthSettingsEntryPoint::class.java,
            ).settingsRepository()
        }.getOrNull()
    }
}
