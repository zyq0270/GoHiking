package com.gohiking.core.elevation.di

import com.gohiking.core.elevation.source.CachedDemTileSource
import com.gohiking.core.elevation.source.DemTileSource
import com.gohiking.core.elevation.source.ElevationRemoteSource
import com.gohiking.core.elevation.source.OpenMeteoElevationSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ElevationModule {

    @Binds
    @Singleton
    abstract fun bindRemoteSource(impl: OpenMeteoElevationSource): ElevationRemoteSource

    /** 降级链第②层：本地缓存 IDW 插值（替代恒未覆盖的 EmptyDemTileSource，离线爬升不再恒「—」）。 */
    @Binds
    @Singleton
    abstract fun bindDemTileSource(impl: CachedDemTileSource): DemTileSource
}
