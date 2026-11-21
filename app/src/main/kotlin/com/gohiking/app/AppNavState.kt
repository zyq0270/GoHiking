// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 显式子页返回栈（v0.7.0 架构清理）。
 *
 * 替换 MainActivity 里 15 个互斥布尔的 else-if 硬遮蔽：任何一个子页都是栈里的一帧，
 * 「子页 A → 子页 B → 逐级返回」由 [push] / [pop] 天然成立，[goBack] 只认这个栈。
 * 记录页 / 盲步行走页由 [RecordingSession] 状态驱动（返回键走 moveTaskToBack），不进栈。
 *
 * 本轮**不启用 Navigation Compose**：全量路由重写风险高，先用最小状态机达到同样的返回语义。
 */
sealed interface AppPage {
    /** 首启权限引导（同意隐私后展示一次） */
    data object PermGuide : AppPage

    data class TripDetail(val tripId: String) : AppPage
    data object Wizard : AppPage
    data class PlanDetail(val routeId: String) : AppPage
    data object Plan : AppPage
    data object PhotoMap : AppPage
    data object About : AppPage
    data object Settings : AppPage
}

class AppNavState {

    /** 主 Tab：map / plan / history / health / me（health = 健康页 P-25 / F-WEAR-36） */
    var currentTab by mutableStateOf("map")

    private val stack = mutableStateListOf<AppPage>()

    /** 栈顶 = 当前展示的子页；null = 回到主 Tab 页 */
    val current: AppPage? get() = stack.lastOrNull()

    /** 点底部 Tab：切 Tab 并清空子页栈（用户明确要回主页面） */
    fun selectTab(tab: String): Unit {
        currentTab = tab
        stack.clear()
    }

    /** 只改 Tab、不动栈（如向导保存后 pop 回 plan Tab） */
    fun setTab(tab: String): Unit {
        currentTab = tab
    }

    /** 压入子页；重复压同一帧直接忽略，避免连点产生两帧 */
    fun push(page: AppPage): Unit {
        if (stack.lastOrNull() != page) stack += page
    }

    /** 弹出一帧；栈已空返回 false（交给调用方处理 Tab / 退出） */
    fun pop(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    fun clear(): Unit {
        stack.clear()
    }
}
