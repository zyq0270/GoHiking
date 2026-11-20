package com.gohiking.core.data.di

import com.gohiking.core.data.impl.sleep.SleepRepositorySink
import com.gohiking.core.wearable.driver.huawei.sleepflow.SleepNightSink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * **睡眠落库出口**的 Hilt 绑定。
 *
 * ## ⭐ 为什么单独一个模块（而不是塞进 [SleepModule]）
 *
 * - [SleepModule] 是「睡眠仓储」的绑定（**上一条 lane 写的**）；
 * - ⇒ ⇒ 本模块只管**出口**（驱动 → 落库）⇒ ⇒ 两件事分开 ⇒ ⇒ 以后改哪边都不碰另一边。
 *
 * ## ⚠ 依赖方向
 *
 * - 接口 [SleepNightSink] 在 `core:wearable` ⇒ ⇒ **驱动只认接口**；
 * - 实现 [SleepRepositorySink] 在 `core:data` ⇒ ⇒ **只有数据层知道数据库**。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SleepSinkModule {

    /**
     * **睡眠夜的出口** ⇒ 数据层实现（落库）。
     *
     * ⚠ **作用域只标在 `@Binds` 方法上**（Dagger 不允许 `@Binds` 的参数类型再带作用域）。
     */
    @Binds
    @Singleton
    abstract fun bindSleepNightSink(impl: SleepRepositorySink): SleepNightSink
}
