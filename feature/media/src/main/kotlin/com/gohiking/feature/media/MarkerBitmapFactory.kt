package com.gohiking.feature.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * 聚合 marker 位图（P-12，F-MEDIA-13）。
 * - 气泡：圆形 + 数量文字，直径按 MediaClusterer.bubbleSizeDp 四级（dp→px 由 density 换算）；
 * - bitmap 尺寸用 px（AMap marker icon 直接吃像素）。
 *
 * ⚠ **只出气泡，不出照片缩略图**（2026-11-10 真机崩溃修复 + 用户裁定「全数字气泡」）：
 * 此前单点簇会为每张照片解码一张 96×96 缩略图当作 marker 图标 —— 七千张照片就是
 * 七千张位图（约 258MB）外加七千个 Marker，手机直接 OOM。现在地图上一律用带数量的
 * 圆形气泡，**地图渲染阶段不再解码任何照片**；要看照片由用户点开气泡后的聚合缩略图条
 * （那一簇才加载，不会一次性加载几千张）。
 */
object MarkerBitmapFactory {

    private val bubbleFill = Color.parseColor("#E65100") // 与登顶标记同色系（橙红）
    private val bubbleStroke = Color.WHITE
    private val textColor = Color.WHITE

    /**
     * 气泡位图缓存（按数量缓存）。
     *
     * 每次缩放重建 marker 都会重画一遍气泡；不缓存的话一次重建就是几百张位图的
     * 分配与回收。缓存后同一数量直接复用同一张位图。
     */
    private val bubbleCache = object : android.util.LruCache<Int, Bitmap>(BUBBLE_CACHE_SIZE) {
        override fun sizeOf(key: Int, value: Bitmap): Int = 1
    }

    /** 气泡缓存条目数（每条 ≤ 56dp 见方的位图，量级很小） */
    private const val BUBBLE_CACHE_SIZE = 64

    /** 气泡（[density] = 屏幕密度（dp→px 系数）） */
    fun bubble(context: Context, count: Int, density: Float): Bitmap {
        bubbleCache.get(count)?.let { return it }
        val sizeDp = com.gohiking.core.data.media.MediaClusterer.bubbleSizeDp(count)
        val sizePx = (sizeDp * density).toInt().coerceAtLeast(16)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bubbleFill
            style = Paint.Style.FILL
        }
        val cx = sizePx / 2f
        val r = sizePx / 2f - 2f
        canvas.drawCircle(cx, cx, r, paint)
        // 白描边
        paint.style = Paint.Style.STROKE
        paint.color = bubbleStroke
        paint.strokeWidth = 2f * density
        canvas.drawCircle(cx, cx, r - paint.strokeWidth / 2f, paint)
        // 数量文字
        paint.style = Paint.Style.FILL
        paint.color = textColor
        paint.textSize = sizePx * 0.42f
        paint.textAlign = Paint.Align.CENTER
        val text = if (count > 999) "999+" else count.toString()
        val textY = cx - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(text, cx, textY, paint)
        bubbleCache.put(count, bitmap)
        return bitmap
    }

    /** 退出照片地图页时清空气泡缓存（位图不留在内存里） */
    fun clearCache() = bubbleCache.evictAll()
}
