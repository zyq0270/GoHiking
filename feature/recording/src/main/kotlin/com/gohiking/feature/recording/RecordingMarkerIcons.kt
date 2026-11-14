package com.gohiking.feature.recording

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.amap.api.maps.model.BitmapDescriptor
import com.amap.api.maps.model.BitmapDescriptorFactory

/**
 * 记录页标记图标（F-REC-76）：本模块自建小 bitmap，避免跨模块依赖 feature/media。
 * 纯图形，不写任何文字/数字（文案走 stringResource，登顶点描述用 rec_marker_summit_cd）。
 *
 * - 登顶点 SUMMIT：红旗
 * - 用户标记 MANUAL：橙水滴
 * - 提醒点 ALERT_ASCENT：绿上箭头 / ALERT_DESCENT：橙下箭头
 * - 其余（ALERT_DISTANCE / UNKNOWN）：蓝点
 *
 * 按 type 缓存 [BitmapDescriptor]，避免 markers 重建时反复分配位图。
 */
object RecordingMarkerIcons {

    private const val SIZE_PX = 48
    private val RED = Color.parseColor("#E24B4A")
    private val ORANGE = Color.parseColor("#EF9F27")
    private val GREEN = Color.parseColor("#639922")
    private val BLUE = Color.parseColor("#2F80ED")
    private val DARK = Color.parseColor("#1B1F24")

    private val cache = HashMap<String, BitmapDescriptor>()

    fun descriptor(type: String): BitmapDescriptor =
        cache.getOrPut(type) { BitmapDescriptorFactory.fromBitmap(draw(type)) }

    private fun draw(type: String): Bitmap {
        val bmp = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        when (type) {
            "SUMMIT" -> drawFlag(canvas, paint)
            "MANUAL" -> drawDrop(canvas, paint)
            "ALERT_ASCENT" -> drawArrow(canvas, paint, up = true, color = GREEN)
            "ALERT_DESCENT" -> drawArrow(canvas, paint, up = false, color = ORANGE)
            else -> drawDot(canvas, paint)
        }
        return bmp
    }

    /** 红旗：旗杆 + 右上三角旗 */
    private fun drawFlag(c: Canvas, p: Paint) {
        p.style = Paint.Style.FILL
        p.color = DARK
        c.drawRect(20f, 7f, 23f, 43f, p)
        p.color = RED
        val flag = Path().apply {
            moveTo(23f, 8f)
            lineTo(41f, 14f)
            lineTo(23f, 22f)
            close()
        }
        c.drawPath(flag, p)
    }

    /** 橙水滴：上圆 + 下尖 */
    private fun drawDrop(c: Canvas, p: Paint) {
        p.style = Paint.Style.FILL
        p.color = ORANGE
        c.drawCircle(24f, 20f, 12f, p)
        val tip = Path().apply {
            moveTo(13f, 24f)
            lineTo(35f, 24f)
            lineTo(24f, 43f)
            close()
        }
        c.drawPath(tip, p)
        p.color = Color.WHITE
        c.drawCircle(24f, 19f, 4f, p)
    }

    /** 上/下箭头：三角头 + 矩形杆 */
    private fun drawArrow(c: Canvas, p: Paint, up: Boolean, color: Int) {
        p.style = Paint.Style.FILL
        p.color = color
        val head = Path()
        if (up) {
            head.moveTo(24f, 5f)
            head.lineTo(42f, 25f)
            head.lineTo(6f, 25f)
            c.drawRect(18f, 25f, 30f, 43f, p)
        } else {
            head.moveTo(24f, 43f)
            head.lineTo(6f, 23f)
            head.lineTo(42f, 23f)
            c.drawRect(18f, 5f, 30f, 23f, p)
        }
        head.close()
        c.drawPath(head, p)
    }

    /** 蓝点：白色描边圆 + 蓝填充 */
    private fun drawDot(c: Canvas, p: Paint) {
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        c.drawCircle(24f, 24f, 15f, p)
        p.color = BLUE
        c.drawCircle(24f, 24f, 11f, p)
    }
}
