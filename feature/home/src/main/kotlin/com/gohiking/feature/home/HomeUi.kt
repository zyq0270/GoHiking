// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.database.entity.PlannedRouteWithLegs
import com.gohiking.core.location.LocationFix
import com.gohiking.core.resources.R as CoreR

@Composable
fun PrivacyGate(onAgree: () -> Unit, onDecline: () -> Unit): Unit {
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text(stringResource(CoreR.string.common_privacy_title)) },
        text = { Text(stringResource(CoreR.string.common_privacy_message)) },
        confirmButton = {
            TextButton(onClick = onAgree) { Text(stringResource(CoreR.string.common_privacy_agree)) }
        },
        dismissButton = {
            TextButton(onClick = onDecline) { Text(stringResource(CoreR.string.common_privacy_decline)) }
        },
    )
}

/** P-02 地图右上的圆形工具按钮（44dp 白底 12dp 圆角，20dp 图标）。 */
@Composable
fun MapButton(
    icon: ImageVector,
    contentDescriptionRes: Int,
    onClick: () -> Unit,
): Unit {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = stringResource(contentDescriptionRes),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** P-01/P-02 通用胶囊按钮（原型 .btn.pri/.red/.gray：高 48dp、圆角 12dp、图标+文案）。 */
@Composable
fun GhPillButton(
    text: String,
    icon: ImageVector?,
    container: Color,
    content: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null,
): Unit {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(container)
            .then(
                if (border != null) {
                    Modifier.border(border, shape)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                color = content,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/**
 * P-01 权限引导页（prototype 对齐）：品牌头 + 逐项权限说明卡 + 「全部允许 / 稍后设置」。
 * 仅在首次同意隐私政策后展示一次；定位权限仍会在开始记录时兜底申请（F-REC-53）。
 */
@Composable
fun PermissionGuideScreen(onDone: () -> Unit): Unit {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(setOf<String>()) }

    fun refresh(): Unit {
        fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        granted = buildSet {
            // 定位只看精确定位：「大致位置」不算就绪（F-REC-53）
            if (has(Manifest.permission.ACCESS_FINE_LOCATION)) add("loc")
            if (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)) add("notif")
            if (Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACTIVITY_RECOGNITION)) add("sensor")
            // ⚠ 媒体读取权限**不在本页申请**（PRD §8.1 P-01、§10 按需档）：
            // 媒体只服务照片地图一个功能，进那个页面时按需申请即可。
        }
    }

    DisposableEffect(Unit) {
        refresh()
        onDispose { }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { refresh() }

    data class GuideRow(val key: String, val title: Int, val desc: Int, val required: Boolean, val perms: List<String>)

    val rows = remember {
        buildList {
            add(
                GuideRow(
                    "loc", CoreR.string.guide_loc, CoreR.string.guide_loc_desc, true,
                    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                ),
            )
            add(
                GuideRow(
                    "notif", CoreR.string.guide_notif, CoreR.string.guide_notif_desc, false,
                    if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(),
                ),
            )
            add(
                GuideRow(
                    "sensor", CoreR.string.guide_sensor, CoreR.string.guide_sensor_desc, false,
                    if (Build.VERSION.SDK_INT >= 29) listOf(Manifest.permission.ACTIVITY_RECOGNITION) else emptyList(),
                ),
            )
            // ⚠ **没有媒体行**：媒体读取权限只服务照片地图，按 PRD §8.1 P-01 与 §10 按需档，
            // 首次进入照片地图页时再申请，首启不索取。
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding(),
    ) {
        // 品牌头
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Filled.Landscape,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(CoreR.string.app_name),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(6.dp))
            Text(text = "GoHiking", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Text(
            text = stringResource(CoreR.string.guide_title),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 4.dp),
        )
        Text(
            text = stringResource(CoreR.string.guide_subtitle),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 19.sp,
            modifier = Modifier
                .padding(horizontal = 18.dp)
                .padding(bottom = 12.dp),
        )

        // 权限卡
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Column {
                rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 13.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text = stringResource(row.title), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                if (row.required) {
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(MaterialTheme.colorScheme.errorContainer)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(CoreR.string.guide_tag_need_location),
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = stringResource(row.desc),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 17.sp,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        val isGranted = row.key in granted || row.perms.isEmpty()
                        val btnShape = RoundedCornerShape(10.dp)
                        Box(
                            modifier = Modifier
                                .clip(btnShape)
                                .background(
                                    if (isGranted) {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                )
                                .then(
                                    if (isGranted) {
                                        Modifier
                                    } else {
                                        Modifier.border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), btnShape)
                                    },
                                )
                                .then(
                                    if (isGranted || row.perms.isEmpty()) {
                                        Modifier
                                    } else {
                                        Modifier.clickable { launcher.launch(row.perms.toTypedArray()) }
                                    },
                                )
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isGranted) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(
                                    text = stringResource(
                                        if (isGranted) CoreR.string.guide_allowed else CoreR.string.guide_allow,
                                    ),
                                    fontSize = 13.sp,
                                    color = if (isGranted) {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 操作区：全部允许 / 稍后设置
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GhPillButton(
                text = stringResource(CoreR.string.guide_allow_all),
                icon = null,
                container = MaterialTheme.colorScheme.primary,
                content = MaterialTheme.colorScheme.onPrimary,
                onClick = {
                    fun isPermGranted(pp: String) =
                        ContextCompat.checkSelfPermission(context, pp) == PackageManager.PERMISSION_GRANTED
                    val pending = rows.flatMap { it.perms }.filterNot { isPermGranted(it) }.toTypedArray()
                    if (pending.isEmpty()) {
                        onDone()
                    } else {
                        launcher.launch(pending)
                    }
                },
                modifier = Modifier.weight(1f),
            )
            GhPillButton(
                text = stringResource(CoreR.string.guide_later),
                icon = null,
                container = MaterialTheme.colorScheme.surface,
                content = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                onClick = onDone,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Tab 高度（内容 56dp + 视觉余量），主 Tab 页按此值抬高底部内容。 */
val TabBarHeight = 64.dp

/**
 * P-02/07/10/14/25 底部 Tab 导航（原型 tabbar：地图/计划/记录/健康/我的）。
 * 仅主 Tab 页显示；子页面（选点/详情/照片地图/关于）不显示。
 */
@Composable
fun MainTabBar(
    current: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
): Unit {
    val tabs = listOf(
        Triple("map", Icons.Filled.LocationOn, CoreR.string.common_tab_map),
        Triple("plan", Icons.Filled.Route, CoreR.string.common_tab_plan),
        Triple("history", Icons.Filled.History, CoreR.string.common_tab_history),
        // F-WEAR-36 / P-25：健康板块（第 5 个 Tab），落在「记录」与「我的」之间
        Triple("health", Icons.Filled.FavoriteBorder, CoreR.string.common_tab_health),
        Triple("me", Icons.Filled.Person, CoreR.string.common_tab_me),
    )
    Surface(color = MaterialTheme.colorScheme.surface, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(56.dp),
        ) {
            tabs.forEach { (key, icon, labelRes) ->
                val selected = current == key
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable { onSelect(key) },
                ) {
                    Icon(
                        icon,
                        contentDescription = stringResource(labelRes),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        },
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(labelRes),
                        fontSize = 10.sp,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 需求 2：开始记录弹窗的行（计划 / 随意记录），选中态蓝底。 */
@Composable
fun PlanPickRow(
    title: String,
    subtitle: String?,
    badge: String?,
    selected: Boolean,
    onClick: () -> Unit,
): Unit {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (badge != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(text = badge, fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

/** 需求 2：计划 outbound 首点到当前位置的距离（推荐「最近」计划的依据）。 */
fun nearestDistanceMeters(
    fix: com.gohiking.core.location.LocationFix,
    plan: com.gohiking.core.database.entity.PlannedRouteWithLegs,
): Float {
    val leg = plan.legs.firstOrNull { it.legType == "OUTBOUND" } ?: plan.legs.firstOrNull()
    val first = leg?.let { leg ->
        runCatching { PolylineJson.decode(leg.polylineJson) }.getOrNull()
    }?.firstOrNull() ?: return Float.MAX_VALUE
    return distanceMeters(fix.lat, fix.lng, first.latitude, first.longitude).toFloat()
}

/** Haversine 球面距离（米）。GCJ-02 同系坐标直接算，误差远小于「最近」判据粒度。 */
fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val r = 6371000.0
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dp = Math.toRadians(lat2 - lat1)
    val dl = Math.toRadians(lng2 - lng1)
    val a = Math.pow(Math.sin(dp / 2), 2.0) + Math.cos(p1) * Math.cos(p2) * Math.pow(Math.sin(dl / 2), 2.0)
    return 2 * r * Math.asin(Math.sqrt(a))
}
