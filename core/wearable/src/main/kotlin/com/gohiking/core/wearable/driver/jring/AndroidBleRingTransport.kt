package com.gohiking.core.wearable.driver.jring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.gohiking.core.wearable.driver.ble.BleWriteType
import com.gohiking.core.wearable.driver.ble.resolveWriteType
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * 真实 BLE 传输层实现（`BluetoothGatt`）。
 *
 * ## 三个必须记住的坑（§10 / BLE-RING-INTEGRATION §4.2「已知的实现陷阱」）
 * 1. **`BluetoothGatt` 在 `disconnect()` 后不可复用** ⇒ 每次连接都新建实例（本类只在
 *    [connect] 里 `connectGatt`，断开时 `close()` 掉）。
 * 2. **权限被撤销时抛 `SecurityException`，且发生在 connect / write 运行时** ⇒ 每个 BLE 入口都兜。
 * 3. **回调落在 binder 线程** ⇒ 解析与状态迁移必须切到协程（解析在 session 侧用 `flowOn`）。
 *
 * ## 为什么本层不迁到通用 BLE 层（`driver/ble`）
 *
 * 官方口径是**两层并存**：通用层 `driver/ble`（厂商无关的 GATT 客户端）与本层
 * （JRing 私有协议的实现）**各自独立演进**；把 JRing 迁到通用层是**后续的独立步骤**
 * （牵涉协议字节的归属、连接生命周期语义、驱动层契约等），**不在本次改动范围内**。
 * ⇒ 本次**只补洞**（写类型硬编码），**不动结构**：不重构、不改类名、不改调用方契约。
 *
 * ## 写类型（本次修的洞）
 *
 * 本层**不走**通用层 ⇒ 写类型必须**自己**按**特征自身属性**解析，**不能**写死
 * `WRITE_TYPE_DEFAULT`（详见 [writeFrame] 与 [resolveWriteType]）。
 * **行为边界**：默认路径（特征支持 `PROPERTY_WRITE`(0x08) ⇒ 有响应写）**零行为变化**；
 * 只有「特征**仅**支持无响应写」与「特征**完全**不可写」两种情况与改前不同。
 *
 * @property context 应用上下文（只用来拿 [BluetoothManager] 与建 GATT 连接）。
 * @property device 目标设备。
 * @property deadline **协议级截止时间**（PRD `F-WEAR-50` ②③④⑤：自有守护定时线程 +
 *   墙钟预算自检 + 自证日志 + 可注入）—— ⚠ **不得**用协程 `withTimeout` 表达「最多等多久」。
 */
@SuppressLint("MissingPermission")
class AndroidBleRingTransport(
    context: Context,
    private val device: BluetoothDevice,
    private val deadline: ProtocolDeadline = ProtocolDeadline.Default,
) : RingTransport {

    private val appContext: Context = context.applicationContext

    /** 设备 → 手机的帧流（热流，多收集者共享）。 */
    private val frames = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = FRAME_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val gattRef = AtomicReference<BluetoothGatt?>(null)
    private val writeCharacteristicRef = AtomicReference<BluetoothGattCharacteristic?>(null)
    private val notifyCharacteristicRef = AtomicReference<BluetoothGattCharacteristic?>(null)
    private val pendingConnect = AtomicReference<CancellableContinuation<RingConnectOutcome>?>(null)
    private val pendingWrite = AtomicReference<CancellableContinuation<Boolean>?>(null)

    /** 断链事件（热流：订阅者可能还没到场 ⇒ 至少留一条，别把故障信号丢在空气里）。 */
    private val lostEvents = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * 是否已主动断开。
     *
     * ⚠ `BluetoothGatt.close()` 之后系统仍会回调一次 `onConnectionStateChange(DISCONNECTED)`
     * ⇒ 不加这个标志，「用户自己断开」会被上层当成断链，立刻又连回去。
     */
    private val closed = AtomicBoolean(false)

    /**
     * 建立 GATT 连接并订阅通知（**三态**）。
     *
     * ⚠ **超时实现在传输层内部**（这里），**不要在驱动层包** ——
     * 否则会 `close()` 两次同一个 `BluetoothGatt`（`invokeOnCancellation` 已经关过一次）。
     */
    override suspend fun connect(timeoutMs: Long): RingConnectOutcome {
        val adapter = bluetoothAdapter() ?: return RingConnectOutcome.TRANSPORT_FAILED
        if (!adapter.isEnabled) return RingConnectOutcome.TRANSPORT_FAILED
        return try {
            // ⚠ 超时 ⇒ 取消挂起的连接 ⇒ `invokeOnCancellation` 会关掉 gatt ⇒ 返回「传输层失败」
            // 审查修复：STD-3-03 / SPC-3-02 协议级截止时间改用自有守护定时线程（不用 withTimeout）
            deadline.within(timeoutMs, "ring-connect") { connectGatt() } ?: RingConnectOutcome.TRANSPORT_FAILED
        } catch (e: SecurityException) {
            // 权限在运行时被撤销（Android 12+ 的「附近设备」权限）
            Timber.w(e, "BLE 连接被拒：权限可能已被撤销")
            RingConnectOutcome.TRANSPORT_FAILED
        }
    }

    override suspend fun write(frame: ByteArray): Boolean {
        val gatt = gattRef.get() ?: return false
        val characteristic = writeCharacteristicRef.get() ?: return false
        return try {
            suspendCancellableCoroutine { continuation ->
                pendingWrite.set(continuation)
                val accepted = writeFrame(gatt, characteristic, frame)
                if (!accepted) {
                    pendingWrite.compareAndSet(continuation, null)
                    continuation.resume(false)
                }
                continuation.invokeOnCancellation {
                    pendingWrite.compareAndSet(continuation, null)
                }
            }
        } catch (e: SecurityException) {
            Timber.w(e, "写特征值被拒：权限可能已被撤销")
            false
        }
    }

    /**
     * 写特征值（**按 API 分支**：Android 13 起返回值从 boolean 变成状态码 int）。
     *
     * ⚠ Android 13（API 33）把 `writeCharacteristic(char, byte[], int)` 的返回类型
     * 从 `boolean` 改成了 `int`（状态码）⇒ 同一个方法描述符在旧系统上不存在 ⇒
     * **API 33 以下必须走旧的 1 参重载**，否则 `NoSuchMethodError`。
     *
     * ⚠ **写类型不能写死**（本次修的洞）：Android 的写特征值**不会**替调用方挑写类型
     * ⇒ 必须按**特征自身属性**解析（[resolveWriteType]，与通用 BLE 层**同一口径**）：
     * - 特征支持 `PROPERTY_WRITE`(0x08) ⇒ **有响应写**（**与改前逐位相同** ⇒ 默认路径零行为变化）；
     * - 特征**只**支持 `PROPERTY_WRITE_NO_RESPONSE`(0x04) ⇒ **降级**成无响应写
     *   （**这就是要修的洞**：只支持无响应写的特征，写必失败）；
     * - 两种写**都不**支持 ⇒ 特征**不可写** ⇒ **返回 false**（**不抛异常**）。
     *
     * @param gatt 当前 GATT 连接。
     * @param characteristic 写特征值。
     * @param frame 要写入的字节。
     * @return 写是否被系统接受（特征不可写时为 `false`）。
     */
    private fun writeFrame(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray,
    ): Boolean {
        val writeType = resolveWriteType(BleWriteType.WITH_RESPONSE, characteristic.properties)
        if (writeType == null) {
            // ⚠ 特征不可写 ⇒ 直接失败（**不抛异常**，让上层按「写失败」处理）
            Timber.w(
                "写特征不可写（既不支持有响应写也不支持无响应写）：uuid=%s properties=0x%02X",
                characteristic.uuid,
                characteristic.properties,
            )
            return false
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic,
                frame,
                writeType.toAndroidWriteType(),
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            writeFrameLegacy(gatt, characteristic, frame, writeType)
        }
    }

    /**
     * Android 12 及以下：先把值塞进特征值，再调 1 参重载（都是已废弃 API，仅旧系统可用）。
     *
     * ⚠ 1 参重载**没有写类型参数** ⇒ 写类型**只能**由 `characteristic.writeType` 给出
     * ⇒ 这里**必须**按解析结果设置，否则**只支持无响应写**的特征写必失败。
     *
     * @param writeType **已按特征属性解析好**的写类型（[resolveWriteType] 的结果）。
     */
    @Suppress("DEPRECATION")
    @SuppressLint("Deprecated")
    private fun writeFrameLegacy(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray,
        writeType: BleWriteType,
    ): Boolean {
        characteristic.writeType = writeType.toAndroidWriteType()
        characteristic.setValue(frame)
        return gatt.writeCharacteristic(characteristic)
    }

    /**
     * 把 [BleWriteType] 映射成 **Android 的写类型常量**（两条 API 分支共用同一口径）。
     *
     * ⚠ `WRITE_TYPE_DEFAULT`(2) 在 Android 侧就是「**有响应写**」，
     * `WRITE_TYPE_NO_RESPONSE`(4) 才是「**无响应写**」—— 两者**不等价**，
     * 对**只支持无响应写**的特征必须用后者。
     */
    private fun BleWriteType.toAndroidWriteType(): Int = when (this) {
        BleWriteType.WITH_RESPONSE -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        BleWriteType.WITHOUT_RESPONSE -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
    }

    override fun incoming(): Flow<ByteArray> = frames.asSharedFlow()

    override fun linkLost(): Flow<Unit> = lostEvents.asSharedFlow()

    override fun disconnect() {
        // 先落标志再关连接：close() 触发的断开回调不该被当成故障
        closed.set(true)
        writeCharacteristicRef.set(null)
        notifyCharacteristicRef.set(null)
        closeGatt()
    }

    private suspend fun connectGatt(): RingConnectOutcome = suspendCancellableCoroutine { continuation ->
        val gatt = try {
            device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            Timber.w(e, "connectGatt 被拒：权限可能已被撤销")
            continuation.resume(RingConnectOutcome.TRANSPORT_FAILED)
            return@suspendCancellableCoroutine
        }
        gattRef.set(gatt)
        pendingConnect.set(continuation)
        continuation.invokeOnCancellation {
            pendingConnect.compareAndSet(continuation, null)
            closeGatt()
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothGatt.STATE_CONNECTED) {
                try {
                    gatt.discoverServices()
                } catch (e: SecurityException) {
                    Timber.w(e, "服务发现被拒：权限可能已被撤销")
                    resumeConnect(RingConnectOutcome.TRANSPORT_FAILED)
                }
            } else {
                // 断链（实测手机侧连接会被周期性断开 ⇒ 由上层做退避重连，§6.2）
                if (!closed.get()) {
                    Timber.w("BLE 连接断开：status=$status newState=$newState")
                    // 连接尝试本身失败时上层还没订阅（订阅发生在 connect() 成功之后）⇒ 发出去也没人收
                    lostEvents.tryEmit(Unit)
                }
                resumeConnect(RingConnectOutcome.TRANSPORT_FAILED)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                resumeConnect(RingConnectOutcome.TRANSPORT_FAILED)
                return
            }
            val service = gatt.getService(RingGattAttributes.SERVICE_UUID)
            val writeCharacteristic = service?.getCharacteristic(RingGattAttributes.WRITE_UUID)
            val notifyCharacteristic = service?.getCharacteristic(RingGattAttributes.NOTIFY_UUID)
            if (writeCharacteristic == null || notifyCharacteristic == null) {
                Timber.w("厂商服务里找不到读写特征值")
                // ⚠ **服务缺失 ≠ 连不上** ⇒ 单独一态（「不是我的设备」）
                resumeConnect(RingConnectOutcome.SERVICE_MISSING)
                return
            }
            writeCharacteristicRef.set(writeCharacteristic)
            notifyCharacteristicRef.set(notifyCharacteristic)
            resumeConnect(
                if (subscribeNotifications(gatt, notifyCharacteristic)) {
                    RingConnectOutcome.CONNECTED
                } else {
                    RingConnectOutcome.TRANSPORT_FAILED
                },
            )
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            val continuation = pendingWrite.getAndSet(null) ?: return
            continuation.resume(status == BluetoothGatt.GATT_SUCCESS)
        }

        /** Android 13（API 33）起：通知字节随回调给出（内存安全）。 */
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            // 审阅修复：第三轮 N-WEAR-01 —— 帧长异常只留痕不改行为（正常帧 20 字节，短帧由解析层丢弃）
            if (value.size != RingFrameCodec.FRAME_LENGTH) {
                Timber.w(
                    "JRing 通知帧长异常：size=%d（期望 %d），仍按原样上抛",
                    value.size,
                    RingFrameCodec.FRAME_LENGTH,
                )
            }
            emit(value)
        }

        /** Android 12 及以下：字节只能从已废弃的 getter 取（见 [readLegacyValue]）。 */
        @Suppress("DEPRECATION")
        @SuppressLint("Deprecated")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val value = readLegacyValue(characteristic)
            // 审阅修复：第三轮 N-WEAR-01 —— 同上：帧长异常只留痕，不改行为
            if (value != null && value.size != RingFrameCodec.FRAME_LENGTH) {
                Timber.w(
                    "JRing 通知帧长异常：size=%d（期望 %d），仍按原样上抛",
                    value.size,
                    RingFrameCodec.FRAME_LENGTH,
                )
            }
            value?.let { emit(it) }
        }
    }

    /** 订阅通知：开本地通知 + 写 CCC 描述符（`01 00`）。 */
    private fun subscribeNotifications(
        gatt: BluetoothGatt,
        notifyCharacteristic: BluetoothGattCharacteristic,
    ): Boolean = try {
        gatt.setCharacteristicNotification(notifyCharacteristic, true)
        val ccc = notifyCharacteristic.getDescriptor(RingGattAttributes.CCC_UUID)
        if (ccc == null) {
            Timber.w("找不到 CCC 描述符")
            false
        } else {
            writeCccDescriptor(gatt, ccc)
        }
    } catch (e: SecurityException) {
        Timber.w(e, "订阅通知被拒：权限可能已被撤销")
        false
    }

    /**
     * 写 CCC 描述符（开通知）。
     *
     * ⚠ Android 13（API 33）把描述符值从**十六进制字符串**改成 **byte[]**
     * （`setValue(String)` 被删、`ENABLE_NOTIFICATION_VALUE` 从 String 变成 byte[]）
     * ⇒ 旧系统的字符串 setter 在新 SDK 里**已不存在**，只能用反射调。
     */
    private fun writeCccDescriptor(gatt: BluetoothGatt, ccc: BluetoothGattDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(ccc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            writeCccDescriptorLegacy(gatt, ccc)
        }

    /** Android 12 及以下：描述符值是十六进制字符串（`"0100"`）。 */
    @Suppress("DEPRECATION")
    @SuppressLint("Deprecated")
    private fun writeCccDescriptorLegacy(gatt: BluetoothGatt, ccc: BluetoothGattDescriptor): Boolean = try {
        val setter = ccc.javaClass.getMethod("setValue", String::class.java)
        (setter.invoke(ccc, CCC_ENABLE_NOTIFICATION_HEX) as? Boolean) == true &&
            gatt.writeDescriptor(ccc)
    } catch (e: ReflectiveOperationException) {
        Timber.w(e, "旧系统上找不到描述符的字符串 setter")
        false
    }

    /**
     * Android 12 及以下取通知字节的**唯一无损办法**。
     *
     * `BluetoothGattCharacteristic.getValue()` 在 API 33 改了返回类型（`String` → `byte[]`），
     * 且旧实现是「按默认字符集解码」⇒ 二进制帧会失真；而 `getIntValue(FORMAT_UINT8, i)`
     * 读的是底层字节数组 ⇒ 用「返回 null 即越界」探测长度，逐字节取。
     */
    @Suppress("DEPRECATION")
    @SuppressLint("Deprecated")
    private fun readLegacyValue(characteristic: BluetoothGattCharacteristic): ByteArray? {
        val bytes = ArrayList<Byte>(RingFrameCodec.FRAME_LENGTH)
        var offset = 0
        while (offset < MAX_LEGACY_FRAME_BYTES) {
            val value = characteristic.getIntValue(
                BluetoothGattCharacteristic.FORMAT_UINT8,
                offset,
            ) ?: break
            bytes += value.toByte()
            offset++
        }
        return if (bytes.isEmpty()) null else bytes.toByteArray()
    }

    private fun emit(frame: ByteArray) {
        frames.tryEmit(frame.copyOf())
    }

    private fun resumeConnect(outcome: RingConnectOutcome) {
        val continuation = pendingConnect.getAndSet(null) ?: return
        continuation.resume(outcome)
    }

    /**
     * 关闭 GATT 连接（**幂等**）。
     *
     * ⚠ 幂等是必须的：超时取消时 `invokeOnCancellation` 已经关过一次，
     * 驱动层再关一次就是对同一个 `BluetoothGatt` 调两次 `close()`。
     */
    private fun closeGatt() {
        val gatt = gattRef.getAndSet(null) ?: return
        try {
            gatt.disconnect()
            gatt.close()
        } catch (e: SecurityException) {
            Timber.w(e, "断开 BLE 被拒：权限可能已被撤销")
        }
    }

    private fun bluetoothAdapter() =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter

    private companion object {
        /** 帧缓冲条数（1 Hz 心率 + 快照 ⇒ 64 条足够）。 */
        const val FRAME_BUFFER_CAPACITY: Int = 64

        /** 旧版 API 逐字节读取时的长度上限（兜底：设备不会发超过 512 字节的帧）。 */
        const val MAX_LEGACY_FRAME_BYTES: Int = 512

        /** 旧系统上 CCC 描述符的十六进制值（开通知）。 */
        const val CCC_ENABLE_NOTIFICATION_HEX: String = "0100"
    }
}
