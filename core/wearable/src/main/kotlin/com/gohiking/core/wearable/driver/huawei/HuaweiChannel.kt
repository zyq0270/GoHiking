package com.gohiking.core.wearable.driver.huawei

/**
 * **华为协议通道**（纯 Kotlin 接口 ⇒ 可 JVM 单测）。
 *
 * 握手流程只依赖这个接口 ⇒ D2a 用**假 channel**（预置真机帧）在 PC 上跑通全流程；
 * D2b 把 `driver/rfcomm/AndroidRfcommTransport` 接进来即可，**握手代码一行不改**。
 *
 * ⚠ **通道负责「收发整帧」**：5A 帧的魔数 / 长度 / CRC / 分片重组由
 * [HuaweiFrameCodec] / [HuaweiFrameReader] / [HuaweiFrameReassembler] 处理（D1），
 * 通道拿到的是**已解码的 [HuaweiFrame]**。
 */
interface HuaweiChannel {

    /**
     * 读一帧。
     *
     * @return 已解码的帧；**通道断开 ⇒ 抛异常**（调用方按「链路失败」处理）。
     */
    suspend fun readFrame(): HuaweiFrame

    /**
     * 写一帧（**通道负责编码成 5A 帧字节**）。
     */
    suspend fun writeFrame(frame: HuaweiFrame)

    /** 关闭通道（**幂等**、不抛异常）。 */
    fun close()
}
