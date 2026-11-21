package com.gohiking.core.wearable.driver.ble

import kotlinx.coroutines.flow.Flow

/**
 * **通用 GATT 客户端**（**接口**）—— 厂商无关 BLE 传输层。
 *
 * ## 这一层负责什么
 *
 * 连接 → 服务发现 → 定位特征 → 读 / 写 → 订阅通知 → 写 CCC → 断链事件 → 关闭。
 * **只搬运字节**：写就是「把这段字节写到特征 X」，读就是「把特征 X 的字节拿回来」。
 *
 * ## 这一层**不**负责什么（纪律）
 *
 * **协议字节布局是厂商驱动的私有类**（`core/wearable/driver/HealthDriver.kt`）——
 * 本层**不做任何协议编解码**，也**不知道**帧长、命令码、厂商私有 UUID。
 * 上提的只是「传输」这一段机械活（GATT 连接 / 读写 / 订阅）。
 *
 * ## 为什么接口与实现分开
 *
 * 接口与全部数据类**零 Android 依赖** ⇒ 可 JVM 单测（`BleGattServiceCatalogTest` /
 * `BleCharacteristicSpecTest` 等）；真机实现（`AndroidBleGattClient`）另立一个文件。
 */
interface BleGattClient {

    /**
     * 连接成功后解析出的**服务目录**（设备暴露的全部 service / characteristic）。
     *
     * 未连接（或连接失败）时为 null —— 驱动据此判断「这台设备到底有没有某个服务」。
     */
    val catalog: BleGattServiceCatalog?

    /**
     * 建立 GATT 连接并完成**服务发现**；成功返回 true。
     *
     * 失败不抛异常，返回 false（权限被撤销 / 蓝牙关闭 / 服务发现失败 / 超时都归到 false）。
     *
     * @param timeoutMs 连接超时上限（默认 [ConnectTimeouts.GATT_CONNECT_MS] = 8 s）。
     *   ⚠ **超时实现在传输层内部** —— 不要在驱动层再包一层，否则会对同一个
     *   `BluetoothGatt` 关两次（取消时已经关过一次）。
     */
    suspend fun connect(timeoutMs: Long = ConnectTimeouts.GATT_CONNECT_MS): Boolean

    /**
     * 写特征值（**字节原样发出** —— 本层不做任何协议编解码）。
     *
     * ## ⚠ 写操作必须由调用方**串行化**
     *
     * 本实现（`AndroidBleGattClient`）**只有一个在途写槽** ⇒ 两个并发 [write]
     * 会**互相覆盖**（后一个把前一个的挂起点顶掉 ⇒ 前一个永远收不到写回调）。
     * 这是 GATT 协议本身的约束（同一时刻只处理一个操作）⇒ **调用方自己负责排队**。
     *
     * @param spec 特征定位描述（UUID + 能力位 + 期望写类型）。
     * @param value 要写出的字节。
     * @return 写入是否成功。
     */
    suspend fun write(spec: BleCharacteristicSpec, value: ByteArray): Boolean

    /**
     * 读特征值。
     *
     * @return 读到的字节；**读不到 / 失败返回 null**（不抛异常 —— 特征不存在是正常情形）。
     */
    suspend fun read(spec: BleCharacteristicSpec): ByteArray?

    /**
     * 订阅通知（开本地通知；[BleCharacteristicSpec.requiresCccd] 为 true 时**写 CCC 描述符**）。
     *
     * @return 订阅是否成功。
     */
    suspend fun subscribe(spec: BleCharacteristicSpec): Boolean

    /**
     * 该特征值的**通知字节流**（热流：多个收集者共享同一批数据）。
     *
     * 订阅后才有数据；未订阅时是空流（不会抛异常）。
     */
    fun notifications(spec: BleCharacteristicSpec): Flow<ByteArray>

    /**
     * **断链信号**（一次性事件流）。
     *
     * ⚠ **主动 [close] 不触发**：那是有意断开，不该被上层当成故障去重连
     * （否则用户自己断开会被立刻连回去）。
     */
    fun linkLost(): Flow<Unit>

    /** 断开连接并释放资源（**可重复调用**）。 */
    fun close()
}
