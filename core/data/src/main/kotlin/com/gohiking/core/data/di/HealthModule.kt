package com.gohiking.core.data.di

import com.gohiking.core.data.impl.health.HealthRepositoryImpl
import com.gohiking.core.data.repository.HealthRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 健康设备接入的 Hilt 绑定（DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）。
 *
 * feature 模块只注入**接口** [HealthRepository]（`core/data/repository/`），
 * 不接触 `:core:wearable` 的驱动 —— 连接的唯一主人在 [HealthRepositoryImpl]。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class HealthModule {

    @Binds
    @Singleton
    abstract fun bindHealthRepository(impl: HealthRepositoryImpl): HealthRepository
}
