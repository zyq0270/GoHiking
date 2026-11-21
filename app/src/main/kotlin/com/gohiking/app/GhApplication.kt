// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.app

import android.app.Application
import com.gohiking.core.common.diag.GhDiagnostics
import com.gohiking.core.common.logging.GhTimberTree
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber

/**
 * 应用入口。
 *
 * 隐私合规红线（DEV §1.5）：onCreate 里【只】初始化 Timber 与 Hilt，
 * 严禁在此初始化高德 SDK / AMapLocationClient —— 必须等用户同意隐私政策后，
 * 由 core:map / core:location 的 Gate 类收口调用。
 */
@HiltAndroidApp
class GhApplication : Application() {

    override fun onCreate(): Unit {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(GhTimberTree())
        }
        // v0.7.0：全局崩溃/诊断记录。只在 Timber 之后注册一个 UncaughtExceptionHandler，
        // 不初始化任何 SDK、不联网、不加权限 —— 隐私同意时序保持原样（仍由 Gate 收口）。
        GhDiagnostics.install(this)
    }
}
