package com.gohiking.core.wearable.driver.rfcomm

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * **RFCOMM / SPP 真机实现**（`BluetoothDevice.createRfcommSocketToServiceRecord` → `BluetoothSocket`）。
 *
 * ## ⚠⚠ 最大的未验证点：**阻塞的 `socket.connect()` 怎么被超时打断**
 *
 * Android 的 `BluetoothSocket.connect()` 是**阻塞**的，对端离线时可能**远超 8 s**
 * （L2CAP 层超时，可能到分钟级）⇒ 光靠 `withTimeout` **打不断它**（协程取消传不进阻塞调用）。
 *
 * ⇒ 本实现的做法：
 * 1. 阻塞的 `connect()` 跑在**独立线程**上（不是协程的 IO 线程）⇒ 协程超时能如期返回；
 * 2. 超时取消时，从**调用方线程**执行 `socket.close()` ⇒ **打断仍在阻塞的 connect()**
 *    （关 socket 会让阻塞的 connect 抛异常返回）⇒ 工作线程随之退出；
 * 3. `close()` 幂等（`getAndSet(null)` 后再关）⇒ 取消路径与显式 close 不会关两次同一个 socket。
 *
 * ⚠ **残余风险**：`socket.close()` 是否**立即**打断 L2CAP 层的 connect，**本机未验证**
 * （需要一台离线的对端才能触发）⇒ D2 接入真机时必须复测「对端离线时能否在 8 s 内返回」。
 *
 * @property deadline **协议级截止时间**（PRD `F-WEAR-50` ②③④⑤：自有守护定时线程 +
 *   墙钟预算自检 + 自证日志 + 可注入）—— ⚠ **不得**用协程 `withTimeout` 表达「最多等多久」。
 */
class AndroidRfcommTransport(
    context: Context,
    private val device: BluetoothDevice,
    private val serviceUuids: List<UUID> = DEFAULT_SERVICE_UUIDS,
    private val deadline: ProtocolDeadline = ProtocolDeadline.Default,
) : RfcommTransport {

    private val appContext: Context = context.applicationContext

    private val socketRef = AtomicReference<BluetoothSocket?>(null)

    /** 设备 → 手机的字节流（热流；`DROP_OLDEST` ⇒ 消费端慢不会把写线程堵住）。 */
    private val incomingFlow = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = INCOMING_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    @Volatile
    private var readerThread: Thread? = null

    /**
     * 建立 RFCOMM 连接（**超时真能打断** ⇒ 见类 KDoc 的「最大的未验证点」）。
     *
     * ⚠ **候选服务 UUID 依次尝试**：`createRfcommSocketToServiceRecord(uuid)` 依赖**对端 SDP 里
     * 确实登记了这个 UUID**。实测华为手表**没有**登记应用私有 UUID `82ff3820-…`
     * （MIUI 栈日志：`Unable to check RFCOMM connection peer:00:00:00:00:00:00` ⇒ SDP 查不到对端地址）
     * ⇒ 改用**标准 SPP UUID `00001101-…`**（与官方 App 的「标准 SPP 回落」一致）。
     * 两个都试一遍，谁通用谁。
     */
    @SuppressLint("MissingPermission")
    override suspend fun connect(timeoutMs: Long): Boolean {
        for (uuid in serviceUuids) {
            if (connectWith(uuid, timeoutMs)) {
                return true
            }
        }
        Timber.w("RFCOMM 连接失败（已尝试 %d 个服务 UUID：%s）", serviceUuids.size, serviceUuids)
        return false
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectWith(serviceUuid: UUID, timeoutMs: Long): Boolean {
        val socket = try {
            device.createRfcommSocketToServiceRecord(serviceUuid)
        } catch (e: IOException) {
            Timber.w(e, "创建 RFCOMM socket 失败（uuid=%s）", serviceUuid)
            return false
        } catch (e: SecurityException) {
            Timber.w(e, "创建 RFCOMM socket 被拒：权限可能已被撤销")
            return false
        }
        socketRef.set(socket)

        // 审查修复：STD-3-03 / SPC-3-02 协议级截止时间改用自有守护定时线程（不用 withTimeout）
        val connected = deadline.within(timeoutMs, "rfcomm-connect") {
            suspendCancellableCoroutine { continuation ->
                val worker = Thread({
                    try {
                        socket.connect()
                        continuation.resume(true)
                    } catch (t: Throwable) {
                        // ⚠ **必须记下异常本身** —— 否则「连不上」只有一句话，
                        //   到底是 SDP 查不到 UUID / 设备离线 / 通道被占 / 权限，全分不出来。
                        Timber.w(t, "RFCOMM connect 抛异常（address=%s uuid=%s）", device.address, serviceUuid)
                        if (continuation.isActive) continuation.resume(false)
                    }
                }, "rfcomm-connect")
                worker.isDaemon = true
                worker.start()
                continuation.invokeOnCancellation {
                    // ⚠ 关键：从**另一个线程**关 socket ⇒ 打断仍在阻塞的 connect()
                    Timber.w("RFCOMM connect 被超时取消（address=%s）", device.address)
                    closeSocket(socket)
                }
            }
        } ?: false

        if (!connected) {
            Timber.w("RFCOMM 连接失败或超时（%d ms，address=%s）", timeoutMs, device.address)
            close()
            return false
        }
        startReader(socket)
        return true
    }

    override suspend fun write(bytes: ByteArray): Boolean {
        val socket = socketRef.get() ?: return false
        return try {
            withContext(Dispatchers.IO) {
                socket.outputStream.write(bytes)
                socket.outputStream.flush()
            }
            true
        } catch (e: IOException) {
            Timber.w(e, "RFCOMM 写失败")
            false
        } catch (e: SecurityException) {
            Timber.w(e, "RFCOMM 写被拒")
            false
        }
    }

    override fun incoming(): Flow<ByteArray> = incomingFlow.asSharedFlow()

    /** 断开并释放资源（**幂等**、**不抛异常**）。 */
    override fun close() {
        readerThread?.interrupt()
        readerThread = null
        closeSocket(socketRef.getAndSet(null))
    }

    /** 后台读线程：把 socket 的字节读进热流。 */
    private fun startReader(socket: BluetoothSocket) {
        val worker = Thread({
            try {
                val input = socket.inputStream
                val buffer = ByteArray(READ_BUFFER_BYTES)
                while (!Thread.currentThread().isInterrupted) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        incomingFlow.tryEmit(buffer.copyOf(read))
                    }
                }
            } catch (e: IOException) {
                // socket 被关闭 ⇒ 正常退出
            } catch (e: SecurityException) {
                Timber.w(e, "RFCOMM 读被拒")
            }
        }, "rfcomm-reader")
        worker.isDaemon = true
        readerThread = worker
        worker.start()
    }

    /** 关 socket（**幂等**、**不抛异常**）。 */
    private fun closeSocket(socket: BluetoothSocket?) {
        if (socket == null) return
        try {
            socket.close()
        } catch (e: IOException) {
            Timber.w(e, "关闭 RFCOMM socket 失败")
        } catch (e: SecurityException) {
            Timber.w(e, "关闭 RFCOMM socket 被拒")
        }
    }

    companion object {
        /**
         * 华为手表的 RFCOMM 服务 UUID **候选**（按顺序尝试，谁通用谁）。
         *
         * ⚠ **目标机在 BLE GATT 上不可用**（真机实测：连接 30 s 超时、服务目录全空）⇒ 走经典蓝牙。
         *
         * ⚠ **应用私有 UUID 在目标机 SDP 里查不到**（真机实测：MIUI 栈
         * `bta_jv_port_mgmt_cl_cback: Unable to check RFCOMM connection peer:00:00:00:00:00:00`
         * ⇒ `createRfcommSocketToServiceRecord` 拿不到对端地址，连接在建立阶段就断）。
         * ⇒ 追加**标准 SPP UUID**（与官方 App 代码里的「标准 SPP 回落」一致）。
         */
        val DEFAULT_SERVICE_UUIDS: List<UUID> = listOf(
            UUID.fromString("82ff3820-8411-400c-b85a-55bdb32cf060"),
            UUID.fromString("00001101-0000-1000-8000-00805f9b34fb"),
        )

        /** 接收缓冲条数。 */
        const val INCOMING_BUFFER_CAPACITY: Int = 64

        /** 单次读缓冲（字节）。 */
        const val READ_BUFFER_BYTES: Int = 4096
    }
}
