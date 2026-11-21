package com.gohiking.core.wearable.driver.huawei.sleepflow

import java.io.File

/**
 * **睡眠原始文件的「目录约定」** —— 真机文件放哪、离线标定台从哪读。
 *
 * ## ⭐ 为什么要一个「固定目录」
 *
 * - 明天真机把 `sleep_state.bin` / `sleep_data.bin` 取下来 ⇒ ⇒ **放到本机某个固定目录**
 *   ⇒ ⇒ 离线标定台（一个 JVM 单测）就能**直接读** ⇒ ⇒ **改阈值 ⇒ 本机几秒重跑**
 *   （**不用再连表**）；
 * - ⇒ ⇒ 目录解析顺序（**先到先得**）：
 *
 * | 顺序 | 来源 | 说明 |
 * |---|---|---|
 * | 1 | **显式参数** | 测试 / 调用方直接给（⇒ 最可控） |
 * | 2 | **环境变量 `GO_HIKING_SLEEP_FILES`** | ⭐ **最常用**（一条命令换目录） |
 * | 3 | **系统属性 `gohiking.sleep.files`** | 备用口子 |
 * | 4 | `<java.io.tmpdir>/opencode/sleepfiles` | 兜底（**可移植**） |
 *
 * ## ⚠⚠ **审查修复：STD-1-11 / SPC-1-05**
 *
 * - ⚠ 原先候选链里第 4 条是「**本机约定目录**」= **开发者本机的绝对路径**
 *   （形如 `C:\Users\<某人>\AppData\Local\Temp\opencode\sleepfiles`）⇒ ⇒ **已删除**
 *   （**个人机路径不许进源码** ⇒ 更不许进 APK）；
 * - ⚠ 本文件（连同 `HuaweiSleepBench`）**只被测试引用** ⇒ ⇒ **整体移出生产源集**
 *   （现在住在 `core/wearable/src/test/.../huawei/sleepflow/` ⇒ **不进 APK**）。
 *
 * ## ⚠ 环境变量**可能读到旧值**（Gradle 守护进程）
 *
 * - Gradle 的测试工作进程**继承守护进程的环境** ⇒ ⇒ 守护进程是在设变量**之前**起的
 *   ⇒ ⇒ 读到的还是旧值；
 * - ⇒ ⇒ **改了环境变量要 `--stop` / `--no-daemon` 再跑**（交付说明里写清楚）。
 *
 * ## ⚠ 读文件**不抛异常**
 *
 * - 文件不在 / 读不动 ⇒ 返回 **null** ⇒ ⇒ 标定台「跳过」而不是「红」。
 */
object SleepFileSources {

    /** **环境变量名**（指定睡眠文件目录）。 */
    const val ENV_DIR: String = "GO_HIKING_SLEEP_FILES"

    /** **系统属性名**（指定睡眠文件目录）。 */
    const val PROP_DIR: String = "gohiking.sleep.files"

    /** `sleep_state.bin` 的文件名（= 表侧文件类型 14）。 */
    const val STATE_FILE_NAME: String = "sleep_state.bin"

    /** `sleep_data.bin` 的文件名（= 表侧文件类型 15）。 */
    const val DATA_FILE_NAME: String = "sleep_data.bin"

    /**
     * **候选目录**（按优先级排列；⚠ **可能重复** ⇒ 读取方按顺序试即可）。
     *
     * ## ⚠⚠ **显式指定 ⇒ 就用它**（**不再看后面的候选**）
     *
     * - ⇒ ⇒ 单测**确定**（不会因为「某个候选目录里恰好有文件」而变红）；
     * - ⇒ ⇒ 调用方说「就看这个目录」时，我们**不越权**去别的目录找。
     *
     * @param explicitDir 显式指定的目录（**空白 ⇒ 走下面的候选链**）。
     */
    fun candidateDirs(explicitDir: String? = null): List<File> {
        val explicit = explicitDir?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) {
            return listOf(File(explicit))
        }
        val result = LinkedHashSet<File>()
        System.getenv(ENV_DIR)?.trim()?.takeIf { it.isNotEmpty() }?.let { result += File(it) }
        System.getProperty(PROP_DIR)?.trim()?.takeIf { it.isNotEmpty() }?.let { result += File(it) }
        // ⚠ 审查修复：STD-1-11 / SPC-1-05 删掉了「开发者本机绝对路径」那条候选
        //   ⇒ ⇒ 只留**可移植**的兜底（`<java.io.tmpdir>/opencode/sleepfiles`）。
        System.getProperty("java.io.tmpdir")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            result += File(it, "opencode/sleepfiles")
        }
        return result.toList()
    }

    /**
     * **解析目录**（= 第一个候选）。
     *
     * @param explicitDir 显式指定的目录（**空白 ⇒ 忽略**）。
     */
    fun resolveDir(explicitDir: String? = null): File =
        candidateDirs(explicitDir).first()

    /**
     * **读 `sleep_state.bin`**（⚠ **不在 ⇒ null**；读失败 ⇒ null，**不抛异常**）。
     */
    fun readState(dir: File): ByteArray? = readIfExists(File(dir, STATE_FILE_NAME))

    /**
     * **读 `sleep_data.bin`**（⚠ **不在 ⇒ null**；读失败 ⇒ null，**不抛异常**）。
     */
    fun readData(dir: File): ByteArray? = readIfExists(File(dir, DATA_FILE_NAME))

    /**
     * **目录里有没有睡眠文件**（⇒ 标定台据此决定「跑」还是「跳过」）。
     */
    fun hasSleepFiles(dir: File): Boolean =
        File(dir, STATE_FILE_NAME).isFile || File(dir, DATA_FILE_NAME).isFile

    /** **读文件**（不存在 / 读不动 ⇒ null）。 */
    private fun readIfExists(file: File): ByteArray? =
        if (!file.isFile) {
            null
        } else {
            try {
                file.readBytes()
            } catch (e: Exception) {
                // ⚠ **读不动就当没有**（⇒ 标定台跳过）⇒ 绝不把异常抛给测试。
                null
            }
        }
}
