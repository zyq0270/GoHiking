package com.gohiking.core.data.di

import com.gohiking.core.common.coroutine.ApplicationScope
import com.gohiking.core.data.alert.AlertSettingsProvider
import com.gohiking.core.data.alert.DataStoreAlertSettingsProvider
import com.gohiking.core.datastore.DataStoreSettingsRepository
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.location.LocationProvider
import com.gohiking.core.location.source.AmapLocationSource
import com.gohiking.core.location.source.FusedLocationSource
import com.gohiking.core.location.altitude.AltitudeFuserFactory
import com.gohiking.core.location.altitude.RealAltitudeFuserFactory
import com.gohiking.core.location.compass.CompassProviderFactory
import com.gohiking.core.location.compass.RotationVectorCompassProvider
import com.gohiking.core.location.source.SwitchingLocationProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import android.content.Context
import dagger.Binds
import dagger.hilt.android.qualifiers.ApplicationContext

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /** 应用级协程作用域（会话/服务内长生命周期任务用） */
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 设置仓储（F-SET-01）：DataStore 实现需要 @ApplicationContext（裸 Context 在 datastore 模块无 hilt 注解依赖） */
    @Provides
    @Singleton
    fun provideSettingsRepository(@ApplicationContext context: Context): SettingsRepository =
        DataStoreSettingsRepository(context)

    /** 主备切换定位（DEV D-08）：高德主 + Fused 备（GMS 不可用时备源为 null，运行时降级） */
    @Provides
    @Singleton
    fun provideSwitchingLocationProvider(
        @ApplicationContext context: Context,
        primary: AmapLocationSource,
        @ApplicationScope scope: CoroutineScope,
    ): SwitchingLocationProvider =
        SwitchingLocationProvider(
            primary = primary,
            backup = if (FusedLocationSource.isAvailable(context)) FusedLocationSource(context) else null,
            scope = scope,
        )

    /**
     * 海拔融合器**工厂**（文档审阅 H-3 / D10）：`AltitudeFuser` 有逐场状态，
     * `RecordingSession` 必须每场新建而不是持有实例；接口化同时让单测可注入
     * `FakeAltitudeFuserFactory`。
     */
    @Provides
    @Singleton
    fun provideAltitudeFuserFactory(): AltitudeFuserFactory = RealAltitudeFuserFactory

    /**
     * 罗盘**工厂**（盲步 F-BLIND-06）：每场盲步新建一个 [RotationVectorCompassProvider]
     * ——它构造时读取当前屏幕旋转做坐标重映射，且传感器监听只应在盲步行走期间存活。
     * 设备没有 `TYPE_ROTATION_VECTOR` 时工厂仍返回实例，由实现自己把 `available` 报 false，
     * UI 走「绝对方位角 + 文字方向」降级链（不静默失败）。
     */
    @Provides
    @Singleton
    fun provideCompassProviderFactory(@ApplicationContext context: Context): CompassProviderFactory =
        CompassProviderFactory { RotationVectorCompassProvider.create(context) }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LocationBindModule {

    @Binds
    @Singleton
    abstract fun bindLocationProvider(impl: SwitchingLocationProvider): LocationProvider
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AlertBindModule {

    @Binds
    @Singleton
    abstract fun bindAlertSettingsProvider(impl: DataStoreAlertSettingsProvider): AlertSettingsProvider
}
