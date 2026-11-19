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

/**
 * **能「不阻塞地看一眼」的通道**（**可选能力**）。
 *
 * ## ⚠⚠ 为什么需要它（取数独占通道的前提）
 *
 * 样本流与取数**共用同一条帧队列** ⇒ 取数必须**独占**通道（见 `HuaweiSession`）。
 * ⇒ 样本流那侧**绝不能**拿着独占锁去「阻塞等一帧」——
 *   表息屏时业务命令**一律不回包**（真机实测）⇒ 那一等就是**几分钟**
 *   ⇒ 取数会被**饿死**（= 又一次「等一个永远不来的帧」）。
 * ⇒ 于是样本流改成「**看一眼 ⇒ 没有就歇一会儿 ⇒ 再看一眼**」⇒ **歇的时候不占锁**。
 *
 * ⚠ **默认不实现**（假通道不必实现）⇒ 调用方回退到「阻塞读」
 *   （⚠ 那条路只在**测试**里走 —— 假通道的帧是测试自己安排的 ⇒ 不会挂）。
 */
interface HuaweiPeekableChannel {

    /**
     * **立刻取一帧**；**暂时没有 ⇒ null**。
     *
     * ⚠ **绝不挂起**（这是它存在的全部意义：让调用方**不占着锁**去等）。
     *
     * @throws IOException **通道已关闭**（⚠ 必须与「暂时没有帧」分得开：
     *   前者要**结束**样本流，后者要**继续等**）。
     */
    suspend fun tryReadFrame(): HuaweiFrame?
}
