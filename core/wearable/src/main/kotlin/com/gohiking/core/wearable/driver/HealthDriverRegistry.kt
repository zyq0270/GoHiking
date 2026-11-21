package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.BondedDeviceKind
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import com.gohiking.core.wearable.driver.bt.BondedDeviceSource
import kotlinx.coroutines.flow.Flow
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * **厂商驱动注册表**（docs/WEARABLE-HEALTH-DEVICE.md §5 驱动 SPI；DEV-DESIGN §9.3 D-88 / D-92）。
 *
 * 定位：`:core:wearable` 里「**新增一个品牌 = 新增一个实现类**」这条纪律不变，但**编排层不再直接持有
 * 某一个 [HealthDriver]** —— 编排层持有的是**注册表**：
 * - **发现** = **只读系统 bond 列表的元数据**（vendor 无关，毫秒级，**不连接**）；
 * - **连接** = **探测认领**（probe & claim）—— `vendorId` 是认领的**结果**，不是连接的**输入**。
 *
 * 这样新增第二个品牌（华为手表）时**只加一个实现类 + 一条 `@Binds @IntoSet`**，
 * 编排层（`:core:data`）**一行都不用改**。
 *
 * ## 认领机制（**行为契约**，改动前先读）
 *
 * 认领标志（服务目录里有没有 `0x180D` / `000056ff` / `0xFE86`）**只有连接并服务发现之后才知道**
 * ⇒ 连接**不再**按 `vendorId` 找驱动，而是：
 *
 * 1. 读该地址的**元数据**（`metaOf`）⇒ 读不到 ⇒ `NOT_PAIRED`；
 * 2. **剪枝**：按 `meta.kind` 砍掉不可能的传输层组
 *    （`LE_ONLY` ⇒ 砍掉 RFCOMM 组；`CLASSIC_ONLY` ⇒ 砍掉 GATT 组；`DUAL` / `UNKNOWN` ⇒ 两组都留）；
 * 3. **排序**：按 **`(claimHint desc, vendorId asc)`** ——
 *    ⚠ **必须用显式排序键**：Dagger 的 `@IntoSet` 集合**顺序不是契约**，
 *    而这里顺序**语义承重**（决定谁先试）⇒ **不依赖注入顺序**；
 * 4. **按传输层分组**，逐组逐个试（见下）。
 *
 * ## 三条必须守住的规则
 *
 * 1. **同一传输层组内，第一个「传输层失败」即中止该组** —— 同组下一个驱动用的是同一条射频、
 *    同一个设备，再试一次只会再吃一次同样的超时；
 * 2. **全局阻塞（权限缺失 / 蓝牙关闭 / 未配对）立即中止整个探测**，不能每个驱动各报一遍；
 * 3. **顺序必须用显式排序键 `(claimHint desc, vendorId asc)`**（见上）。
 *
 * ## 失败负缓存（防手抖连点造成风暴）
 *
 * `地址 → (失败原因, 时间戳)`；**60 s 内重复请求直接返回上次结论**；
 * **只缓存失败**（成功必须真连 —— 缓存成功会挡住「设备刚上电」这种真实恢复）。
 */
class HealthDriverRegistry(
    private val drivers: List<HealthDriver>,
    private val lister: BondedDeviceSource,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** 已注册的厂商标识（按注册顺序去重；新增品牌后这里自动多一项）。 */
    val vendorIds: Set<String> = drivers.mapTo(LinkedHashSet()) { it.vendorId }

    /**
     * 按厂商标识找驱动（**已认领设备的直连快路径**用）。
     *
     * @return 匹配到的驱动；**没有该厂商的驱动时返回 null**。
     */
    fun driverFor(vendorId: String): HealthDriver? =
        drivers.firstOrNull { it.vendorId == vendorId }

    /**
     * **发现**：系统已配对设备（**只读元数据，毫秒级，不连接**）。
     *
     * @return 设备列表（`vendorId` **一律为 null** = 尚未认领）+ 失败原因。
     */
    suspend fun discover(): DeviceDiscoveryResult {
        val listing = lister.list()
        if (listing.devices.isEmpty()) {
            // ⚠ lister 已按「权限缺失 → 蓝牙关闭 → 空列表 ⇒ NOT_PAIRED」判好 ⇒ 直接透传
            return DeviceDiscoveryResult(devices = emptyList(), failure = listing.failure)
        }
        val devices = listing.devices.map { meta -> toDevice(meta) }
        return DeviceDiscoveryResult(devices = devices, failure = listing.failure)
    }

    /**
     * **连接**：已认领 ⇒ 按 `vendorId` 直连快路径；未认领 ⇒ **探测认领**。
     *
     * @throws DeviceConnectionException 连接失败（带 [DeviceReason]）。
     */
    suspend fun connect(device: HealthDevice): DeviceSession {
        // 快路径：已认领（vendorId 非空）⇒ 直连对应驱动（**不做探测**）
        val claimedVendorId = device.vendorId
        if (claimedVendorId != null) {
            val driver = driverFor(claimedVendorId)
                ?: throw DeviceConnectionException(
                    DeviceReason.UNSUPPORTED,
                    "没有该厂商的驱动（vendorId=$claimedVendorId）",
                )
            return claim(device, driver)
        }
        return probeAndClaim(device)
    }

    /**
     * **探测认领**（未认领设备的路径）。
     *
     * 流程：元数据 → 剪枝 → 排序 → 按传输层分组 → 逐组逐个试。
     */
    private suspend fun probeAndClaim(device: HealthDevice): DeviceSession {
        val address = device.identity?.address
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有地址")

        // 失败负缓存：60 s 内重复请求直接返回上次结论（防手抖连点造成探测风暴）
        cachedFailure(address)?.let { cached ->
            Timber.w("命中失败负缓存（address=%s, reason=%s）", address, cached.reason)
            throw DeviceConnectionException(cached.reason, "上次尝试失败（60 s 内不重复探测）")
        }

        val meta = lister.metaOf(address)
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有在系统里配对")

        var reachedButUnclaimed = false
        var lastFailure: DeviceReason? = null
        for (group in candidateGroups(meta)) {
            for (driver in group) {
                try {
                    return claim(device, driver)
                } catch (e: DeviceConnectionException) {
                    when (e.reason) {
                        // 「不是我的设备」⇒ 试下一个驱动
                        DeviceReason.UNSUPPORTED -> {
                            reachedButUnclaimed = true
                            continue
                        }
                        // 全局阻塞 ⇒ 立刻中止整个探测（不能每个驱动各报一遍）
                        DeviceReason.PERMISSION_MISSING,
                        DeviceReason.ADAPTER_OFF,
                        DeviceReason.NOT_PAIRED,
                        -> throw e

                        // 传输层失败 ⇒ **中止本组**（同组再试只是再吃一次同样的超时）
                        else -> {
                            lastFailure = moreSpecific(lastFailure, e.reason)
                            break
                        }
                    }
                }
            }
        }

        val reason = if (reachedButUnclaimed) {
            DeviceReason.NO_SUPPORTED_DRIVER
        } else {
            lastFailure ?: DeviceReason.UNKNOWN
        }
        cacheFailure(address, reason)
        throw DeviceConnectionException(reason, "没有驱动认领这台设备")
    }

    /**
     * 认领成功：拿会话，并把**会话的设备**的 `vendorId` **强制**写成认领它的驱动。
     *
     * ⚠ 驱动不必操心这件事（认领标志是注册表定的）。
     */
    private suspend fun claim(device: HealthDevice, driver: HealthDriver): DeviceSession {
        val session = driver.connect(device)
        val claimed = session.device.copy(vendorId = driver.vendorId)
        return ClaimedSession(delegate = session, device = claimed, vendorId = driver.vendorId)
    }

    /**
     * 候选分组：**剪枝 → 排序 → 按传输层分组**。
     *
     * ⚠ **排序键是显式的** `(claimHint desc, vendorId asc)` —— **不依赖注入顺序**
     * （Dagger 的 `@IntoSet` 集合顺序不是契约）。
     */
    internal fun candidateGroups(meta: BondedDeviceMeta): List<List<HealthDriver>> {
        val pruned = drivers.filter { driver -> isTransportPossible(driver, meta.kind) }
        val sorted = pruned.sortedWith(
            compareByDescending<HealthDriver> { driver -> driver.claimHint(meta) }
                .thenBy { driver -> driver.vendorId },
        )
        // ⚠ 分组顺序 = 排序后**首次出现**该传输层的次序（确定性：排序键已定）
        return sorted.groupBy { driver -> driver.transport }.values.toList()
    }

    /** 设备类型 ⇒ 哪些传输层**有可能**（`LE_ONLY` 不能走 RFCOMM，`CLASSIC_ONLY` 不能走 GATT）。 */
    private fun isTransportPossible(driver: HealthDriver, kind: BondedDeviceKind): Boolean =
        when (kind) {
            BondedDeviceKind.LE_ONLY -> driver.transport == DeviceTransport.GATT
            BondedDeviceKind.CLASSIC_ONLY -> driver.transport == DeviceTransport.RFCOMM
            BondedDeviceKind.DUAL, BondedDeviceKind.UNKNOWN -> true
        }

    /** 失败原因里取**更具体**的那个（沿用注册表的优先级表）。 */
    private fun moreSpecific(current: DeviceReason?, candidate: DeviceReason): DeviceReason =
        if (current == null || priorityOf(candidate) < priorityOf(current)) candidate else current

    /** bond 设备 → 候选设备（**尚未认领** ⇒ `vendorId = null`）。 */
    private fun toDevice(meta: BondedDeviceMeta): HealthDevice = HealthDevice(
        // ⚠ deviceId **只按地址派生**（不带厂商前缀）——
        //   否则认领前后 id 会变 ⇒ 登记与列表对不上。
        deviceId = stableDeviceId(meta.address),
        vendorId = null,
        modelName = meta.name.orEmpty(),
        identity = DeviceIdentity(
            address = meta.address,
            serial = null,
            vendorCode = null,
            productCode = null,
        ),
        firmwareVersion = null,
        capabilities = emptySet(),
        connection = DeviceConnectionState.IDLE,
        bondKind = meta.kind,
    )

    /** 失败负缓存（**只缓存失败**）。 */
    private fun cacheFailure(address: String, reason: DeviceReason) {
        failureCache[address] = CachedFailure(reason = reason, atMs = clock())
    }

    /**
     * **作废某台设备的失败负缓存**（让下一次连接**真的去试**）。
     *
     * ⚠ 负缓存的目的是**防手抖连点**造成探测风暴（一次探测要逐个驱动试、每个传输层 8 s 超时），
     * **不是**为了阻止用户**主动**重试 ⇒ 用户明确要求重试时**必须**先作废它。
     *
     * 典型场景（PRD §6.11.5 / `F-WEAR-31`）：用户按指引去厂商官方 App **解绑**后回到本 App
     * 点「重试连接」—— 若不作废负缓存，这一下会被 60 s 负缓存直接挡掉
     * ⇒ **与 PRD 写的「解绑后一键重试」自相矛盾**。
     */
    fun invalidateFailure(address: String) {
        if (failureCache.remove(address) != null) {
            Timber.i("已作废失败负缓存（address=%s）", address)
        }
    }

    /** 取有效的失败负缓存（超过 [FAILURE_CACHE_MS] 即失效）。 */
    private fun cachedFailure(address: String): CachedFailure? {
        val cached = failureCache[address] ?: return null
        if (clock() - cached.atMs > FAILURE_CACHE_MS) {
            failureCache.remove(address)
            return null
        }
        return cached
    }

    /**
     * 失败原因的优先级（**数值越小越优先**）。
     *
     * ⚠ 顺序即语义：权限缺失 / 蓝牙关闭是全局阻塞，必须优先暴露；其余越具体越优先。
     */
    private fun priorityOf(reason: DeviceReason): Int =
        FAILURE_PRIORITY[reason] ?: FAILURE_PRIORITY.size

    /** 一条失败负缓存。 */
    private data class CachedFailure(val reason: DeviceReason, val atMs: Long)

    /** 失败负缓存表（**只缓存失败**）。 */
    private val failureCache = ConcurrentHashMap<String, CachedFailure>()

    private companion object {

        /** 失败负缓存的有效期（毫秒）：60 s 内重复请求直接返回上次结论。 */
        const val FAILURE_CACHE_MS: Long = 60_000L

        /** 失败原因优先级表（高 → 低）。 */
        val FAILURE_PRIORITY: Map<DeviceReason, Int> = listOf(
            DeviceReason.PERMISSION_MISSING,
            DeviceReason.ADAPTER_OFF,
            DeviceReason.HOST_OCCUPIED,
            DeviceReason.NOT_PAIRED,
            DeviceReason.NOT_BOUND_TO_THIS_PHONE,
            DeviceReason.DEVICE_NOT_POWERED,
            DeviceReason.NO_SUPPORTED_DRIVER,
            DeviceReason.UNSUPPORTED,
            DeviceReason.UNKNOWN,
        ).withIndex().associate { (index, reason) -> reason to index }

        /**
         * 本地稳定 UUID：**只按地址派生**（不带厂商前缀）。
         *
         * ⚠ 认领前后必须是**同一个 id** ⇒ 不能把厂商标识掺进来
         * （否则认领后 id 变了 ⇒ 已登记的设备与列表里的对不上）。
         */
        fun stableDeviceId(address: String): String =
            UUID.nameUUIDFromBytes("bt:$address".toByteArray(Charsets.UTF_8)).toString()
    }
}

/**
 * **认领后的会话**（把 `device.vendorId` 强制写成认领者的驱动标识）。
 *
 * ⚠ 委托给原会话 ⇒ 样本流 / 断链 / 开测量 / 关闭全部原样转发（**不改变任何行为**）。
 */
private class ClaimedSession(
    private val delegate: DeviceSession,
    override val device: HealthDevice,
    override val vendorId: String,
) : DeviceSession {

    // 审查修复：STD-3-02 公开 API 必须显式声明返回类型
    override fun samples(): Flow<HealthSample> = delegate.samples()

    override suspend fun startMeasurement(capability: HealthCapability) =
        delegate.startMeasurement(capability)

    override val measurementRenewalMs: Long? get() = delegate.measurementRenewalMs

    // ⚠ **必须转发**（默认实现是 null ⇒ 不转发就丢掉了驱动新签发的长期凭据）
    override val issuedCredential: DeviceCredential? get() = delegate.issuedCredential

    override val linkLost get() = delegate.linkLost

    // 审查修复：STD-3-02 公开 API 必须显式声明返回类型
    override fun close(): Unit = delegate.close()
}
