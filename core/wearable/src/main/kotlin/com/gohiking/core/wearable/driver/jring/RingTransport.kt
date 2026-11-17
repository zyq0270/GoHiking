package com.gohiking.core.wearable.driver.jring

import kotlinx.coroutines.flow.Flow

/**
 * JRing 的**传输层缝**（§10 J1 / J2）。
 *
 * 只做「把 20 字节帧送出去 / 把 20 字节帧收进来」，**不含协议语义** ——
 * 协议编解码在 [RingFrameCodec] / [RingResponseParser]，私有协议不进通用层（§5）。
 */
interface RingTransport {

    /** 建立 GATT 连接并订阅通知；成功返回 true。 */
    suspend fun connect(): Boolean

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
