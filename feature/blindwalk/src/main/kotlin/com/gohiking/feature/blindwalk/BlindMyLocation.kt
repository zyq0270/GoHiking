package com.gohiking.feature.blindwalk

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.amap.api.maps.AMap
import com.amap.api.maps.model.BitmapDescriptor
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.Circle
import com.amap.api.maps.model.CircleOptions
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.gohiking.core.location.LocationFix
import kotlin.math.roundToInt

/**
 * 当前位置蓝点的层级：**必须高于已走轨迹折线（10）**，否则蓝点会被红线整段盖住。
 *
 * 高德图层做不到这件事：`isMyLocationEnabled` 的蓝点画在所有业务覆盖物**下面**。
 */
private const val MY_LOCATION_MARKER_Z = 20f

/** 精度圈层级：压在轨迹折线之上、蓝点之下（蓝点永远在最上面） */
private const val MY_LOCATION_CIRCLE_Z = 15f

/** 蓝点直径（dp）：与首页高德蓝点观感一致，24dp 在 17 级底图上一眼能看见 */
private const val MY_LOCATION_DOT_DP = 24f

/**
 * 精度圈最大绘制半径（米）。
 *
 * 刚开机/室内时定位精度可能到上千米，铺满整屏会把底图糊成一片蓝，
 * 轨迹也就看不见了 —— 超过这个半径就按这个半径画。
 */
private const val MY_LOCATION_ACCURACY_MAX_M = 300.0

/** 蓝点色（#2F80ED，与首页高德蓝点、计划线路去程同色系） */
private const val MY_LOCATION_BLUE = 0xFF2F80ED.toInt()

/** 精度圈填充 / 描边（与首页 `MyLocationStyle` 同色同透明度：alpha 18 / 70） */
private val MY_LOCATION_ACCURACY_FILL = Color.argb(18, 47, 128, 237)
private val MY_LOCATION_ACCURACY_STROKE = Color.argb(70, 47, 128, 237)

/**
 * 盲步行走页的「当前位置」覆盖物：蓝点 + 精度圈 + 朝向。
 *
 * ## 为什么自己画，不用高德的「我的位置」图层
 * - **层级**：SDK 的定位图层画在业务覆盖物**下面**，而已走轨迹折线 zIndex = 10 正好压在上面 → 蓝点被红线盖住；
 * - **时机**：`isMyLocationEnabled = true` 必须在视图挂到窗口之后开，挂在组合里时机不可靠（实测整层不出现）；
 * - **重复**：SDK 蓝点与自绘蓝点会叠在一起，分不清哪个是自己。
 *
 * ## 层级关系
 * | 覆盖物 | zIndex |
 * | --- | --- |
 * | 已走轨迹折线 | 10 |
 * | 精度圈 | 15 |
 * | 当前位置蓝点 | 20 |
 *
 * ## 朝向
 * 高德 `Marker.rotateAngle` 的定义是「**正北为 0、逆时针**为正」，
 * 而定位的 `bearing` 是「正北为 0、**顺时针**为正」→ 传给 SDK 时要**取负**。
 * 指针画成「尖端指北」，绕锚点（圆心）旋转。
 */
internal class BlindMyLocationOverlay(
    private val aMap: AMap?,
    /** 屏幕密度：位图按 dp 换算成 px，高密度屏上的蓝点不会被画小 */
    private val density: Float,
) {

    /**
     * 最近一次定位。
     *
     * 「手动定位」按钮要读它，但它是 1 Hz 的 —— 用普通字段而不是 Compose state，
     * 否则每秒都会重组整页（和相机跟随里的 `FollowControl` 同一个理由）。
     */
    var lastFix: LocationFix? = null
        private set

    private var marker: Marker? = null
    private var circle: Circle? = null

    /** 当前图标是否带朝向指针（bearing 由「无效」变「有效」时要换图） */
    private var needleShown: Boolean? = null

    /** 定位流来一个点：更新蓝点位置、朝向与精度圈 */
    fun update(fix: LocationFix) {
        val map = aMap ?: return
        lastFix = fix
        val ll = LatLng(fix.lat, fix.lng)

        val m = marker ?: map.addMarker(
            MarkerOptions()
                .position(ll)
                .icon(MyLocationDotIcon.of(dotSizePx(), withNeedle = false))
                .anchor(0.5f, 0.5f)
                .zIndex(MY_LOCATION_MARKER_Z)
                // 还没拿到第一个点之前不显示（避免先闪一个默认位置）
                .visible(false),
        ).also {
            marker = it
            needleShown = false
        }

        val c = circle ?: map.addCircle(
            CircleOptions()
                .center(ll)
                .radius(accuracyRadiusM(fix))
                .fillColor(MY_LOCATION_ACCURACY_FILL)
                .strokeColor(MY_LOCATION_ACCURACY_STROKE)
                .strokeWidth(2f)
                .zIndex(MY_LOCATION_CIRCLE_Z)
                .visible(false),
        ).also { circle = it }

        // 蓝点：位置 + 朝向
        m.setPosition(ll)
        val hasBearing = !fix.bearing.isNaN()
        if (needleShown != hasBearing) {
            m.setIcon(MyLocationDotIcon.of(dotSizePx(), withNeedle = hasBearing))
            needleShown = hasBearing
        }
        // 高德 rotateAngle「正北为 0、逆时针为正」，bearing「正北为 0、顺时针为正」→ 取负
        m.setRotateAngle(if (hasBearing) normalizeAngle(-fix.bearing) else 0f)
        m.setVisible(true)

        // 精度圈：跟着定位精度走；精度未知（<= 0）时不画，免得给一个假的圈
        c.setCenter(ll)
        c.setRadius(accuracyRadiusM(fix))
        c.setVisible(fix.accuracyM > 0f)
    }

    /**
     * 拆掉自己创建的覆盖物。
     *
     * ⚠ **只清自己的** —— 不能 `map.clear()`：那会连已走轨迹折线一起清掉。
     */
    fun dispose() {
        runCatching { marker?.remove() }
        runCatching { circle?.remove() }
        marker = null
        circle = null
        needleShown = null
    }

    /** 蓝点位图像素尺寸 */
    private fun dotSizePx(): Int = (MY_LOCATION_DOT_DP * density).roundToInt().coerceAtLeast(24)

    /** 精度圈半径（米）：夹在 1~300 m 之间 */
    private fun accuracyRadiusM(fix: LocationFix): Double =
        fix.accuracyM.toDouble().coerceIn(1.0, MY_LOCATION_ACCURACY_MAX_M)

    /** 角度归一到 [-180, 180)：SDK 的 rotateAngle 只认这个范围，传 350 会被绕回去 */
    private fun normalizeAngle(deg: Float): Float = ((deg + 540f) % 360f) - 180f
}

/**
 * 「当前位置」蓝点纹理：白色外圈 + 蓝色实心圆（与首页蓝点观感一致）。
 *
 * - 按 (像素尺寸, 是否带朝向指针) 缓存 [BitmapDescriptor]：
 *   位图上传纹理有成本，不能每秒重建；
 * - 朝向指针画成「尖端指北」，由 Marker 的 `rotateAngle` 绕锚点（圆心）旋转。
 */
private object MyLocationDotIcon {

    private val cache = LinkedHashMap<Int, BitmapDescriptor>()

    @Synchronized
    fun of(sizePx: Int, withNeedle: Boolean): BitmapDescriptor {
        val key = (sizePx shl 1) or (if (withNeedle) 1 else 0)
        cache[key]?.let { return it }

        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val c = sizePx / 2f
        val outer = c - 1f // 白圈外缘（留 1px 透明边，别让边缘被裁掉）
        val inner = outer * 0.62f // 蓝点半径
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        canvas.drawCircle(c, c, outer, paint.apply { color = Color.WHITE })
        canvas.drawCircle(c, c, inner, paint.apply { color = MY_LOCATION_BLUE })

        if (withNeedle) {
            // 朝向指针：尖端指北（正北），绕锚点（圆心）旋转
            val path = Path().apply {
                moveTo(c, c - inner * 0.88f)
                lineTo(c + inner * 0.46f, c + inner * 0.50f)
                lineTo(c, c + inner * 0.14f)
                lineTo(c - inner * 0.46f, c + inner * 0.50f)
                close()
            }
            canvas.drawPath(path, paint.apply { color = Color.WHITE })
        }

        return BitmapDescriptorFactory.fromBitmap(bmp).also { cache[key] = it }
    }
}
