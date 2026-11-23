// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.map.location

import com.amap.api.maps.LocationSource
import com.gohiking.core.location.LocationFix
import com.gohiking.core.location.LocationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 把全局 [LocationProvider] 的定位流桥接到高德「我的位置」图层。
 *
 * 蓝点/精度圈样式由 MyLocationStyle 承担（高德 App 同款），定位源只有一条链
 * （SwitchingLocationProvider），避免 SDK 默认源另起 AMapLocationClient 双份耗电。
 *
 * ⚠ **本类不管理 provider 的生命周期**：activate 不 start、deactivate 不 stop。
 * 定位源的启停归**持有者**：首页蓝点由页面自己的 startFixCache/stopFixCache 负责，
 * 盲步行走页由 RecordingSession 在会话期间负责。原因是同一个 LocationProvider 可能
 * 被多方共享（盲步会话正在采样记录轨迹时，地图图层也会订阅同一流），若地图图层在
 * deactivate 时把 provider 停掉，会连带把正在进行的记录采样、轨迹落库与语音播报一起冻住。
 */
class ProviderLocationSource(
    private val provider: LocationProvider,
    private val scope: CoroutineScope,
) : LocationSource {
    private var listener: LocationSource.OnLocationChangedListener? = null
    private var job: Job? = null

    override fun activate(l: LocationSource.OnLocationChangedListener?): Unit {
        listener = l
        job?.cancel()
        job = scope.launch {
            provider.fixes.collect { fix ->
                listener?.onLocationChanged(fix.toAndroidLocation())
            }
        }
    }

    override fun deactivate(): Unit {
        job?.cancel()
        job = null
        listener = null
    }
}

/**
 * [LocationFix] → [android.location.Location]：高德「我的位置」图层只认 framework 的 Location。
 *
 * 坐标已是 GCJ-02（高德原生），高德图层直接用，不需要再做坐标转换。
 */
fun LocationFix.toAndroidLocation(): android.location.Location =
    android.location.Location("GoHiking").apply {
        latitude = this@toAndroidLocation.lat
        longitude = this@toAndroidLocation.lng
        // ⚠⚠ 审查修复：**缺失海拔不能写成 0**。
        //   `Location.setAltitude` 会让 `hasAltitude()` 返回 true ⇒ 向下游（高德定位图层、
        //   任何读 Location 的代码）声明「海拔确为 0 m」。`LocationFix.altitudeM` 明确是
        //   `Double?`，缺失是有语义的（红线：不编数据）。
        this@toAndroidLocation.altitudeM?.let { altitude = it }
        accuracy = this@toAndroidLocation.accuracyM
        bearing = this@toAndroidLocation.bearing
        speed = this@toAndroidLocation.speedMps
        time = this@toAndroidLocation.timestampMs
    }
