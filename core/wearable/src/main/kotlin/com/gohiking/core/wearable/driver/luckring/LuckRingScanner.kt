package com.gohiking.core.wearable.driver.luckring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.CompletableDeferred
import timber.log.Timber

/**
 * **LuckRing 的 BLE 扫描判据**（**纯逻辑、零 Android 依赖** ⇒ 可 JVM 单测）。
 *
 * ## ⭐ 为什么需要扫描器（背景）
 *
 * - 官方 LuckRing App 在**系统蓝牙未配对**的状态下就能连上并读到睡眠数据
 *   ⇒ ⇒ **实证该戒指的 GATT 通道不需要配对**（与厂商 SDK 取证一致：GATT 路径不做 bond）；
 * - 官方 App 走的是「**扫描 → 连接**」路径 ⇒ ⇒ 它能发现**未被系统配对**的设备；
 * - ⚠ 而 GoHiking 的设备枚举**只读 `adapter.bondedDevices`**
 *   （[com.gohiking.core.wearable.driver.bt.BondedDeviceLister]）
 *   ⇒ ⇒ **没被系统配对的设备，GoHiking 根本列不出来**。
 *
 * ## ⭐ 厂商的扫描判据（**照抄**，取证结论）
 *
 * 厂商 SDK 的扫描实现是 `ce/com/cenewbluesdk/scan/CEScanDev_4_Android5.java`，
 * 过滤逻辑在 `scan/K6ManufacturerInfo.java:38-49`：
 *
 * - **要求** 广播的 service UUID 列表**第 0 项** == `0000f618-0000-1000-8000-00805f9b34fb`；
 * - **且** `manufacturerSpecificData.size() == 1`；
 * - 否则判为「非本厂设备」⇒ 丢弃。
 *
 * ⚠ **厂商的「全量扫描」其实没有生效的过滤条件**（它构造 `ParcelUuid.fromString("F618-0-0-0-0")`
 * 会抛 `IllegalArgumentException` 被吞掉 ⇒ 过滤器列表为空）⇒ ⇒ **我们不要抄这个 bug**
 * ⇒ ⇒ 我们用**正确的 128 位 UUID** 做平台级过滤（见 [LuckRingScanner]）。
 *
 * ## ⭐ 设备名：**只有广播自带名**（**真机实测**）
 *
 * ⚠⚠ **真机事实**：这只戒指的**广播名 = `XMCTD_06FF`**（10 个字符）
 * ⇒ ⇒ 厂商数据里**根本没有设备名**（`[11..13]` 是 **customerId**，⚠ **不是名字**）
 * ⇒ ⇒ **设备名一律取广播自带名** ⇒ ⇒ 广播没名字 ⇒ `null`（**不编**）。
 *
 * ## ⚠⚠ 厂商数据布局（**gen-9 核实**，⚠ **取代**旧 brief 的偏移；⚠ **全部待真机核对**）
 *
 * ⚠ **本节取代**早先 brief 给的偏移（那份已被 gen-9 核实**推翻** ⇒ 别再按旧口径读）。
 *
 * 核实方式：`jadx -m simple` 反编译 **gen-9** 厂商包 ⇒ 载荷布局：
 *
 * | 字节区间 | 语义 | 本实现的落点 |
 * |---|---|---|
 * | `[0..1]` | **devId**（**4 位 hex**，**稳定**） | [devIdFrom]（⚠ **小端**读 ⇒ 待真机核对） |
 * | `[2..10]` | 9 字节，**SDK 不读** | ⚠ 疑静态 MAC / 序列号 ⇒ **不解析** |
 * | `[11..13]` | **customerId**（**3 字符**） | [customerIdFrom]（⚠ **不是名字**！） |
 * | `[14]` | 未知 | ⚠ **不解析** |
 * | `[15..16]` | devType | ⚠ **不解析**（本轮不需要） |
 *
 * ## ⚠⚠ 电量 / 充电**不在载荷里** ⇒ 在 **company-id 的 2 字节**里
 *
 * ⚠ Android 的 `manufacturerSpecificData` 的 **key** 就是 **company-id**（2 字节）⇒ ⇒
 * 厂商把两个状态**塞进了 company-id 本身**：
 *
 * - **低字节** = **电量 %**；
 * - **高字节** = **充电**（⚠ 本实现取「**非 0 即充电**」⇒ 待真机核对）。
 *
 * ⇒ ⇒ ⚠ **别从载荷取电量 / 充电**（载荷里没有）⇒ ⇒ 本实现从 **company-id** 取
 * ⇒ ⇒ [batteryPercentFrom] / [chargingFrom] 的入参是 **company-id**，**不是**载荷字节。
 *
 * ## ⚠ 名字是不是由 MAC 派生的（**只读诊断**，⚠ **待真机核对**）
 *
 * ⚠ 广播名 `XMCTD_06FF` 的尾部 `06FF` **看着像 MAC 的末 2 字节**
 * ⇒ ⇒ 若**确实**一致 ⇒ ⇒ **名字由 MAC 派生** ⇒ ⇒ **BLE 地址稳定**
 * ⇒ ⇒ ⇒ **`deviceId` 不会随连接漂**（⚠ 对「同一只戒指 = 同一条记录」这件事**很关键**）。
 *
 * ⇒ ⇒ 本对象提供 [nameDerivedFromMac]（**纯函数**）⇒ 扫描器**只打日志、不做判断**
 * ⇒ ⇒ ⚠ **待真机核对**：真机扫一次，看「名尾 == mac 尾」是否成立。
 *
 * ⚠ **真机核对清单**：devId 的**字节序**（本实现按小端）、customerId 的**字符集**
 * （本实现按可打印 ASCII）、company-id 里两个字节的**确切语义**，
 * 以及 `[2..10]` / `[14]` / `[15..16]` 到底是什么。
 */
object LuckRingScanFilter {

    /**
     * **LuckRing 的 service UUID**（广播里 service UUID 列表的**第 0 项**必须等于它）。
     *
     * ⚠ 与 [LuckRingProtocol.SERVICE_UUID] 是**同一个值**（引用它 ⇒ 全仓只有一处字面量）。
     */
    const val SERVICE_UUID: String = LuckRingProtocol.SERVICE_UUID

    /**
     * **一条扫描候选**（= 一次扫描里被判定为「本厂设备」的一台）。
     *
     * ⚠⚠ **名字只有一个来源**：广播自带名（真机 = `XMCTD_06FF`）
     * ⇒ ⇒ 厂商数据里**没有设备名**（`[11..13]` 是 **customerId**）⇒ ⇒ **没有兜底名**。
     *
     * @property address BLE 地址（**大写冒号分隔**，如 `AA:BB:CC:DD:EE:FF`）。
     * @property name **广播自带名**（⚠ 真机实测 = `XMCTD_06FF`；广播里没名字 ⇒ `null`）。
     * @property devId **厂商数据 `[0..1]`** 的 **4 位 hex**（⚠ **稳定** ⇒ 可当设备标识；
     *   ⚠ **字节序待真机核对** —— 本实现按**小端**读）。
     * @property customerId **厂商数据 `[11..13]`** 的 **3 字符**（⚠ **不是名字**！）。
     * @property companyId **company-id**（Android `manufacturerSpecificData` 的 **key**，2 字节）
     *   —— ⚠ **低字节 = 电量 %，高字节 = 充电**（见 [batteryPercentFrom] / [chargingFrom]）。
     * @property batteryPercent **电量百分比**（⚠ 来自 **company-id 低字节**；⚠ 待真机核对）。
     * @property charging **是否正在充电**（⚠ 来自 **company-id 高字节**；⚠ 待真机核对）。
     * @property rssi 信号强度（dBm；⚠ 越接近 0 越强）。
     * @property serviceUuids 广播里的 service UUID 列表（**小写规范形式**；⚠ 顺序即广播顺序）。
     * @property manufacturerDataHex 厂商数据的 hex（**小写、连续无空格**；没有 ⇒ 空串）。
     */
    data class LuckRingScanCandidate(
        val address: String,
        val name: String?,
        val devId: String?,
        val customerId: String?,
        val companyId: Int?,
        val batteryPercent: Int?,
        val charging: Boolean?,
        val rssi: Int,
        val serviceUuids: List<String>,
        val manufacturerDataHex: String,
    )

    /**
     * **这条广播是不是 LuckRing 的**（**照抄厂商判据**：`K6ManufacturerInfo.java:38-49`）。
     *
     * ## 判据（**两条都要满足**）
     *
     * 1. ⚠ **service UUID 列表的第 0 项** == [SERVICE_UUID]（**忽略大小写**）
     *    —— ⚠ **只认第 0 项**：厂商就是这么取的（不是「列表里包含」）；
     * 2. ⚠ **厂商数据条目数 == 1**（`manufacturerSpecificData.size() == 1`）。
     *
     * ## ⚠ 为什么第 1 条**只认第 0 项**
     *
     * 厂商的代码取的是 `getServiceUuids().get(0)` ⇒ ⇒ 一台设备若把 F618 放在列表的**第 1 项**
     * （前面还有别的 UUID）⇒ **厂商会判它「不是本厂设备」** ⇒ ⇒ **我们照抄**（不替厂商「修正」）
     * ⇒ ⇒ 偏差留给真机核对时统一处理。
     *
     * @param serviceUuids 广播里的 service UUID 列表（**按广播顺序**）。
     * @param manufacturerDataCount 厂商数据的**条目数**（不是字节数）。
     * @return 是本厂设备 ⇒ `true`。
     */
    fun accept(serviceUuids: List<String>, manufacturerDataCount: Int): Boolean {
        if (manufacturerDataCount != MANUFACTURER_DATA_ENTRY_COUNT) return false
        val first = serviceUuids.firstOrNull() ?: return false
        return first.equals(SERVICE_UUID, ignoreCase = true)
    }

    /**
     * **从厂商数据里取 devId**（gen-9 口径：字节 `[0..1]` = **4 位 hex**，**稳定**）。
     *
     * ⚠⚠ **字节序待真机核对**：本实现按**小端**读（`b0 | b1 << 8`）
     * ⇒ ⇒ 与本仓其它多字节整数（**一律小端**）一致 ⇒ ⇒ **真机核对后可能要改**。
     *
     * ⚠ **载荷太短 ⇒ 返回 `null`**（**不抛异常** —— 广播数据是外部输入，
     * 一条畸形广播**不许**把整个扫描打断）。
     *
     * @param manufacturerData 厂商数据的**全部**字节。
     * @return devId（**4 位大写 hex**，如 `1A2B`）；取不到 ⇒ `null`。
     */
    fun devIdFrom(manufacturerData: ByteArray): String? {
        if (manufacturerData.size < DEV_ID_LENGTH) return null
        val value = (manufacturerData[0].toInt() and 0xFF) or
            ((manufacturerData[1].toInt() and 0xFF) shl 8)
        return value.toHex4()
    }

    /**
     * **从厂商数据里取 customerId**（gen-9 口径：字节 `[11..13]` = **3 字符**）。
     *
     * ⚠⚠⚠ **它不是设备名**（旧 brief 把它误当「3 字节设备名」⇒ **已被 gen-9 核实推翻**）
     * ⇒ ⇒ **设备名只能取广播自带名**。
     *
     * ⚠ **字符集待真机核对**：本实现按**可打印 ASCII**（`0x20`..`0x7E`）读
     * ⇒ ⇒ 有非 ASCII 字节 ⇒ 返回 `null`（**不糊一个乱码上去**）。
     *
     * ⚠ **载荷太短 ⇒ 返回 `null`**（**不抛异常**）。
     *
     * @param manufacturerData 厂商数据的**全部**字节。
     * @return customerId（3 个字符）；取不到 ⇒ `null`。
     */
    fun customerIdFrom(manufacturerData: ByteArray): String? {
        if (manufacturerData.size < CUSTOMER_ID_OFFSET + CUSTOMER_ID_LENGTH) return null
        val chars = StringBuilder(CUSTOMER_ID_LENGTH)
        for (index in CUSTOMER_ID_OFFSET until CUSTOMER_ID_OFFSET + CUSTOMER_ID_LENGTH) {
            val code = manufacturerData[index].toInt() and 0xFF
            if (code < PRINTABLE_ASCII_MIN || code > PRINTABLE_ASCII_MAX) return null
            chars.append(code.toChar())
        }
        return chars.toString()
    }

    /**
     * **从 company-id 取电量百分比**（gen-9 口径：**低字节** = 电量 %）。
     *
     * ⚠⚠ **电量不在载荷里**（旧 brief 说的 `data[1]` **已被 gen-9 核实推翻**）
     * ⇒ ⇒ 入参是 **company-id**（Android `manufacturerSpecificData` 的 **key**），**不是**载荷。
     *
     * ⚠ **待真机核对**：company-id 是 2 字节 ⇒ 低字节 = 电量 %；⚠ 字节序
     * （Android 的 key 已是**标准形式**，低字节 = 广播里的**第 1 个字节**）
     * ⇒ ⇒ 真机核对前，这个值**只能当线索看，不能当电量用**。
     *
     * ⚠ **不做范围裁剪**（> 100 也照原样返回）—— 裁剪 = **编数据**（红线）。
     *
     * @param companyId company-id（2 字节；⚠ 不是载荷）。
     * @return 电量百分比（0..255 的原始字节值）。
     */
    fun batteryPercentFrom(companyId: Int): Int = companyId and 0xFF

    /**
     * **从 company-id 取充电状态**（gen-9 口径：**高字节** = 充电）。
     *
     * ⚠⚠ **充电不在载荷里**（旧 brief 说的 `data[0]` **已被 gen-9 核实推翻**）
     * ⇒ ⇒ 入参是 **company-id**（Android `manufacturerSpecificData` 的 **key**），**不是**载荷。
     *
     * ⚠ **待真机核对**：「**非 0 即充电**」是本实现的取值口径
     * （厂商是否只用 `1` 表示充电**未证实**）。
     *
     * @param companyId company-id（2 字节；⚠ 不是载荷）。
     * @return 是否正在充电。
     */
    fun chargingFrom(companyId: Int): Boolean = (companyId shr 8) and 0xFF != 0

    /**
     * **广播名尾部的 `_XXXX`**（= 最后一个 `_` 之后的 **4 位十六进制**）。
     *
     * ⚠ 真机实测广播名 = `XMCTD_06FF` ⇒ ⇒ 尾部 = `06FF`（⚠ **看着像 MAC 的末 2 字节**）。
     *
     * ⚠ **取不到 ⇒ `null`**：名字为 `null` / 没有 `_` / `_` 后不是 **4 位** / 不是十六进制。
     *
     * @param name 广播自带名（如 `XMCTD_06FF`）。
     * @return 尾部 4 位十六进制（**大写**）；取不到 ⇒ `null`。
     */
    fun advertisedNameTail(name: String?): String? {
        val text = name?.trim().orEmpty()
        if (text.isEmpty()) return null
        val separator = text.lastIndexOf(SEPARATOR)
        if (separator < 0) return null
        val tail = text.substring(separator + 1)
        if (tail.length != TAIL_HEX_LENGTH) return null
        if (!tail.all { isHexDigit(it) }) return null
        return tail.uppercase()
    }

    /**
     * **MAC 地址尾部的 4 位十六进制**（= 去掉 `:` / `-` 之后的**末 4 位**）。
     *
     * ⚠ 例：地址 `C0:49:EF:12:06:FF` ⇒ ⇒ 尾部 = `06FF`。
     *
     * ⚠ **取不到 ⇒ `null`**：地址为空 / 不足 4 位 / 不是十六进制。
     *
     * @param address BLE 地址（`AA:BB:CC:DD:EE:FF` 形式；也容忍 `AA-BB-…` 与无分隔符）。
     * @return 尾部 4 位十六进制（**大写**）；取不到 ⇒ `null`。
     */
    fun macTailHex(address: String): String? {
        val hex = address.replace(":", "").replace("-", "").trim()
        if (hex.length < TAIL_HEX_LENGTH) return null
        val tail = hex.takeLast(TAIL_HEX_LENGTH)
        if (!tail.all { isHexDigit(it) }) return null
        return tail.uppercase()
    }

    /**
     * **广播名是不是由 MAC 派生的**（**只读诊断** ⇒ 只打日志、不做任何判断）。
     *
     * ## 口径
     *
     * 广播名的 `_XXXX` 尾部与 MAC 的末 4 位**一致** ⇒ ⇒ **名字由 MAC 派生**
     * ⇒ ⇒ **BLE 地址稳定** ⇒ ⇒ **`deviceId` 不会随连接漂**
     * （⚠ 对「同一只戒指 = 同一条记录」这件事**很关键**）。
     *
     * ⚠⚠ **待真机核对**：本判据**只是假设**（真机只观察到名字 `XMCTD_06FF`，
     * 还没核对过它的尾部与 MAC 尾部的对应关系）⇒ ⇒ **只当线索，不当结论**。
     *
     * @param name 广播自带名。
     * @param address BLE 地址。
     * @return `true` = 尾部一致（**名字由 MAC 派生**）；`false` = 尾部不一致；
     *   ⚠ `null` = **无法判定**（名字没 `_XXXX` / MAC 格式不对）。
     */
    fun nameDerivedFromMac(name: String?, address: String): Boolean? {
        val nameTail = advertisedNameTail(name) ?: return null
        val macTail = macTailHex(address) ?: return null
        return nameTail == macTail
    }

    /** **devId 的字节长度**（gen-9 口径：`[0..1]` = 2 字节 = 4 位 hex）。 */
    private const val DEV_ID_LENGTH: Int = 2

    /** **customerId 的字节偏移**（gen-9 口径：`[11..13]`）。 */
    private const val CUSTOMER_ID_OFFSET: Int = 11

    /** **customerId 的字节长度**（gen-9 口径：3 字符 = 3 字节）。 */
    private const val CUSTOMER_ID_LENGTH: Int = 3

    /** **可打印 ASCII 的下界**（customerId 的字符集口径，⚠ 待真机核对）。 */
    private const val PRINTABLE_ASCII_MIN: Int = 0x20

    /** **可打印 ASCII 的上界**（customerId 的字符集口径，⚠ 待真机核对）。 */
    private const val PRINTABLE_ASCII_MAX: Int = 0x7E

    /** **厂商数据条目数**（厂商判据：`manufacturerSpecificData.size() == 1`）。 */
    private const val MANUFACTURER_DATA_ENTRY_COUNT: Int = 1

    /** **广播名里分隔「前缀」与「尾部」的字符**（真机实测 = `_`）。 */
    private const val SEPARATOR: Char = '_'

    /** **尾部 / MAC 尾部的十六进制位数**（= MAC 的末 2 字节）。 */
    private const val TAIL_HEX_LENGTH: Int = 4

    /** **是不是十六进制数字**（`0-9` / `a-f` / `A-F`）。 */
    private fun isHexDigit(char: Char): Boolean =
        char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'
}

/**
 * **一条扫描候选**的顶层别名。
 *
 * ⚠ **两种写法等价**：`LuckRingScanCandidate` 与 `LuckRingScanFilter.LuckRingScanCandidate`
 * ⇒ ⇒ 调用方按自己的习惯写，不必记住它挂在哪个对象里。
 */
typealias LuckRingScanCandidate = LuckRingScanFilter.LuckRingScanCandidate

/**
 * **LuckRing 的 BLE 扫描器**（Android `BluetoothLeScanner`）—— 发现**未被系统配对**的 LuckRing 戒指。
 *
 * ## ⭐ 本轮交付的是「能力」，**不接进产品枚举路径**
 *
 * ⚠ **本类不接进「设备枚举」**（[com.gohiking.core.wearable.driver.bt.BondedDeviceLister] /
 * [com.gohiking.core.wearable.driver.HealthDriverRegistry] / 配对页**一律不动**）
 * ⇒ ⇒ 那属 PRD 级变更（要推翻「不做 BLE 扫描」的裁定）⇒ ⇒ **本轮只交付扫描器本体
 * + 可单测的纯逻辑 + 自证日志**。
 *
 * ## ⚠⚠ 权限（**当前清单里没有 `BLUETOOTH_SCAN`**）
 *
 * - `app/src/main/AndroidManifest.xml` **只声明了 `BLUETOOTH_CONNECT`**
 *   （注释里明写「⚠ 已去掉 BLUETOOTH_SCAN：不再扫描 BLE」）；
 * - ⇒ ⇒ **Android 12+（API 31+）上扫描会被系统拒绝**；
 * - ⇒ ⇒ **新增运行时权限会改变 App 的授权流程**（属产品变更）⇒ ⇒ **本轮不擅自加**
 *   ⇒ ⇒ **实现成「权限缺失时返回空列表 + 明确日志」**（真机一眼看出是缺权限，不是没设备）。
 *
 * ## ⚠ 两层过滤（**都要**）
 *
 * 1. **平台级**：[ScanFilter] 用**正确的 128 位** [ParcelUuid]（⚠ **不抄厂商那个非法的 16 位写法**）；
 * 2. **代码级**：回调里再跑一遍 [LuckRingScanFilter.accept]
 *    （广播可能带了多个 service UUID ⇒ 第 0 项未必是 F618；厂商数据条目数也可能不是 1）。
 *
 * ## ⚠⚠ 停扫描必须可靠
 *
 * ⚠ **绝不能漏停**（漏停 ⇒ 持续耗电 + 后续 `connectGatt` 可能失败）⇒ ⇒ `stopScan` 放在 **`finally`** 里。
 *
 * ## ⚠ 设备名（**真机实测**）
 *
 * ⚠ 广播名 = **`XMCTD_06FF`**（10 字符）⇒ ⇒ **设备名只有广播名这一个来源**
 * ⇒ ⇒ 厂商数据里**没有名字**（`[11..13]` 是 **customerId**）⇒ ⇒ 广播没名字 ⇒ `null`。
 *
 * ## ⚠ 厂商数据取值口径（**gen-9 核实**，⚠ **全部待真机核对**）
 *
 * - `[0..1]` = **devId**（4 位 hex，**稳定**）⇒ ⇒ [LuckRingScanCandidate.devId]；
 * - `[11..13]` = **customerId**（3 字符）⇒ ⇒ [LuckRingScanCandidate.customerId]；
 * - ⚠⚠ **电量 / 充电不在载荷里** ⇒ 在 **company-id** 的 **低 / 高字节**
 *   ⇒ ⇒ [LuckRingScanCandidate.batteryPercent] / [LuckRingScanCandidate.charging]。
 *
 * ## ⚠ 只读诊断：名字是不是由 MAC 派生
 *
 * ⚠ 广播名尾部 `_XXXX` 与 MAC 尾部**一致** ⇒ ⇒ 名字由 MAC 派生 ⇒ ⇒ **地址稳定**
 * ⇒ ⇒ **`deviceId` 不会随连接漂**（⚠ 对「同一只戒指 = 同一条记录」**很关键**）
 * ⇒ ⇒ **只打日志**（[LuckRingScanFilter.nameDerivedFromMac]）⇒ ⇒ ⚠ **待真机核对**。
 *
 * ## ⚠ 超时
 *
 * ⚠ **一律走 [ProtocolDeadline.within]**（自有守护定时线程）⇒ **禁用**协程 `withTimeout`
 * （真机实证：全局 `DefaultExecutor` 被第三方 SDK 卡住 342.9 s ⇒ 全 App 超时一起失效）。
 * ⚠ 默认 **12 s**（对齐厂商 `CEScanDev_4_Android5` 的扫描超时）。
 *
 * @property context 应用上下文（BLE 入口）。
 * @property deadline 协议级截止时间（⚠ **不得**用协程 `withTimeout`）。
 */
internal class LuckRingScanner(
    context: Context,
    private val deadline: ProtocolDeadline = ProtocolDeadline.Default,
) {

    /** 应用上下文（**不持有 Activity** ⇒ 防泄漏）。 */
    private val appContext: Context = context.applicationContext

    /**
     * **扫一轮**（发现未被系统配对的 LuckRing 戒指）。
     *
     * ## 返回
     *
     * - **命中** ⇒ 候选列表（**按 RSSI 降序**、**同地址已去重**、保留 RSSI 最强的那条）；
     * - ⚠ **未命中 / 权限缺失 / 适配器不可用** ⇒ **空列表**（⚠ **不抛异常**）
     *   ⇒ ⇒ **每一种情况都有一条明确日志**（⚠ 空结果本身就是信息）。
     *
     * ## ⚠ 副作用
     *
     * 扫描期间**持续耗电** ⇒ ⇒ 必须在 [timeoutMs] 内结束 ⇒ ⇒ `stopScan` 在 `finally` 里（绝不能漏停）。
     *
     * @param timeoutMs 扫描时长（毫秒；默认 [DEFAULT_TIMEOUT_MS] = 12 s，对齐厂商）。
     * @return 候选列表（按 RSSI 降序）。
     */
    @SuppressLint("MissingPermission")
    suspend fun scan(timeoutMs: Long = DEFAULT_TIMEOUT_MS): List<LuckRingScanCandidate> {
        val startedNs = System.nanoTime()

        // ① 权限（⚠ Android 12+ 需要 BLUETOOTH_SCAN 运行时权限 ⇒ 缺了就直接返回空列表）
        if (!hasScanPermission()) {
            Timber.w(
                "%s 扫描未开始：缺 %s 运行时权限 ⇒ 返回空列表（⚠ 需要在清单里声明该权限才能用）",
                DIAG_TAG,
                BLUETOOTH_SCAN_PERMISSION,
            )
            return emptyList()
        }

        // ② 适配器（没有 / 没开 ⇒ 空列表 + 日志，不抛异常）
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            Timber.w("%s 扫描未开始：本机没有蓝牙适配器 ⇒ 返回空列表", DIAG_TAG)
            return emptyList()
        }
        val adapterEnabled = try {
            adapter.isEnabled
        } catch (e: SecurityException) {
            Timber.w(e, "%s 扫描未开始：读蓝牙状态被拒（权限被撤销）⇒ 返回空列表", DIAG_TAG)
            false
        }
        if (!adapterEnabled) {
            Timber.w("%s 扫描未开始：蓝牙未开启 ⇒ 返回空列表", DIAG_TAG)
            return emptyList()
        }
        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (e: SecurityException) {
            Timber.w(e, "%s 扫描未开始：取扫描器被拒（权限被撤销）⇒ 返回空列表", DIAG_TAG)
            null
        }
        if (scanner == null) {
            Timber.w("%s 扫描未开始：拿不到 BLE 扫描器 ⇒ 返回空列表", DIAG_TAG)
            return emptyList()
        }

        // ③ 扫一轮
        val found = LinkedHashMap<String, LuckRingScanCandidate>()
        val lock = Any()
        val finished = CompletableDeferred<Unit>()
        val callback = object : ScanCallback() {

            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val hit = toHit(result) ?: return
                synchronized(lock) {
                    val previous = found[hit.candidate.address]
                    if (previous == null || hit.candidate.rssi > previous.rssi) {
                        found[hit.candidate.address] = hit.candidate
                    }
                }
                logHit(hit)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                Timber.w("%s 扫描失败 errorCode=%d ⇒ 提前结束", DIAG_TAG, errorCode)
                finished.complete(Unit)
            }
        }

        val filters = listOf(
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid.fromString(LuckRingScanFilter.SERVICE_UUID))
                .build(),
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        try {
            scanner.startScan(filters, settings, callback)
            Timber.i(
                "%s 扫描开始 超时=%d ms 过滤=service:%s",
                DIAG_TAG,
                timeoutMs,
                LuckRingScanFilter.SERVICE_UUID,
            )
            // ⚠ 到点由 [ProtocolDeadline] 掐断（**不走**协程 `withTimeout`）
            deadline.within(timeoutMs, SCAN_DEADLINE_LABEL) { finished.await() }
        } catch (e: SecurityException) {
            Timber.w(e, "%s 扫描被系统拒绝（权限被撤销）⇒ 返回空列表", DIAG_TAG)
        } catch (e: IllegalStateException) {
            Timber.w(e, "%s 扫描启动失败（已有扫描在跑？）⇒ 返回空列表", DIAG_TAG)
        } finally {
            // ⚠⚠ **绝不能漏停**（漏停 ⇒ 持续耗电 + 后续 `connectGatt` 可能失败）
            stopScanQuietly(scanner, callback)
        }

        // ④ 汇总（**RSSI 降序**；同地址已去重）
        val candidates = synchronized(lock) { found.values.toList() }
            .sortedByDescending { it.rssi }
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        Timber.i("%s 扫描结束 耗时=%d ms 命中=%d", DIAG_TAG, elapsedMs, candidates.size)
        if (candidates.isEmpty()) {
            // ⚠ **空结果本身就是信息**（没广播 / 被系统过滤 / 权限缺失 ⇒ 三种都长这样）
            Timber.w(
                "%s 扫描未命中：0 个候选（⚠ 空结果本身是信息：可能没在广播 / 被平台过滤 / 权限缺失）",
                DIAG_TAG,
            )
        }
        return candidates
    }

    /**
     * **扫描权限够不够**（Android 12+ / API 31+ 需要 `BLUETOOTH_SCAN` 运行时权限）。
     *
     * ⚠ Android 11 及以下（API ≤ 30）**没有这个运行时权限**（扫描本身不需要）
     * ⇒ ⇒ 那里一律放行（⚠ 但 API 23~30 上**系统会另外要求定位权限**才能拿到扫描结果
     * ⇒ ⇒ 那种情况由 `startScan` 抛 `SecurityException` ⇒ 本类记日志并返回空列表）。
     */
    private fun hasScanPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return appContext.checkSelfPermission(BLUETOOTH_SCAN_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * **一条扫描结果 ⇒ 候选**（⚠ **不是本厂设备就丢掉** ⇒ 这就是**第二层过滤**）。
     *
     * @param result 系统回调给的一条扫描结果。
     * @return 候选；**不是本厂设备 / 数据不全** ⇒ `null`（丢弃）。
     */
    @SuppressLint("MissingPermission")
    private fun toHit(result: ScanResult?): Hit? {
        val scanResult = result ?: return null
        val record = scanResult.scanRecord ?: return null
        val serviceUuids: List<String> = record.serviceUuids
            ?.map { it.uuid.toString().lowercase() }
            ?: emptyList()
        val manufacturerData = record.manufacturerSpecificData
        val manufacturerDataCount = manufacturerData?.size() ?: 0
        // ⚠ **第二层过滤**（平台级 ScanFilter 之外 ⇒ 再判一次厂商口径）
        if (!LuckRingScanFilter.accept(serviceUuids, manufacturerDataCount)) return null
        val manufacturerBytes: ByteArray = manufacturerData?.valueAt(0) ?: ByteArray(0)
        // ⚠⚠ **company-id**（`manufacturerSpecificData` 的 **key**）= 2 字节
        //   ⇒ ⇒ **低字节 = 电量 %，高字节 = 充电**（gen-9 口径；⚠ **不在载荷里**）
        val companyId: Int? = manufacturerData?.keyAt(0)
        val address = try {
            scanResult.device.address
        } catch (e: SecurityException) {
            Timber.w(e, "%s 读设备地址被拒（权限被撤销）⇒ 丢弃这条结果", DIAG_TAG)
            null
        } ?: return null
        // ⚠ 设备名：**只有广播自带名**（真机 `XMCTD_06FF`）⇒ 厂商数据里**没有名字**
        val advertisedName = record.deviceName?.takeIf { it.isNotBlank() }
        return Hit(
            candidate = LuckRingScanCandidate(
                address = address,
                name = advertisedName,
                devId = LuckRingScanFilter.devIdFrom(manufacturerBytes),
                customerId = LuckRingScanFilter.customerIdFrom(manufacturerBytes),
                companyId = companyId,
                batteryPercent = companyId?.let { LuckRingScanFilter.batteryPercentFrom(it) },
                charging = companyId?.let { LuckRingScanFilter.chargingFrom(it) },
                rssi = scanResult.rssi,
                serviceUuids = serviceUuids,
                manufacturerDataHex = manufacturerBytes.toLowerHex(),
            ),
        )
    }

    /**
     * **打一条命中日志**（格式固定 ⇒ 真机一眼能读；⚠ 一次 `adb logcat` 全捞）。
     *
     * 格式：`扫描命中 addr=XX:XX:XX:XX:XX:XX name=... rssi=-52 svc=[...] mfg=<hex> batt=.. chg=..
     * devId=.. customerId=.. cid=0x.. 名派生=..`
     *
     * - `name` = **广播自带名**（真机 = `XMCTD_06FF`；⚠ 厂商数据里**没有名字**）；
     * - ⚠ `batt` / `chg` = **company-id 的低 / 高字节**（⚠ **不在载荷里**）；
     * - `devId` = 厂商数据 `[0..1]`（**4 位 hex，稳定**）；`customerId` = 厂商数据 `[11..13]`；
     * - ⚠ `名派生` = 广播名尾部 `_XXXX` 与 MAC 尾部**是否一致**（`是` / `否` / `未知`）
     *   ⇒ ⇒ **只读诊断**：一致 ⇒ 名字由 MAC 派生 ⇒ **地址稳定 ⇒ `deviceId` 不漂**
     *   ⇒ ⇒ ⚠ **待真机核对**（本判据**只是假设**，不当结论）。
     */
    private fun logHit(hit: Hit) {
        val candidate = hit.candidate
        Timber.i(
            "%s 扫描命中 addr=%s name=%s rssi=%d svc=[%s] mfg=%s batt=%s chg=%s " +
                "devId=%s customerId=%s cid=0x%s 名派生=%s",
            DIAG_TAG,
            candidate.address,
            candidate.name ?: UNKNOWN_NAME,
            candidate.rssi,
            candidate.serviceUuids.joinToString(", "),
            candidate.manufacturerDataHex,
            candidate.batteryPercent?.toString() ?: UNKNOWN_VALUE,
            candidate.charging?.toString() ?: UNKNOWN_VALUE,
            candidate.devId ?: UNKNOWN_NAME,
            candidate.customerId ?: UNKNOWN_NAME,
            candidate.companyId?.toHex4() ?: UNKNOWN_VALUE,
            derivationText(candidate),
        )
    }

    /**
     * **「名字是不是由 MAC 派生」的诊断文案**（**只读** ⇒ 不影响任何行为）。
     *
     * ⚠ 形如 `是(名尾=06FF mac尾=06FF)` / `否(名尾=06FF mac尾=1234)` / `未知(名尾=无 mac尾=无)`。
     */
    private fun derivationText(candidate: LuckRingScanCandidate): String {
        val nameTail = LuckRingScanFilter.advertisedNameTail(candidate.name) ?: UNKNOWN_TAIL
        val macTail = LuckRingScanFilter.macTailHex(candidate.address) ?: UNKNOWN_TAIL
        val verdict = when (LuckRingScanFilter.nameDerivedFromMac(candidate.name, candidate.address)) {
            true -> "是"
            false -> "否"
            null -> "未知"
        }
        return "$verdict(名尾=$nameTail mac尾=$macTail)"
    }

    /**
     * **停扫描**（⚠ **绝不能漏停** ⇒ 失败也不往上抛）。
     *
     * ⚠ 权限被撤销时 `stopScan` 会抛 `SecurityException` ⇒ ⇒ 兜住（**吞掉**：
     * 权限没了 ⇒ 系统自己也会把扫描停掉）。
     */
    @SuppressLint("MissingPermission")
    private fun stopScanQuietly(scanner: BluetoothLeScanner, callback: ScanCallback) {
        try {
            scanner.stopScan(callback)
        } catch (e: SecurityException) {
            Timber.w(e, "%s 停止扫描被拒（权限被撤销）", DIAG_TAG)
        }
    }

    /**
     * **一条命中**（= 候选本身；⚠ 电量 / 充电**已经在 company-id 里解析完** ⇒ 不再带原始字节）。
     *
     * @property candidate 候选（进结果列表的）。
     */
    private class Hit(
        val candidate: LuckRingScanCandidate,
    )

    companion object {

        /** **扫描时长**（毫秒）= **12 s**（对齐厂商 `CEScanDev_4_Android5` 的扫描超时）。 */
        const val DEFAULT_TIMEOUT_MS: Long = 12_000L

        /** **诊断日志的 tag**（与连接期诊断**同一个** ⇒ 一条 `adb logcat` 全捞）。 */
        const val DIAG_TAG: String = "wearable.luckring.diag"

        /** 截止时间的标签（自证日志里区分「扫描超时」）。 */
        private const val SCAN_DEADLINE_LABEL: String = "luckring-scan"

        /** 设备名取不到时的占位（**日志里可读** ⇒ 不用 `null` 字面量）。 */
        private const val UNKNOWN_NAME: String = "未知"

        /** 数值取不到时的占位（**日志里可读**）。 */
        private const val UNKNOWN_VALUE: String = "?"

        /** 名字尾部 / MAC 尾部取不到时的占位（**日志里可读**）。 */
        private const val UNKNOWN_TAIL: String = "无"
    }
}

/**
 * **Android 12+（API 31+）的扫描权限名**。
 *
 * ⚠ **写成字面量而不是 `Manifest.permission.BLUETOOTH_SCAN`** —— 后者会被**编译期内联**
 * （且在 API 31 以下不存在）⇒ ⇒ 本文件用字面量 ⇒ **API 级别判断与权限检查都能编译过**。
 */
private const val BLUETOOTH_SCAN_PERMISSION: String = "android.permission.BLUETOOTH_SCAN"

/**
 * **字节 → 小写 hex**（**连续无空格**；空数组 ⇒ 空串）。
 *
 * ⚠ 与 [LuckRingProbe] 里的 `toHexString()` 同格式，但**独立一份** ⇒
 * 免得探针那边改动时把本文件一起拖下水。
 */
private fun ByteArray.toLowerHex(): String {
    if (isEmpty()) return ""
    val out = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xFF
        out.append(HEX_DIGITS[value shr 4])
        out.append(HEX_DIGITS[value and 0x0F])
    }
    return out.toString()
}

/** 十六进制字符表（**小写**）。 */
private const val HEX_DIGITS: String = "0123456789abcdef"

/** 十六进制基数（devId / company-id 输出用）。 */
private const val HEX_RADIX: Int = 16

/**
 * **16 位值 → 4 位大写 hex**（如 `0x1A2B` ⇒ `1A2B`）。
 *
 * ⚠ 用 `Integer.toString(radix)` 而不是 `String.format` —— 后者**带 locale**（数字可能被本地化）。
 */
private fun Int.toHex4(): String =
    (this and 0xFFFF).toString(HEX_RADIX).uppercase().padStart(HEX4_LENGTH, '0')

/** **4 位十六进制的位数**（devId / company-id 的宽度）。 */
private const val HEX4_LENGTH: Int = 4
