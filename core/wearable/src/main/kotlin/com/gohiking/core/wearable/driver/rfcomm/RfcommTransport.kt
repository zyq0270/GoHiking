package com.gohiking.core.wearable.driver.rfcomm

import com.gohiking.core.wearable.driver.ble.ConnectTimeouts
import kotlinx.coroutines.flow.Flow

/**
 * **经典蓝牙（RFCOMM / SPP）传输缝**（纯 Kotlin ⇒ 可 JVM 单测）。
 *
 * 与 [com.gohiking.core.wearable.driver.ble.BleGattClient] 平级：BLE 与经典蓝牙是**两条不同的
 * 承载**（华为手表实测走 RFCOMM，见 `driver/huawei/`）。
 *
 * ⚠ **应用层看到的是干净的字节流** —— RFCOMM 的头 / FCS 由 Android 协议栈处理掉，
 * 我们只管字节 ⇒ **5A 帧可能跨多次读到达**，拆帧缓冲在
 * [com.gohiking.core.wearable.driver.huawei.HuaweiFrameReader]（**不放传输层**）。
 */
interface RfcommTransport {

    /**
     * 建立 RFCOMM 连接。
     *
     * @param timeoutMs 连接超时上限（默认 [ConnectTimeouts.RFCOMM_CONNECT_MS] = 8 s）。
     * @return 是否连上。
     */
    suspend fun connect(timeoutMs: Long = ConnectTimeouts.RFCOMM_CONNECT_MS): Boolean

    /**
     * 写字节（**原样发出**，不做任何协议编解码）。
     */
    suspend fun write(bytes: ByteArray): Boolean

    /**
     * 设备 → 手机的字节流（**热流**：多个收集者共享同一批数据）。
     *
     * ⚠ **一次读到的字节不一定是完整的一帧**（拆帧在编解码层做）。
     */
    fun incoming(): Flow<ByteArray>

    /** 断开并释放资源（**幂等**，**不抛异常**）。 */
    fun close()
}
