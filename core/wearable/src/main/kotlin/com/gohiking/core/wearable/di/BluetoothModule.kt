package com.gohiking.core.wearable.di

import android.content.Context
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.HealthDriverRegistry
import com.gohiking.core.wearable.driver.bt.BluetoothLinkTracker
import com.gohiking.core.wearable.driver.bt.BondedDeviceLister
import com.gohiking.core.wearable.driver.bt.BondedDeviceSource
import com.gohiking.core.wearable.driver.huawei.HuaweiHealthDriver
import com.gohiking.core.wearable.driver.jring.JringHealthDriver
import com.gohiking.core.wearable.driver.standard.StandardHrsDriver
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * 蓝牙 / 可穿戴设备的 Hilt 绑定（docs/WEARABLE-HEALTH-DEVICE.md §4.1 / §6）。
 *
 * v1 起有 **两个厂商实现**：**JRing 私有协议** 与 **标准 BLE 心率服务（HRS）**；
 * **已改为「驱动注册表」**：各厂商驱动通过 `@Binds @IntoSet` 进入集合，
 * 由 [HealthDriverRegistry] 统一承载 —— **发现走聚合、连接按 `vendorId` 路由**。
 * 新增品牌（华为手表等）时**只加一个实现类 + 一条 `@Binds @IntoSet`**，
 * 编排层（`:core:data`）一行都不用改。
 *
 * ⚠ **作用域只标在 `@Binds` 方法上**：[JringHealthDriver] 类本身**不标** `@Singleton`
 * （Dagger 不允许 `@Binds` 的参数类型再带作用域）。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class BluetoothModule {

    /**
     * 厂商驱动（JRing 私有协议）进入驱动集合。
     *
     * 驱动本身无状态（每次连接新建会话），用 [Singleton] 复用扫描器配置即可。
     */
    @Binds
    @IntoSet
    @Singleton
    abstract fun bindJringHealthDriver(driver: JringHealthDriver): HealthDriver

    /**
     * 厂商驱动（**标准 BLE 心率服务 HRS**）进入驱动集合。
     *
     * ⚠ 作用域**只标在 `@Binds` 方法上**（Dagger 不允许 `@Binds` 的参数类型再带作用域）。
     */
    @Binds
    @IntoSet
    @Singleton
    abstract fun bindStandardHrsDriver(driver: StandardHrsDriver): HealthDriver

    /**
     * 厂商驱动（**华为专有协议**，经典蓝牙 RFCOMM）进入驱动集合。
     *
     * ⚠ 作用域**只标在 `@Binds` 方法上**（Dagger 不允许 `@Binds` 的参数类型再带作用域）。
     */
    @Binds
    @IntoSet
    @Singleton
    abstract fun bindHuaweiHealthDriver(driver: HuaweiHealthDriver): HealthDriver

    companion object {

        /**
         * **已配对设备来源**（真机实现：读系统 bond 列表，**只读元数据、不连接**）。
         *
         * ⚠ 注册表依赖的是**接口** [BondedDeviceSource]（JVM 单测要能替换），
         * 这里提供真机实现。
         */
        @Provides
        @Singleton
        fun provideBondedDeviceSource(
            @ApplicationContext context: Context,
        ): BondedDeviceSource = BondedDeviceLister(context)

        /**
         * **系统蓝牙链路状态跟踪器**（真机实现：ACL 广播 + GATT 轮询）。
         *
         * ⚠ 进程级单例：广播接收器要在**进程活着**时才有 ⇒ 冷启动会错过
         * 「进程起来之前」发生的 ACL 连接事件（公开 API 的硬限制，见 [BluetoothLinkTracker] 类注释）。
         */
        @Provides
        @Singleton
        fun provideBluetoothLinkTracker(
            @ApplicationContext context: Context,
        ): BluetoothLinkTracker = BluetoothLinkTracker(context)

        /**
         * 厂商驱动注册表（把驱动集合收成注册表，供编排层发现 / 认领 / 路由用）。
         *
         * ⚠ 放在 `companion object` 里：Dagger **不允许**同一个抽象模块里既有抽象的
         * `@Binds` 方法、又有实例的 `@Provides` 方法（companion 里的方法按静态方法处理）。
         * ⚠ `@JvmSuppressWildcards`：Kotlin 的 `Set<E>` 声明为协变（`Set<out E>`），
         * 用作参数类型时会生成 `Set<? extends E>` ⇒ Dagger 匹配不到多绑定产出的
         * `Set<HealthDriver>`（MissingBinding），必须显式抑制通配符。
         */
        @Provides
        @Singleton
        fun provideHealthDriverRegistry(
            drivers: Set<@JvmSuppressWildcards HealthDriver>,
            bondedDeviceSource: BondedDeviceSource,
        ): HealthDriverRegistry = HealthDriverRegistry(drivers.toList(), bondedDeviceSource)
    }
}
