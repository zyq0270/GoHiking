// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.common.logging

import timber.log.Timber

/**
 * 全局 Timber Tree：把 logcat 的 tag 统一成「**外层类名**」。
 *
 * ## 为什么需要它（2026-11-19 真机排查华为手表时踩的坑）
 *
 * Timber 5.0.1 的 tag 取自**调用栈里第一个非 Timber 帧**。实测（`javap` 反编译
 * `timber-5.0.1.aar` 里的 `timber.log.Timber$DebugTree`）：
 *
 * ```
 * getTag$timber_release():
 *   1) 先取 super.tag（即显式 tag，`Timber.tag("X")` 设的那个；为 null 才继续）
 *   2) new Throwable().stackTrace → 遍历，取【第一个 className 不在 fqcnIgnore 里】的帧
 *      （fqcnIgnore = Timber / Timber$Forest / Timber$Tree / Timber$DebugTree）
 *   3) 把该帧交给 createStackElementTag(element) 生成 tag
 * ```
 *
 * 而 Kotlin 的**非 inline lambda** 会被编译成独立的合成类，于是写在 lambda 里的
 * `Timber.*`，它的「第一个非 Timber 帧」就是那个合成类 ⇒ tag 变成合成类名：
 *
 * | 合成类 | 原 logcat tag | 本 Tree 修好后 |
 * |---|---|---|
 * | `HuaweiHealthDriver$connect$2` | `HuaweiHealthDriver$connect` | `HuaweiHealthDriver` |
 * | `HuaweiSession$samples$1` | `HuaweiSession$samples` | `HuaweiSession` |
 * | `HuaweiSession$awaitResponseOrNull$2` | `HuaweiSession$awaitResponseOrNull` | `HuaweiSession` |
 * | `HuaweiRfcommChannel$1` | `HuaweiRfcommChannel` | `HuaweiRfcommChannel` |
 *
 * ⇒ 这些 tag **≠ 外层类名** ⇒ `adb logcat -s HuaweiSession:V` / `-s HuaweiHealthDriver:V`
 * 这类**按外层类名过滤**的命令会把它们**静默丢掉**（当时误判成「这行没打」）。
 *
 * ## 修法（一处改动，覆盖全部调用点）
 *
 * Timber 5.0.1 留了唯一一个扩展点：[Timber.DebugTree.createStackElementTag]。
 * 本 Tree 只覆盖它的 **tag 计算**部分，把 tag 换成外层类名 ——
 * **不需要**逐个去改那 30 处 `Timber.*` 调用点（那是打地鼠）。
 *
 * ## ⚠ 副作用（预期行为）
 *
 * 生效后**所有** `Timber.*` 的 tag 都变成外层类名 ⇒ 原本靠 `$` 后缀区分的日志会
 * **合并到同一个 tag**（`HuaweiSession$samples` 与 `HuaweiSession$awaitResponseOrNull`
 * 都变成 `HuaweiSession`）。这是**预期且正确**的：外层类名才是有意义的身份，
 * 合成类名只是编译器产物。
 *
 * 另外两点：
 * - 显式 tag（`Timber.tag("X")`）优先级更高，**不受本 Tree 影响**（Timber 先查 explicitTag）。
 * - 本 Tree 不做 23 字符截断（Timber 只在 `Build.VERSION.SDK_INT < 26` 时截断）；
 *   本项目 minSdk = 26，且 Android O 以后 logcat tag 不再有长度限制。
 */
class GhTimberTree : Timber.DebugTree() {

    /**
     * 覆盖 tag 的计算：永远返回**外层类名**。
     *
     * Timber 5.0.1 的实际可覆盖签名（`javap -p timber-5.0.1.aar` 实测）：
     * `protected String createStackElementTag(StackTraceElement)`，
     * Kotlin 侧为 `protected open fun createStackElementTag(element: StackTraceElement): String?`
     * （方法带 `ACC_PROTECTED` 且**没有** `ACC_FINAL` ⇒ 是 `open`，可被外部模块的子类覆盖）。
     *
     * ⚠ 与 Timber 4.x 的 `createStackElementTag(stackTrace: Array<StackTraceElement>)`
     * **签名不同**，升级/降级 Timber 时必须重新核对。
     */
    override fun createStackElementTag(element: StackTraceElement): String? =
        stableTag(element.className)
}

/**
 * 纯函数：类名 → 稳定 tag。
 *
 * 规则：取简单类名（去掉包名），再**从第一个 `$` 起截断**（含 `$` 本身）：
 *
 * | 入参 | 出参 |
 * |---|---|
 * | `HuaweiHealthDriver$connect` | `HuaweiHealthDriver` |
 * | `HuaweiSession$samples` | `HuaweiSession` |
 * | `HuaweiHealthDriver` | `HuaweiHealthDriver`（原样） |
 * | `Some$Outer$1` | `Some`（只去掉**第一个 `$` 之后**的） |
 * | `com.gohiking.core.wearable.huawei.HuaweiSession$samples` | `HuaweiSession` |
 *
 * 为什么只去到**第一个** `$`：Kotlin 的嵌套/内部类形如 `Outer$Inner`，
 * `Outer` 才是有意义的身份。
 *
 * 纯函数 ⇒ **零 Android 依赖**（不碰 Android 框架日志 / `android.os.Build`），
 * 可直接在本地 JVM 单测里测（见 `GhTimberTreeTest`）。
 */
internal fun stableTag(className: String): String {
    val simpleName = className.substringAfterLast('.')
    val dollarIndex = simpleName.indexOf('$')
    return if (dollarIndex >= 0) simpleName.substring(0, dollarIndex) else simpleName
}
