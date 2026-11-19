package com.gohiking.core.data.di

import com.gohiking.core.data.impl.health.DatastoreDeviceCredentialSource
import com.gohiking.core.data.impl.health.HealthRepositoryImpl
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.driver.DeviceCredentialSource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 健康设备接入的 Hilt 绑定（DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）。
 *
 * feature 模块只注入**接口** [HealthRepository]，
 * 不接触 `:core:wearable` 的驱动 —— 连接的唯一主人在 [HealthRepositoryImpl]。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class HealthModule {

    @Binds
    @Singleton
    abstract fun bindHealthRepository(impl: HealthRepositoryImpl): HealthRepository

    companion object {

        /**
         * **长期凭据的来源**（华为 authCode）—— **编排层**从 DataStore 读。
         *
         * ⚠ **驱动不能依赖 datastore**（依赖方向是 `core:data → core:wearable`）
         *   ⇒ 由本模块提供实现（接口在 `:core:wearable`），驱动只拿到不透明的凭据对象。
         * ⚠⚠ **凭据只存本机、不导出、不上传**（PRD F-WEAR-18）。
         */
        @Provides
        @Singleton
        fun provideDeviceCredentialSource(
            settings: SettingsRepository,
        ): DeviceCredentialSource = DatastoreDeviceCredentialSource(settings)
    }
}
