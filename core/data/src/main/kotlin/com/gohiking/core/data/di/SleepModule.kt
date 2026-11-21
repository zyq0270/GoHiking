package com.gohiking.core.data.di

import com.gohiking.core.data.impl.sleep.SleepRepositoryImpl
import com.gohiking.core.data.repository.SleepRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 睡眠仓储的 Hilt 绑定（DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）。
 *
 * feature / 驱动侧只注入**接口** [SleepRepository]，不接触落库细节
 * ⇒ ⇒ 下一条 lane（驱动取到睡眠 ⇒ 落库）只需注入本接口即可。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SleepModule {

    @Binds
    @Singleton
    abstract fun bindSleepRepository(impl: SleepRepositoryImpl): SleepRepository
}
