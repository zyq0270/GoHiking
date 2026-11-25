// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.blindwalk

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.entity.PlannedLegEntity
import com.gohiking.core.database.entity.PlannedRouteEntity
import com.gohiking.core.common.map.MapDisplayProvider
import com.gohiking.core.location.geo.GeoMath
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.model.LatLngValue
import com.gohiking.core.resources.R as CoreR
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.launch

/**
 * 盲步揭晓面板（P-20，盲步设计文档 §6.3）。
 *
 * **此处允许显示目标** —— 到达之后目标不再是秘密。
 * 与行走页的「不剧透」硬规则（§6.4）互补：行走页不画，揭晓页画。
 *
 * 统计区按 F-BLIND-11 显示地点名、坐标、实际距离、运动时长、**爬升**与**均配速**；
 * 四项数值口径与记录页（P-08）同源（爬升取同一个累加器，配速走同一个公式）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlindRevealSheet(
    placeName: String?,
    targetLat: Double?,
    targetLng: Double?,
    walkedPath: List<LatLngValue>,
    distanceText: String,
    elapsedText: String,
    /** 累计爬升（已按当前单位格式化） */
    ascentText: String,
    /** 平均配速；null = 不可用（距离 < 50 m），显示「--」 */
    avgPaceText: String?,
    plannedRouteDao: PlannedRouteDao,
    onAgain: () -> Unit,
    onFinish: () -> Unit,
    busy: Boolean = false,
    saveFailed: Boolean = false,
    /** 规划折线（GCJ-02，行进方向）；存线路时与起点/目标点拼成完整折线 */
    planPathPoints: List<LatLngValue> = emptyList(),
    /** 起点坐标（GCJ-02） */
    startLat: Double? = null,
    startLng: Double? = null,
): Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var planSaved by remember { mutableStateOf(false) }
    var planFailed by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = { /* 到达后必须做出选择，不允许随手划掉 */ },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(CoreR.string.blind_reveal_title),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))

            // 地点名：逆地理失败时显示「未知地点」，**不得留空**（A-7）
            Text(
                text = placeName?.takeIf { it.isNotBlank() }
                    ?: stringResource(CoreR.string.blind_reveal_unknown_place),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
            if (targetLat != null && targetLng != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        CoreR.string.blind_reveal_coord,
                        String.format(Locale.getDefault(), "%.5f", targetLat),
                        String.format(Locale.getDefault(), "%.5f", targetLng),
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(12.dp))

            // 目标位置缩略图（此处**允许**显示目标标记）
            if (targetLat != null && targetLng != null) {
                RevealMiniMap(
                    targetLat = targetLat,
                    targetLng = targetLng,
                    walkedPath = walkedPath,
                    modifier = Modifier.fillMaxWidth().height(170.dp),
                )
                Spacer(Modifier.height(12.dp))
            }

            // 本次统计（2×2：距离 / 运动时长 / 爬升 / 均配速 —— F-BLIND-11）
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp)) {
                    Row {
                        RevealStat(
                            label = stringResource(CoreR.string.rec_stat_distance),
                            value = distanceText.ifEmpty { stringResource(CoreR.string.common_stat_unknown) },
                            modifier = Modifier.weight(1f),
                        )
                        RevealStat(
                            label = stringResource(CoreR.string.rec_stat_duration),
                            value = elapsedText,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row {
                        RevealStat(
                            label = stringResource(CoreR.string.rec_stat_climb),
                            value = ascentText.ifEmpty { stringResource(CoreR.string.common_stat_unknown) },
                            modifier = Modifier.weight(1f),
                        )
                        RevealStat(
                            label = stringResource(CoreR.string.hist_overview_avg_pace),
                            value = avgPaceText ?: stringResource(CoreR.string.common_stat_unknown),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (saveFailed) {
                Text(
                    text = stringResource(CoreR.string.rec_save_failed),
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onAgain, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text(stringResource(CoreR.string.blind_reveal_again))
                }
                Button(onClick = onFinish, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text(stringResource(CoreR.string.blind_reveal_finish))
                }
            }

            // 次要操作：存为计划线路（把足迹变成可复用资产）
            Spacer(Modifier.height(4.dp))
            val planRouteName = stringResource(
                CoreR.string.blind_trip_name,
                placeName?.takeIf { it.isNotBlank() }
                    ?: stringResource(CoreR.string.blind_reveal_unknown_place),
            )
            TextButton(
                onClick = {
                    scope.launch {
                        val ok = saveAsPlannedRoute(
                            plannedRouteDao = plannedRouteDao,
                            routeName = planRouteName,
                            walkedPath = walkedPath,
                            planPathPoints = planPathPoints,
                            startLat = startLat,
                            startLng = startLng,
                            targetLat = targetLat,
                            targetLng = targetLng,
                        )
                        planSaved = ok
                        planFailed = !ok
                    }
                },
                enabled = !planSaved && !busy,
            ) {
                Text(
                    stringResource(
                        if (planSaved) CoreR.string.blind_reveal_plan_saved else CoreR.string.blind_reveal_save_plan,
                    ),
                    fontSize = 13.sp,
                )
            }
            if (planSaved) {
                Text(
                    text = stringResource(CoreR.string.blind_route_saved),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                )
            } else if (planFailed) {
                Text(
                    text = stringResource(CoreR.string.blind_route_save_failed),
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun RevealStat(label: String, value: String, modifier: Modifier = Modifier): Unit {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 目标位置缩略图：目标标记 + 已走轨迹 */
@Composable
private fun RevealMiniMap(
    targetLat: Double,
    targetLng: Double,
    walkedPath: List<LatLngValue>,
    modifier: Modifier = Modifier,
): Unit {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val target = LatLng(targetLat, targetLng)
    // PRD 6.7「轨迹线宽」：与行走页/详情页同源
    val trackWidthPx = with(LocalDensity.current) { MapDisplayProvider.current.trackWidthDp.dp.toPx() }

    val mapView = remember {
        MapsInitializer.updatePrivacyShow(context, true, true)
        MapsInitializer.updatePrivacyAgree(context, true)
        MapView(context).apply {
            onCreate(null)
            map.uiSettings.isZoomControlsEnabled = false
            map.uiSettings.setZoomGesturesEnabled(false)
        }
    }
    // PRD 2080：深色主题下缩略图底图同样切高德夜间样式（原本只有标准底图，satellite 恒为 false）
    val isDark = LocalIsDarkTheme.current
    LaunchedEffect(isDark) {
        mapView.map.mapType = AmapMapType.of(isDark, satellite = false)
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(targetLat, targetLng, walkedPath.size) {
        val aMap = mapView.map
        aMap.clear()
        // 已走轨迹
        if (walkedPath.size >= 2) {
            aMap.addPolyline(
                PolylineOptions()
                    .addAll(walkedPath.map { LatLng(it.latitude, it.longitude) })
                    .width(trackWidthPx)
                    .color(BLIND_TRACK_RED),
            )
        }
        // 目标标记（**此处允许** —— 到达之后目标不再是秘密）
        aMap.addMarker(
            MarkerOptions()
                .position(target)
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED)),
        )
        // 取景：把目标与已走轨迹一起框住（自行算中心与缩放，避免依赖 LatLngBounds 工厂）
        val lats = walkedPath.map { it.latitude } + targetLat
        val lngs = walkedPath.map { it.longitude } + targetLng
        val centerLat = (lats.min() + lats.max()) / 2.0
        val centerLng = (lngs.min() + lngs.max()) / 2.0
        val span = maxOf(lats.max() - lats.min(), lngs.max() - lngs.min())
        val zoom = when {
            span <= 0.0005 -> 17f
            span <= 0.002 -> 16f
            span <= 0.01 -> 15f
            span <= 0.05 -> 14f
            else -> 13f
        }
        aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(centerLat, centerLng), zoom))
    }

    Box(modifier = modifier.clip(RoundedCornerShape(12.dp))) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxWidth().height(170.dp))
    }
}

/**
 * 把盲步足迹存为计划线路（§6.3「存为计划线路」）。
 *
 * 名称取「盲步 · <地点名>」，与保存到历史列表的行程名同款口径（由调用方本地化后传入）。
 * 高程数据不可用时写 null（**绝不写 0**，PRD H-06）。
 */
private suspend fun saveAsPlannedRoute(
    plannedRouteDao: PlannedRouteDao,
    routeName: String,
    walkedPath: List<LatLngValue>,
    planPathPoints: List<LatLngValue>,
    startLat: Double?,
    startLng: Double?,
    targetLat: Double?,
    targetLng: Double?,
): Boolean = try {
    // F-BLIND-14：优先「起点 + 规划折线 + 目标点」构成的完整折线；无规划折线时退回已走轨迹。
    // 最终折线点数 < 2 才判失败（由 UI 显示 blind_route_save_failed，绝不静默返回）。
    val routePoints = buildSavedRoutePolyline(
        startLat = startLat,
        startLng = startLng,
        targetLat = targetLat,
        targetLng = targetLng,
        planPath = planPathPoints,
        walkedPath = walkedPath,
    )
    if (routePoints.size < 2) {
        false
    } else {
        val routeId = UUID.randomUUID().toString()
        val legId = UUID.randomUUID().toString()
        val distance = pathLengthM(routePoints)
        plannedRouteDao.saveWithLegs(
            route = PlannedRouteEntity(
                id = routeId,
                name = routeName,
                note = null,
                source = "BLIND",
                createdAt = System.currentTimeMillis(),
                totalDistanceM = distance,
                totalAscentM = null,
                totalDescentM = null,
            ),
            legs = listOf(
                PlannedLegEntity(
                    id = legId,
                    plannedRouteId = routeId,
                    legType = "OUTBOUND",
                    distanceM = distance,
                    ascentM = null,
                    descentM = null,
                    estimatedMin = null,
                    difficulty = null,
                    polylineJson = PolylineJson.encode(routePoints),
                ),
            ),
        )
        true
    }
} catch (t: Throwable) {
    false
}

/** 折线总长（逐段 Haversine 求和，与统计口径同源） */
private fun pathLengthM(path: List<LatLngValue>): Double {
    var sum = 0.0
    for (i in 0 until path.size - 1) {
        val a = path[i]
        val b = path[i + 1]
        sum += GeoMath.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
    }
    return sum
}
