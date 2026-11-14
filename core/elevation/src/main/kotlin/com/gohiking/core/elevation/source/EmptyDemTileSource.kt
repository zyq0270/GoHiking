package com.gohiking.core.elevation.source

import com.gohiking.core.model.LatLngValue
import javax.inject.Inject
import javax.inject.Singleton

/**
 * M2 切片的本地瓦片源：始终返回「未覆盖」（D-18）。
 * 降级链为 缓存 → 本地瓦片 → 远程；本实现让链路直达远程，行为与 DEV §4.10 表一致。
 *
 * 注意：默认绑定已在 `ElevationModule` 切换为 `CachedDemTileSource`（本地缓存 IDW 插值）。
 * 本类保留作离线回退 / 测试替身，行为不变；`lastLookupReason()` 走接口默认实现返回 null。
 */
@Singleton
class EmptyDemTileSource @Inject constructor() : DemTileSource {
    override suspend fun lookupWgs84(points: List<LatLngValue>): List<Double?>? = null
}
