package com.gohiking.core.wearable.driver.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * **系统蓝牙链路状态跟踪器**（vendor 无关、**只读**）。
 *
 * 回答一个问题：**这台设备现在跟手机有蓝牙链路吗？**
 * 用来把设备列表分成三组：**已连接**（平铺在上方）、**未确认**（平铺，标「未确认」）、
 * **离线**（收进折叠分组）。归类口径见 [DeviceLinkResolver]。
 *
 * ## ⚠ 公开 API 的硬限制（**必须如实知道**，别假装能精确判定）
 *
 * | 链路 | 公开 API 能不能查 | 怎么查 |
 * |---|---|---|
 * | LE（GATT） | ✅ **能** | `getDevicesMatchingConnectionStates(GATT, STATE_CONNECTED)` |
 * | BR/EDR（**SPP / RFCOMM**） | ❌ **不能** | **系统没有公开的 SPP profile 常量** ⇒ 按 profile 查不到它 |
 *
 * ① LE 的查询入口 = `BluetoothManager.getDevicesMatchingConnectionStates`，
 * 第二个参数 = `intArrayOf(BluetoothProfile.STATE_CONNECTED)`。
 *
 * ⇒ **华为手表走经典蓝牙 RFCOMM** ⇒ 它「当前链路是否通着」**公开 API 查不到**。
 * 本类因此把证据合并（合并口径见 [DeviceLinkResolver]）：
 *
 * ① **ACL 连接 / 断开广播**（`BluetoothDevice.ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED`）
 *    —— protected 广播，第三方 App **可以**收到；覆盖 BR/EDR 与 LE 的物理链路；
 * ② **GATT 状态**（LE 设备，轮询）—— 只覆盖 LE；
 * ③ **本地登记**（「本 App 此前成功连接过这台设备」）—— 由调用方提供（弱证据）。
 *
 * ## ⚠ 冷启动会错过 ①（**这是公开 API 的硬限制，不是 bug**）
 *
 * ACL 连接事件只发生在「链路刚建立」的那一刻。若手机与手表**早就**连着、
 * 而本 App 的进程此刻才起来 ⇒ **收不到**那条广播 ⇒ 状态只能是 `UNKNOWN`
 * ⇒ 该设备会落进「**未确认**」组（**不是「离线」** —— 我们不知道它断没断）。
 *
 * ⚠ ③（本地登记）**不能**用来把它改判成「已连接」——
 * 历史事实 ≠ 当前状态 ⇒ 它只能当**辅助提示**（界面上一行小字）。
 *
 * ## 为什么放在 `driver/bt/`（vendor 无关层）
 *
 * 「系统里有哪些设备、它们现在有没有链路」都是**系统事实**，与厂商无关
 * ⇒ 与 [BondedDeviceLister]（读系统 bond 列表）做邻居，**不塞进任何厂商私有包**。
 *
 * ## 权限
 *
 * 读地址 / 查 GATT 状态在 Android 12+（API 31+）需要 `BLUETOOTH_CONNECT`
 * （清单里已声明）⇒ 所有调用都兜住 `SecurityException`，缺权限时**降级为「查不到」**，
 * 绝不崩。
 */
class BluetoothLinkTracker(context: Context) {

    private val appContext: Context = context.applicationContext

    /** 地址 → ACL 链路的**实时**状态（true = 已连上 / false = 已断开）。 */
    private val aclState = ConcurrentHashMap<String, Boolean>()

    /** 对外的实时状态（地址 → 状态）；ACL 广播与 GATT 轮询都会更新它。 */
    private val _linkStates = MutableStateFlow<Map<String, DeviceLinkState>>(emptyMap())
    val linkStates: StateFlow<Map<String, DeviceLinkState>> = _linkStates.asStateFlow()

    /** 轮询 / 发布用的小作用域（Binder 调用不放在主线程）。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var registered = false

    /**
     * ACL 连接 / 断开广播接收器。
     *
     * ⚠ `ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED` 是 **protected 广播** ——
     * 只有系统能发 ⇒ 注册时用 `RECEIVER_NOT_EXPORTED`（Android 13+ 必需，
     * 且**不会**因此收不到系统广播）。
     */
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val connected = when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> true
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
                else -> return
            }
            val address = intent.bondedDevice()?.safeAddress() ?: return
            aclState[address] = connected
            Timber.i("蓝牙链路%s：%s", if (connected) "连上" else "断开", address)
            publishAsync()
        }
    }

    init {
        start()
    }

    /**
     * 开始监听（**幂等**）。
     *
     * ⚠ 注册的是**应用级**广播接收器 ⇒ 只有进程活着才收得到 ⇒ 冷启动会错过
     * 「进程起来之前」发生的 ACL 连接事件（见类注释）。
     */
    @Synchronized
    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(receiver, filter)
            }
            registered = true
            Timber.i("蓝牙链路状态监听已启动")
        } catch (t: Throwable) {
            Timber.w(t, "注册蓝牙链路广播接收器失败 ⇒ 只能靠 GATT 轮询与本地记录")
        }
        publishAsync()
    }

    /** 停止监听（**幂等**）。 */
    @Synchronized
    fun stop() {
        if (!registered) return
        runCatching { appContext.unregisterReceiver(receiver) }
        registered = false
    }

    /** 重新轮询一次 GATT 状态并发布（界面重新出现时调一次）。 */
    fun refresh() {
        publishAsync()
    }

    /** 发布当前状态（**在后台线程**跑 —— 里面有 Binder 调用）。 */
    private fun publishAsync() {
        scope.launch { publish() }
    }

    /** 把「ACL 实时状态」与「GATT 轮询结果」合成一张表并发布。 */
    private fun publish() {
        val map = HashMap<String, DeviceLinkState>()
        for ((address, connected) in aclState) {
            map[address] = if (connected) DeviceLinkState.CONNECTED else DeviceLinkState.DISCONNECTED
        }
        // ⚠ GATT 轮询是**权威**（直接问系统）⇒ 覆盖 ACL 表里的旧值
        for (address in queryGattConnected()) {
            map[address] = DeviceLinkState.CONNECTED
        }
        _linkStates.value = map
    }

    /**
     * 查「当前 GATT 已连接」的设备地址集合。
     *
     * ⚠ **只覆盖 LE**：经典蓝牙（SPP / RFCOMM）没有公开的 profile 常量 ⇒ 查不到。
     * 权限被拒 / 蓝牙关闭 ⇒ 返回空集合（**降级，不崩**）。
     */
    @SuppressLint("MissingPermission")
    private fun queryGattConnected(): Set<String> {
        val manager = appContext.getSystemService(BluetoothManager::class.java) ?: return emptySet()
        val addresses = LinkedHashSet<String>()
        try {
            manager.getDevicesMatchingConnectionStates(
                BluetoothProfile.GATT,
                intArrayOf(BluetoothProfile.STATE_CONNECTED),
            ).forEach { device -> device.safeAddress()?.let(addresses::add) }
        } catch (e: SecurityException) {
            Timber.w(e, "读取 GATT 连接状态被拒：缺少「附近设备」权限")
        } catch (t: Throwable) {
            Timber.w(t, "读取 GATT 连接状态失败")
        }
        try {
            manager.getConnectedDevices(BluetoothProfile.GATT)
                .forEach { device -> device.safeAddress()?.let(addresses::add) }
        } catch (e: SecurityException) {
            // 同上：权限缺失 ⇒ 忽略这一路
        } catch (t: Throwable) {
            Timber.w(t, "读取已连接设备列表失败")
        }
        return addresses
    }

    /** 取广播里的设备（API 33+ 走类型安全的重载）。 */
    @Suppress("DEPRECATION")
    private fun Intent.bondedDevice(): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    /** 读蓝牙地址（API 31+ 需要 `BLUETOOTH_CONNECT` ⇒ 兜住 `SecurityException`）。 */
    @SuppressLint("MissingPermission")
    private fun BluetoothDevice.safeAddress(): String? = try {
        address
    } catch (e: SecurityException) {
        Timber.w(e, "读蓝牙地址被拒：缺少「附近设备」权限")
        null
    }
}
