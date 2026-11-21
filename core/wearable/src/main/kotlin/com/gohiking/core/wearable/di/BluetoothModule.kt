package com.gohiking.core.wearable.di

import android.content.Context
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.HealthDriverRegistry
import com.gohiking.core.wearable.driver.bt.BluetoothLinkTracker
import com.gohiking.core.wearable.driver.bt.BondedDeviceLister
import com.gohiking.core.wearable.driver.bt.BondedDeviceSource
import com.gohiking.core.wearable.driver.bt.ScanEndpointCache
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import com.gohiking.core.wearable.driver.huawei.HuaweiHealthDriver
import com.gohiking.core.wearable.driver.jring.JringHealthDriver
import com.gohiking.core.wearable.driver.luckring.LuckRingHealthDriver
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
 * v1 起有 **四个厂商实现**：**JRing 私有协议**、**标准 BLE 心率服务（HRS）**、
 * **华为专有协议**（经典蓝牙 RFCOMM）与 **LuckRing 智能戒指**（BLE 私有协议）；
 * **已改为「驱动注册表」**：各厂商驱动通过
 * `@Binds @IntoSet` 进入集合，由 [HealthDriverRegistry] 统一承载。
 *
 * ## ⚠ 发现与连接的分工（DEV §9.3 **D-92** ②）
 *
 * - **发现**走**聚合**：只读系统已配对设备列表（**vendor 无关**的元数据读取）⇒
 *   设备**先出现在列表里**（还没有厂商身份）；
 * - **认领**之后才有 `vendorId` ⇒ ⇒ **`vendorId` 是认领的「结果」，不是连接的「输入」**；
 * - **连接**按**认领结果**路由：注册表按 `claimHint` 排序试驱动 ⇒ ⇒ **不是**「拿 `vendorId` 去连」。
 *
 * 新增品牌时**只加一个实现类 + 一条 `@Binds @IntoSet`**，
 * 编排层（`:core:data`）一行都不用改。
 *
 * ## ⚠ 两条发现来源（**并列**）
 *
 * - **bond 列表**（vendor 无关的系统元数据读取）；
 * - **BLE 扫描**（**驱动的可选能力** ⇒ 扫到**没被系统配对**的设备）。
 *
 * ⇒ ⇒ 两者靠 [ScanEndpointCache] **合流**：扫描结果**写**进缓存，
 * [BondedDeviceLister] 查元数据时**兜底查缓存** ⇒ ⇒ 扫到的设备才连得上。
 * ⚠ **必须是同一个实例** ⇒ ⇒ 这里用 `@Singleton` 提供（**别建成两个**）。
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

    /**
     * 厂商驱动（**LuckRing 智能戒指**，BLE 私有协议）进入驱动集合。
     *
     * ⚠ 作用域**只标在 `@Binds` 方法上**（Dagger 不允许 `@Binds` 的参数类型再带作用域）。
     */
    @Binds
    @IntoSet
    @Singleton
    abstract fun bindLuckRingHealthDriver(driver: LuckRingHealthDriver): HealthDriver

    companion object {

        /**
         * **协议级截止时间**（PRD `F-WEAR-50` ②③④⑤）—— **进程内唯一**的守护定时线程。
         *
         * ⚠ **为什么放这里**：所有传输层（通用 BLE / RFCOMM / 戒指 / 标准 HRS）共用**一根**线程
         * ⇒ ⇒ 不会随连接次数增长 ⇒ ⇒ 也保证「协议截止时间**不依赖**全局
         * `kotlinx.coroutines.DefaultExecutor`」（真机实证：那根线程被第三方 SDK 卡住 ⇒
         * 全 App 超时一起失效）。
         *
         * @see com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
         */
        @Provides
        @Singleton
        fun provideProtocolDeadline(): ProtocolDeadline = ProtocolDeadline.Default

        /**
         * **扫描结果缓存**（**进程内单例**）。
         *
         * ⚠ **必须是同一个实例**：注册表把扫描结果**写**进去，[BondedDeviceLister] 再**读**出来
         * （**元数据来源 = bond 列表 ∪ 扫描缓存**）⇒ ⇒ 建出两个实例的话，
         * 扫到的设备**仍然查不到元数据** ⇒ ⇒ **扫到了也一台都连不上**。
         */
        @Provides
        @Singleton
        fun provideScanEndpointCache(): ScanEndpointCache = ScanEndpointCache()

        /**
         * **已配对设备来源**（真机实现：读系统 bond 列表，**只读元数据、不连接**）。
         *
         * ⚠ 注册表依赖的是**接口** [BondedDeviceSource]（JVM 单测要能替换），
         * 这里提供真机实现。
         *
         * @param scanEndpointCache 扫描结果缓存（**元数据的第二来源**）。
         */
        @Provides
        @Singleton
        fun provideBondedDeviceSource(
            @ApplicationContext context: Context,
            scanEndpointCache: ScanEndpointCache,
        ): BondedDeviceSource = BondedDeviceLister(context, scanEndpointCache)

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
            scanEndpointCache: ScanEndpointCache,
        ): HealthDriverRegistry = HealthDriverRegistry(
            drivers = drivers.toList(),
            lister = bondedDeviceSource,
            scanCache = scanEndpointCache,
        )
    }
}
