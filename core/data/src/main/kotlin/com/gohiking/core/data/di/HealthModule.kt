package com.gohiking.core.data.di

import com.gohiking.core.common.coroutine.ApplicationScope
import com.gohiking.core.data.impl.health.DatastoreDeviceCredentialSource
import com.gohiking.core.data.impl.health.DatastoreHuaweiAccountIdSource
import com.gohiking.core.data.impl.health.DriverReportedWearDeviceDetailRepository
import com.gohiking.core.data.impl.health.HealthRepositoryImpl
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.WearDeviceDetailRepository
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.driver.DeviceCredentialSource
import com.gohiking.core.wearable.driver.huawei.HuaweiAccountIdSource
import com.gohiking.core.wearable.driver.huawei.HuaweiDeviceInfoHub
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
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

        /**
         * **华为账号 ID 的来源**（PRD `F-WEAR-38` ①「手动录入」）—— **编排层**从 DataStore 读。
         *
         * ⚠ **驱动不能依赖 datastore**（依赖方向是 `core:data → core:wearable`）
         *   ⇒ 由本模块提供实现（接口在 `:core:wearable`），驱动只拿到一个不透明的账号字符串。
         * ⚠⚠ **账号是敏感凭据**：只存本机、不导出、不上传、不进日志（PRD `F-WEAR-38`）。
         *
         * ⚠ 审查修复：SPC-1-04 / SPC-7-02 —— 此前驱动侧是**写死的 `{ null }`**
         *   ⇒ `0x1A01` 永远跳过、`0x1A05` 永远只发空账号形态 ⇒ **账号录入链路不可达**。
         */
        @Provides
        @Singleton
        fun provideHuaweiAccountIdSource(
            settings: SettingsRepository,
            @ApplicationScope scope: CoroutineScope,
        ): HuaweiAccountIdSource = DatastoreHuaweiAccountIdSource(settings, scope)

        /**
         * **设备详情**（型号 / 固件 / 设备标识 / 已验证能力）—— **厂商中立**的契约。
         *
         * ⚠ 审查修复：STD-7-03 / SPC-7-12 —— 此前 feature 层直接 import 华为专有的
         *   `HuaweiDeviceInfoHub` ⇒ 违反 DEV §2.1（只有 `:core:data` 的 Impl 做跨模块编排）
         *   且换厂商时设备详情页恒为空 ⇒ 现在由本模块提供**厂商中立**的实现。
         */
        @Provides
        @Singleton
        fun provideWearDeviceDetailRepository(
            health: HealthRepository,
            deviceInfoHub: HuaweiDeviceInfoHub,
            @ApplicationScope scope: CoroutineScope,
        ): WearDeviceDetailRepository =
            DriverReportedWearDeviceDetailRepository(health, deviceInfoHub, scope)
    }
}
