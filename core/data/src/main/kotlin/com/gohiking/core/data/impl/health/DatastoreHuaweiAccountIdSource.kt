package com.gohiking.core.data.impl.health

import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.driver.huawei.HuaweiAccountIdSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * **华为账号 ID 的来源**（DataStore 实现）—— **编排层**负责持久化与保密口径。
 *
 * ## 数据流（账号从 datastore 到驱动）
 *
 * ```
 * DataStore（wear_huawei_account_id，用户在设置里手动录入）
 *   → DatastoreHuaweiAccountIdSource（**编排层读**）
 *   → HuaweiAccountIdSource（驱动问「这台设备对应哪个账号」）
 *   → HuaweiHealthDriver（拿到 ⇒ `0x1A05` 带账号下发 / `0x1A01` 也才发）
 * ```
 *
 * ⚠ **驱动不依赖 datastore**（依赖方向是 `core:data → core:wearable`）⇒ 由本类中转。
 * ⚠⚠ **敏感凭据**（PRD `F-WEAR-38`）：**只存本机、不导出、不上传、不进日志**
 *   —— 这个键**不在**备份导出的白名单里；本类也**不打任何日志**（账号值只进内存）。
 *
 * ## ⚠ 为什么是「**缓存**」而不是每次现读
 *
 * ⚠ 本接口是**同步**的（[HuaweiAccountIdSource.accountIdOf]）⇒ DataStore 只有挂起 API
 *   ⇒ **每次现读就得 `runBlocking`**（阻塞驱动线程 ⇒ 可能踩到协议截止时间）
 *   ⇒ 改成「**构造时起一个协程收集 flow，把值刷进缓存**」。
 *
 * ⚠ 缓存是 `@Volatile` 的**单个字符串**（不是整个设置对象）⇒ 读侧**零锁**、零分配。
 *
 * ## ⚠ 冷启动瞬间的取值（诚实说明）
 *
 * 缓存由收集协程**异步**填充 ⇒ 极短窗口内（App 刚起来、收集协程还没收到第一个值）
 *   `accountIdOf` 会返回 `null`（= 走官方的「没登录」形态）。
 * ⇒ **不阻塞等待**（阻塞会把驱动的协议超时拖长 ⇒ 更糟）。
 * ⇒ 用户点「重试」再连一次即可命中（值已在缓存里）。
 */
class DatastoreHuaweiAccountIdSource(
    private val settings: SettingsRepository,
    scope: CoroutineScope,
) : HuaweiAccountIdSource {

    /**
     * **缓存的账号 ID**（空串 = 没录入）。
     *
     * ⚠ `@Volatile` ⇒ 收集协程写、驱动线程读，**跨线程可见**（不靠 happens-before 的偶然）。
     */
    @Volatile
    private var cachedAccountId: String = ""

    init {
        // ⚠ `UNDISPATCHED` ⇒ **构造返回前就已订阅** flow ⇒ 第一个值尽早到达（少一段空窗）。
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            settings.settings
                .collect { snapshot -> cachedAccountId = snapshot.wearHuaweiAccountId.trim() }
        }
    }

    /**
     * 取该设备对应的账号 ID。
     *
     * ⚠ **按设备取**：账号是**用户手动录入**的（不是设备签发的）⇒ 本账号对本机所有华为设备通用
     *   ⇒ 这里**不按 deviceId 过滤**（换设备不必重录）。
     * ⚠ **没录入 / 缓存还没就绪 ⇒ null** ⇒ 驱动走官方的「没登录」形态（**不编造账号**）。
     */
    override fun accountIdOf(deviceId: String): String? =
        cachedAccountId.takeIf { it.isNotEmpty() }
}
