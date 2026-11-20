package com.gohiking.core.wearable.driver.huawei.sleepflow

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **睡眠文件目录约定**的单元测试（**纯 JVM**；⚠ **不碰真机文件**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **文件不在 ⇒ 读到 null**（不是抛异常） | 抛异常 ⇒ 明天「文件还没取到」就把标定台跑红 |
 * | 2 | **文件在 ⇒ 读得到且内容一致** | 读错文件 ⇒ 标定台看的是别的表 |
 * | 3 | ⚠ **显式目录 ⇒ 就用它**（不看别的候选） | 偷偷去别的目录找 ⇒ 单测不确定 |
 *
 * ## ⚠ 夹具写在**临时目录**里（用完删掉 ⇒ 不污染仓库）
 */
class SleepFileSourcesTest {

    /** **临时目录**（每个用例一个 ⇒ 互不干扰）。 */
    private fun tempDir(): File {
        val dir = File.createTempFile("gohiking-sleep-src", "")
        assertTrue(dir.delete())
        assertTrue(dir.mkdirs())
        return dir
    }

    /**
     * ⚠ **文件不在 ⇒ 读到 null**（**不抛异常**）。
     */
    @Test
    fun `目录里没有文件时读到null`() {
        val dir = tempDir()
        try {
            assertNull(SleepFileSources.readState(dir))
            assertNull(SleepFileSources.readData(dir))
            assertFalse(SleepFileSources.hasSleepFiles(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * ⚠ **文件在 ⇒ 读得到且内容一致**。
     */
    @Test
    fun `目录里有文件时读得到`() {
        val dir = tempDir()
        try {
            val state = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
            val data = byteArrayOf(9, 10, 11)
            File(dir, SleepFileSources.STATE_FILE_NAME).writeBytes(state)
            File(dir, SleepFileSources.DATA_FILE_NAME).writeBytes(data)

            assertTrue(SleepFileSources.hasSleepFiles(dir))
            assertArrayEquals(state, SleepFileSources.readState(dir))
            assertArrayEquals(data, SleepFileSources.readData(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * ⚠ **显式目录 ⇒ 就用它**（不再看后面的候选 ⇒ 单测确定）。
     */
    @Test
    fun `显式目录优先且是排他的`() {
        val dir = tempDir()
        try {
            val candidates = SleepFileSources.candidateDirs(dir.path)
            assertEquals(1, candidates.size)
            assertEquals(dir.path, candidates[0].path)
            assertEquals(dir.path, SleepFileSources.resolveDir(dir.path).path)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * ⚠ **没显式指定 ⇒ 至少有一个候选**（默认目录永远在链上 ⇒ 明天把文件放那儿就能用）。
     */
    @Test
    fun `没有显式指定时也有候选目录`() {
        val candidates = SleepFileSources.candidateDirs()
        assertTrue("候选目录不能为空", candidates.isNotEmpty())
        assertEquals(candidates.first().path, SleepFileSources.resolveDir().path)
    }
}
