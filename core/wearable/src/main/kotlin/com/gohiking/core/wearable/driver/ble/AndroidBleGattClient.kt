package com.gohiking.core.wearable.driver.ble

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
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * [BleGattClient] 的**真机实现**（`BluetoothGatt`）。
 *
 * ## 三个必须记住的坑（§10 / BLE-RING-INTEGRATION §4.2「已知的实现陷阱」）
 * 1. **`BluetoothGatt` 在 `disconnect()` 后不可复用** ⇒ 每次连接都新建实例（本类只在
 *    [connect] 里 `connectGatt`，断开时 `close()` 掉）。
 * 2. **权限被撤销时抛 `SecurityException`，且发生在 connect / write 运行时** ⇒ 每个 BLE 入口都兜。
 * 3. **回调落在 binder 线程** ⇒ 解析与状态迁移必须切到协程（解析在 session 侧用 `flowOn`）。
 *
 * ## 本层**不做**协议编解码
 *
 * 只搬字节：写 = 「把这段字节写到特征 X」，读 = 「把特征 X 的字节拿回来」。
 * **帧长、命令码、厂商私有 UUID 一概不知**（那是厂商驱动私有类的事）。
 *
 * ## GATT 操作是**串行**的
 *
 * 同一时刻只允许**一次写 / 一次读**在途 —— GATT 协议本身一次只处理一个操作，
 * 本实现用**单个挂起槽**承接回调 ⇒ 并发调用会互相覆盖（调用方需自行串行化）。
 *
 * @property context 应用上下文（只用来拿 [BluetoothManager] 与建 GATT 连接）。
 * @property device 目标设备。
 * @property deadline **协议级截止时间**（PRD `F-WEAR-50` ②③④⑤：自有守护定时线程 +
 *   墙钟预算自检 + 自证日志 + 可注入）—— ⚠ **不得**用协程 `withTimeout` 表达「最多等多久」。
 */
@SuppressLint("MissingPermission")
class AndroidBleGattClient(
    context: Context,
    private val device: BluetoothDevice,
    private val deadline: ProtocolDeadline = ProtocolDeadline.Default,
) : BleGattClient {

    private val appContext: Context = context.applicationContext

    private val gattRef = AtomicReference<BluetoothGatt?>(null)
    private val catalogRef = AtomicReference<BleGattServiceCatalog?>(null)
    private val pendingConnect = AtomicReference<CancellableContinuation<Boolean>?>(null)
    private val pendingWrite = AtomicReference<CancellableContinuation<Boolean>?>(null)
    private val pendingRead = AtomicReference<CancellableContinuation<ByteArray?>?>(null)

    /**
     * 是否已主动断开。
     *
     * ⚠ `BluetoothGatt.close()` 之后系统仍会回调一次 `onConnectionStateChange(DISCONNECTED)`
     * ⇒ 不加这个标志，「用户自己断开」会被上层当成断链，立刻又连回去。
     */
    private val closed = AtomicBoolean(false)

    /**
     * 连接代次（**代次防陈旧回调**）。
     *
     * ⚠ `close()` 之后旧连接的回调仍可能迟到；若此时已经发起新连接，旧回调会被误当成
     * 新连接的断链 ⇒ 用代次把过期回调作废（每次 connect / close 自增）。
     */
    private val epoch = AtomicLong(0)

    /** 断链事件（热流：订阅者可能还没到场 ⇒ 至少留一条，别把故障信号丢在空气里）。 */
    private val lostEvents = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 每个特征值一条通知流（按**规范化 UUID** 分桶）。 */
    private val notificationFlows = ConcurrentHashMap<String, MutableSharedFlow<ByteArray>>()

    override val catalog: BleGattServiceCatalog?
        get() = catalogRef.get()

    /**
     * 建立 GATT 连接并完成服务发现。
     *
     * ⚠ **超时实现在传输层内部**（这里），**不要在驱动层包** ——
     * 否则会 `close()` 两次同一个 `BluetoothGatt`（`invokeOnCancellation` 已经关过一次）。
     */
    override suspend fun connect(timeoutMs: Long): Boolean {
        val adapter = bluetoothAdapter() ?: return false
        if (!adapter.isEnabled) return false
        // 新一次连接 ⇒ 清掉「已主动断开」标志并自增代次（旧连接的迟到回调一律作废）
        closed.set(false)
        val myEpoch = epoch.incrementAndGet()
        return try {
            // ⚠ 超时 ⇒ 取消挂起的连接 ⇒ `invokeOnCancellation` 会关掉 gatt ⇒ 视为连接失败
            // 审查修复：STD-3-03 / SPC-3-02 协议级截止时间改用自有守护定时线程（不用 withTimeout）
            val connected = deadline.within(timeoutMs, "ble-connect") { connectGatt(myEpoch) }
            if (connected == null) {
                // ⚠ 超时 ⇒ 作废迟到的回调（与 close() 同款语义）+ 关掉连接
                epoch.incrementAndGet()
                closeGatt()
                false
            } else {
                connected
            }
        } catch (e: SecurityException) {
            // 权限在运行时被撤销（Android 12+ 的「附近设备」权限）
            Timber.w(e, "BLE 连接被拒：权限可能已被撤销")
            false
        }
    }

    override suspend fun write(spec: BleCharacteristicSpec, value: ByteArray): Boolean {
        val gatt = gattRef.get() ?: return false
        val characteristic = findCharacteristic(gatt, spec) ?: return false
        // ⚠ 写类型必须**按特征自身的属性**来定（见 [resolveWriteType]）：
        // 写死「有响应写」遇到**只支持无响应写**的特征 ⇒ **写必失败**（本次修的洞）。
        val writeType = resolveWriteType(spec.writeType, characteristic.properties)
        if (writeType == null) {
            // 特征不可写 ⇒ 写失败（**不抛异常**，与「找不到特征」的降级语义一致）
            Timber.w(
                "特征不可写，写入被拒：uuid=%s properties=0x%s",
                characteristic.uuid,
                characteristic.properties.toString(16),
            )
            return false
        }
        return try {
            suspendCancellableCoroutine { continuation ->
                pendingWrite.set(continuation)
                val accepted = writeValue(gatt, characteristic, value, writeType)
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

    override suspend fun read(spec: BleCharacteristicSpec): ByteArray? {
        val gatt = gattRef.get() ?: return null
        val characteristic = findCharacteristic(gatt, spec) ?: return null
        return try {
            suspendCancellableCoroutine { continuation ->
                pendingRead.set(continuation)
                val accepted = readValue(gatt, characteristic)
                if (!accepted) {
                    pendingRead.compareAndSet(continuation, null)
                    continuation.resume(null)
                }
                continuation.invokeOnCancellation {
                    pendingRead.compareAndSet(continuation, null)
                }
            }
        } catch (e: SecurityException) {
            Timber.w(e, "读特征值被拒：权限可能已被撤销")
            null
        }
    }

    override suspend fun subscribe(spec: BleCharacteristicSpec): Boolean {
        val gatt = gattRef.get() ?: return false
        val characteristic = findCharacteristic(gatt, spec) ?: return false
        return try {
            gatt.setCharacteristicNotification(characteristic, true)
            if (!spec.requiresCccd) {
                true
            } else {
                val ccc = characteristic.getDescriptor(UUID.fromString(StandardBleUuids.CCC_DESCRIPTOR))
                if (ccc == null) {
                    Timber.w("找不到 CCC 描述符")
                    false
                } else {
                    writeCccDescriptor(gatt, ccc)
                }
            }
        } catch (e: SecurityException) {
            Timber.w(e, "订阅通知被拒：权限可能已被撤销")
            false
        }
    }

    override fun notifications(spec: BleCharacteristicSpec): Flow<ByteArray> =
        notificationFlows
            .getOrPut(spec.normalizedUuid) { newNotificationFlow() }
            .asSharedFlow()

    override fun linkLost(): Flow<Unit> = lostEvents.asSharedFlow()

    override fun close() {
        // 先落标志再关连接：close() 触发的断开回调不该被当成故障
        closed.set(true)
        // 自增代次：本次连接之后迟到的回调一律作废
        epoch.incrementAndGet()
        catalogRef.set(null)
        // 让在途的挂起操作立刻收场（否则连接 / 读写会一直挂着，调用方拿不到结果）
        resumeConnect(false)
        pendingWrite.getAndSet(null)?.resume(false)
        pendingRead.getAndSet(null)?.resume(null)
        closeGatt()
    }

    private suspend fun connectGatt(myEpoch: Long): Boolean = suspendCancellableCoroutine { continuation ->
        val gatt = try {
            device.connectGatt(appContext, false, gattCallback(myEpoch), BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            Timber.w(e, "connectGatt 被拒：权限可能已被撤销")
            continuation.resume(false)
            return@suspendCancellableCoroutine
        }
        gattRef.set(gatt)
        pendingConnect.set(continuation)
        continuation.invokeOnCancellation {
            pendingConnect.compareAndSet(continuation, null)
            closeGatt()
        }
    }

    /**
     * GATT 回调（**每次连接一份** —— 回调里带代次，迟到的旧回调直接作废）。
     */
    private fun gattCallback(myEpoch: Long) = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (epoch.get() != myEpoch) return // 代次作废：迟到的旧连接回调
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothGatt.STATE_CONNECTED) {
                try {
                    gatt.discoverServices()
                } catch (e: SecurityException) {
                    Timber.w(e, "服务发现被拒：权限可能已被撤销")
                    resumeConnect(false)
                }
            } else {
                // 断链（实测手机侧连接会被周期性断开 ⇒ 由上层做退避重连，§6.2）
                if (!closed.get()) {
                    Timber.w("BLE 连接断开：status=$status newState=$newState")
                    // 连接尝试本身失败时上层还没订阅（订阅发生在 connect() 成功之后）⇒ 发出去也没人收
                    lostEvents.tryEmit(Unit)
                }
                resumeConnect(false)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (epoch.get() != myEpoch) return // 代次作废
            if (status != BluetoothGatt.GATT_SUCCESS) {
                resumeConnect(false)
                return
            }
            // 服务发现成功 ⇒ 把设备暴露的**全部**服务 / 特征枚举成纯数据的目录
            catalogRef.set(parseCatalog(gatt))
            resumeConnect(true)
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
            emit(characteristic, value)
        }

        /** Android 12 及以下：字节只能从已废弃的 getter 取（见 [readLegacyValue]）。 */
        @Suppress("DEPRECATION")
        @SuppressLint("Deprecated")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            readLegacyValue(characteristic)?.let { bytes -> emit(characteristic, bytes) }
        }

        /** Android 13（API 33）起：读回的字节随回调给出（内存安全）。 */
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            val continuation = pendingRead.getAndSet(null) ?: return
            val bytes = if (status == BluetoothGatt.GATT_SUCCESS) {
                extractValue(characteristic, value)
            } else {
                null
            }
            continuation.resume(bytes)
        }

        /** Android 12 及以下：字节只能从已废弃的 getter 逐字节取（见 [readLegacyValue]）。 */
        @Suppress("DEPRECATION")
        @SuppressLint("Deprecated")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            val continuation = pendingRead.getAndSet(null) ?: return
            val bytes = if (status == BluetoothGatt.GATT_SUCCESS) {
                extractValue(characteristic, null)
            } else {
                null
            }
            continuation.resume(bytes)
        }
    }

    /**
     * 写特征值（**按 API 分支**：Android 13 起返回值从 boolean 变成状态码 int）。
     *
     * ⚠ Android 13（API 33）把 `writeCharacteristic(char, byte[], int)` 的返回类型
     * 从 `boolean` 改成了 `int`（状态码）⇒ 同一个方法描述符在旧系统上不存在 ⇒
     * **API 33 以下必须走旧的 1 参重载**，否则 `NoSuchMethodError`。
     *
     * **策略由纯函数 [BleApiLevel.writeStrategy] 给出**（唯一口径，分界点由单测钉住）；
     * 内层的 `Build.VERSION.SDK_INT` **直接比较是 lint 可识别的版本守卫** ——
     * lint 的 `NewApi` / `InlinedApi` 检查**看不穿普通函数调用**（本模块
     * `warningsAsErrors = true`，判红即失败）⇒ 没有这层直接比较就会红。
     *
     * @param writeType **实际生效**的写类型（已由 [resolveWriteType] 按特征属性解析好）——
     *   ⚠ 两条 API 分支**都必须**用它，漏一条 ⇒ 该系统上写入必失败。
     */
    private fun writeValue(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: BleWriteType,
    ): Boolean {
        val strategy = BleApiLevel.writeStrategy(Build.VERSION.SDK_INT)
        if (strategy == BleWriteStrategy.MODERN_STATUS_CODE) {
            // ⚠ 该守卫必须与 `BleApiLevel.TIRAMISU` **同源**（一致性由 `BleApiLevelTest` 钉住）：
            // 两者一旦漂移 ⇒ modern 分支被静默跳过 ⇒ 该条 API 分支**静默不生效**
            // （不报错、不崩溃、门禁全绿 —— D-87 反复强调的「沉默失败」）。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return gatt.writeCharacteristic(
                    characteristic,
                    value,
                    writeType.toAndroidWriteType(),
                ) == BluetoothStatusCodes.SUCCESS
            }
        }
        return writeValueLegacy(gatt, characteristic, value, writeType)
    }

    /**
     * Android 12 及以下：先把值塞进特征值，再调 1 参重载（都是已废弃 API，仅旧系统可用）。
     *
     * ⚠ 1 参重载**没有写类型参数** ⇒ 写类型只能由 `characteristic.writeType` 给出
     * ⇒ 这里**必须**按解析结果设置，否则**只支持无响应写**的特征写必失败。
     */
    @Suppress("DEPRECATION")
    @SuppressLint("Deprecated")
    private fun writeValueLegacy(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: BleWriteType,
    ): Boolean {
        characteristic.writeType = writeType.toAndroidWriteType()
        characteristic.setValue(value)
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

    /**
     * 读特征值（**请求本身新旧同一条** —— `readCharacteristic(char)` 返回 boolean）。
     *
     * ⚠ 分歧不在「怎么发起读」，而在「**字节从哪儿来**」：
     * API 33 起字节随回调的 `byte[]` 参数给出；旧系统回调只给状态码，
     * 字节得从特征值里**逐字节**取（见 [readLegacyValue]、[BleApiLevel.readStrategy]）。
     */
    private fun readValue(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic): Boolean =
        gatt.readCharacteristic(characteristic)

    /**
     * 取特征值里的字节（**按 API 分支**）。
     *
     * **策略由纯函数 [BleApiLevel.readStrategy] 给出**（唯一口径）；旧系统即使拿到
     * 现代回调也会退回**逐字节取**（无损，且旧系统上本来就是唯一可行路径）。
     *
     * @param modern API 33+ 回调直接给出的字节（旧系统为 null）。
     */
    private fun extractValue(
        characteristic: BluetoothGattCharacteristic,
        modern: ByteArray?,
    ): ByteArray? {
        val strategy = BleApiLevel.readStrategy(Build.VERSION.SDK_INT)
        if (strategy == BleReadStrategy.MODERN_BYTE_ARRAY) {
            // ⚠ 该守卫必须与 `BleApiLevel.TIRAMISU` **同源**（一致性由 `BleApiLevelTest` 钉住）：
            // 两者一旦漂移 ⇒ modern 分支被静默跳过 ⇒ 该条 API 分支**静默不生效**
            // （不报错、不崩溃、门禁全绿 —— D-87 反复强调的「沉默失败」）。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return modern ?: readLegacyValue(characteristic)
            }
        }
        return readLegacyValue(characteristic)
    }

    /**
     * 写 CCC 描述符（开通知）。
     *
     * ⚠ Android 13（API 33）把描述符值从**十六进制字符串**改成 **byte[]**
     * （`setValue(String)` 被删、`ENABLE_NOTIFICATION_VALUE` 从 String 变成 byte[]）
     * ⇒ 旧系统的字符串 setter 在新 SDK 里**已不存在**，只能用反射调。
     *
     * **策略由纯函数 [BleApiLevel.descriptorWriteStrategy] 给出**；内层的
     * `Build.VERSION.SDK_INT` 直接比较是 **lint 可识别的版本守卫**（理由同 [writeValue]）。
     */
    private fun writeCccDescriptor(gatt: BluetoothGatt, ccc: BluetoothGattDescriptor): Boolean {
        val strategy = BleApiLevel.descriptorWriteStrategy(Build.VERSION.SDK_INT)
        if (strategy == BleDescriptorWriteStrategy.MODERN_BYTE_ARRAY) {
            // ⚠ 该守卫必须与 `BleApiLevel.TIRAMISU` **同源**（一致性由 `BleApiLevelTest` 钉住）：
            // 两者一旦漂移 ⇒ modern 分支被静默跳过 ⇒ 该条 API 分支**静默不生效**
            // （不报错、不崩溃、门禁全绿 —— D-87 反复强调的「沉默失败」）。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return gatt.writeDescriptor(
                    ccc,
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
                ) == BluetoothStatusCodes.SUCCESS
            }
        }
        return writeCccDescriptorLegacy(gatt, ccc)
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
     * Android 12 及以下取通知 / 读回字节的**唯一无损办法**。
     *
     * `BluetoothGattCharacteristic.getValue()` 在 API 33 改了返回类型（`String` → `byte[]`），
     * 且旧实现是「按默认字符集解码」⇒ 二进制帧会失真；而 `getIntValue(FORMAT_UINT8, i)`
     * 读的是底层字节数组 ⇒ 用「返回 null 即越界」探测长度，逐字节取。
     */
    @Suppress("DEPRECATION")
    @SuppressLint("Deprecated")
    private fun readLegacyValue(characteristic: BluetoothGattCharacteristic): ByteArray? {
        val bytes = ArrayList<Byte>(LEGACY_VALUE_INITIAL_CAPACITY)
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

    /**
     * 按 [spec] 在真机上定位特征值。
     *
     * ⚠ **必须与 [BleGattServiceCatalog.find] 用同一套规则**（UUID 规范化 + 能力位过滤 +
     * 「首个匹配」）⇒ 否则「目录里选到的」与「真机上读到的」可能不是同一个特征值。
     */
    private fun findCharacteristic(
        gatt: BluetoothGatt,
        spec: BleCharacteristicSpec,
    ): BluetoothGattCharacteristic? {
        for (service in gatt.services) {
            for (characteristic in service.characteristics) {
                val candidate = BleGattCharacteristic(
                    uuid = characteristic.uuid.toString(),
                    properties = characteristic.properties,
                )
                if (spec.matches(candidate)) return characteristic
            }
        }
        return null
    }

    /** 把 Android 的 GATT 服务树映射成**纯数据**的服务目录（解析规则见 [BleGattServiceCatalog]）。 */
    private fun parseCatalog(gatt: BluetoothGatt): BleGattServiceCatalog {
        val services = gatt.services.map { service ->
            BleGattService(
                uuid = service.uuid.toString(),
                characteristics = service.characteristics.map { characteristic ->
                    BleGattCharacteristic(
                        uuid = characteristic.uuid.toString(),
                        properties = characteristic.properties,
                    )
                },
            )
        }
        return BleGattServiceCatalog.parse(services)
    }

    private fun newNotificationFlow(): MutableSharedFlow<ByteArray> = MutableSharedFlow(
        replay = 0,
        extraBufferCapacity = NOTIFICATION_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private fun emit(characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        val key = normalizeBleUuid(characteristic.uuid.toString())
        notificationFlows.getOrPut(key) { newNotificationFlow() }.tryEmit(bytes.copyOf())
    }

    private fun resumeConnect(success: Boolean) {
        val continuation = pendingConnect.getAndSet(null) ?: return
        continuation.resume(success)
    }

    /**
     * 关闭 GATT 连接（**幂等**）。
     *
     * ⚠ 幂等是必须的：超时取消时 `invokeOnCancellation` 已经关过一次，
     * 再关一次就是对同一个 `BluetoothGatt` 调两次 `close()`。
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
        /** 通知缓冲条数（设备 1 Hz 推送 ⇒ 64 条足够）。 */
        const val NOTIFICATION_BUFFER_CAPACITY: Int = 64

        /** 旧版 API 逐字节读取时的初始容量（只是容量预分配，不是协议帧长）。 */
        const val LEGACY_VALUE_INITIAL_CAPACITY: Int = 64

        /** 旧版 API 逐字节读取时的长度上限（兜底：设备不会发超过 512 字节的单次通知）。 */
        const val MAX_LEGACY_FRAME_BYTES: Int = 512

        /** 旧系统上 CCC 描述符的十六进制值（开通知）。 */
        const val CCC_ENABLE_NOTIFICATION_HEX: String = "0100"
    }
}

/**
 * 解析**实际生效**的写类型（**纯函数** ⇒ 可 JVM 单测，不碰 Android）。
 *
 * ## 为什么必须有这个函数
 *
 * Android 的写特征值**不会**替调用方挑写类型：写类型要么由
 * `writeCharacteristic(char, byte[], int)` 的第三个参数显式给出（API 33+），
 * 要么由 `characteristic.writeType` 给出（API 32 及以下）⇒ **通用层必须自己选**。
 * 而厂商 SDK（旧 API `gatt.writeCharacteristic(char)`）是**按特征自身属性自动选**的
 * ⇒ 通用层若把写类型写死成「有响应写」，遇到**只支持无响应写**的特征就**必失败**。
 *
 * ## 规则（**行为契约**）
 *
 * 1. 特征**既不支持** `PROPERTY_WRITE`(0x08) **也不支持** `PROPERTY_WRITE_NO_RESPONSE`(0x04)
 *    ⇒ 返回 **null**（该特征不可写；调用方应「写失败返回 false」，**不抛异常**）。
 * 2. 调用方**显式**要 [BleWriteType.WITHOUT_RESPONSE] 且特征支持它 ⇒ 用 `WITHOUT_RESPONSE`。
 * 3. 特征支持 `PROPERTY_WRITE`(0x08) ⇒ 用 [BleWriteType.WITH_RESPONSE]
 *    （**默认路径**：与「写死有响应写」的旧行为一致 ⇒ 现有驱动**零行为变化**）。
 * 4. 特征**只**支持 `PROPERTY_WRITE_NO_RESPONSE`(0x04) ⇒ **降级**用 `WITHOUT_RESPONSE`
 *    （**这就是本次修的洞**：只支持无响应写的特征，写必失败）。
 *
 * @param specWriteType 调用方**希望**用的写类型（[BleCharacteristicSpec.writeType]）。
 * @param characteristicProperties 特征自身的属性标志位（见 [BleGattProperties]）。
 * @return 实际生效的写类型；**null 表示该特征不可写**。
 */
fun resolveWriteType(specWriteType: BleWriteType, characteristicProperties: Int): BleWriteType? {
    val supportsWrite = characteristicProperties and BleGattProperties.WRITE != 0
    val supportsWriteNoResponse =
        characteristicProperties and BleGattProperties.WRITE_NO_RESPONSE != 0
    // 规则 ①：两种写都不支持 ⇒ 不可写
    if (!supportsWrite && !supportsWriteNoResponse) return null
    // 规则 ②：调用方显式要无响应写且特征支持 ⇒ 照办（优先于规则 ③）
    if (specWriteType == BleWriteType.WITHOUT_RESPONSE && supportsWriteNoResponse) {
        return BleWriteType.WITHOUT_RESPONSE
    }
    // 规则 ③：特征支持有响应写 ⇒ 用有响应写（默认路径）
    if (supportsWrite) return BleWriteType.WITH_RESPONSE
    // 规则 ④：只剩无响应写 ⇒ 降级用无响应写
    return BleWriteType.WITHOUT_RESPONSE
}
