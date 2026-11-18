package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.driver.ble.ConnectTimeouts
import kotlinx.coroutines.flow.Flow

/**
 * JRing 的**传输层缝**（§10 J1 / J2）。
 *
 * 只做「把 20 字节帧送出去 / 把 20 字节帧收进来」，**不含协议语义** ——
 * 协议编解码在 [RingFrameCodec] / [RingResponseParser]，私有协议不进通用层（§5）。
 */
interface RingTransport {

    /**
     * 建立 GATT 连接并订阅通知。
     *
     * ⚠ **三态**（不是 boolean）：「连不上」与「连上了但没有 JRing 的服务」是**两回事**
     * —— 前者是**设备没在工作**，后者是**「不是我的设备」** ⇒ 注册表据此决定
     * 「中止本组」还是「试下一个驱动」。
     *
     * @param timeoutMs 连接超时上限（默认 [ConnectTimeouts.GATT_CONNECT_MS]）。
     */
    suspend fun connect(timeoutMs: Long = ConnectTimeouts.GATT_CONNECT_MS): RingConnectOutcome

    /** 写一帧（必须是 [RingFrameCodec.FRAME_LENGTH] 字节）。 */
    suspend fun write(frame: ByteArray): Boolean

    /** 设备 → 手机的帧流（热流：多个收集者都能收到同一帧）。 */
    fun incoming(): Flow<ByteArray>

    /**
     * 断链信号（一次性事件流）。
     *
     * ⚠ **主动 [disconnect] 不触发**：那是有意断开，不该被上层当成故障去重连。
     */
    fun linkLost(): Flow<Unit>

    /** 断开连接并释放资源（可重复调用）。 */
    fun disconnect()
}

/**
 * GATT 连接的**三态**。
 *
 * ⚠ 以前 `connect()` 返回 boolean，把「服务缺失」与「连不上」**压成了同一个 false**
 * ⇒ 注册表分不清「不是我的设备」与「设备没在工作」⇒ 用户会被误导。
 */
enum class RingConnectOutcome {
    /** 连上了，服务与特征值都找到了。 */
    CONNECTED,

    /** 连上了，但**没有 JRing 的厂商服务 / 读写特征值** ⇒ 「不是我的设备」。 */
    SERVICE_MISSING,

    /** **GATT 连不上**（超时 / 状态异常 / 权限被撤销）⇒ 「设备没在工作」。 */
    TRANSPORT_FAILED,
}
