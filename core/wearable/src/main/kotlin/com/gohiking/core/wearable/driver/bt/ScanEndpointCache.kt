package com.gohiking.core.wearable.driver.bt

import com.gohiking.core.wearable.domain.ScannedEndpoint

/**
 * **最近一次扫描到的端点元数据缓存**（**纯 Kotlin、零 Android 依赖 ⇒ 可 JVM 单测**）。
 *
 * ## 为什么需要它（**这一轮最关键的一环**）
 *
 * 扫描到一台设备 ⇒ 它的地址**不在系统 bond 列表**里 ⇒ 而注册表在「探测认领」之前
 * **必须**先拿到该地址的元数据（[BondedDeviceMeta]）⇒ 若元数据**只**查 bond 列表，
 * 扫到的设备**必然**被判成「没配对」（`NOT_PAIRED`）⇒ ⇒ **全局中止 ⇒ 扫到了也一台都连不上**。
 *
 * ⇒ 本缓存就是**元数据的第二来源** ⇒ **bond 列表 ∪ 扫描缓存**（见 [BondedDeviceLister]）。
 *
 * ## TTL 为什么是 5 分钟（**理由**）
 *
 * 扫描结果**只该服务于「用户刚扫完就点某一台」这个窗口** ⇒ ⇒ **过期即失效**：
 *
 * - 过了这个窗口，用户看到的扫描结果**已经不是当前事实**（设备可能已走远 / 已关机）；
 * - 缓存里的地址**不该**在几分钟后还能被当成「刚扫到的那台」去连接。
 *
 * 5 分钟足够覆盖「扫完 → 看清列表 → 点某一台」的正常节奏，又不会让陈旧地址长期有效。
 *
 * ## 线程安全
 *
 * 写入方 = 扫描线程；读取方 = 连接线程 ⇒ ⇒ 用 [synchronized] 保护
 * （**纯 Kotlin ⇒ 可以直接跑 JVM 单测**，不必上 `Mutex`）。
 */
class ScanEndpointCache(private val ttlMs: Long = DEFAULT_TTL_MS) {

    /** 端点缓存（**key = 大写地址** ⇒ 查找天然大小写不敏感）。 */
    private val entries = LinkedHashMap<String, Entry>()

    /** 锁对象（**一把锁管全部读写** ⇒ 杜绝并发下的可见性问题）。 */
    private val lock = Any()

    /**
     * 记下一条扫描结果（**同地址覆盖** ⇒ 保留最新一次的那条）。
     *
     * @param endpoint 扫描到的端点。
     * @param nowMs 当前时刻（毫秒；⚠ **由调用方传入** ⇒ 时钟可测）。
     */
    fun put(endpoint: ScannedEndpoint, nowMs: Long) {
        synchronized(lock) {
            entries[endpoint.address.uppercase()] = Entry(endpoint = endpoint, atMs = nowMs)
        }
    }

    /**
     * 按地址找端点（**大小写不敏感**；**TTL 满即失效**）。
     *
     * @param address 蓝牙地址（大小写随意）。
     * @param nowMs 当前时刻（毫秒）。
     * @return 命中的端点；没命中 / 已过期 ⇒ `null`。
     */
    fun find(address: String, nowMs: Long): ScannedEndpoint? = synchronized(lock) {
        val key = address.uppercase()
        val entry = entries[key] ?: return@synchronized null
        if (nowMs - entry.atMs >= ttlMs) {
            // ⚠ 过期即失效（**顺手清掉** ⇒ 不让陈旧地址一直占着）
            entries.remove(key)
            null
        } else {
            entry.endpoint
        }
    }

    /** 清空缓存（**每轮扫描开始时调用** ⇒ 「每次扫描结果整体替换上一次」）。 */
    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    /** 一条缓存项（端点 + 写入时刻）。 */
    private data class Entry(val endpoint: ScannedEndpoint, val atMs: Long)

    companion object {

        /** **默认有效期**：5 分钟（理由见类注释）。 */
        const val DEFAULT_TTL_MS: Long = 5 * 60 * 1000L
    }
}
