// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location

/**
 * 隐私合规闸门（DEV §1.5 红线）。
 *
 * 高德 **地图** SDK 要求 `MapsInitializer.updatePrivacyShow/Agree` 先于首个 MapView 创建；
 * **定位** SDK 同样要求 `AMapLocationClient.updatePrivacyShow/Agree` 先于首个
 * `AMapLocationClient` 实例化（loc 6.4.5 起强制）。C-03：此前全仓库只调了地图那两个，
 * 定位侧的从未被调用——既违反「用户同意前不初始化 SDK」，合规未通过时也会直接拒绝定位。
 *
 * 用法：App 在用户点击「同意」后调用 [markAgreed]；core 层各 SDK 包装类在初始化前 [assertAgreed]。
 */
object PrivacyConsent {

    /**
     * Holder 模式（DEV §1.2「禁 `object` 单例中的可变字段」）：
     * 进程级可变状态放在 Holder **实例**里，`object` 本身只保留一个不可变引用。
     */
    private class Holder {
        @Volatile
        var agreed: Boolean = false
    }

    private val holder = Holder()

    /** 用户是否已同意隐私政策（只读；写入只能经 [markAgreed]）。 */
    val agreed: Boolean get() = holder.agreed

    fun markAgreed(): Unit {
        holder.agreed = true
    }

    fun assertAgreed(component: String): Unit {
        check(holder.agreed) {
            "AMap $component 在用户同意隐私政策前被初始化（DEV §1.5 红线）"
        }
    }
}
