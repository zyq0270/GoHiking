package com.gohiking.core.wearable.driver.luckring

/**
 * **LuckRing（CenewBlue / 倔蓝 K6 平台）协议常量与枚举**。
 *
 * ⚠ **纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测。
 *
 * ## 证据出处（全部为静态证据 L1）
 *
 * - GATT service UUID：`transport-evidence.md` §2.1；
 * - 帧格式 / 分包规则：`transport-evidence.md` §3.1~§3.4；
 * - 命令号（cmd）与应答码：`transport-evidence.md` §4.1、§4.2；
 * - 业务命令号（dataType）：`transport-evidence.md` §4.3；
 * - 载荷布局：`payload-evidence.md` §2~§4；睡眠语义：`sleep-evidence.md` §4、§5.3。
 *
 * ⚠ 本仓**没有真机报文**（全部是静态证据 L1）⇒ 凡标「**待真机验证**」处，
 * 都是原厂实现里**自相矛盾**或**证据不足**的地方 ⇒ **不猜、不编**。
 */
object LuckRingProtocol {

    /**
     * **本厂商驱动的 `vendorId`**（= `DataSourceId` wire 串的第二段）。
     *
     * ⚠⚠ **必须与 `driver/bt/VendorUnbindGuide.kt` 里登记的字面量 `"luckring"` 保持一致** ——
     * 那边**故意不 import** 驱动常量（否则会形成 `driver/bt → driver/luckring` 的**反向依赖**）
     * ⇒ ⇒ 两边只能靠**人工对齐** ⇒ ⇒ **改这里必须同步改那边**。
     *
     * ⚠ 本仓**只有这一份**「LuckRing 的 vendorId」⇒ 驱动层、累加器、来源 wire 串**全部引用它**
     * ⇒ ⇒ 不会字面量漂移。
     */
    const val VENDOR_ID: String = "luckring"

    /**
     * 本协议**唯一**的 GATT service。
     *
     * 依据 `transport-evidence.md` §2.1：原厂 `ce/com/cenewbluesdk/proxy/CEDevK6Proxy.java:49`
     * `public static final String UUID = "0000f618-0000-1000-8000-00805f9b34fb"`。
     *
     * ⚠ **读写 characteristic 的 UUID 原厂不写死**（运行时从该 service 下发现，
     * `bluetooth/CEBlueTooth_5.java:366-399`）⇒ 本常量**不含**特征 UUID。
     */
    const val SERVICE_UUID: String = "0000f618-0000-1000-8000-00805f9b34fb"

    /**
     * **定长子帧长度**（字节）。
     *
     * 依据 `transport-evidence.md` §3.1/§3.2：头帧与续帧**都是 20 字节**；
     * 接收端 `Analysis` 每次只消费 `bArr[0..19]` ⇒ **设备 notify 必须是 20 字节一包**（代码推论）。
     */
    const val FRAME_SIZE: Int = 20

    /**
     * **产品类型 / PID**（帧 byte1）。
     *
     * 依据 `transport-evidence.md` §3.1：原厂恒发 `1`
     * （`CEBC.PID_TYPE.PID_618=1`，`CEBC.java:255`；`new CEProtocolB(1)` @ `CEDevK6Proxy.java:73`）。
     *
     * ⚠ `CEBC.PID_TYPE` 还定义了 2~5 ⇒ **取值范围待真机验证**（`transport-evidence.md` §10 U13）。
     */
    const val DEV_TYPE: Int = 1

    /**
     * **头帧能装的载荷字节数**（帧 byte10..19，共 10 字节）。
     *
     * 依据 `transport-evidence.md` §3.1：头帧最后一格是 `payload[0..9]`。
     */
    const val HEAD_PAYLOAD_CAPACITY: Int = 10

    /**
     * **每个续帧能装的载荷字节数**（帧 byte1..19，共 19 字节）。
     *
     * 依据 `transport-evidence.md` §3.2：续帧 byte0 = 序号，byte1..19 = 载荷。
     */
    const val CONT_PAYLOAD_CAPACITY: Int = 19

    /**
     * **单条消息的最大页数**（帧 byte2 的取值上界）。
     *
     * 依据 `transport-evidence.md` §3.1：`totalPage` 是 1 字节 ⇒ 上界 255；
     * 原厂超长时**写 0xFF 截断**（`CEProtocolB.java:195-203`）⇒ 本实现**不截断**，
     * 超限直接抛异常（红线：截断 = 静默丢数据）。
     */
    const val MAX_PAGES: Int = 255
}

/**
 * **LuckRing 命令类型**（帧 byte4，**低 4 位有效**）。
 *
 * 依据 `transport-evidence.md` §4.1（定义在 `ce/com/cenewbluesdk/CEBC.java:62-66`）：
 * 1 = SEND、2 = SEND_NO_ACK、3 = REQUEST、4 = ACK。
 *
 * ⚠ **只取低 4 位**：原厂接收端 `bArr[4] & 15`（`CEProtocolB.java:70`）⇒ 高 4 位是别的标志位。
 */
enum class LuckRingCmd(val code: Int) {

    /** 下发数据（**期待设备 ACK**）。App→设备。依据 `transport-evidence.md` §4.1。 */
    SEND(1),

    /** 下发数据且**不期待应答**。App→设备。依据 `transport-evidence.md` §4.1。 */
    SEND_NO_ACK(2),

    /** 请求设备返回数据（**无载荷**）。App→设备。依据 `transport-evidence.md` §4.1、§4.4。 */
    REQUEST(3),

    /**
     * 应答 / ACK。
     *
     * 双向：设备用它 ACK App 的命令（`transport-evidence.md` §3.4），
     * App 用它 ACK 设备推完的数据（§3.5、§6.3 ①「结束传输」）。
     */
    ACK(4),
    ;

    /** wire 值（协议字节）。 */
    fun wire(): Int = code

    companion object {
        /**
         * wire 字节 → 命令类型（**低 4 位有效**）。
         *
         * @return 未知命令码返回 `null`（私有协议无版本协商 ⇒ 不崩、不抛异常）。
         */
        fun fromWire(raw: Int): LuckRingCmd? = entries.firstOrNull { it.code == (raw and 0x0F) }
    }
}

/**
 * **LuckRing 业务命令号**（帧 byte5，dataType）。
 *
 * ⚠⚠ **同一个 dataType 在两个方向的载荷语义可能完全不同** ⇒ 见各项 KDoc。
 *
 * 编号出处：`transport-evidence.md` §4.3（原厂 `ce/com/cenewbluesdk/CEBC.java:67-192`）。
 * 载荷布局出处：`payload-evidence.md` §3。
 */
enum class LuckRingDataType(val code: Int) {

    /**
     * `2` **设备信息**。方向：**设备→App**（App 用 cmd=3 请求，无载荷）。
     *
     * 载荷 6 或 7 字节：**没有 MAC**（MAC 取 BLE 地址）、**没有 SN**。
     * 依据 `payload-evidence.md` §3.1（原厂 `PROCESSDATA_TYPE_DEVINFO.java:32-48`）。
     */
    DEVICE_INFO(2),

    /**
     * `3` **电量**。方向：**设备→App**。
     *
     * 载荷：`[0]` = 百分比，`[1]` = 充电中（**仅当载荷长度 > 1 才存在**）。
     * 依据 `payload-evidence.md` §3.2（原厂 `PROCESSDATA_TYPE_BATTERY_INFO.java:36-49`）。
     */
    BATTERY(3),

    /**
     * `4` **实时运动 / 步数**。方向：App→设备 cmd=3 请求；**设备→App** 回包（3 字节头 + 20 字节/条）。
     *
     * 依据 `transport-evidence.md` §4.3、§4.4；`payload-evidence.md` §3.3。
     */
    REAL_SPORT(4),

    /**
     * `6` **睡眠数据**。方向：App→设备 cmd=3 请求（**无载荷**）；**设备→App** 回包（分段载荷）。
     *
     * 依据 `sleep-evidence.md` §2.1、§9 Step 3；载荷布局见 §2.4 与 `payload-evidence.md` §3.16。
     */
    SLEEP(6),

    /**
     * `7` **实时心率**（手动测量结果）。方向：**设备→App**（3 字节头 + 5 字节/条）。
     *
     * 依据 `transport-evidence.md` §4.3；`payload-evidence.md` §3.5。
     */
    REAL_HEART(7),

    /**
     * `8` **历史心率**。方向：**设备→App**（3 字节头 + 5 字节/条）。
     *
     * ⚠ 原厂 App **没有对应的请求命令**（`transport-evidence.md` §4.4）⇒ **触发字节未知，待真机验证**。
     */
    HISTORY_HEART(8),

    /**
     * `9` **设备同步**。方向：App→设备 cmd=3 请求（**无载荷**）；**设备→App** 回包。
     *
     * ⚠ 设备→App 的回包 = **与 MIX_INFO(110) 同构的 TLV 容器**（设备当前设置 / 状态快照）。
     * 依据 `payload-evidence.md` §3.13（原厂 `ProcessDATA_TYPE_DEV_SYNC.java:55-72`）。
     */
    DEV_SYNC(9),

    /**
     * `18` **实时血压**。⚠⚠ **双向载荷语义不同**。
     *
     * - **App→设备**：开关 / 触发包（`payload-evidence.md` §4.1 记 6 字节 `{epoch秒 LE4, 收缩压, 舒张压}`；
     *   §4.3 又写成 `{t,0,0,0,sbp,dbp}` ⇒ **两种说法自相矛盾，待真机验证**）；
     *   另据 `transport-evidence.md` §6.3 ②：**载荷首字节 = 0 表示「关闭实时测量」**；
     * - **设备→App**：3 字节头 + **6 字节/条**（epoch 秒 u32LE + 收缩压 + 舒张压，**无脉搏**）。
     *
     * 依据 `payload-evidence.md` §3.6、§4.3。
     */
    REAL_BP(18),

    /**
     * `19` **实时 ECG**。⚠⚠ **双向载荷语义不同**。
     *
     * - **App→设备**：12 字节触发包 `{epoch秒 LE4, 0×8}`；
     * - **设备→App**：3 字节头 + **12 字节/条**（时间戳 + 心率 + 收缩压 + 舒张压 + 血氧 + 4 字节保留）。
     *
     * 依据 `payload-evidence.md` §3.8、§4.3。
     */
    REAL_ECG(19),

    /**
     * `20` **实时血氧**。⚠⚠ **双向载荷语义不同**。
     *
     * - **App→设备**：5 字节触发包 `{epoch秒 LE4, 值}`；
     * - **设备→App**：3 字节头 + **5 字节/条**（epoch 秒 u32LE + **SpO2 百分比** u8）。
     *
     * 依据 `payload-evidence.md` §3.7、§4.3。
     */
    REAL_O2(20),

    /**
     * `24` **实时心率测量开关**。⚠⚠ **双向载荷语义不同**。
     *
     * - **App→设备**：1 字节开关 `{0 关 / 1 开}`；
     * - **设备→App**：**原厂没有任何接收处理器**（`payload-evidence.md` §5.2）⇒ 回包会被丢弃。
     *
     * 依据 `payload-evidence.md` §4.1、§5.2。
     */
    REAL_HR_SWITCH(24),

    /**
     * `25` **EDR / 音频蓝牙地址 + 固件自报 BLE 名**（原厂 `ProcessDATA_TYPE_BTEDR_ADDR`）。
     *
     * 方向：App→设备 `cmd=3 REQUEST`（**无载荷**）；**设备→App** 回包。
     *
     * ## ⭐ 为什么官方 App 从来没发过它（**我们自己发**）
     *
     * 原厂 `K6SendDataManager.sendK6_SEND_DATA_TYPE_BTEDR_ADDR()` 走 `push(new CEDevData(3, 25))`
     * （= `cmd=3` + `dt=25` + **空载荷**），但**全仓无调用点 ⇒ 死代码路径**；
     * ⚠ 而**接收侧解析是活的**（`ProcessDATA_TYPE_BTEDR_ADDR.a(25)`）
     * ⇒ ⇒ **我们可以自己主动发**（探针矩阵的 `P10` 步）。
     *
     * ## 载荷布局（依据原厂 `ProcessDATA_TYPE_BTEDR_ADDR.realProcess`；⚠ **待真机核对**）
     *
     * ```
     * off 0..5 : 6 字节 EDR（音频蓝牙 / A2DP）MAC —— **固件小端**
     *            （原厂 `formatBelMac` 显示时按 `:` **逆序**重排 ⇒ 显示序 = 固件字节序的逆序）
     * off 6..  : 固件自报的 BLE 名（ASCII；原厂缓冲 24 字节 ⇒ **载荷 ≤ 30 字节**）
     * ```
     *
     * ⚠ **载荷不足 6 字节 ⇒ 原厂会数组越界** ⇒ ⇒ 我们**不编数据**（解析结果一律 `null`）。
     *
     * 依据：`docs/DEV-DESIGN.md` D-143 ③（EDR MAC = **芯片烧死**的硬件地址 ⇒ 不受 BLE 私有地址随机化影响）。
     */
    EDR_BLE_INFO(25),

    /**
     * `40` **历史血氧**。方向：**设备→App**（3 字节头 + 5 字节/条）。
     *
     * ⚠ 原厂 App **没有对应的请求命令** ⇒ **触发字节未知，待真机验证**（`payload-evidence.md` §5.1）。
     */
    HISTORY_O2(40),

    /**
     * `41` **历史血压**。方向：**设备→App**（3 字节头 + 6 字节/条）。
     *
     * ⚠ 原厂 App **没有对应的请求命令** ⇒ **触发字节未知，待真机验证**（`payload-evidence.md` §5.1）。
     */
    HISTORY_BP(41),

    /**
     * `42` **历史 HRV**。方向：**设备→App**（3 字节头 + **5 字节/条**，与心率同一布局）。
     *
     * ⚠⚠ 载荷里**没有独立的 SDNN / RMSSD** ⇒ 「HRV 源」实际只给心率数值。
     * 依据 `payload-evidence.md` §3.5、§6-10。
     */
    HISTORY_HRV(42),

    /**
     * `43` **睡眠监测开关**。方向：**App→设备**（1 字节 `{0 关 / 1 开}`）；**设备→App 回包内容未知**。
     *
     * ⚠ 原厂接收侧**只把原始字节写日志、不解析任何字段**（`payload-evidence.md` §3.10）⇒ **待真机验证**。
     */
    SLEEP_MONITOR(43),

    /**
     * `45` **实时 HRV 测量**。⚠⚠ **双向载荷语义不同**。
     *
     * - **App→设备**：1 字节开关 `{0 关 / 1 开}`；
     * - **设备→App**：3 字节头 + **5 字节/条**（与心率同一布局 ⇒ **没有独立 HRV 数值**）。
     *
     * 依据 `payload-evidence.md` §3.5、§4.3。
     */
    REAL_HRV(45),

    /**
     * `46` **实时体温**。⚠⚠ **双向载荷语义不同**。
     *
     * - **App→设备**：1 字节开关 `{0 关 / 1 开}`；
     * - **设备→App**：3 字节头 + **8 字节/条**（epoch 秒 + ℃×10 的 u16LE + 2 字节保留）。
     *
     * 依据 `payload-evidence.md` §3.9、§4.3。
     */
    REAL_TEMP(46),

    /**
     * `47` **历史体温**。方向：**设备→App**（3 字节头 + 8 字节/条）。
     *
     * ⚠ 原厂 App **没有对应的请求命令** ⇒ **触发字节未知，待真机验证**（`payload-evidence.md` §5.1）。
     */
    HISTORY_TEMP(47),

    /**
     * `70` **配对开始**（载荷 2 字节）。方向：**App→设备**。
     *
     * ⚠ 原厂 `sendPairStart` **全仓无调用点 = 死代码**（`transport-evidence.md` §4.3、§8.3）。
     */
    PAIR_START(70),

    /**
     * `73` **历史 GPS**。方向：**设备→App**（3 字节头 + 14 字节/条）。
     *
     * ⚠ 原厂处理器 `@Deprecated` 且 **App 无 cmd=3 请求命令** ⇒ **待真机验证**（`payload-evidence.md` §3.17）。
     */
    HISTORY_GPS(73),

    /**
     * `104` **时间同步**。方向：**App→设备**（cmd=1，9 字节载荷）；**设备→App** 回读同结构。
     *
     * 载荷 = epoch 秒 u32LE + **时区偏移秒**（i32LE，可为负）+ 格式位。
     * 依据 `transport-evidence.md` §7；`payload-evidence.md` §3.15。
     */
    TIME(104),

    /**
     * `109` **实时测量总开关**。方向：**App→设备**（1 字节 `{0 关 / 1 开}`）。
     *
     * ⚠ 原厂**没有任何接收处理器** ⇒ 设备若回 109 会被丢弃（`payload-evidence.md` §3.11、§5.2）；
     * ⚠ 语义「实时测量总开关」是**由变量名推断**、未证实（`transport-evidence.md` §10 U11）。
     */
    SET_DATA_SWITCH(109),

    /**
     * `110` **混合信息（MIX_INFO）批量下发**。方向：**App→设备**（TLV 容器）。
     *
     * ⚠ **双向同构**：设备→App 的 `9 DEV_SYNC` 回包也是这个容器 ⇒ **解析器共用**。
     * 依据 `payload-evidence.md` §2、§3.13。
     */
    MIX_INFO(110),

    /**
     * `120` **配对完成**（载荷 2 字节 `{b2, 0}`）。方向：**App→设备**；**设备→App** 回包（内容未解析）。
     *
     * `b2 = 1` ⇒ 首次配对完成；`b2 = 0` ⇒ 常规同步（`payload-evidence.md` §3.14）。
     */
    PAIR_FINISH(120),

    /**
     * `144` **运动数据**（免 ACK 的全量帧）。方向：**设备→App**。
     *
     * 收到后原厂**不回复 ACK**（`transport-evidence.md` §3.4）。
     */
    MOTION_DATA(144),

    /**
     * `163` **计步器同步**。方向：App→设备 cmd=3 请求（**无载荷**）/ 8 字节清除包；**设备→App** 回包。
     *
     * 依据 `payload-evidence.md` §3.12；`transport-evidence.md` §4.4。
     */
    PEDOMETER(163),
    ;

    /** wire 值（协议字节）。 */
    fun wire(): Int = code

    companion object {
        /** wire 字节 → dataType；未知返回 `null`（不崩、不抛异常）。 */
        fun fromWire(raw: Int): LuckRingDataType? = entries.firstOrNull { it.code == (raw and 0xFF) }
    }
}

/**
 * **ACK 载荷里的应答码**（ACK 帧的载荷第 1 字节）。
 *
 * 依据 `transport-evidence.md` §3.5、§4.2（原厂 `CEProtocolB.java:140-152`）。
 */
object LuckRingAck {

    /** 成功。 */
    const val SUCCESS: Int = 1

    /** 错误（命令 / 参数不对）。 */
    const val WRONG: Int = 2

    /**
     * CRC16 不符。
     *
     * ⚠⚠ **主数据通道实际上没有 CRC**（`figureCrc16()` 是返回 0 的桩，`entity/CEDevData.java:37-39`）
     * ⇒ ⇒ 原厂 App 回的 ACK **恒为 [SUCCESS]**（`transport-evidence.md` §3.6）。
     */
    const val CRC16_WRONG: Int = 3

    /** 溢出 / 超限。 */
    const val OVER: Int = 4
}
