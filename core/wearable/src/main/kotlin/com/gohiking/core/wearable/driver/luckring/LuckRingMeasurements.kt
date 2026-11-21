package com.gohiking.core.wearable.driver.luckring

/**
 * **通用「测量头」**（除 MIX_INFO / DEV_SYNC 外，所有测量类载荷共享的 3 字节头）。
 *
 * 依据 `payload-evidence.md` §3.0：
 *
 * ```
 * off 0..1 : u16LE allItem    累计总条目数（跨帧）
 * off 2    : u8    itemInFrame 本帧条目数（= 0 即「本帧无数据 / 结束」）
 * off 3+   :      定长条目
 * ```
 *
 * ⚠ **原厂心率解析器忽略 `payload[2]`**（改用 `payloadLen/5` 推条数，`K6_HeartStruct.java:28-35`）
 * ⇒ ⇒ 本实现允许 `items == 0` 时**按实际字节数**取条数（见 [parseHeartRate]）。
 *
 * @property totalItems 累计总条目数（allItem，u16LE）。
 * @property items 本帧条目数（u8）。
 * @property body 本帧的条目字节区（载荷 `[3..]` 的**拷贝**）。
 */
data class LuckRingMeasurementFrame(
    val totalItems: Int,
    val items: Int,
    val body: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LuckRingMeasurementFrame) return false
        return totalItems == other.totalItems && items == other.items && body.contentEquals(other.body)
    }

    override fun hashCode(): Int {
        var result = totalItems
        result = 31 * result + items
        result = 31 * result + body.contentHashCode()
        return result
    }
}

/**
 * **一条血氧记录**（dataType 20 / 40）。
 *
 * @property timestampSeconds 时刻（epoch 秒，u32 LE）。
 * @property percent SpO₂ **百分比**（0..100；⚠ 不是「置信度」——原厂直接当血氧值入库）。
 */
data class LuckRingSpO2(
    val timestampSeconds: Long,
    val percent: Int,
)

/**
 * **一条血压记录**（dataType 18 / 41）。
 *
 * ⚠⚠ **结束标志**：原厂 `K6_DATA_TYPE_REAL_BP.java:85-89` 判 **条目首字节 == 0** ⇒ 该条目是
 * 「结束哨兵」⇒ ⇒ 此时**收缩压 / 舒张压未知** ⇒ 用 `null` 表达（⚠ **不编数据**）。
 *
 * ⚠ **载荷里没有脉搏字段**（`payload-evidence.md` §3.6、§⑥-3）。
 *
 * @property timestampSeconds 时刻（epoch 秒，u32 LE）。
 * @property systolic 收缩压（mmHg）；结束哨兵条目为 `null`。
 * @property diastolic 舒张压（mmHg）；结束哨兵条目为 `null`。
 * @property isEnd 是否是结束哨兵条目。
 */
data class LuckRingBloodPressure(
    val timestampSeconds: Long,
    val systolic: Int?,
    val diastolic: Int?,
    val isEnd: Boolean,
)

/**
 * **一条心率记录**（dataType 7 / 8 / 24 / 42 / 45）。
 *
 * ⚠⚠ **HRV 源（42 / 45）复用同一 5 字节布局** ⇒ 载荷里**没有独立的 SDNN / RMSSD**
 * ⇒ ⇒ 「HRV 源」实际只给得出**心率数值**（`payload-evidence.md` §3.5、§⑥-10）。
 *
 * @property timestampSeconds 时刻（epoch 秒，u32 LE）。
 * @property bpm 心率（bpm）。
 */
data class LuckRingHeartRate(
    val timestampSeconds: Long,
    val bpm: Int,
)

/**
 * **一条体温记录**（dataType 46 / 47）。
 *
 * @property timestampSeconds 时刻（epoch 秒，u32 LE）。
 * @property celsiusTenths 体温（**℃ × 10**，原厂 `K6_TempStruct.java:21` 用 `/10.0f` 还原）。
 */
data class LuckRingTemperature(
    val timestampSeconds: Long,
    val celsiusTenths: Int,
)

/**
 * **电量**（dataType 3）。
 *
 * @property percent 电量百分比（0..100）。
 * @property charging 充电中；⚠ `null` = **载荷里没有这个字段**（长度 ≤ 1）
 *   或**取值不是 0/1**（未知状态 ⇒ 不猜）。
 */
data class LuckRingBattery(
    val percent: Int,
    val charging: Boolean?,
)

/**
 * **设备信息**（dataType 2）。
 *
 * ⚠⚠ **载荷里没有 MAC**（MAC 取 BLE 地址，`PROCESSDATA_TYPE_DEVINFO.java:21`）
 * ⚠⚠ **载荷里没有 SN**（`payload-evidence.md` §3.1）。
 *
 * 版本串 = `customerId.hardware_id.code_id.picture_id.font_id`（`K6_DevInfoStruct.java:112`）。
 *
 * @property customerId 客户号（7 字节形态 = `(b6 << 8) + b1`；6 字节形态只有低字节）。
 * @property hardwareId 硬件型号 id。
 * @property codeId 固件 / 代码 id。
 * @property pictureId 表盘 / 图片 id。
 * @property fontId 字体 id。
 * @property versionString 版本串（`customerId.hw.code.pic.font`）。
 * @property lengthIndicator 载荷首字节（原厂当「载荷长度指示」：`== 12` ⇒ 7 字节形态）。
 */
data class LuckRingDeviceInfo(
    val customerId: Int?,
    val hardwareId: Int?,
    val codeId: Int?,
    val pictureId: Int?,
    val fontId: Int?,
    val versionString: String?,
    val lengthIndicator: Int?,
)

/**
 * **解析通用 3 字节测量头**。
 *
 * @param payload 完整载荷。
 * @return 解析结果；**载荷长度 < 3 ⇒ `null`**（⚠ 不抛异常）。
 */
fun parseMeasurementHeader(payload: ByteArray): LuckRingMeasurementFrame? {
    if (payload.size < 3) return null
    return LuckRingMeasurementFrame(
        totalItems = LuckRingBytes.u16Le(payload, 0),
        items = LuckRingBytes.u8(payload, 2),
        body = LuckRingBytes.slice(payload, 3, payload.size - 3),
    )
}

/**
 * **解析血氧条目**（dataType 20 / 40）：**5 字节/条** = epoch 秒 u32LE + SpO₂ % u8。
 *
 * 依据 `payload-evidence.md` §3.7（原厂 `K6_DATA_TYPE_REAL_O2.java:19-20`）。
 *
 * @return 条目列表；**字节数与条目长对不上 ⇒ `null`**（⚠ 不抛异常、不猜）。
 */
fun parseSpO2(frame: LuckRingMeasurementFrame): List<LuckRingSpO2>? {
    val count = entryCountOf(frame, ENTRY_BYTES_SP_O2) ?: return null
    val result = ArrayList<LuckRingSpO2>(count)
    for (index in 0 until count) {
        val offset = index * ENTRY_BYTES_SP_O2
        result.add(
            LuckRingSpO2(
                timestampSeconds = LuckRingBytes.u32Le(frame.body, offset),
                percent = LuckRingBytes.u8(frame.body, offset + 4),
            ),
        )
    }
    return result
}

/**
 * **解析血压条目**（dataType 18 / 41）：**6 字节/条** = epoch 秒 u32LE + 收缩压 + 舒张压。
 *
 * 依据 `payload-evidence.md` §3.6（原厂 `K6_DATA_TYPE_REAL_BP.java:84-93`）。
 *
 * ⚠ **条目首字节 == 0 ⇒ 该条目是结束哨兵** ⇒ 压力值用 `null` 表达。
 */
fun parseBloodPressure(frame: LuckRingMeasurementFrame): List<LuckRingBloodPressure>? {
    val count = entryCountOf(frame, ENTRY_BYTES_BLOOD_PRESSURE) ?: return null
    val result = ArrayList<LuckRingBloodPressure>(count)
    for (index in 0 until count) {
        val offset = index * ENTRY_BYTES_BLOOD_PRESSURE
        val isEnd = frame.body[offset].toInt() and 0xFF == 0
        result.add(
            LuckRingBloodPressure(
                timestampSeconds = LuckRingBytes.u32Le(frame.body, offset),
                systolic = if (isEnd) null else LuckRingBytes.u8(frame.body, offset + 4),
                diastolic = if (isEnd) null else LuckRingBytes.u8(frame.body, offset + 5),
                isEnd = isEnd,
            ),
        )
    }
    return result
}

/**
 * **解析心率条目**（dataType 7 / 8 / 24 / 42 / 45）：**5 字节/条** = epoch 秒 u32LE + bpm u8。
 *
 * 依据 `payload-evidence.md` §3.5（原厂 `K6_HeartStruct.java:22-24`）。
 *
 * ⚠⚠ **HRV 源（42 / 45）用的也是这个布局** ⇒ **拿不到独立的 HRV 数值**。
 */
fun parseHeartRate(frame: LuckRingMeasurementFrame): List<LuckRingHeartRate>? {
    val count = entryCountOf(frame, ENTRY_BYTES_HEART_RATE) ?: return null
    val result = ArrayList<LuckRingHeartRate>(count)
    for (index in 0 until count) {
        val offset = index * ENTRY_BYTES_HEART_RATE
        result.add(
            LuckRingHeartRate(
                timestampSeconds = LuckRingBytes.u32Le(frame.body, offset),
                bpm = LuckRingBytes.u8(frame.body, offset + 4),
            ),
        )
    }
    return result
}

/**
 * **解析体温条目**（dataType 46 / 47）：**8 字节/条** = epoch 秒 u32LE + ℃×10 (u16LE) + 2 字节保留。
 *
 * 依据 `payload-evidence.md` §3.9（原厂 `K6_TempStruct.java:18-22`）。
 */
fun parseTemperature(frame: LuckRingMeasurementFrame): List<LuckRingTemperature>? {
    val count = entryCountOf(frame, ENTRY_BYTES_TEMPERATURE) ?: return null
    val result = ArrayList<LuckRingTemperature>(count)
    for (index in 0 until count) {
        val offset = index * ENTRY_BYTES_TEMPERATURE
        result.add(
            LuckRingTemperature(
                timestampSeconds = LuckRingBytes.u32Le(frame.body, offset),
                celsiusTenths = LuckRingBytes.u16Le(frame.body, offset + 4),
            ),
        )
    }
    return result
}

/**
 * **解析电量载荷**（dataType 3）：`[0]` = 百分比，`[1]` = 充电中（**仅当载荷长度 > 1 才存在**）。
 *
 * 依据 `payload-evidence.md` §3.2（原厂 `PROCESSDATA_TYPE_BATTERY_INFO.java:36-49`）。
 *
 * @return 解析结果；**载荷为空 ⇒ `null`**。
 */
fun parseBattery(payload: ByteArray): LuckRingBattery? {
    if (payload.isEmpty()) return null
    val percent = LuckRingBytes.u8(payload, 0)
    val charging = if (payload.size > 1) {
        when (LuckRingBytes.u8(payload, 1)) {
            1 -> true
            0 -> false
            else -> null // ⚠ 未知状态 ⇒ 不猜
        }
    } else {
        null // ⚠ 载荷里**没有**这个字段
    }
    return LuckRingBattery(percent = percent, charging = charging)
}

/**
 * **解析设备信息载荷**（dataType 2）：**6 或 7 字节**。
 *
 * 布局（依据 `payload-evidence.md` §3.1、原厂 `PROCESSDATA_TYPE_DEVINFO.java:32-48`）：
 *
 * ```
 * off 0 : items        载荷长度指示（`== 12` ⇒ 7 字节形态；否则 6 字节形态）
 * off 1 : customer_lo  客户号低字节
 * off 2 : hardware_id
 * off 3 : code_id
 * off 4 : picture_id
 * off 5 : font_id
 * off 6 : customer_hi  客户号高字节（**仅 7 字节形态存在**）
 * ```
 *
 * ⚠⚠ **载荷里没有 MAC、没有 SN**（MAC 取 BLE 地址）。
 *
 * @return 解析结果；**长度不是 6 / 7 ⇒ `null`**。
 */
fun parseDeviceInfo(payload: ByteArray): LuckRingDeviceInfo? {
    if (payload.size != 6 && payload.size != 7) return null
    val customerLo = LuckRingBytes.u8(payload, 1)
    val customerId = if (payload.size == 7) {
        (LuckRingBytes.u8(payload, 6) shl 8) or customerLo
    } else {
        customerLo
    }
    val hardwareId = LuckRingBytes.u8(payload, 2)
    val codeId = LuckRingBytes.u8(payload, 3)
    val pictureId = LuckRingBytes.u8(payload, 4)
    val fontId = LuckRingBytes.u8(payload, 5)
    return LuckRingDeviceInfo(
        customerId = customerId,
        hardwareId = hardwareId,
        codeId = codeId,
        pictureId = pictureId,
        fontId = fontId,
        versionString = "$customerId.$hardwareId.$codeId.$pictureId.$fontId",
        lengthIndicator = LuckRingBytes.u8(payload, 0),
    )
}

/** 血氧条目长度（字节）。 */
private const val ENTRY_BYTES_SP_O2: Int = 5

/** 血压条目长度（字节）。 */
private const val ENTRY_BYTES_BLOOD_PRESSURE: Int = 6

/** 心率条目长度（字节）。 */
private const val ENTRY_BYTES_HEART_RATE: Int = 5

/** 体温条目长度（字节）。 */
private const val ENTRY_BYTES_TEMPERATURE: Int = 8

/**
 * **本帧能解析出多少条目**。
 *
 * 规则（**刻意保守**，宁可返回 `null` 也不猜）：
 * 1. 字节区长度**必须**与条目长**整除**（否则布局对不上 ⇒ 解析失败）；
 * 2. 头帧声明的 `items` 与字节区实际能装的条目数**一致** ⇒ 用它；
 * 3. `items == 0` ⇒ **按字节区实际能装的条目数**取
 *    （⚠ 原厂心率解析器就忽略 `payload[2]`，`K6_HeartStruct.java:28-35`）；
 * 4. 其余情况（声明与实际对不上）⇒ `null`（⚠ **不猜、不丢条目**）。
 */
private fun entryCountOf(frame: LuckRingMeasurementFrame, entryBytes: Int): Int? {
    if (frame.body.size % entryBytes != 0) return null
    val byBytes = frame.body.size / entryBytes
    if (frame.items == byBytes || frame.items == 0) return byBytes
    return null
}
