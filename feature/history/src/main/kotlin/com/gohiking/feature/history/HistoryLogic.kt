package com.gohiking.feature.history

import com.gohiking.core.common.geo.PolylineSimplifier
import com.gohiking.core.model.LatLngValue
import com.gohiking.core.model.WalkType

/**
 * feature:history 的纯逻辑（与 Android / Compose / Room 解耦，供 JVM 单测直接调用）。
 * 契约 v0.7：缩略图抽稀、盲步低精度点绘制、GPX 开关判定、多选集合。
 */

/**
 * 详情页轨迹**绘制**的点过滤（F-HIS-21 + 盲步补绘）：
 * - 普通记录只画 quality==0 的正常点；
 * - 盲步记录（BLIND）额外纳入 quality==1 的低精度点 —— 盲步整段可能都是低精度，
 *   若仍只取 quality==0，地图上会是一片空白（F-HIS 盲步详情轨迹不空白）。
 *
 * 注意：本函数**只影响绘制**。统计口径（chartSeries / kmSplits / gainSplits）仍走
 * 仓库里 quality==0 的查询，绝不改变任何数字。
 */
fun includeTrackPointForDraw(quality: Int, walkType: String): Boolean =
    quality == 0 || (WalkType.fromWire(walkType) == WalkType.BLIND && quality == 1)

/**
 * GPX 导出入口开关（F-IO-04 / F-IO-16）：仅当设置的 ioExtraFormats 含 "GPX" 时显示。
 * 与设置页写入值一致（SettingsViewModel：`"GPX" in s.ioExtraFormats`），大小写敏感。
 */
fun isGpxExportEnabled(extraFormats: Set<String>): Boolean = "GPX" in extraFormats

/**
 * 列表真缩略图抽稀：把真实轨迹点压到 ≤ maxPoints 个点（lat,lng 交替），
 * 先用已有的 [PolylineSimplifier] 去掉肉眼不可见的抖动，再等距降采样并保留首尾，
 * 避免几千点进 Compose 卡顿。空轨迹返回空列表（由 UI 画占位灰线，不伪装成真实轨迹）。
 * 输出格式与 [TripRowUi.thumbPoints] 既有字段一致：lat,lng,lat,lng…
 */
fun buildThumbPoints(latLngs: List<Pair<Double, Double>>, maxPoints: Int = THUMB_MAX_POINTS): List<Double> {
    if (latLngs.isEmpty() || maxPoints <= 0) return emptyList()
    val simplified = PolylineSimplifier.simplify(
        latLngs.map { LatLngValue(it.first, it.second) },
        THUMB_EPSILON_M,
    )
    val picked = downsampleKeepEnds(simplified, maxPoints)
    return ArrayList<Double>(picked.size * 2).apply {
        for (p in picked) {
            add(p.latitude)
            add(p.longitude)
        }
    }
}

/** 每列表缩略图最多点数（DEV §3.2：渲染层抽稀，数据库永远存原始点） */
const val THUMB_MAX_POINTS = 40

/** 缩略图几何抽稀容差（米）：52dp 的方块里 20m 以内的抖动不可见 */
private const val THUMB_EPSILON_M = 20.0

/** 等距降采样：保留首尾，中间每隔 size/maxPoints 取 1（O(n)，曲线形状基本不变） */
private fun <T> downsampleKeepEnds(src: List<T>, maxPoints: Int): List<T> {
    if (src.size <= maxPoints) return src
    val out = ArrayList<T>(maxPoints + 1)
    val step = src.size.toDouble() / maxPoints
    var i = 0.0
    while (i < src.size - 1) {
        out.add(src[i.toInt()])
        i += step
    }
    out.add(src[src.size - 1])
    return out
}

/** 多选：切换单条选中状态（已选则取消、未选则加入），返回新的不可变集合。 */
fun toggleSelection(selected: Set<String>, id: String): Set<String> =
    if (id in selected) selected - id else selected + id

/** 多选：全选当前可见 id 列表（去重）。 */
fun selectAllIds(ids: List<String>): Set<String> = ids.toSet()
