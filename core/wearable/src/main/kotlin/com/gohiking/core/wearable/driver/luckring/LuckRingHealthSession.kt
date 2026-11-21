package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.deviceChannel
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceCredential
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.sleepflow.SleepNightSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform
import timber.log.Timber

/**
 * **LuckRing 会话**（[DeviceSession] 实现）。
 *
 * ## ⭐ 本轮只做「已坐实」的那几件事
 *
 * - **样本**（[samples]）：电量（`dt=3`）、心率（`dt=7`）、血氧（`dt=20`）、体温（`dt=46`）；
 * - **开测量**（[startMeasurement]）：心率（`dt=24`）、血氧（`dt=20`）、体温（`dt=46`）；
 * - **快照刷新**（[refreshSnapshot]）：设备信息（`dt=2`）、电量（`dt=3`）、睡眠（`dt=6`）。
 *
 * ⚠⚠ **布局没坐实的**（步数 / 血压 / HRV / 运动 …）**一律不解析**
 * ⇒ ⇒ **宁可不产样本，也不编**（仓库红线）。
 *
 * ## ⚠⚠ 时区偏移**必填注入**
 *
 * @property tzOffsetMinutes 时区偏移（**分钟**，东八区 = `480`）—— ⚠⚠ **不给默认值**。
 *   ⚠ **本层与解析层绝不读系统默认时区**（系统默认时区会随机器 / 跑批时刻变 ⇒ 归属日会飘）
 *   ⇒ ⇒ 由**驱动边缘**取当前偏移后**显式注入**。
 *
 * @property deviceClockTrusted 设备时钟**是否已同步**（由驱动在时间同步成功后给 `true`）。
 *   ⚠ `false` ⇒ **不落库睡眠**（睡眠时间戳来自设备时钟 ⇒ 时钟不可信 ⇒ 落库就是编数据）。
 *
 * @property sleepSink 睡眠夜的出口（`core:wearable` → `core:data` 的**唯一**通道）。
 * @property runMode **运行模式**（独占 / 共存-保守 / 共存-全量；⚠ 默认独占 = 今天的行为）。
 */
internal class LuckRingHealthSession(
    override val device: HealthDevice,
    private val link: LuckRingLink,
    private val tzOffsetMinutes: Int,
    private val sleepSink: SleepNightSink = SleepNightSink.NONE,
    private val deviceClockTrusted: Boolean = true,
    private val clock: () -> Long = System::currentTimeMillis,
    private val runMode: LuckRingRunMode = LuckRingRunMode.EXCLUSIVE,
) : DeviceSession {

    /** 认领本会话的驱动（**非空** = 已认领；见 [DeviceSession.vendorId]）。 */
    override val vendorId: String = LuckRingProtocol.VENDOR_ID

    /** 快照样本的补发槽（`replay = 1` ⇒ 首个订阅者一定收到，晚到的订阅者也不漏）。 */
    private val snapshotSamples = MutableSharedFlow<HealthSample>(replay = 1)

    /** 睡眠累加器（**时区偏移在这里注入** ⇒ 解析层不读系统时区）。 */
    private val sleepAccumulator = LuckRingSleepAccumulator(tzOffsetMinutes)

    /** **上一轮睡眠载荷的内容哈希**（⇒ 载荷没变就跳过落库）。 */
    private var lastSleepPayloadHash: String? = null

    override val linkLost: Flow<Unit> get() = link.linkLost

    /** LuckRing 支持按需刷新快照（[refreshSnapshot]）。 */
    override val supportsSnapshotRefresh: Boolean = true

    /** 本驱动**没有测量窗口概念** ⇒ 不需续开。 */
    override val measurementRenewalMs: Long? = null

    /** 本协议**没有长期凭据** ⇒ 不签发。 */
    override val issuedCredential: DeviceCredential? = null

    /**
     * **实时流 + 快照走同一个流**（§5 的会话契约）。
     *
     * ⚠ **实时流**来自链路的「设备主动推送」流（**没有对应 pending** 的那些消息）；
     * ⚠ **快照**（刷新时读到的电量）走 [snapshotSamples]（`replay = 1` ⇒ 不漏）。
     */
    override fun samples(): Flow<HealthSample> = merge(
        link.pushed.transform { message ->
            toSamples(message).forEach { sample -> emit(sample) }
        },
        snapshotSamples,
    )
        // BLE 回调落在 binder 线程 ⇒ 解析切到默认调度器
        .flowOn(Dispatchers.Default)

    /**
     * **开启某能力的测量**（载荷首字节：`1` = 开、`0` = 关）。
     *
     * ⚠⚠ **只对「已坐实」的开关返回 `true`**（不谎报）：
     *
     * | 能力 | dataType | 载荷 |
     * |---|---|---|
     * | 心率 | `24`（REAL_HR_SWITCH） | `{1}` |
     * | 血氧 | `20`（REAL_O2） | `{1}` |
     * | 体温 | `46`（REAL_TEMP） | `{1}` |
     *
     * ⚠ `dt=45`（REAL_HRV，HRV 开关）**在本轮不可达** —— [HealthCapability] **没有 HRV 项**
     * ⇒ ⇒ 等能力枚举补上 HRV 再接（⚠ **待补**）。
     *
     * ⚠⚠ **dt=20 的载荷口径待真机验证**：原厂证据里 `dt=20` 的 **App→设备**载荷是
     * **5 字节触发包**（`{epoch 秒 LE4, 值}`），而本轮按规格发 **1 字节 `{1}`**
     * （首字节 `1` = 开、`0` = 关）⇒ ⇒ 设备怎么解释这一字节**必须真机对一下**
     * ⇒ ⇒ 若设备不认，改成 5 字节触发包（**只改这一处**）。
     *
     * ⚠ 其余能力**一律返回 `false`**（电量 / 设备信息是**快照**不是测量；睡眠 / 步数 / 压力
     *   / 距离 / 卡路里**布局没坐实** ⇒ 不谎报）。
     */
    override suspend fun startMeasurement(capability: HealthCapability): Boolean = when (capability) {
        HealthCapability.HEART_RATE -> switchOn(LuckRingDataType.REAL_HR_SWITCH)
        HealthCapability.SPO2 -> switchOn(LuckRingDataType.REAL_O2)
        HealthCapability.TEMPERATURE -> switchOn(LuckRingDataType.REAL_TEMP)
        HealthCapability.BATTERY,
        HealthCapability.DEVICE_INFO,
        HealthCapability.SLEEP,
        HealthCapability.STRESS,
        HealthCapability.STEPS,
        HealthCapability.DISTANCE,
        HealthCapability.CALORIES,
        // ⚠⚠ **血压本轮不开启**（维持本文件「布局没坐实 ⇒ 宁可不产样本，也不编」的口径）：
        //   `parseBloodPressure` 这个**纯函数**虽然已存在，但**零生产调用方**
        //   ⇒ ⇒ 载荷布局没坐实 ⇒ **不接**（⚠ 待真机核对布局后再接产出）。
        HealthCapability.BLOOD_PRESSURE,
        HealthCapability.UNKNOWN,
        -> false
    }

    /**
     * **按需刷新一次快照**（设备信息 / 电量 / 睡眠）。
     *
     * ## 流程（**命令集按运行模式收敛**）
     *
     * | 模式 | 请求的 dataType |
     * |---|---|
     * | 独占 | `2`（设备信息）、`3`（电量）、`6`（睡眠）—— 今天的行为，不变 |
     * | 共存-保守 | **只 `2` 与 `3`**（轻量、只读、单帧）⇒ **不请求 `6`** |
     * | 共存-全量 | `2`、`3`、`6` |
     *
     * 1. 请求 `dt=2`（设备信息）、`dt=3`（电量）、（独占 / 共存-全量才）`dt=6`（睡眠）；
     * 2. 电量 ⇒ 产出一条**快照样本**（进 [snapshotSamples]）；
     * 3. 睡眠 ⇒ 解析 ⇒ 累加成一夜一夜 ⇒ **交出去**（[sleepSink]）。
     *
     * ## ⚠ 三条硬规矩（**两个模式都一样**）
     *
     * - ⚠⚠ **绝不抛异常**（接口契约）⇒ 任何失败都**记日志 + 返回 `false`**；
     *   （⚠ **取消例外**：取消必须原样透传 ⇒ 绝不当成「失败」吞掉）；
     * - ⚠⚠ **时间同步失败 ⇒ 不落库睡眠**（[deviceClockTrusted] = `false` ⇒ 睡眠时间戳不可信
     *   ⇒ 落库就是**编数据**）；
     * - ⚠⚠ **载荷内容哈希未变 ⇒ 跳过落库**（避免每轮重写、反复刷新 `updatedAtMs`）。
     *
     * @return 本轮**至少取到一样** ⇒ `true`；全没取到 ⇒ `false`。
     */
    override suspend fun refreshSnapshot(): Boolean {
        return try {
            var any = false

            // ① 设备信息
            val info = link.request(LuckRingDataType.DEVICE_INFO)
            if (info != null) {
                any = true
                parseDeviceInfo(info)?.let { parsed ->
                    Timber.i(
                        "wearable.luckring.device 设备信息：版本=%s",
                        parsed.versionString ?: "-",
                    )
                }
            }

            // ② 电量（⇒ 快照样本）
            val battery = link.request(LuckRingDataType.BATTERY)
            if (battery != null) {
                any = true
                emitBatterySample(battery)
            }

            // ③ 睡眠（⇒ 落库）
            //   ⚠⚠ **共存-保守档不请求 `dt=6`**（睡眠全量 = 重传输 ⇒ 两个 App 同时拉风险最高）
            if (runMode.allowsRetransmission) {
                val sleep = link.request(LuckRingDataType.SLEEP)
                if (sleep != null) {
                    any = true
                    persistSleep(sleep)
                }
            } else {
                Timber.i("wearable.luckring 共存-保守档 ⇒ 不请求 dt=6（睡眠全量）")
            }

            any
        } catch (e: CancellationException) {
            // ⚠⚠ **取消必须原样透传**（不是「失败」）
            throw e
        } catch (e: Throwable) {
            // ⚠ **绝不抛异常**（接口契约）
            Timber.w(e, "wearable.luckring.fail 快照刷新失败（不抛异常）")
            false
        }
    }

    override fun close() {
        link.close()
    }

    // ------------------------------------------------------------------ 内部

    /** **开某个实时测量的开关**（载荷首字节 `1` = 开）。 */
    private suspend fun switchOn(dataType: LuckRingDataType): Boolean =
        link.sendAndAwaitAck(LuckRingCmd.SEND, dataType, byteArrayOf(1))

    /** 把链路推来的一条消息转成领域样本（⚠ **布局没坐实的一律不产样本**）。 */
    private fun toSamples(message: LuckRingMessage): List<HealthSample> {
        val dataType = message.dataType ?: return emptyList()
        return when (dataType) {
            LuckRingDataType.BATTERY -> batterySamples(message.payload)
            LuckRingDataType.REAL_HEART -> heartRateSamples(message.payload)
            LuckRingDataType.REAL_O2 -> spo2Samples(message.payload)
            LuckRingDataType.REAL_TEMP -> temperatureSamples(message.payload)
            else -> emptyList()
        }
    }

    /** **电量样本**（`dt=3`）。 */
    private fun batterySamples(payload: ByteArray): List<HealthSample> {
        val battery = parseBattery(payload) ?: return emptyList()
        return listOf(
            sample(
                capability = HealthCapability.BATTERY,
                value = battery.percent.toDouble(),
                measuredAtMs = null,
                origin = SampleOrigin.DEVICE_STREAM,
            ),
        )
    }

    /** **心率样本**（`dt=7`；3 字节头 + 5 字节/条）。 */
    private fun heartRateSamples(payload: ByteArray): List<HealthSample> {
        val frame = parseMeasurementHeader(payload) ?: return emptyList()
        val entries = parseHeartRate(frame) ?: return emptyList()
        return entries.map { entry ->
            sample(
                capability = HealthCapability.HEART_RATE,
                value = entry.bpm.toDouble(),
                measuredAtMs = entry.timestampSeconds * MILLIS_PER_SECOND,
                origin = SampleOrigin.DEVICE_STREAM,
            )
        }
    }

    /** **血氧样本**（`dt=20`；3 字节头 + 5 字节/条）。 */
    private fun spo2Samples(payload: ByteArray): List<HealthSample> {
        val frame = parseMeasurementHeader(payload) ?: return emptyList()
        val entries = parseSpO2(frame) ?: return emptyList()
        return entries.map { entry ->
            sample(
                capability = HealthCapability.SPO2,
                value = entry.percent.toDouble(),
                measuredAtMs = entry.timestampSeconds * MILLIS_PER_SECOND,
                origin = SampleOrigin.DEVICE_STREAM,
            )
        }
    }

    /** **体温样本**（`dt=46`；3 字节头 + 8 字节/条）。 */
    private fun temperatureSamples(payload: ByteArray): List<HealthSample> {
        val frame = parseMeasurementHeader(payload) ?: return emptyList()
        val entries = parseTemperature(frame) ?: return emptyList()
        return entries.map { entry ->
            sample(
                capability = HealthCapability.TEMPERATURE,
                value = entry.celsiusTenths / TEN_TENTHS,
                measuredAtMs = entry.timestampSeconds * MILLIS_PER_SECOND,
                origin = SampleOrigin.DEVICE_STREAM,
            )
        }
    }

    /** 刷新时读到的电量 ⇒ **快照样本**（进补发槽）。 */
    private fun emitBatterySample(payload: ByteArray) {
        val battery = parseBattery(payload) ?: return
        snapshotSamples.tryEmit(
            sample(
                capability = HealthCapability.BATTERY,
                value = battery.percent.toDouble(),
                measuredAtMs = null,
                origin = SampleOrigin.DEVICE_SNAPSHOT,
            ),
        )
    }

    /**
     * **睡眠载荷 ⇒ 一夜一夜 ⇒ 交出去**（落库由 [sleepSink] 的实现做）。
     *
     * ## ⚠ 三条硬规矩（见 [refreshSnapshot] 的 KDoc）
     *
     * 1. **时钟不可信 ⇒ 不落库**（不编时间戳）；
     * 2. **载荷内容哈希未变 ⇒ 跳过落库**；
     * 3. **解析不出来 ⇒ 不落库**（不猜、不用默认值）。
     */
    private suspend fun persistSleep(payload: ByteArray) {
        if (!deviceClockTrusted) {
            // ⚠⚠ **时间同步失败 ⇒ 不落库睡眠**（不编数据）
            Timber.w("wearable.luckring.sleep 设备时钟未同步 ⇒ 不落库睡眠（不编时间戳）")
            return
        }
        val parsed = LuckRingSleepParser.parse(payload)
        if (parsed == null) {
            // ⚠ **解析不出来就是解析不出来**（不猜、不用默认值）
            Timber.w("wearable.luckring.sleep 睡眠载荷解析不出来 ⇒ 不落库")
            return
        }
        val hash = hashOf(payload)
        if (hash == lastSleepPayloadHash) {
            // ⚠⚠ **载荷没变 ⇒ 跳过落库**（避免每轮重写、反复刷新 `updatedAtMs`）
            Timber.i("wearable.luckring.sleep 睡眠载荷未变化 ⇒ 跳过落库")
            return
        }
        val nights = sleepAccumulator.accumulateNights(
            payload = parsed,
            deviceId = device.deviceId,
            sourceName = device.modelName.takeIf { name -> name.isNotBlank() },
        )
        if (nights.isEmpty()) {
            Timber.i("wearable.luckring.sleep 睡眠载荷没有合法段 ⇒ 不落库")
            return
        }
        try {
            sleepSink.onNights(nights, tzOffsetMinutes)
            lastSleepPayloadHash = hash
            Timber.i(
                "wearable.luckring.sleep 交出夜：夜数=%d 偏移=%d",
                nights.size,
                tzOffsetMinutes,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // ⚠ **落库失败不阻断**（连接照常用）
            Timber.w(e, "wearable.luckring.fail 睡眠落库失败（不阻断）")
        }
    }

    /**
     * **载荷内容哈希**（**稳定摘要** ⇒ 同内容必同哈希）。
     *
     * ⚠ **算法自定**（载荷字节的稳定摘要即可）⇒ 这里用 **FNV-1a 64 位**
     * ⇒ 纯 Kotlin、无依赖、跨平台一致（⚠ **不是**加密用途 ⇒ 不需要抗碰撞强度）。
     */
    private fun hashOf(payload: ByteArray): String {
        var hash = FNV_OFFSET_BASELINE
        for (byte in payload) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= FNV_PRIME
        }
        return java.lang.Long.toHexString(hash)
    }

    /** 造一条样本（⚠ 值 `0` 视为「没上报」⇒ `null`；⚠ 时钟不可信 ⇒ 不给设备时间）。 */
    private fun sample(
        capability: HealthCapability,
        value: Double,
        measuredAtMs: Long?,
        origin: SampleOrigin,
    ): HealthSample = HealthSample(
        capability = capability,
        value = if (value > 0.0) value else null,
        measuredAtMs = if (deviceClockTrusted) measuredAtMs else null,
        receivedAtMs = clock(),
        origin = origin,
        sourceId = sourceIdOf(capability),
        sourceName = device.modelName.takeIf { name -> name.isNotBlank() },
    )

    /** 该能力的**来源 wire 串**（`KIND|vendorId|deviceId|channel`）。 */
    private fun sourceIdOf(capability: HealthCapability): String = DataSourceId(
        kind = SourceKind.WEARABLE,
        vendorId = LuckRingProtocol.VENDOR_ID,
        deviceId = device.deviceId,
        channel = capability.toMetricClass()?.deviceChannel,
    ).wire

    private companion object {

        /** 一秒 = 1000 毫秒（设备给的是 **epoch 秒**）。 */
        const val MILLIS_PER_SECOND: Long = 1000L

        /** 体温单位换算：设备给 **℃ × 10** ⇒ 除以 10 才是 ℃。 */
        const val TEN_TENTHS: Double = 10.0

        /** FNV-1a 64 位的初始基线。 */
        const val FNV_OFFSET_BASELINE: Long = -3750763034362895579L // 0xcbf29ce484222325

        /** FNV-1a 64 位的质数。 */
        const val FNV_PRIME: Long = 1099511628211L // 0x100000001b3
    }
}
