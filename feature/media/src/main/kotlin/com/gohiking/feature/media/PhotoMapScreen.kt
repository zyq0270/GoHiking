// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.media

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil3.compose.AsyncImage
import coil3.request.crossfade
import coil3.video.videoFrameMillis
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.CameraPosition
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.MarkerOptions
import com.gohiking.core.data.media.MediaClusterer
import com.gohiking.core.common.map.MapDisplayProvider
import com.gohiking.core.data.media.MediaRepository
import com.gohiking.core.database.entity.MediaIndexEntity
import com.gohiking.core.map.search.AmapSearchClient
import com.gohiking.core.map.style.AmapMapType
import com.gohiking.core.designsystem.theme.LocalIsDarkTheme
import com.gohiking.core.resources.R as CoreR
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** 地图初始缩放级别（与上面 moveCamera 的 4.5f 一致）；N-10 首次渲染时用它兜底 */
private const val DEFAULT_MAP_ZOOM = 4.5f

/**
 * **地图上同时存在的 Marker 数上限**（2026-11-10 真机崩溃修复）。
 *
 * 七千张照片在固定 60dp 网格下会散成几千个簇 → 几千个 Marker，每个还带一张位图，
 * 手机直接 OOM。现在两道闸：① 聚类阶段簇数超上限就**自动放大聚合粒度**；
 * ② 地图上最多 [MAX_MARKERS] 个 Marker。照片一张不丢，只是邻近的合并成带数量的气泡。
 */
private const val MAX_MARKERS = 300

/**
 * 照片地图页（P-12，F-MEDIA-10~15/20~25/30~34；P2 项 24/35/36/42 按 DEV §9.3 暂缓）。
 * - 权限（F-MEDIA-04/05）：媒体读取 + ACCESS_MEDIA_LOCATION，进页面按需申请；
 * - 聚合（F-MEDIA-11/12）：zoom 变化结束（防抖 150ms，DEV §4.6）→ MediaClusterer 网格聚类重建 marker；
 *   **簇数有上限**（[MAX_MARKERS]）：超限时自动放大聚合粒度，照片不丢、只合并气泡；
 * - 气泡（F-MEDIA-13）四级直径，**地图上一律是带数量的数字气泡**（不再解码照片缩略图，F-MEDIA-14 已改口径）；
 * - 点击聚合 → BottomSheet 缩略图条（F-MEDIA-20~23）：横向滑动的缩略图条，点缩略图地图定位（F-MEDIA-21）；
 * - 点缩略图 → 全屏查看器（F-MEDIA-30~34）：双指缩放/双击放大 + 翻页 + 序号/拍摄时间。
 *   拖动平移（F-MEDIA-31 的一部分）在 v1.0 简化为随缩放视图整体缩放，平移手势与翻页冲突留 v1.1。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoMapScreen(
    mediaRepository: MediaRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
): Unit {
    val appContext = LocalContext.current.applicationContext
    val viewModel: PhotoMapViewModel = viewModel(
        factory = viewModelFactory {
            initializer { PhotoMapViewModel(mediaRepository, appContext) }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val regeoClient = remember { AmapSearchClient(appContext) }

    // ---- 权限（F-MEDIA-04/05）----
    // N-23：权限判定统一走 MediaRepository.hasMediaAccess —— 此前本页与详情页各抄一份
    // 口径，Android 13/14 的分支条件写得还不一样，导致「一处说有权限、一处说没有」。
    // N-24：该函数已把 Android 14 的 READ_MEDIA_VISUAL_USER_SELECTED（部分访问）算作授权。
    var mediaGranted by remember { mutableStateOf(mediaRepository.hasMediaAccess(appContext)) }
    //
    // ⚠ **ACCESS_MEDIA_LOCATION 必须单独申请**（2026-11-10 真机反馈修正）。
    // Android 10+ 未授它时系统会**隐藏**照片里的经纬度（MediaStore 的经纬度列取不到、
    // EXIF 的 GPS 标签被抹掉）→ 扫出来「每张照片都没位置」→ 页面显示「未找到带位置信息
    // 的照片或视频」。而旧实现只在「媒体读取权限被拒」时才连带申请它 —— 可 P-01 已经
    // 要过 READ_MEDIA_IMAGES，用户给了，这张引导卡就永远不出现，这个权限**从未被申请过**。
    // 现在：媒体权限已就绪但精确位置权限缺失时，单独申请并给出常驻的说明卡。
    var locationGranted by remember { mutableStateOf(mediaRepository.hasMediaLocationAccess(appContext)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        mediaGranted = mediaRepository.hasMediaAccess(appContext)
        locationGranted = mediaRepository.hasMediaLocationAccess(appContext)
        if (mediaGranted) viewModel.onPermissionGranted()
    }
    // 精确位置单独一路：媒体权限已给、精确位置没给时只问这一项
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        locationGranted = mediaRepository.hasMediaLocationAccess(appContext)
        // 拿到精确位置后重扫：上次扫描写下的「无位置」结论不可信（media_index.scanTrusted）
        if (mediaGranted && locationGranted) viewModel.startScan()
    }
    LaunchedEffect(mediaGranted) {
        if (mediaGranted) viewModel.onPermissionGranted()
    }
    // 进页面时若「媒体已授权 + 精确位置未授权」，主动问一次精确位置。
    // 不问的话用户永远看不到「为什么照片不上地图」的说明，只会看到空地图。
    var askedLocation by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(mediaGranted, locationGranted) {
        if (mediaGranted && !locationGranted && !askedLocation &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        ) {
            askedLocation = true
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
    }

    // ---- 地图（隐私红线：MapView 创建前调用 privacy 接口，幂等）----
    val mapView = remember {
        MapsInitializer.updatePrivacyShow(appContext, true, true)
        MapsInitializer.updatePrivacyAgree(appContext, true)
        MapView(appContext).apply {
            onCreate(null)
            map.uiSettings.isZoomControlsEnabled = false
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(35.86, 104.19), 4.5f))
        }
    }
    // PRD 2080：深色主题下底图切高德夜间样式（照片地图页原本只有标准底图，satellite 恒为 false）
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
            // N-19：从上一页返回时 Activity 并未 pause，直接 onDestroy() 会让 AMap
            // 内部 GL 资源与监听器释放顺序错乱（地图黑屏/瓦片不刷新/偶发崩溃）。
            // 必须保证 pause → destroy 的调用顺序（与 MainActivity 的修法一致）。
            mapView.onPause()
            mapView.onDestroy()
            // 退出照片地图页：清空气泡位图缓存（这些位图只服务这一页，不留在内存里）
            MarkerBitmapFactory.clearCache()
        }
    }

    // ---- 聚合状态 ----
    var clusters by remember { mutableStateOf<List<MediaClusterer.Cluster>>(emptyList()) }
    var selected by remember { mutableStateOf<MediaClusterer.Cluster?>(null) }
    var viewerList by remember { mutableStateOf<List<MediaIndexEntity>?>(null) }
    var viewerIndex by remember { mutableStateOf(0) }
    val sheetState = rememberModalBottomSheetState()

    fun rebuildCluster(zoom: Float): Unit {
        val photos = state.photos ?: return
        val cellPx = with(density) { 60.dp.toPx() } // DEV §4.6：必须密度换算（审阅 D8）
        // ⚠ **聚类带上限**（2026-11-10 真机崩溃修复）：固定 60dp 网格在照片多的时候会散成
        // 几千个单点簇 → 几千个 Marker + 几千张位图 → OOM。这里让聚类器在簇数超上限时
        // **自动放大聚合粒度**重算，照片一张不丢，只是邻近的合并成一个气泡。
        // PRD 6.7「显示照片聚合」：此前该开关只写 DataStore、无人读取（关了照样聚合）。
        // 关闭时每张照片各占一个气泡（仍受 MAX_MARKERS 上限保护，只截断显示、不丢数据）。
        clusters = if (MapDisplayProvider.current.showMediaCluster) {
            MediaClusterer.clusterCapped(photos, zoom, cellPx, MAX_MARKERS)
        } else {
            photos.mapNotNull { m ->
                val lat = m.latGcj02 ?: return@mapNotNull null
                val lng = m.lngGcj02 ?: return@mapNotNull null
                MediaClusterer.Cluster(lat, lng, listOf(m))
            }.take(MAX_MARKERS)
        }
        // ⚠ **重建后仍然保持选中**（2026-11-11 真机反馈）：此前这里写的是 `selected = null`，
        // 而「点缩略图」会先调 `onLocate` 把地图移到那张照片 → 触发相机变化 → 150ms 防抖后
        // 重建聚类 → `selected` 被清空 → **底部缩略图条在大图关闭后就没了**，用户没法继续看别的图。
        // 现在按「同一张照片还在哪个簇里」把选中重新映射回去；照片不在了才真的取消选中。
        val prevUri = selected?.items?.firstOrNull()?.uri
        selected = prevUri?.let { uri ->
            var found: MediaClusterer.Cluster? = null
            for (c in clusters) {
                if (c.items.any { it.uri == uri }) { found = c; break }
            }
            found
        }
        renderMarkers(mapView.map, clusters, density.density, appContext)
    }

    // N-10：扫描是异步完成的，而 rebuildCluster 此前**只在**相机 zoom 变化回调里被调用。
    // 进入页面时监听器已注册但 state.photos 仍为 null → 首次回调直接 return → 扫描完成后
    // 没有任何东西再触发渲染 → 地图上一个照片 marker 都没有，页面核心内容（P-12）不可达。
    LaunchedEffect(state.photos) {
        val photos = state.photos ?: return@LaunchedEffect
        if (photos.isEmpty()) {
            clusters = emptyList()
            renderMarkers(mapView.map, emptyList(), density.density, appContext)
            return@LaunchedEffect
        }
        rebuildCluster(mapView.map.cameraPosition?.zoom ?: DEFAULT_MAP_ZOOM)
    }

    Box(modifier = modifier.fillMaxSize()) {
        // state 是委托属性，不能对 state.photos 做智能转换 —— 取一次局部值
        val photos = state.photos
        AndroidView(
            factory = { _ ->
                mapView.apply {
                    var debounceJob: Job? = null
                    var lastZoom = Float.NaN
                    var lastTarget: LatLng? = null
                    map.setOnCameraChangeListener(object : AMap.OnCameraChangeListener {
                        override fun onCameraChange(position: CameraPosition?) = Unit
                        override fun onCameraChangeFinish(position: CameraPosition?): Unit {
                            val zoom = position?.zoom ?: return
                            val target = position.target
                            // N-10：原条件「zoom 相同即 return」使**平移**地图后 marker 不刷新，
                            // 用户只能靠缩放逼出渲染。这里补充位移判定（约 1m 以上算移动）。
                            // 取局部 val 让空安全可智能转换（lastTarget 是闭包捕获的 var，不能直接 smart cast）。
                            val prevTarget = lastTarget
                            val moved = if (target != null && prevTarget != null) {
                                abs(target.latitude - prevTarget.latitude) > 1e-5 ||
                                    abs(target.longitude - prevTarget.longitude) > 1e-5
                            } else {
                                false
                            }
                            if (!zoom.isNaN() && zoom == lastZoom && !moved) return
                            lastZoom = zoom
                            lastTarget = target
                            debounceJob?.cancel()
                            debounceJob = scope.launch(Dispatchers.Main) {
                                delay(150) // DEV §4.6：zoom 变化结束防抖 150ms
                                rebuildCluster(zoom)
                            }
                        }
                    })
                    map.setOnMarkerClickListener { marker ->
                        marker.title?.toIntOrNull()?.let { idx ->
                            clusters.getOrNull(idx)?.let { c -> selected = c }
                        }
                        true
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        // 顶部返回 + 扫描进度（F-MEDIA-08）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 40.dp, start = 12.dp, end = 12.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(CoreR.string.common_action_back),
                    tint = Color.White,
                )
            }
            if (state.scanning) {
                Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 4.dp) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            text = stringResource(CoreR.string.photo_map_scanning, state.scanDone, state.scanTotal),
                            style = MaterialTheme.typography.labelSmall,
                        )
                        LinearProgressIndicator(
                            progress = {
                                if (state.scanTotal > 0) state.scanDone.toFloat() / state.scanTotal else 0f
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            // 重新扫描：刚拍的新照片、刚拿到精确位置权限、或用户改了照片的位置后，
            // 都需要一个明确的重扫入口（F-MEDIA-09 的「重建索引」入口，此前只有 DAO 方法没有 UI）。
            IconButton(
                onClick = { viewModel.startScan(force = true) },
                enabled = mediaGranted && !state.scanning,
            ) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = stringResource(CoreR.string.photo_map_rescan),
                    tint = Color.White,
                )
            }
        }

        // F-MEDIA-05：模糊位置提示
        if (state.approximateCount > 0) {
            Surface(
                tonalElevation = 4.dp,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = stringResource(CoreR.string.photo_map_approximate, state.approximateCount),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // ⚠ 第三轮审阅修复（N-DATA-05）：删除同步被跳过时向用户解释
        //   「为什么照片看着没更新」—— 跳过原因此前只留在日志里。
        //   ⚠ 放在模糊位置提示**上方**（两者可能同时出现，避免重叠）。
        if (state.deletionSyncSkipped) {
            Surface(
                tonalElevation = 4.dp,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 60.dp),
            ) {
                Text(
                    text = stringResource(CoreR.string.photo_map_deletion_skipped),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // 无权限引导（F-MEDIA-04：媒体权限不进 P-01，进本页时按需申请）
        if (!mediaGranted && !state.scanning) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp),
                ) {
                    Text(
                        stringResource(CoreR.string.photo_map_need_permission),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(CoreR.string.photo_map_need_permission_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Button(
                        onClick = {
                            val perms = buildList {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.READ_MEDIA_IMAGES)
                                    add(Manifest.permission.READ_MEDIA_VIDEO)
                                } else {
                                    add(Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    add(Manifest.permission.ACCESS_MEDIA_LOCATION)
                                }
                            }
                            permissionLauncher.launch(perms.toTypedArray())
                        },
                        modifier = Modifier.padding(top = 16.dp),
                    ) {
                        Text(stringResource(CoreR.string.photo_map_grant))
                    }
                }
            }
        }

        // ⚠ 精确位置权限缺失（F-MEDIA-05，2026-11-10 真机反馈修正）：
        // Android 10+ 系统会**隐藏**照片里的经纬度，没有这个权限就一张也上不了图。
        // 这张卡常驻到用户授权为止 —— 否则用户只会看到「空地图」，不知道差什么。
        if (mediaGranted && !locationGranted && !state.scanning &&
            (photos == null || photos.isEmpty())
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp),
                ) {
                    Text(
                        stringResource(CoreR.string.photo_map_need_location),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(CoreR.string.photo_map_need_location_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(top = 16.dp),
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            Button(onClick = {
                                locationPermissionLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                            }) {
                                Text(stringResource(CoreR.string.photo_map_grant_location))
                            }
                        }
                        OutlinedButton(onClick = { viewModel.startScan(force = true) }) {
                            Text(stringResource(CoreR.string.photo_map_rescan))
                        }
                    }
                }
            }
        }

        // 空态：扫完了但没有能上图的媒体（原型 P-12 空态：标题 + 说明 + 可操作按钮）
        if (photos != null && !state.scanning && photos.isEmpty() && locationGranted) {
            Surface(
                tonalElevation = 4.dp,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(16.dp),
                ) {
                    Text(
                        text = stringResource(CoreR.string.photo_map_empty),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(CoreR.string.photo_map_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    OutlinedButton(
                        onClick = { viewModel.startScan(force = true) },
                        modifier = Modifier.padding(top = 12.dp),
                    ) {
                        Text(stringResource(CoreR.string.photo_map_rescan))
                    }
                }
            }
        }
    }

    // ---- F-MEDIA-20~23 缩略图条（BottomSheet）----
    selected?.let { cluster ->
        ModalBottomSheet(onDismissRequest = { selected = null }, sheetState = sheetState) {
            ClusterSheet(
                cluster = cluster,
                regeoClient = regeoClient,
                onOpenViewer = { index ->
                    viewerList = cluster.items
                    viewerIndex = index
                },
                onLocate = { item ->
                    // F-MEDIA-21：选择缩略图时地图定位对应点
                    val la = item.latGcj02
                    val lo = item.lngGcj02
                    if (la != null && lo != null) {
                        mapView.map.moveCamera(CameraUpdateFactory.changeLatLng(LatLng(la, lo)))
                    }
                },
            )
        }
    }

    // ---- F-MEDIA-30~34 全屏查看器 ----
    viewerList?.let { list ->
        MediaViewerDialog(
            photos = list,
            initialIndex = viewerIndex,
            onDismiss = { viewerList = null },
        )
    }
}

/**
 * 重建 marker：先清后加。
 *
 * ⚠ **只画数字气泡，不画照片缩略图**（2026-11-10 真机崩溃修复 + 用户裁定「全数字气泡」）：
 * 此前每个单点簇都会为那张照片解码一张 96×96 缩略图当图标 —— 七千张照片就是七千张位图
 * （约 258MB）外加七千个 Marker，手机直接 OOM。现在：
 * - 每个簇一个带数量的圆形气泡，**渲染阶段不解码任何照片**；
 * - 照片由用户点开气泡后的聚合缩略图条按需加载（一次只加载一簇）。
 *
 * Marker 数还有第二道闸：[MAX_MARKERS]（聚类阶段就会把簇数压到上限内）。
 */
private fun renderMarkers(
    map: AMap,
    clusters: List<MediaClusterer.Cluster>,
    density: Float,
    context: android.content.Context,
): Unit {
    map.clear()
    clusters.forEachIndexed { index, c ->
        val marker = map.addMarker(
            MarkerOptions()
                .position(LatLng(c.latGcj02, c.lngGcj02))
                .anchor(0.5f, 0.5f)
                .setFlat(true)
                .title(index.toString()), // 簇下标走 title，点击回查（不展示）
        ) ?: return@forEachIndexed
        marker.setIcon(
            BitmapDescriptorFactory.fromBitmap(
                MarkerBitmapFactory.bubble(context, c.items.size, density),
            ),
        )
    }
}

/** F-MEDIA-20~23：聚合气泡点击后的缩略图条（横向滑动 + 拍摄时间 + 逆地理位置，离线「—」） */
@Composable
private fun ClusterSheet(
    cluster: MediaClusterer.Cluster,
    regeoClient: AmapSearchClient,
    onOpenViewer: (Int) -> Unit,
    onLocate: (MediaIndexEntity) -> Unit,
): Unit {
    val title = if (cluster.items.size == 1) {
        stringResource(CoreR.string.photo_map_single)
    } else {
        stringResource(CoreR.string.photo_map_cluster, cluster.items.size)
    }
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            items(cluster.items, key = { it.uri }) { m ->
                val index = cluster.items.indexOf(m)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(120.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                onLocate(m)
                                onOpenViewer(index)
                            },
                    ) {
                        val ctx = LocalContext.current
                        val model = remember(m.uri) {
                            coil3.request.ImageRequest.Builder(ctx)
                                .data(m.uri)
                                .apply { if (m.mediaType == "VIDEO") videoFrameMillis(0) }
                                .crossfade(true)
                                .build()
                        }
                        AsyncImage(
                            model = model,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (m.mediaType == "VIDEO") {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.align(Alignment.Center).size(32.dp),
                            )
                        }
                    }
                    Text(
                        text = formatTime(m),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    var place by remember(m.uri) { mutableStateOf<String?>(null) }
                    LaunchedEffect(m.uri) {
                        val la = m.latGcj02 ?: return@LaunchedEffect
                        val lo = m.lngGcj02 ?: return@LaunchedEffect
                        place = withContext(Dispatchers.IO) { regeoClient.regeocode(la, lo) }
                            ?: "" // null = 离线/失败 → 显示「—」（F-MEDIA-23）
                    }
                    Text(
                        // L-19：硬编码 "—" 与资源约定 common_stat_unknown 不一致
                        text = place?.ifEmpty { stringResource(CoreR.string.common_stat_unknown) }
                            ?: stringResource(CoreR.string.photo_map_locating),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

/** F-MEDIA-30~34：全屏查看器（双指缩放/双击放大 + 左右翻页 + 顶部序号/拍摄时间） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaViewerDialog(
    photos: List<MediaIndexEntity>,
    initialIndex: Int,
    onDismiss: () -> Unit,
): Unit {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        val pagerState = rememberPagerState(initialPage = initialIndex) { photos.size }
        var scale by remember { mutableStateOf(1f) }
        val ctx = LocalContext.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f }, // F-MEDIA-31 双击放大
                    )
                },
        ) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                val m = photos[page]
                val transformState = rememberTransformableState { zoomChange, _, _ ->
                    scale = (scale * zoomChange).coerceIn(1f, 5f) // F-MEDIA-31 双指缩放
                }
                val model = remember(m.uri) {
                    coil3.request.ImageRequest.Builder(ctx)
                        .data(m.uri)
                        .apply { if (m.mediaType == "VIDEO") videoFrameMillis(0) }
                        .crossfade(true)
                        .build()
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    AsyncImage(
                        model = model,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            }
                            // ⚠ **canPan = { scale > 1f }**（2026-11-11 真机反馈）：
                            // `transformable` 默认**连平移一起吃掉**，手指横向拖动被它消费掉，
                            // 上层的 `HorizontalPager` 收不到拖动事件 → **左右滑动切换照片没反应**
                            // （PRD `F-MEDIA-32` 早就要求能左右翻页，是实现没做到）。
                            // 未放大时不允许平移，横向拖动留给 pager；放大后才允许拖动图片本身。
                            .transformable(transformState, canPan = { scale > 1f }),
                    )
                    if (m.mediaType == "VIDEO") {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.align(Alignment.Center).size(48.dp),
                        )
                    }
                }
            }
            // F-MEDIA-34 顶部序号 + 拍摄时间
            // N-11：40.dp 是拍脑袋的魔法数，在刘海/挖孔机型上遮挡程度不一。改用系统 insets。
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding(),
            ) {
                Text(
                    text = stringResource(
                        CoreR.string.photo_map_viewer_index,
                        pagerState.currentPage + 1,
                        photos.size,
                    ),
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                )
                photos.getOrNull(pagerState.currentPage)?.let { m ->
                    Text(
                        text = formatTime(m),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            // F-MEDIA-33 视频走系统播放器（内置播放器 v1.1）+ 关闭
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
            ) {
                val current = photos.getOrNull(pagerState.currentPage)
                if (current?.mediaType == "VIDEO") {
                    TextButton(onClick = {
                        runCatching {
                            ctx.startActivity(
                                Intent(Intent.ACTION_VIEW)
                                    .setDataAndType(android.net.Uri.parse(current.uri), "video/*")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            )
                        }
                    }) {
                        Text(stringResource(CoreR.string.photo_map_play_video), color = Color.White)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(CoreR.string.common_action_close), color = Color.White)
                }
            }
        }
    }
}

// L-19：改为 @Composable，才能走资源里的 common_stat_unknown（原来是硬编码 "—"）
@Composable
private fun formatTime(m: MediaIndexEntity): String {
    val t = m.dateTakenMs ?: m.dateModifiedMs
    if (t <= 0) return stringResource(CoreR.string.common_stat_unknown)
    return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(t))
}
