package com.gohiking.core.data.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 媒体扫描「能不能跳过 EXIF 重读」的判定单测。
 *
 * 这条判定是 2026-11-10 真机反馈的核心：用户手机里的照片都有 GPS，照片地图却显示
 * 「未找到带位置信息的照片或视频」—— 因为第一次扫描时没授 ACCESS_MEDIA_LOCATION，
 * 系统隐藏了照片位置，那批「空位置」被增量扫描永久缓存了下来。
 *
 * 纯函数，不依赖 Android 框架，可在 JVM 上跑。
 */
class MediaScannerSkipTest {

    @Test
    fun `没扫过的条目必须重读`() {
        assertFalse(canSkipExifRead(null, oldScanTrusted = true, newDateModifiedMs = 100, force = false))
    }

    @Test
    fun `文件变了必须重读`() {
        assertFalse(canSkipExifRead(100, oldScanTrusted = true, newDateModifiedMs = 200, force = false))
    }

    @Test
    fun `位置结论不可信时必须重读`() {
        // 没授 ACCESS_MEDIA_LOCATION 时扫出来的「没位置」不能当结论缓存
        assertFalse(canSkipExifRead(100, oldScanTrusted = false, newDateModifiedMs = 100, force = false))
    }

    @Test
    fun `强制重扫时一律重读`() {
        assertFalse(canSkipExifRead(100, oldScanTrusted = true, newDateModifiedMs = 100, force = true))
        assertFalse(canSkipExifRead(100, oldScanTrusted = false, newDateModifiedMs = 100, force = true))
    }

    @Test
    fun `文件没变且结论可信才跳过`() {
        assertTrue(canSkipExifRead(100, oldScanTrusted = true, newDateModifiedMs = 100, force = false))
    }
}
