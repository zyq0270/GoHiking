package com.gohiking.core.wearable.di

import android.content.Context
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.jring.JringHealthDriver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 蓝牙 / 可穿戴设备的 Hilt 绑定（docs/WEARABLE-HEALTH-DEVICE.md §4.1 / §6）。
 *
 * v1 只有 **JRing 一个厂商实现**（BLE-RING-INTEGRATION §10 M5）；
 * 将来新增品牌时改成「驱动注册表」，不要在这里堆第二个 [HealthDriver] 绑定。
 */
@Module
@InstallIn(SingletonComponent::class)
object BluetoothModule {

    /**
     * 厂商驱动（JRing 私有协议）。
     *
     * 驱动本身无状态（每次连接新建会话），用 [Singleton] 复用扫描器配置即可。
     */
    @Provides
    @Singleton
    fun provideHealthDriver(@ApplicationContext context: Context): HealthDriver =
        JringHealthDriver(context)
}
