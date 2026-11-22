# 可穿戴健康设备接入层 · 开发设计（GoHiking）

| 项目 | 内容 |
| --- | --- |
| 文档名称 | 可穿戴健康设备接入层开发设计 |
| 文档版本 | v2.18 |
| 文档状态 | **实施中**（通用层 + JRing 驱动 + 连接维持 + **厂商无关 BLE 传输层** + **标准 HRS 驱动** + **已配对设备元数据层** + **探测认领** + **华为协议编解码层 / RFCOMM 传输层 / HiChain3 握手流程 / 驱动与会话**已落地；**截至 v2.14 尚未做真机复测**，验收按 §16 逐项过）。v2.0 已按架构评审裁剪（删掉约两层推测性抽象、把 v1 范围收缩到「领域模型 + 标准 BLE 驱动」、补齐「第二个品牌（标准 BLE 手表）」会立刻撞到的差异），v2.1 并入界面设计，v2.7 补「厂商驱动注册表」，v2.8 补「通用 BLE 层与厂商驱动的边界」，v2.9 补「标准 BLE 服务驱动的口径」，v2.10 补「已配对设备元数据层」，v2.11 补「探测认领 + 删除 BLE 扫描」，v2.12 补「华为专有协议的帧格式 / TLV / 加密容器口径」，v2.13 补「华为专有协议的鉴权流程口径」（D2a：HiChain3 握手流程 + KDF 链，**只做协议层，不接传输层**），**v2.14 补「华为驱动的已知与未知边界」**（D2b：驱动 + 会话 + DI 接线，**链路已通、业务命令语义待确认**），**v2.16 补「LuckRing 智能戒指（CenewBlue K6）」**（**第二可穿戴来源** / 第二个厂商驱动 `luckring`：**与 JRing 两套协议并存**、复用通用 BLE 层、**设备固件分期睡眠**（含 REM）+ **事件驱动的精确区间落库** + **区间仲裁**；实现层决策登记见 DEV §9.3 **D-140 / D-141**），**v2.17 补「BLE 扫描作为设备发现来源」与「睡眠阶段的产得出判据」**（**扫描只由用户手势触发** / 12 s 上限 / **只收广播零 GATT** / **扫描与连接互斥** / 元数据来源 = 已配对列表 ∪ 扫描缓存 / **失败原因优先级订正** / **血压纳入指标体系**（第 16 项）/ **睡眠阶段图例恒列四档**、**当前来源产不出的那档置灰标「（不可得）」**、判据 = **来源可产阶段集合** + **数据优先** ⇒ 实现层决策登记见 DEV §9.3 **D-142 ~ D-146**）。⚠️ 实测中那枚 JRing 戒指的「只有插着充电线才开 BLE」经所有者 2026-11-16 判定为**该枚设备的个体硬件故障** —— 本文与全部设计**按正常可穿戴硬件**（戴着、不充电、可连续工作）设计，不把它当作品类约束。 |
| 最后更新 | 2026-11-21 |
| 上游需求基线 | [docs/PRD.md](./PRD.md) **v1.74** |
| 工程基线 | [docs/DEV-DESIGN.md](./DEV-DESIGN.md) **v1.55** |
| 配套文档 | [docs/BLE-RING-INTEGRATION.md](./BLE-RING-INTEGRATION.md) —— JRing 协议还原实测档案（**本层的一个驱动实现**） |
| 决策登记 | 本文拥有 **DEV-DESIGN §9.3 的 D-75 ~ D-79**；BLE-RING-INTEGRATION 从 **D-80** 起 |
| 文档用途 | **实现规格**。实施时必须把结论回填 `DEV-DESIGN.md`（§2.1 模块图 / §2.2 接口表 / §9.3）与 `PRD.md`（§4.6 / §5 / §9.5 / §10 / §13），然后本文归档到 `docs/archive/`。**两份口径不允许并存。** |

---

## 1. 定位与范围

### 1.1 要解决的问题

让 GoHiking 能接入**用户自己带的**健康硬件（戒指、手环、手表），把生理指标带进登山记录。

但这类硬件的现实（全部来自 JRing 实测，协议已还原到 L3）：

| 现实 | 对设计的要求 |
| --- | --- |
| **每家协议都不同**（私有帧 / 标准 BLE 服务 / 文件导出） | 厂商无关的领域模型 + 可插拔驱动 |
| **能力由设备自己声明**，且各家的「声明方式」不同（位图 / 服务清单 / 文件字段） | 能力来源要可插拔，且**只映射健康数据** |
| **设备时钟可能偏差巨大**（实测 ≈16.8 天） | 时间同步是接入的强制步骤，且要**复读确认** |
| **设备可能只在特定状态下在线**（未开机 / 未佩戴 / 故障） | 连接前置条件必须可解释 |
| **有些指标要"开测量"才有**（心率/血氧/ECG） | 能力描述里要带「需测量窗口」 |
| **有的设备根本没有时钟**（标准 BLE HRS 不带时间戳） | 采样时间模型要容忍「无设备时间」 |
| **要账号/密钥/绑定**（厂商 SDK 普遍如此） | 鉴权是驱动内部的事，通用层不管 |

### 1.2 明确不做

- 不做通用健康平台、不聚合多品牌云账号
- 不做表盘/通知/消息推送/OTA/门禁卡 —— 能力位图里这类位**直接不映射**
- 不做逆向第三方 App 作为产品前提
- **不做「导入厂商导出文件」这条路**（所有者 2026-11-16 裁定）⇒ 接入**只有直连一条路**

---

## 2. 实测教训（设计依据）

| # | 教训 | 出处 |
| --- | --- | --- |
| 1 | 设备时钟偏差可达 **16.8 天**；不自行同步则历史数据时间戳整体偏，**数值看着合理所以看不出来** | JRing 实测 |
| 2 | ⚠️ **实测那枚 JRing 戒指「只有插着充电线才开 BLE」**（拔线 20 s 内失联且完全不广播，即使电池读数 100%、佩戴中）—— 经所有者 2026-11-16 判定为**该枚设备的个体硬件故障**，**不作为协议结论、也不作为品类通例**；本设计按**正常可穿戴硬件**（戴着、不充电、可连续工作与测量）设计 | JRing 实测 + 所有者裁定 |
| 3 | 厂商私有帧会**原样回显写命令作 ACK**，ACK 与业务数据同首字节 ⇒ 需按「与上次写内容相同」来区分 | JRing 实测 |
| 4 | 心率/血氧/ECG 必须**先开测量**才有数据，且**没有就绪信号**，要等首帧 | JRing 实测 |
| 5 | 能力自描述里**混着大量非健康功能**（表盘/通知/门禁卡/隐藏开关） | JRing 96 位位图 |
| 6 | **「设备没上报」与「值是 0」必须可区分**（SDK 里写死 0 的字段实际是设备没报） | JRing 实测 |
| 7 | 私有协议**无版本协商**，固件升级可能改帧格式 | JRing 实测 |
| 8 | API ≤30 上 BLE 扫描需要**精确定位**权限；只有「大致位置」⇒ 扫不到任何设备且**无提示** | 平台行为 |
| 9 | **单主机绑定**：设备绑在别的手机上就连不上 | JRing 实测 |
| 10 | 该固件的**充电标志位恒为 1**（厂商缺陷，官方 App 因此永远显示「充电中」） | JRing 实测 + SDK 语义 |

---

## 3. 领域模型

> 放在 `core:wearable/domain`，**不放 `core:model`**（健康类型只有一个消费者，多建一个包反而制造两份口径）。
> 遵循仓库约定：**枚举即协议**（`wire()` / `fromWire()` / `UNKNOWN` 兜底）、可选字段带默认值、纯 Kotlin 无 Android 依赖。

### 3.1 能力（v1 只留真正有消费者的）

```kotlin
/**
 * 健康数据能力。**只表达健康数据**，不表达手表功能（表盘/通知/门禁卡等位不映射进来）。
 * 枚举即协议：持久化/导出用 wire()，解析用 fromWire()，未知值降级为 UNKNOWN。
 */
enum class HealthCapability {
    HEART_RATE,
    SPO2,
    BATTERY,
    DEVICE_INFO,
    UNKNOWN,                       // 未知/未来能力：按 UNKNOWN 降级，不崩
    ;
    fun wire(): String = name
    companion object {
        fun fromWire(raw: String?): HealthCapability =
            entries.firstOrNull { it.name == raw } ?: UNKNOWN
    }
}
```

> **候选扩展**（等有真实消费者再加进枚举）：`BLOOD_PRESSURE` `TEMPERATURE` `ECG` `SLEEP` `STEPS` `DISTANCE` `CALORIES` `CHARGING_STATE` `SIGNAL_RSSI`。
> ⚠️ **`STEPS` / `DISTANCE` / `CALORIES` 不进 v1 枚举** —— 这三项已有权威来源（`TripStats` / `TripEntity`），
> 引入第二个来源就是 D-37「一个指标、一个公式、一个口径」被打破（见 §11）。

### 3.2 能力规格（只两件事）

```kotlin
/** 数据形态。 */
enum class Delivery { STREAM, SNAPSHOT }

/**
 * 能力的采集规格（只有两个字段；单位放 UI 层，见 §9）。
 * 测量窗口秒数是**驱动元数据**，不进领域模型。
 */
data class HealthCapabilitySpec(
    val capability: HealthCapability,
    val delivery: Delivery,
    /** 是否需要先「开测量」再等首帧（如心率/血氧/ECG）。 */
    val requiresMeasurementWindow: Boolean = false,
)
```

### 3.3 样本

```kotlin
/** 一条指标样本。 */
data class HealthSample(
    val capability: HealthCapability,
    /** ⭐ 可空：null = 设备未上报（≠ 值是 0）。 */
    val value: Double?,
    /** 设备侧时间；**设备无时钟时为 null**，此时只能用 receivedAtMs。 */
    val measuredAtMs: Long?,
    /** 手机侧接收时间 —— 新鲜度判定一律用它（不受设备时钟偏差影响）。 */
    val receivedAtMs: Long,
    /** 来源：设备实时 / 设备快照。 */
    val origin: SampleOrigin,
)

enum class SampleOrigin { DEVICE_STREAM, DEVICE_SNAPSHOT }

/** 一条**落到行程上**的健康采样点（写库形态）。 */
data class HealthPoint(
    val tripId: String,
    val capability: HealthCapability,
    val timestamp: Long,     // 设备时间轴（已同步）
    val value: Double,      // 非空：未上报的样本不进库（见 §8.3）
)

/** 一项指标的汇总（详情页消费；由查询聚合得出，**不落 `TripEntity`**）。 */
data class MetricSummary(
    val average: Double,
    val max: Double,
    val min: Double,
    val count: Int,
)

/** 某次行程的健康数据汇总（记录详情页「健康数据」区块的数据源）。 */
data class HealthSummary(
    val deviceName: String?,        // 数据来源设备（可空：设备已解绑/改名）
    val heartRate: MetricSummary?,  // 无该能力 ⇒ null（**不是**「—」）
    val spo2: MetricSummary?,
    val series: List<HealthPoint>,  // 画曲线用；可为空（样本太少则不画曲线）
)
```

### 3.4 设备

```kotlin
/** 一台已配对的设备。 */
data class HealthDevice(
    /** ⭐ 本地生成的稳定 UUID。**不用 MAC**（Android 10+ 会随机化地址，且 MAC 属设备标识不得导出）。 */
    val deviceId: String,
    val vendorId: String,          // "jring" / "generic"…
    val modelName: String,          // 设备自述型号，如 "Smart_Ring_01_18"
    /** 设备身份信息（MAC/序列号）。**仅本地留存，永不导出**（PRD §9.5）。 */
    val identity: DeviceIdentity?,
    val firmwareVersion: Int?,
    val capabilities: Set<HealthCapability>,
    val connection: DeviceConnectionState,
)

data class DeviceIdentity(
    val address: String?,           // 设备自述 MAC（可能随机）
    val serial: String?,
    val vendorCode: String?,
    val productCode: String?,
)
```

### 3.5 连接状态

```kotlin
enum class DeviceConnectionState {
    IDLE,
    DISCOVERING,
    CONNECTING,
    SYNCING_CLOCK,      // ⭐ 已连上，正在同步/校验设备时钟
    READY,
    RECONNECTING,
    UNAVAILABLE,        // 不可用（原因见 GhError）
}
```

> **`SYNCING_CLOCK` 是独立状态**：「连上了但时钟没同步」与「完全没连上」是两种故障，
> 前者会**静默产出错误数据**（教训 1）。UI 的可用性判定必须包含它。

### 3.6 不可用原因（进 `GhError`，不新建类型）

> 仓库约定（DEV §1.6）：**core 层不放面向用户的文案**，错误走 `GhResult` / `GhError` → `ErrorTextMapper` → `strings_error.xml`。

```kotlin
// core/common 的 GhError 增加：
GhError.DeviceUnavailable(val reason: DeviceReason)

/** 设备不可用的原因（枚举，文案在 UI 层映射）。 */
enum class DeviceReason {
    PERMISSION_MISSING,       // 运行时权限未授予
    ADAPTER_OFF,              // 蓝牙关闭
    NOT_DISCOVERABLE,         // 扫不到（可能在充电/不在佩戴/已被占用）
    NOT_PAIRED,               // 未配对/未绑定
    NOT_BOUND_TO_THIS_PHONE,  // 绑定在别的手机上（单主机绑定）
    HOST_OCCUPIED,            // 被其它 App 占用
    DEVICE_NOT_POWERED,       // 设备当前没有工作（未开机 / 故障）
    UNSUPPORTED,              // 协议/固件版本不受支持
    UNKNOWN,
}
```

---

## 4. 模块与依赖

```
feature/recording   feature/settings
        │                 │
        ▼                 ▼
core:wearable  ────────────────────────────────┐
  ├─ domain/     能力模型、状态机、纯策略        │
  ├─ driver/     驱动实现                       │
  │   ├─ standard/   标准 BLE 服务（HRS/电池/设备信息）│
  │   └─ jring/      JRing 私有协议（本次逆向成果）    │
  ├─ session/    连接生命周期、保活、时间同步      │
  └─ di/         Hilt 绑定                       │
        │                                          │
        ▼                                          │
core:data  ─────────────────────────────────────────┘
  （唯一做跨模块编排的实现层；DEV §2.1 / D-59）
        │
        ▼
core:common（GhResult / GhError / Formatters）
```

| 规则 | 说明 |
| --- | --- |
| `core:wearable` **不得依赖 `core:location`** | `core:location` 带 `amap.combined` + `play.services.location`（D-15/D-17 重复类地雷） |
| `core:data → core:wearable` | 编排边：记录会话消费设备数据。**这条边必须画在依赖图里**（v1.0 漏了，导致设计不可实现） |
| `core:wearable` **不依赖 `core:database`**（领域与驱动保持纯 Android/纯逻辑）；健康样本的**落库由 `core:data` 编排**（DEV §2.1 / D-59：只有 `core:data` 的 Impl 做跨模块编排），`core:data → core:wearable`、`core:data → core:database` | 健康样本落 `health_sample` 表（见 §8） |
| `core:wearable` **不依赖 `core:model`** | 健康类型只有一个消费者，放本模块 `domain/` |
| 依赖方向 | `feature → core:data / core:wearable`；`core:wearable → core:common` |

### 4.1 落位清单

| 变更 | 内容 |
| --- | --- |
| `settings.gradle.kts` | 新增 `include(":core:wearable")`（`:core:*` 组内按字母序，排在 `:core:resources` 之后） |
| `core/wearable/build.gradle.kts` | 以 `core/elevation/build.gradle.kts` 为模板；依赖 `core:common` + coroutines + hilt + ksp + timber + junit4 + coroutines-test；**不引 amap / play-services / core:database / core:location** |
| `core/wearable/di/` | Hilt 绑定（参考 `core/elevation/di/ElevationModule.kt`）：**abstract class** 形态 —— 各厂商驱动用 **`@Binds @IntoSet`** 进集合，**厂商驱动注册表**（`HealthDriverRegistry`）由 `@Provides` 收集集合而成 |
| `core/wearable/driver/HealthDriverRegistry.kt` | **厂商驱动注册表**（DEV §9.3 D-88 / **D-92**）：持有全部 `HealthDriver`，对外 `vendorIds` / `driverFor(vendorId)` / `discover()` / `connect()`。**发现 = 只读系统 bond 列表**（不连接）；**连接 = 探测认领**（`vendorId` 是认领的**结果**）⇒ 新增品牌只加一个实现类 + 一条 `@Binds @IntoSet`，编排层（`:core:data`）一行不用改。**口径见 §5.1** |
| `core/wearable/driver/ble/` | **厂商无关 BLE 层**（DEV §9.3 D-89）：把 BLE 的**机械活**（GATT 连接 / 服务发现 / 特征定位 / 读写 / 订阅 / 写 CCC / 断链事件 / 关闭）上提成通用层。**接口与纯数据类零 Android 依赖 ⇒ 可 JVM 单测**；真机实现另立 `AndroidBleGattClient`。**协议字节仍留在厂商私有包**（见 §5.2「通用 BLE 层与厂商驱动的边界」） |
| `core/wearable/driver/standard/` | **标准 BLE 服务驱动**（DEV §9.3 D-90）：第一个**标准服务**驱动 —— **心率服务 HRS**（`0x180D` / `0x2A37`，`vendorId = "standard-hrs"`）。`HrsMeasurementParser`（纯 Kotlin 解析）+ `StandardHrsDriver` + `HrsSession` + `StandardHrsDiscovery`（认领提示 / 原因映射）。**口径见 §5.3**（无设备时钟 / 无电量 / 不需要开测量窗口） |
| `core/wearable/driver/bt/` | **已配对设备元数据层**（DEV §9.3 D-91，**vendor 无关**）：`BondedDeviceMeta`（纯数据：地址 / 名字 / 设备类型）/ `BondedDeviceMapper`（纯映射：系统类型 → `BondedDeviceKind`）/ `BondedDeviceLister`（读 bond 列表，**只读元数据、不连接**）/ `BondedDeviceSource`（接口，供注册表依赖）/ `BondedListing`（纯数据）。**口径见 §5.4**（发现 = 只读元数据；认领 = 连接的结果） |
| `core/wearable/driver/ble/ConnectTimeouts.kt` | **连接超时的唯一口径**（DEV §9.3 D-91）：GATT / RFCOMM 各 **8 s**（真实连接 1~3 s ⇒ 留足余量）。⚠ **不要把超时散落到各驱动里**（= N 份各自漂移的 magic number） |
| `core/wearable/driver/ble/BleGattCatalogProbe.kt` | **GATT 服务目录探测**（DEV §9.3 D-91）：连一次、取目录、**立刻断开**；**复用** `AndroidBleGattClient` 不重复写 GATT 逻辑。⚠ **绝不能挂在列表渲染 / `discover()` 路径上**（每次探测 = 一次真实 GATT 连接，1~8 s） |
| `core/wearable/driver/rfcomm/` | **经典蓝牙（RFCOMM / SPP）传输层**（DEV §9.3 D-93，与 `driver/ble/` **平级**）：`RfcommTransport`（接口：`connect(timeoutMs)` / `write(bytes)` / `incoming(): Flow<ByteArray>` / `close()`）+ `AndroidRfcommTransport`（`createRfcommSocketToServiceRecord` → `BluetoothSocket`；服务 UUID `82ff3820-8411-400c-b85a-55bdb32cf060`）。**口径见 §5.5** |
| `core/wearable/driver/huawei/` | **华为专有协议编解码层**（DEV §9.3 D-93，**厂商私有包**）：`HuaweiFrameCodec`（5A 帧 / CRC16 / 字节流拆帧 / 分片重组）+ `HuaweiTlv`（tag + VarInt + value）+ `HuaweiCrypto`（SHA-256 / HMAC / HKDF / AES-GCM）+ `HuaweiJson`（最小有序 JSON）+ `HuaweiChannel`（通道接口）+ `HuaweiLinkParams` / `HuaweiPinCode` / `HuaweiHiChain` / `HuaweiSessionKeys` / `HuaweiCryptoChannel` / `HuaweiHandshake`（握手流程）。**口径见 §5.5 ~ §5.7** |
| `core/wearable/driver/huawei/HuaweiHealthDriver.kt` + `HuaweiSession.kt` | **华为驱动与会话**（DEV §9.3 D-95）：`HuaweiHealthDriver`（`vendorId = "huawei-watch"`、`transport = RFCOMM`、`claimHint` 名字含 `watch`/`gt`/`band` ⇒ 100）+ `HuaweiSession`（`DeviceSession` 实现）+ `HuaweiRfcommChannel`（字节流 ⇄ 整帧）。**口径见 §5.7「已知与未知边界」** |
| `core/wearable/driver/luckring/` | **LuckRing 智能戒指驱动**（CenewBlue K6，**第二可穿戴来源**，DEV §9.3 **D-140**）：**厂商私有包** —— 协议常量与枚举（`LuckRingProtocol` / `LuckRingCmd` / `LuckRingDataType` / `LuckRingAck`）/ 字节工具（`LuckRingBytes`）/ 组帧拆帧与重组（`LuckRingFrameCodec` / `LuckRingReassembler`）/ 睡眠载荷与映射（`LuckRingSleep*`）/ 测量与时间同步解析（`LuckRingMeasurements` / `LuckRingTimeSync`）/ MIX_INFO（`LuckRingMixInfo`）/ GATT 发现（`LuckRingGattDiscovery`）/ 链路（`LuckRingLink`）/ 会话（`LuckRingHealthSession`）/ 驱动（`LuckRingHealthDriver`）/ 探针（`LuckRingProbe`）。⚠ **传输层复用 §5.2 的通用 BLE 层、不新增 GATT 客户端**；**协议字节只在本包内**。**口径见 §5.8** |
| `core/wearable/sleepflow/SleepNightSink.kt` | ⚠ **`SleepNightSink` 从 `driver/huawei/sleepflow/` 搬到中立包**（DEV §9.3 **D-141**）：它是**跨厂商契约**（`core:wearable` → `core:data` 的**唯一**通道）⇒ LuckRing 去 import 华为包会造出假的「**厂商 → 厂商**」依赖边 ⇒ 破坏「**新增厂商不牵动别的厂商包**」的纪律。**接口体与成员逐字未改**（只多一句「本接口与厂商无关，任何睡眠来源驱动都可实现」） |
| `app/src/main/AndroidManifest.xml` | **所有 BLE 相关声明都放这里**：`BLUETOOTH_CONNECT` / legacy `BLUETOOTH`+`BLUETOOTH_ADMIN`(`maxSdkVersion=30`) / `<uses-feature android.hardware.bluetooth_le required="false"/>`。⚠ **v2.11 删掉了 `BLUETOOTH_SCAN`**（不再扫描 BLE ⇒ 不需要「附近设备」里的扫描权限；Android ≤ 11 读 bond 列表也**不需要运行时权限**）。**`core:wearable` 不建自己的清单**（保持 `core:data` 是唯一有模块清单的模块） |
| `core/resources` | 新增 `wear_*` 文案键（**三段式** `wear_device_pair` / `wear_status_syncing_clock`），进**现有的** `values/strings.xml` + `values-zh-rCN/strings.xml` 两份（`checkStringKeys` 门禁强制键集合一致） |
| `feature/recording` | 记录页「设备指标」卡（**不新建 feature 模块**，避免模块膨胀） |
| `feature/settings` | 「健康设备」管理页（配对/解绑/能力明细） |

---

## 5. 驱动 SPI（扩展点）

> 保持最小：**新增一个品牌 = 新增一个实现类**。协议字节布局是**驱动私有类**，不做通用编解码 SPI
> （私有协议各家差异极大，提前抽象只会得到一个谁都不合适的中间层；标准 BLE 驱动则根本不需要编解码器）。

```kotlin
/** 厂商驱动。 */
interface HealthDriver {
    val vendorId: String

    /**
     * 认领提示：**只读元数据，不连接**。返回 > 0 = 「更可能是我」；0 = 没意见。
     * ⚠ **只用于排序，绝不作为过滤**（名字缺失 / 改名 ⇒ 仍要能认领）。
     */
    fun claimHint(meta: BondedDeviceMeta): Int = 0

    /** 本驱动连设备走哪条传输层（GATT / RFCOMM）。 */
    val transport: DeviceTransport

    /** 建立会话。实现必须自己完成：连接 → 服务/能力发现 → **时间同步与校验** → 能力复核。 */
    suspend fun connect(device: HealthDevice): DeviceSession
}

data class DeviceDiscoveryResult(
    val devices: List<HealthDevice>,
    val failure: GhError.DeviceUnavailable?,   // 没有已配对设备时给出原因，不抛异常
)

/** 一次会话。 */
interface DeviceSession : AutoCloseable {
    val device: HealthDevice

    /** 认领本会话的驱动（**非空** = 已认领；候选设备的 `vendorId` 才是可空的）。 */
    val vendorId: String

    /** 实时流 + 快照都走这一个流（快照 = 只出一条的一次性样本）。 */
    fun samples(): Flow<HealthSample>

    /** 主动开启某能力的测量（需要测量窗口的能力在开流前调用）。 */
    suspend fun startMeasurement(capability: HealthCapability): Boolean

    /** 测量窗口有限时的续开间隔（毫秒）；null = 无窗口概念（标准 BLE 服务自己持续推）。 */
    val measurementRenewalMs: Long?

    /** 断链信号（一次性；主动 close 不触发）。重连是上层的事，驱动保持无状态。 */
    val linkLost: Flow<Unit>
}
```

> 两个新成员的理由见 §6.2：**窗口是协议事实**（JRing 180 s）⇒ 间隔由驱动给，编排层不写死协议数字；**断链只报不断** ⇒ 重连（退避、状态机、重新同步时钟）统一在 `:core:data` 编排，避免驱动与编排层各重连一次。

> v1 **不做**：`HealthRecord`（睡眠/分段历史 = 独立域，见 §12 M7）、通用 `FrameCodec` SPI、`IntegrationPath` 枚举、
> `CapabilityDescriptor` 单元数据。

### 5.1 厂商驱动注册表（多品牌接入的实现层）

> 决策全文见 `docs/DEV-DESIGN.md` **D-88**（注册表）/ **D-92**（探测认领）。**SPI 本身不变** —— 变的是「**谁持有驱动**」与「**怎么找到该由谁连**」。

```kotlin
/** 厂商驱动注册表：持有全部驱动，发现走系统元数据、连接走探测认领。 */
class HealthDriverRegistry(
    private val drivers: List<HealthDriver>,
    private val lister: BondedDeviceSource,
) {

    /** 已注册的厂商标识。 */
    val vendorIds: Set<String>

    /** 按厂商标识找驱动（**已认领设备的直连快路径**用）；没有该厂商的驱动时返回 null。 */
    fun driverFor(vendorId: String): HealthDriver?

    /** **发现**：系统已配对设备（毫秒级；`device.vendorId` = null = 未认领）。 */
    suspend fun discover(): DeviceDiscoveryResult

    /** **连接**：已认领 ⇒ 按 `vendorId` 直连快路径；未认领 ⇒ **探测认领**。 */
    suspend fun connect(device: HealthDevice): DeviceSession
}
```

**编排层（`:core:data`）持有的是注册表，不是某一个驱动**：

- **发现**：`registry.discover()` —— **只读系统 bond 列表的元数据**（不连接）；
- **连接**：`registry.connect(device)` —— **探测认领**（`vendorId` 是认领的**结果**、不是连接的**输入**）。

**探测认领规则（行为契约，原样写在注册表 KDoc 里）**：

1. 读该地址的**元数据**（读不到 ⇒ `NOT_PAIRED`）；
2. **剪枝**：按设备类型砍掉不可能的传输层组
   （`LE_ONLY` ⇒ 砍掉 RFCOMM 组；`CLASSIC_ONLY` ⇒ 砍掉 GATT 组；`DUAL` / `UNKNOWN` ⇒ 两组都留）；
3. **排序**：**显式** `(claimHint desc, vendorId asc)` ⇒ **不依赖 Dagger `@IntoSet` 的注入顺序**
   （集合顺序不是契约，而这里顺序**语义承重**）；
4. **按传输层分组**逐组逐个试：
   - 驱动抛 `UNSUPPORTED`（**「不是我的设备」**）⇒ **继续试下一个**；
   - 驱动抛**全局阻塞**（权限缺失 / 蓝牙关闭 / 未配对）⇒ **立刻中止整个探测**，原样上报；
   - 驱动抛**传输层失败**（如设备没在工作）⇒ **中止本组**（同组再试只会再吃一次同样的超时）；
5. 认领成功 ⇒ **强制**把会话的 `device.vendorId` 写成认领它的驱动；
6. 全部试完：有人认领过但都不是它 ⇒ `NO_SUPPORTED_DRIVER`；否则上报**最后一个失败原因**；
7. **失败负缓存**：同一地址 **60 s 内**重复请求直接返回上次结论（防手抖连点造成探测风暴），**只缓存失败**。

> ⚠ **「连不上」≠「不是我的设备」**：JRing 的「GATT 连不上」报 `DEVICE_NOT_POWERED`
> （真机实测「已配对但离线」的戒指也走这条路 ⇒ 报「绑在别的手机上」会把用户**误导**）；
> HRS 的「连上了但没数据」也报 `DEVICE_NOT_POWERED`（报 `UNSUPPORTED` 会被当成「不是我的设备」
> ⇒ 注册表继续试别的驱动 ⇒ 用户最后看到「没有驱动认领」）。

⚠ **为什么改成「并发」**：各驱动的 `discover()` 都要**扫 BLE**（JRing 12 s + 标准 HRS 8 s）⇒ 串行时
配对页要等**各驱动扫描时长之和**（再加已配对枚举 ≈ 20 s+）⇒ **用户无法接受**；并发后总耗时 ≈
**max(各驱动)** ≈ 12 s，**与只有 JRing 时持平、不劣化**。**取舍**：并发时扫描与 GATT 连接会互相争抢射频
（可能让某一路慢一点）—— 有意接受。**确定性**：并发只影响「谁先完成」，**不影响结果的顺序与去重口径**
（收集时按注册顺序 ⇒ 「先到先得」= 「注册顺序靠前」）。

> ⚠ **v2.11 订正（D-92）**：**BLE 扫描已删除** ⇒ 驱动**没有 `discover()`** ⇒ 上面的「并发聚合发现」
> 一整套规则**作废**，改为**只读系统 bond 列表**（不连接、毫秒级）；「连接」也不再按 `vendorId` 路由，
> 而是**探测认领**（见上）。

**Hilt 绑定**（`core/wearable/di/BluetoothModule.kt`，**abstract class** 形态）：

```kotlin
@Binds
@IntoSet
@Singleton
abstract fun bindJringHealthDriver(driver: JringHealthDriver): HealthDriver

@Binds
@IntoSet
@Singleton
abstract fun bindStandardHrsDriver(driver: StandardHrsDriver): HealthDriver

@Provides
@Singleton
fun provideBondedDeviceSource(@ApplicationContext context: Context): BondedDeviceSource =
    BondedDeviceLister(context)

@Provides
@Singleton
fun provideHealthDriverRegistry(
    drivers: Set<@JvmSuppressWildcards HealthDriver>,
    bondedDeviceSource: BondedDeviceSource,
): HealthDriverRegistry = HealthDriverRegistry(drivers.toList(), bondedDeviceSource)
```

⚠ 两条 Dagger 约束（踩过一次）：① **同一模块里不能既有抽象 `@Binds` 又有实例 `@Provides`** ⇒ `@Provides` 放进
`companion object`；② Kotlin 的 `Set<E>` 声明为协变（`Set<out E>`）⇒ 参数处生成 `Set<? extends E>`，
**必须 `@JvmSuppressWildcards`**，否则 Dagger 报 `MissingBinding`。

**新增一个品牌要做的事**：① 写一个 `HealthDriver` 实现；② 加一条 `@Binds @IntoSet`。
**编排层（`:core:data`）与界面层都不用改。**

### 5.2 通用 BLE 层与厂商驱动的边界（协议字节留在厂商私有包，传输层上提）

> 决策全文见 `docs/DEV-DESIGN.md` **D-89**。本节只讲**边界在哪、什么归通用层、什么归厂商包**。

#### 5.2.1 为什么会有这一层

BLE 的**机械活**（连接 / 服务发现 / 找特征 / 读写 / 订阅 / 写 CCC / 断链 / 关闭）此前全写在
`driver/jring/AndroidBleRingTransport.kt` 与 `RingBleScanner.kt` 里，**写死了 JRing 的 UUID 与
20 字节帧语义**。下一个品牌（华为手表）与标准 BLE 服务驱动（标准心率 HRS `0x180D`）**都要用通用
GATT 能力** ⇒ 不上提就得把传输层再复制一遍。

#### 5.2.2 分界线（**纪律**）

| 归通用层（`driver/ble/`） | 归厂商私有包（`driver/jring/`、`driver/huawei/` …） |
| --- | --- |
| GATT 连接 / 断开 / 服务发现 | **协议字节布局**（帧长、命令码、字段偏移） |
| 特征定位（UUID + 可写 / 可通知 / 是否要写 CCCD） | **厂商私有 UUID**（JRing 的 `000033f3` / `000033f4` …） |
| 读写原样字节、订阅通知、写 CCC 描述符 | **编解码**（组帧 / 解析 / CRC） |
| 断链事件、主动关闭语义、代次作废 | **能力位图**的语义与映射 |
| UUID 规范化、服务目录解析、API 版本分支判定 | 厂商指纹的**私有知识**（广播名片段 / companyId） |

一句话：**通用层只认「特征 UUID + 读写 / 订阅动作 + 字节数组」**，**不出现「20 字节帧」「JRing UUID」
「华为 5A 帧」这类协议语义**；上提的只是**传输**，**不做通用编解码 SPI**（各家私有协议差异极大，
提前抽象只会造一个谁都不合适的中间层）。

#### 5.2.3 通用层的形状

```kotlin
// driver/ble/BleGattClient.kt —— 接口（纯 Kotlin，零 Android 依赖 ⇒ 可 JVM 单测）
interface BleGattClient {
    val catalog: BleGattServiceCatalog?                 // 连接后枚举到的全部服务 / 特征
    suspend fun connect(): Boolean                      // 连接 + 服务发现
    suspend fun write(spec: BleCharacteristicSpec, value: ByteArray): Boolean
    suspend fun read(spec: BleCharacteristicSpec): ByteArray?
    suspend fun subscribe(spec: BleCharacteristicSpec): Boolean
    fun notifications(spec: BleCharacteristicSpec): Flow<ByteArray>
    fun linkLost(): Flow<Unit>                         // ⚠ 主动 close() 不触发
    fun close()
}
```

- **接口与纯数据类零 Android 依赖** ⇒ `BleGattServiceCatalogTest` / `BleCharacteristicSpecTest` /
  `BleDeviceMatcherTest` / `BleApiLevelTest` / `BleScanHitTest` 全部是 **JVM 单测**；
- **真机实现另立** `AndroidBleGattClient`（`BluetoothGatt`）—— 接口形状与实现分离；
- **厂商指纹**用 `BleDeviceMatcher` 表达：通用层只给**通用积木**（广播名片段 / 广播服务 /
  厂商数据 companyId / `anyOf` / `allOf` / `fingerprint(...)`），**厂商私有知识由厂商驱动在自己的
  私有包里组装**（通用层不出现厂商私有 UUID）；
- **UUID 规范化**：16 位短格式（`180d`）与 32 位格式补全成 128 位 ⇒ **「同一个服务不会认成两个」**。

#### 5.2.4 三处 API 分支（**必须原样搬运**）

真机只有一条分支能命中 ⇒ 另两条**在真机上永远走不到、也验不到** ⇒ 必须逐条钉在单测里：

| 分支 | API 33+（`Build.VERSION_CODES.TIRAMISU`） | API 32 及以下 |
| --- | --- | --- |
| 写特征值 | `writeCharacteristic(char, byte[], int)` 返回**状态码 int** | 先 `setValue(bytes)` 再调 1 参重载（返回 boolean） |
| 写 CCC 描述符 | `writeDescriptor(desc, byte[])` | **反射**调 `setValue(String)`（`"0100"`）—— `setValue(String)` 在新 SDK 里已不存在 |
| 取通知 / 读回字节 | 字节随回调的 `byte[]` 给出 | **逐字节** `getIntValue(FORMAT_UINT8, i)` —— `getValue()` 按默认字符集解码 ⇒ 二进制失真 |

三条判定抽成**纯函数** `BleApiLevel.writeStrategy / readStrategy / descriptorWriteStrategy(sdkInt)`，
分界点（**API 33**）由 `BleApiLevelTest` 锁住。

#### 5.2.5 断链语义（**沿用既有做法**）

- **主动 `close()` 不触发 `linkLost`** —— 否则用户自己断开会被上层当成故障、立刻连回去
  （`AndroidBleRingTransport` 的 `closed` 标志做法，通用层照搬）；
- **连接代次**：每次连接 / 主动断开自增 ⇒ **迟到的旧回调一律作废**（D-87 的口径）。

#### 5.2.6 本步**不改 JRing**（**两层并存**）

`driver/jring/` 一行未动：JRing **仍用自己那套**（`RingBleScanner` / `AndroidBleRingTransport`），
**迁移是后续独立步骤**。JRing 侧**不向新层加任何引用**（不出现半迁移状态）。本次只**新增**通用层，
**不改任何现有行为** ⇒ PRD 不动。

### 5.3 标准 BLE 服务驱动的口径（HRS：**无设备时钟** / **无电量** / **不需要开测量窗口**）

> 决策全文见 `docs/DEV-DESIGN.md` **D-90**。落位 `core/wearable/driver/standard/`，
> `vendorId = "standard-hrs"`，服务 `0x180D` / 心率测量特征值 `0x2A37`。

#### 5.3.1 三条与私有协议**不同**的口径（**别照抄 JRing**）

| 维度 | JRing（私有协议） | **标准 HRS** | 依据 |
| --- | --- | --- | --- |
| **设备时钟** | 有 ⇒ 连接后**强制同步** + 复读确认 | **没有** ⇒ 样本 `measuredAtMs` **恒为 null**，只用 `receivedAtMs` | D-77 ③（设备无时钟 ⇒ 跳过同步） |
| **测量窗口** | 180 s ⇒ `measurementRenewalMs = 150 s`，上层**续开协程** | **没有窗口** ⇒ `measurementRenewalMs = null`，**不启协程**（设备自己持续推） | D-87 ② |
| **电量** | 有 ⇒ 快照能力 + 落库 | **HRS 没有电量** ⇒ **不声明 `BATTERY` 能力** | D-76 ③ / D-85 ②（**谎报能力比不报更糟**） |

⚠ **「不声明」是主动选择**：能力位图/服务清单里没有电量 ⇒ 界面**不显示**电量，而不是显示「—」
让人以为「设备坏了但上报了 0」。

#### 5.3.2 发现：**已配对设备**（扫描已删除）

| 来源 | 做法 | 说明 |
| --- | --- | --- |
| **已配对枚举**（唯一来源） | `BondedDeviceLister.list()` ⇒ **只读系统 bond 列表的元数据**（**不连接**） | ⚠ **v2.11：BLE 扫描这条来源已删除**（D-92）—— 标准 BLE 手表通常**不可发现**，扫描本来就扫不到；而旧实现**逐台 GATT 连接**（每台 30 s）⇒ 5 台 = 150 s ⇒ 配对页没法用 |

- **不抛异常**：权限缺失 ⇒ `PERMISSION_MISSING`；蓝牙关 ⇒ `ADAPTER_OFF`；列表为空 ⇒ `NOT_PAIRED`；
- 设备身份：`deviceId` = **按地址派生的稳定 UUID**（**不把 MAC 当 deviceId**、**不带厂商前缀**
  ⇒ 认领前后同一个 id）；`identity.address` = MAC；`capabilities` = 空集（**连上后由驱动复核**）。

#### 5.3.3 连接：**连接成功 ≠ 有数据**

连接 → 服务发现 → catalog 里找 `0x180D` → 其下找 `0x2A37` → 订阅（写 CCCD `01 00`）→ **等首帧**。

- 找不到服务 / 特征 ⇒ `DeviceConnectionException(UNSUPPORTED, …)`；
- 订阅失败 ⇒ `DeviceConnectionException(UNSUPPORTED, …)`；
- **等不到首帧 ⇒ 连接失败**（与 JRing 握手口径一致，D-87 ①）—— 否则界面永远「—」
  而所有门禁都是绿的（**沉默失败**）；
- ⚠ **收集者必须先于订阅挂上**：通知流是 `replay = 0` 的热流 ⇒ 订阅与收集之间漏掉的那一帧永远拿不到；
- 连接成功后**能力复核**为 `setOf(HEART_RATE)`。

#### 5.3.4 帧解析口径（`0x2A37`）

```
byte 0  flags
  bit0  心率格式：0 = uint8，1 = uint16
  bit1  接触检测到（仅当 bit2 = 1 时有意义）
  bit2  支持接触检测
  bit3  含能量消耗字段
  bit4  含 RR 间隔字段
后续   [uint16 心率（bit0 = 1 时）] [uint16 能量消耗（bit3 = 1）] [uint16 RR 间隔 ×N（bit4 = 1）]
```

- ⚠ **多字节字段一律小端**（Bluetooth Core Spec；Spec 的示例帧里 `04 00` 就是 4）；
- ⚠ **接触检测位在 bit2 = 0 时必须忽略**（不少设备会乱置位 bit1）；
- ⚠ **多个 RR 值是正常情况**（不是解析错误）；
- **非法帧直接丢弃**（不产出样本、**不用 null 值样本占位**）；
- **心率 0 bpm 是合法数据** ⇒ 必须与「帧里没有心率字段」区分开。

#### 5.3.5 ⭐ 附带产出：**`wearable.gatt.catalog` 日志（判断华为走 GATT 还是 RFCOMM）**

`BleBondedDeviceScanner` 枚举到的**每个**设备都会打一行日志，**关键字固定**：

```
wearable.gatt.catalog device=24:81:C7:5E:80:2D name=HUAWEI WATCH GT 3 Pro-02D service=0000180d-...,0000180d-... chars=00002a37-...(notify),...
```

⇒ **手表暴露的全部 GATT 服务就在这里**。真机取法：`adb logcat -d` 过滤 `wearable.gatt.catalog`。
据此判定华为专有协议（FE86）走哪条传输层：**有 `0000fe86` / `0000fe01` / `0000fe02` ⇒ GATT**
（GoHiking 保持 BLE-only）；**没有 ⇒ RFCOMM**。

### 5.4 已配对设备元数据层（**只读、不连接**）

> 决策全文见 `docs/DEV-DESIGN.md` **D-91**。落位 `core/wearable/driver/bt/`（**vendor 无关**）。

#### 5.4.1 为什么去掉 BLE 扫描这条发现来源

**所有者的决定**：GoHiking 只管理「**已在系统蓝牙配对、已被 GoHiking 绑定**」的设备
⇒ 去掉扫描这一路。**实测依据**：旧 `BleBondedDeviceScanner` **逐台 GATT 连接**（每台 30 s 超时）
⇒ 5 台已配对 LE/DUAL 设备 = **150 s** ⇒ 配对页根本没法用。

⇒ **发现 = 只读系统 bond 列表的元数据**（地址 + 名字 + 设备类型），**一次连接都不发起**（毫秒级）。

#### 5.4.2 分工

| 层 | 职责 |
| --- | --- |
| `driver/bt/`（本节） | **发现**：只读元数据 —— 地址 / 名字 / 设备类型 |
| `driver/ble/BleGattCatalogProbe` | **探测**：连一次取服务目录、立刻断开（用户选中某台设备后用） |
| 厂商驱动 | **认领**：连上并完成服务发现后，才知道自己是不是这台设备的主人 |

#### 5.4.3 失败原因的判定顺序（**即语义**）

| 条件 | 原因 |
| --- | --- |
| 读 `bondedDevices` 抛 `SecurityException`（缺 `BLUETOOTH_CONNECT`） | `PERMISSION_MISSING`（**最高优先**） |
| `adapter.isEnabled == false` | `ADAPTER_OFF`（**先判这条** —— 蓝牙关着时列表没意义） |
| 一切正常但 bond 列表为空 | `NOT_PAIRED` |
| 一切正常且列表非空 | `null` |

⚠ **「列表为空 ⇒ `NOT_PAIRED`」是刻意选的**：现有文案「设备还没有配对」/「先在设备的官方 App 里
完成配对」**一字不用改**，比「扫不到设备」准确得多。

#### 5.4.4 设备类型（**保守取值**）

`TYPE_LE → LE_ONLY` / `TYPE_CLASSIC → CLASSIC_ONLY` / `TYPE_DUAL → DUAL` / 其它 → `UNKNOWN`。

- ⚠ **不过滤非 LE 设备** —— 枚举的是**全部**已配对设备（含纯 BR/EDR），将来 RFCOMM 驱动需要它们；
- ⚠ 部分 OEM 对 DUAL 设备返回 `UNKNOWN` ⇒ **`UNKNOWN` 时两组传输层都保留**
  （宁可多试一条路，也不要因为类型判错就漏掉一台设备）。

#### 5.4.5 认领（probe & claim）：`vendorId` 是**结果**，不是**输入**

认领标志**只有连接并完成服务发现之后才知道** ⇒

| 位置 | 类型 | 含义 |
| --- | --- | --- |
| `HealthDevice.vendorId` | **`String?`** | **候选设备**的属性；`null` = **尚未认领**（只出现在「从已配对列表里选、还没认领」的候选上） |
| `DeviceSession.vendorId` | **`String`（非空）** | **会话**的属性 = **认领本会话的驱动**；一个会话只可能来自一个驱动 |

⇒ 认领失败（没人认领这台设备）⇒ `DeviceReason.NO_SUPPORTED_DRIVER`
（与 `UNSUPPORTED` 分开：前者是「没人认识这台设备」，后者是「协议 / 固件版本不认识」）。

### 5.5 华为专有协议的帧格式 / TLV / 加密容器口径（D1）

> 决策全文见 `docs/DEV-DESIGN.md` **D-93**。落位 `driver/huawei/`（**厂商私有包**）
> 与 `driver/rfcomm/`（**经典蓝牙传输层**，与 `driver/ble/` 平级）。
>
> ⚠ **本批次只做编解码与传输层，握手流程（0x0101 / 0x012C / 0x0133 / 0x0128）D2 才做。**

#### 5.5.1 承载：经典蓝牙 RFCOMM（**目标机 BLE GATT 上不可用**）

- 服务 UUID `82ff3820-8411-400c-b85a-55bdb32cf060`（**真机实测 L2**）；
- ⚠ **目标机在 BLE GATT 上不可用**（真机实测：连接 30 s 超时、服务目录全空）⇒ 走 RFCOMM；
- **应用层只看到干净字节流**（RFCOMM 的头 / FCS 由 Android 协议栈处理）⇒
  **5A 帧可能跨多次读到达** ⇒ **拆帧缓冲在编解码层，不放传输层**。

#### 5.5.2 5A 帧格式（**三个易错点**）

```
[0]   0x5A                魔数
[1..2] length（2B 大端）  = **payload 长度 + 1**   ← ⚠ 易错点 ①
[3]   control             0=单包 1=首片 2=中片 3=末片
[4..] payload             长度 = length - 1
末 2 字节 CRC16（高字节在前）
```

- ⚠ **易错点 ①：length = payload + 1** —— 按 payload 长度解析会**整体错位 1 字节**；
- ⚠ **易错点 ②：CRC16 = CRC-16/XMODEM（poly `0x1021`, init `0`）**，**覆盖整个帧
  （从 `0x5A` 到 payload 结束）—— 含魔数本身、不含 CRC 自身**；
- ⚠ **易错点 ③：VarInt 是大端 7 位组**（每字节低 7 位有效、高位为续位标志）：`492 → 83 6c`；
  写成小端组会解出 **13827** 而不是 492（实测踩过的坑）；
- **payload 前 2 字节是命令字**（`serviceId << 8 | commandId`，如 `0x0101`）⇒
  43 字节 payload = 命令字 2 + TLV 41。

#### 5.5.3 TLV

```
tag(1B) | length(VarInt) | value(length)
```

- ⚠ **字符串值带 NUL 结尾**（0x0128 的 JSON = 491 字符 + 1 个 `0x00` = 492）；
- 存在「容器」用法：tag `0x81` 包一层子 TLV。

#### 5.5.4 加密容器（**16 字节 IV**，不是 12）

```
TLV 0x7c = 1 字节，加密算法（1 = AES-GCM）
TLV 0x7d = **16 字节**，IV
TLV 0x7e = 密文（含 AES-GCM 的 16 字节 tag）
```

- 密钥 = `dataKey`（HiChain 派生链，D2）；
- 算法 = **AES/GCM/NoPadding**，**IV = 16 字节**，`aad = null`，**tag 128 位**；
- **密文长度 = 明文长度 + 16**。

#### 5.5.5 传输层的超时（**最大的未验证点**）

Android 的 `BluetoothSocket.connect()` 是**阻塞**的，对端离线时可能**远超 8 s**
（L2CAP 层超时，可能到分钟级）⇒ 光靠 `withTimeout` **打不断它**（协程取消传不进阻塞调用）。
⇒ 实现：阻塞调用跑在**独立线程**上，超时取消时从**调用方线程** `socket.close()` 打断它；
`close()` **幂等**且不抛异常。
⚠ **残余风险**：`socket.close()` 是否**立即**打断 L2CAP 层的 connect **本机未验证**
（需要一台离线的对端才能触发）⇒ **D2 接入真机时必须复测「对端离线时能否在 8 s 内返回」**。

### 5.6 华为专有协议的鉴权流程口径（HiChain3，D2a）

> 决策全文见 `docs/DEV-DESIGN.md` **D-94**。落位 `driver/huawei/`（**协议层，纯 Kotlin**）。
> ⚠ **本批次只做协议层**：握手由**通道接口** `HuaweiChannel` 驱动，D2a 用**假 channel** 离线跑全流程，
> D2b 才把 `driver/rfcomm/AndroidRfcommTransport` 接进来。

#### 5.6.1 流程与**两处自检**

```
① 0x0101 LinkParams   → 协议参数 / authVersion / 服务端 nonce / deviceSupportType（必须 = 4 ⇒ HiChain3）
② 0x012C PinCode      → 用**内置 DIGEST_SECRET** 解出 pin code（★ 用户不需要华为账号 ID）
③ 0x0133 安全协商      → 设备 authId（64 字符）/ 设备蓝牙 MAC
④ 0x0128 deviceAuth 四步（op = 0x01 首配 / 0x02 绑定复连）
⑤ KDF 派生 → sessionKey → dataKey
⑥ 两处自检：派生 token == step1 响应的 token；returnCodeMac == HMAC-SHA256(psk, 00 00 00 00)
```

- **pin code 由手表回传**（`0x012C`）⇒ **用户不需要知道华为账号 ID**，也不需要 APK 签名校验；
- **两处自检是 KDF 链的护栏** —— 任一处对不上 ⇒ 立即失败（**不猜、不改期望值**）。

#### 5.6.2 KDF 链（**顺序与内容都不能错**）

```
key        = SHA-256( ASCII( hex( ASCII(pinCode) ) ) )
psk        = HMAC-SHA256( key, seed )
message    = randPeer || randSelf || authIdPeer || authIdSelf
token      = HMAC-SHA256( psk, message )
sessionKey = HKDF-SHA256( psk,      salt = randSelf||randPeer, info = "hichain_iso_session_key", 32 )
dataKey    = HKDF-SHA256( sessionKey, salt = randSelf||randPeer, info = "hichain_return_key",     32 )
```

- `seed` / `randSelf`（= step1 请求的 `isoSalt`）**由客户端生成**（32 B / 16 B）；
- `randPeer` / `authIdPeer` / `token` 来自 **step1 响应**；
- ⚠ **规格里 `message` 的拼接顺序有两处不一致** ⇒ 派生时**两种顺序都算一遍，取能对上 token 的那个**
  （**不硬猜**；真机上 token 校验通过的那一种即为正确顺序）。

#### 5.6.3 message 号规则（**以真机为准**）

| 步 | op=0x01（首配） | op=0x02（绑定 / 复连） |
|---|---|---|
| step1 | 1 | 17（`0x11`） |
| step2 | 2 | 18（`0x12`） |
| step3 | 3 | **（op=0x02 跳过）** |
| step4 | 4 | **19（`0x13`）** |

响应再加 `0x8000`（step1 响应 = 32785 = `0x8011`）。
⚠ **op=0x02 的 step4 是 19 而不是 20** —— 规格正文的 `step | 0x10`（4 | 16 = 20）与它自己的表格（19）
**矛盾**，而**真机是 19** ⇒ **message 号是「流程里的步序号」**（op=0x02 只有三步 ⇒ 计数器不跳）。

#### 5.6.4 三个易错点（写进 KDoc 且由真机向量钉住）

| 易错点 | 正解 |
|---|---|
| **0x0133 请求 TLV 顺序** | `01 / 02 / **05** / 03 / 04 / 06 / 07`（tag 05 排在 tag 03 之前） |
| **0x0133 请求 TLV 0x01 的值** | **0x04**（认证模式 HiChain3），**不是** operationCode |
| **JSON 里的十六进制** | **大写**（真机如此） |

#### 5.6.5 ⚠ 已知边界：**真机 pin code 不在抓包里**

`inventory.json` 明确标注：pin code 机制是「L1（源码）+ L2（**本次抓包无 0x012C 帧**）」
⇒ **真机 pin code 不可得** ⇒ 「派生 token == 真机 token」**在 PC 上无法证明**
⇒ 单测改用**自洽的假设备**（按规格公式**独立重算**）⇒ 证明的是**接线正确**
（哪个字节进哪个公式、message 怎么拼、两种顺序的兜底能生效），**不是**「真机上的绝对值一致」。
⇒ **D2b 拿到真机 pin code 后必须补一次真机回归**。

### 5.7 华为驱动的**已知与未知边界**（D2b）

> 决策全文见 `docs/DEV-DESIGN.md` **D-95**。落位 `driver/huawei/`（驱动 + 会话）与 `driver/rfcomm/`（传输层）。

#### 5.7.1 已经打通的

| 项 | 状态 |
| --- | --- |
| **RFCOMM 连接**（服务 `82ff3820-8411-400c-b85a-55bdb32cf060`） | ✅ 传输层就绪（超时 8 s） |
| **HiChain3 握手**（0x0101 / 0x012C / 0x0133 / 0x0128 四步 + KDF） | ✅ 协议层就绪（PC 上用假通道验过） |
| **加密数据通道**（`0x7c`/`0x7d`/`0x7e`） | ✅ 加解密就绪 |
| **被注册表认领**（`vendorId = "huawei-watch"`、`transport = RFCOMM`） | ✅ 一条 `@Binds @IntoSet` 即可 |

#### 5.7.2 还没弄清的（**不编造**）

| 项 | 状态 | 现在的行为 |
| --- | --- | --- |
| **业务命令的语义**（健康数据在哪条命令里、字段怎么编码） | ❌ **未确证**（真实载荷从未解密过） | **命令表为空** ⇒ 未知命令**只记一条日志**（命令字 + 长度，**不记载荷内容**）、**不产出样本** |
| **开测量**（要不要发命令才能开始推数据） | ❌ 没有确证过的命令 | `startMeasurement` 一律返回 `false` ⇒ **不假装开了** |
| **本机 authId** | ⚠ 用 `SHA-256(ANDROID_ID)` 前 16 位（**跨会话稳定** ⇒ 重连能过） | 若手表侧存的是**华为账号体系**的 authId ⇒ 需换一套（T3 真机复测的检查点） |
| **`linkLost`（断链信号）** | ⚠ 通道接口没有断链信号 | 会话用 `emptyFlow()` ⇒ **断链不会触发上层重连**（真机复测遗留项） |

⚠ **PRD 红线：数据不编造** —— 产出**猜出来**的样本比没有样本**更糟**（用户会以为设备在测、界面却一直是「—」）。
⇒ 命令表留空 + 只记日志，**确证一条就登记一条**（会话代码不用改）。

#### 5.7.3 认领失败必须释放传输层

SPI 的隐含契约：注册表认领失败后会**接着试别的驱动** ⇒ 这时若华为的 RFCOMM 连接还占着
（**BLE / RFCOMM 都是单连接资源**），下一个驱动就**连不上**。
⇒ 驱动在**任何失败路径**上都要 `channel.close()`（`HuaweiHealthDriver.connect` 已兜住）。

#### 5.7.4 真机验证靠日志（**关键字前缀固定 `wearable.huawei.`**）

| 关键字 | 内容 |
| --- | --- |
| `wearable.huawei.step` | `0101 deviceSupportType=4 authVersion=1 mtu=990` |
| `wearable.huawei.step` | `012c pinCodeLen=16 decrypt=ok` |
| `wearable.huawei.step` | `0128 token=OK` / `token=MISMATCH` |
| `wearable.huawei.step` | `0128 returnCodeMac=OK` / `MISMATCH` |
| `wearable.huawei.step` | `done`（握手完成） |
| `wearable.huawei.frame` | 未知命令字 + 长度（**不含载荷内容**） |
| `wearable.huawei.fail` | 失败原因（`DeviceReason` + 一句话） |

⚠ **绝不打印密钥材料**（pinCode / psk / sessionKey / dataKey 的**值**）—— 只打**长度**与**校验结果**。

---

### 5.8 LuckRing 智能戒指（CenewBlue K6）—— **第二个厂商驱动**

> 决策全文见 `docs/DEV-DESIGN.md` **D-140**（接入）与 **D-141**（睡眠阶段语义与跨源仲裁）。
> 落位 `core/wearable/driver/luckring/`（**厂商私有包**）+ `core/wearable/sleepflow/SleepNightSink.kt`（中立包）。
> 需求侧见 PRD v1.72 `F-WEAR-51 ~ F-WEAR-65`。
> ⚠ **传输层的边界见 §5.2**（通用 BLE 层与厂商驱动的边界）—— 本节**不重复**那条纪律，只讲 LuckRing 自己的口径。

#### 5.8.1 它是「第二个**厂商**驱动」，不是「第二个设备类型」

| 驱动 | `vendorId` | 传输层 | 协议族 |
| --- | --- | --- | --- |
| JRing | `jring` | BLE（自有私有包 `driver/jring/`） | 定长 20 字节**无校验**帧 + **App 端阈值 80 / 1 / 0** 分期 |
| 标准 HRS | `standard-hrs` | BLE（通用层） | 标准 BLE 服务 `0x180D` / `0x2A37` |
| 华为表 | `huawei-watch` | RFCOMM（`driver/rfcomm/`） | 5A 帧 + CRC16 + 加密容器 + HiChain3 |
| **LuckRing 戒指** | **`luckring`** | **BLE（通用层 + `driver/luckring/`）** | **Protocol B：20 字节定长子帧（头帧 + 续帧）+ 设备固件阶段码** |

⇒ 四套驱动**并存**、各自独立 `vendorId` 与**独立来源串** ⇒ 睡眠与健康数据**按来源分别入库、分别显示**。

⇒ **「新增一个品牌要做的事」没有变**：① 写一个 `HealthDriver` 实现；② 加一条 `@Binds @IntoSet`；
**编排层（`:core:data`）与界面层（`:feature:health` / `:feature:settings`）一行都不用改** ——
LuckRing 驱动已经用一条 `@Binds @IntoSet` 接进 `HealthDriverRegistry`（**同一套注册表机制**）。

⚠⚠ **不要把 JRing 的结论套到 LuckRing 身上** —— **两套 SDK、两套帧格式**：

| | JRing | LuckRing |
| --- | --- | --- |
| 帧 | **定长 20 字节、整帧一次到齐、无校验** | **20 字节子帧**（头帧 + 续帧）⇒ **必须重组**才是一条消息 |
| 载荷 | 一帧装完 | **载荷容量 = `10 + 19 × 总页数`**（头帧 10 B + 每个续帧 19 B） |
| 请求-应答 | 回显式 ACK（按「与上次写内容相同」区分） | **协议没有 txid**（帧 byte3 恒 0）⇒ 靠 **`dataType` + 单飞 FIFO** 关联；⚠ **ACK 与数据帧共用 dataType ⇒ 两张挂起表必须分开** |
| 校验 / 加密 / 绑定 | 无 | 无（⚠ 主数据通道的 CRC16 在原厂里是**返回 0 的桩** ⇒ 设备回的 ACK 恒为「成功」）；**无 bonding 前置** |
| 睡眠阶段 | **App 端阈值分期**（80 / 1 / 0）⇒ 只能分「醒 / 睡」 | **设备固件分期**（每条 entry 仅 1 B 阶段码 + 4 B epoch 秒）⇒ **含深睡 / 浅睡 / REM** |

#### 5.8.2 复用通用 BLE 层，协议字节留在厂商私有包

**传输层完全复用 §5.2 的通用 BLE 层**（`BleGattClient` / `BleCharacteristicSpec` / `AndroidBleGattClient`）
⇒ **不新增 GATT 客户端**；**协议字节（帧格式 / 命令号 / 载荷布局 / 阶段码）全部留在 `driver/luckring/`**。

- **唯一私有 service**：`0000f618-0000-1000-8000-00805f9b34fb`；
- **特征 UUID 运行时发现**（原厂 SDK **不写死**）—— 官方判据 = `properties == 16`（`NOTIFY`）**精确等于** ⇒ 通知特征；
  **其余** ⇒ 写候选，**按目录顺序逐个试**（谁先写通谁缓存）；
- **超时三档**（各有出处，**不能统一成一个值**）：**数据 10 s**（返 `null`、**不断连**）/ **ACK 20 s**（**强制断连**，对齐原厂 `CEDevQueue`）/
  **写失败不重试**（对齐原厂 `maxSendFailTime = 0`）；
  ⚠ **一律走仓内的协议级截止时间**（`ProtocolDeadline.within`，DEV §9.3 D-126）⇒ **禁用协程 `withTimeout`**
  （PRD `F-WEAR-50` / `F-WEAR-64` 同一条红线）；
- **历史数据**：**协议没有「按天 / 按区间」请求命令** ⇒ 只能发**无载荷 REQUEST** 让设备**全量推送**，**本地切片**；
- **设备推完一帧后 App 必须回 `cmd=4` ACK**（否则设备不再推下一帧）。

#### 5.8.3 认领：两个戒指驱动并存的前提

- ⚠⚠ **「连上了但目录里没有 F618 服务」必须报 `DeviceReason.UNSUPPORTED`** —— 注册表据此**继续试下一个驱动**；
  报成别的原因 ⇒ **整个 GATT 组被中止** ⇒ **JRing / LuckRing 谁都轮不到**（用户看到「没有驱动认领」，真相是「顺序错了」）。
- `claimHint = 0`（**设备真实蓝牙名未知** —— 原厂走厂商云端做「设备名白名单」校验、我们整步跳过；
  且**两个戒指驱动的名字片段对彼此无区分力** ⇒ 给谁加分都会误导另一家）。

#### 5.8.4 睡眠：设备固件分期 + 精确区间落库 + 区间仲裁

| 项 | 口径 |
| --- | --- |
| **阶段来源** | **设备固件分期**（回包每条 entry **仅 1 B 阶段码 + 4 B epoch 秒**）⇒ **App 侧零阈值算法** ⇒ **与表侧的「本机自研分期」不同构** |
| **阶段码映射** | `0` 未定义 ⇒ **产段但阶段为空**（保留时间覆盖、**不编阶段**）/ `1` 入睡标记 ⇒ 浅睡 / `2` ⇒ 深睡 / `3` ⇒ 浅睡 / `4` ⇒ **不产段**（**会话终点**事件；固件从不表达会话内清醒 ⇒ **绝不编清醒段**）/ `5` ⇒ **REM**（⚠ 原厂常量名是「体动」⇒ **物理定义待真机验证**） |
| **区间归属** | 设备给的是「**在时刻 `t_i` 阶段变为 `c_i`**」的事件序列 ⇒ 区间 **`(t_{i-1}, t_i]` 归前一个事件的码**；码 1 归属时折算为浅睡 ⇒ 「**码 1 的时间戳 = 入睡时刻、码 4 的时间戳 = 醒来时刻**」**逐字成立** |
| **落库粒度** | **事件驱动的精确区间**（秒 → 毫秒）⇒ **不做分钟网格化**（网格会丢掉每段头部 < 60 s 并制造人为空洞 —— 那是**表侧分钟网格级落库的已知失真**）；`mergeSleepNights` 按**端点切片** ⇒ **混合粒度安全** |
| **未闭合会话** | 没等到码 4 ⇒ 数据被截断 ⇒ **丢弃最后一段**（那一段的终点只是「最后一个事件时刻」，**不是**醒来时刻 ⇒ 留着 = 编一个没发生过的醒来） |
| **跨源仲裁** | **规则一个字不改**：`深睡 > 浅睡 > REM > 清醒`，「无阶段」永远最低档、**让位但不重叠部分保留**；**今天表侧阶段为空**（未标定）⇒ 重叠区**由戒指胜出**；⚠ **表侧真机标定落地后必须重新裁定**（届时表侧 DEEP 可压过戒指 LIGHT） |
| **REM 泳道** | **仍由数据决定**（`sleepDrawnLanesOf` 只看数据里有没有 REM ⇒ **不预留空层**）⇒ 戒指源有 REM ⇒ **自动点亮、零 UI 改动**；⚠ **REM 图例的「不可得」改按来源能力判定**（戒指源**产得出** ⇒ **不灰**；表侧产不出 ⇒ 灰 +「（不可得）」⇒ 见 `D-146`） |

#### 5.8.5 本轮**不**做的事

- **能力分阶段声明**：**探针期一个能力都不声明**；**真机拿到过值**才逐项打开（**不谎报能力**）；
- **血压（BP）与 HRV**：**只解析 + 打日志 + 留原始快照**，**不落库、不上界面** —— ⚠ **v1.73 批内已回填（所有者 2026-11-21）**：
  **血压已纳入指标体系**（PRD `F-WEAR-68` / DEV `D-145`，`MetricClass` 的**第 16 项**；⚠ **勿与 `PRESSURE`（= 气压）混淆**）
  ⇒ ⚠ **当前没有任何驱动能产出真血压** ⇒ ⇒ **能力位先开**（枚举层**先有这一项**）**＋ 取不到就收起**（⇒ **收进「N 项无数据」折叠行**、**可手动展开**）
  ⇒ ⚠ **落库不做**（⚠ **双值 schema 未定** —— 收缩压 / 舒张压是**两个值**）⇒ ⚠ **收起无需新逻辑**（复用既有「无数据 ⇒ 收进折叠行」路径）
  ⇒ ⚠ **能力位与显示元数据仍进体系**（**标准数据必须支持** ⇒ 标签 / 单位 / 图标 / 分组齐备）⇒ **等某个来源能产出时自然显示**
  ⇒ ⚠ **不做「睡眠那种永远占位」**（睡眠在缺省表里是占位、行永远在；血压**取不到 ⇒ 收进折叠行**、**不单独占一行**）；
  ⚠ **HRV 不进指标体系** —— 载荷里**没有独立的 SDNN / RMSSD**（复用心率的 5 字节布局）⇒ **直接上报 = 编数据**；
- **「清醒（AWAKE）档不可得」**：按「**这一档我们产不产得出**」盘点 ⇒ **当前没有任何在用驱动产得出 AWAKE**
  （戒指固件无该码、表侧阶段为空）⇒ ⇒ **按显示原则处理 ⇒ 产不出的那档置灰 +「（不可得）」**（⚠ **恒列出、不删档**、⚠ **不是留空位、不是编数据**）；
  **判据 = 来源可产阶段集合**（⚠ **不是「当晚有没有数据」**）⇒ ⇒ 清醒档置灰标「（不可得）」、泳道无清醒带
  （`PRD F-WEAR-69` / `DEV D-146`）；
- **不给睡眠评分**（**不复刻原厂公式**）；**时区偏移必填注入**（解析层 / 会话层**不读系统默认时区兜底** ⇒ 归属日会飘）；
- **绝不连厂商云端**（官方 App 用厂商云端做「设备名白名单」校验 ⇒ 本 App **整步跳过** ⇒ 代码里不得出现指向厂商域名的 HTTP 请求）。

---

## 6. 连接与时间同步

### 6.1 时间同步（强制，不可跳过）

```kotlin
/** 时钟同步策略（纯逻辑，可 JVM 单测）。 */
object ClockSyncPolicy {
    const val SKEW_THRESHOLD_MS = 60_000L          // 偏差超过 1 分钟 ⇒ 必须同步
    const val MAX_ACCEPTABLE_SKEW_MS = 5 * 60_000L  // 超过 5 分钟 ⇒ 该设备的时间轴不可信

    fun needsSync(deviceTimeMs: Long?, phoneTimeMs: Long): Boolean =
        deviceTimeMs != null && abs(deviceTimeMs - phoneTimeMs) > SKEW_THRESHOLD_MS

    /** 设备无时钟（标准 BLE HRS）⇒ 恒为可信，measuredAtMs 用手机接收时间。 */
    fun isTrustworthy(deviceTimeMs: Long?, phoneTimeMs: Long): Boolean =
        deviceTimeMs == null || abs(deviceTimeMs - phoneTimeMs) <= MAX_ACCEPTABLE_SKEW_THRESHOLD_MS
}
```

固定流程：**连接 → 服务/能力发现 → 读设备时间 → 偏差判定 → 必要时写同步命令 → 复读确认**。
- 写入 ≠ 生效 ⇒ **以复读确认**为准
- 设备**无时钟** ⇒ 跳过同步，`measuredAtMs = null`，只用 `receivedAtMs`
- 同步后所有样本的 `measuredAtMs` 以设备时间轴为准，同时保留 `receivedAtMs`
- **重连后必须重新做同步**（设备可能重启 ⇒ 时钟回默认值）

### 6.2 保活与重连

- 指数退避：1s / 2s / 4s / 8s / 15s / 30s 封顶
- 断链期间：UI 显示「重连中」，**指标显示「—」**（不是冻结值）+ 独立状态行
- 重连成功后**复核能力**（固件可能 OTA，能力集会变）

**实现口径（D-87）**：

- **开测量是连接的一部分**：能力位图只说明「声称支持」⇒ READY 后按 `MeasurementArmingPolicy` 逐个 `startMeasurement`；**位图为空集时仍试开心率**（老固件不回位图 ≠ 不支持）。
- **续开间隔由驱动给**：`DeviceSession.measurementRenewalMs`，JRing = 180 s × 5/6 = **150 s**（留 30 s 余量防边界抖动）；`null` ⇒ 不启动维护协程。维护协程同一拍顺带刷电量。
- **电量新鲜度独立**：电量是慢变量 ⇒ 5 分钟窗口（心率 / 血氧仍 30 s）；配合 150 s 刷新，界面不会每 30 秒闪一次「—」。
- **握手期快照必须补发**：`frames` 是 `replay = 0` 的热流，握手时没有订阅者 ⇒ 回包要显式随 `HandshakeResult` 递进会话（会话用 `replay = 1` 的 `initialSnapshots` 补发槽接住），否则电量永远为 null。
- **退避与上限**：`ReconnectPolicy` 1 s / 2 s / 4 s / 8 s / 15 s / 30 s 封顶，最多 **10 次（≈180 s）**；耗尽置 `UNAVAILABLE` + `DEVICE_NOT_POWERED`（能重连说明刚才是连上过的，不可能是绑定冲突）。
- **主动断开不触发重连**：传输层用 `closed` 标志抑制 `Gatt.close()` 的那次回调；断链回调与重连协程都带**代次**，用户换设备 / 主动断开后旧的迟到回调一律作废。

### 6.3 连接前置条件

`DeviceReason` 覆盖：未授权 / 蓝牙关 / 扫不到 / 未配对 / 绑在别的手机 / 被占用 / **设备当前没有工作（未开机或故障）** / 协议版本不支持。
- 驱动尽量在 `discover()` 阶段判定并返回原因
- UI 显示**原因**，不是「连接失败」
- **不承诺做不到的事**：若某型号实测只有插线才在线，其能力集就不提供 `STREAM` 形态

---

## 7. 数据流与新鲜度

### 7.1 形态

| 形态 | 何时用 |
| --- | --- |
| `STREAM` | 设备主动推（标准 HRS 通知流；JRing 的心率帧约 1 Hz） |
| `SNAPSHOT` | 按需查询（电量、固件、型号） |

### 7.2 新鲜度

```kotlin
/** 指标新鲜度（纯逻辑）。判定一律用 receivedAtMs（不受设备时钟偏差影响）。 */
object FreshnessPolicy {
    fun isFresh(sample: HealthSample?, nowMs: Long, maxAgeMs: Long): Boolean =
        sample != null && sample.value != null && nowMs - sample.receivedAtMs <= maxAgeMs
}
```

- **过期窗口按能力区分**：心率 5–10 s；电量等快照不按 10 s 过期（另设策略），睡眠分段不过期
- 断链 / 停止测量 ⇒ 立即过期 ⇒ UI 显示「—」，**绝不显示冻结的数字**（与 PRD「绝不编造」一致）
- 样本的 `measuredAtMs` 未经 `ClockSyncPolicy.isTrustworthy` 判定 ⇒ **不渲染**

### 7.3 与记录流程的合流

- 设备指标**不进 `SessionState.Active`**（那是 GPS 定位点驱动的热路径，两个时钟会打架）
- 由 `core:data` 暴露独立 `StateFlow<HealthSnapshot?>`，**UI 侧 combine**（沿用 DEV D-45 的三源合并做法）
- **v1 落库到独立的 `health_sample` 表**（见 §8）、**不进 `TripStats`/`TripEntity`**（见 §11）

---

## 8. 持久化：健康数据落到「运动记录」上

**决定（2026-11-16 所有者要求，推翻 v2.3 的「v1 不落库」）**：健康数据**写入这次运动记录**，
在**记录详情页**可见，并随记录一起导出/备份。用户可在「设置 → 隐私 → 保存到运动记录」里**关闭**；
关闭时数据只在 App 运行期间用于实时展示，**不落库**。

### 8.1 只新增一张表，不动既有表结构

照 `core/database/.../entity/BlindWalkEntity.kt:16-27` 的形态（FK → trip，CASCADE）：

```kotlin
@Entity(
    tableName = "health_sample",
    foreignKeys = [ForeignKey(entity = TripEntity::class,
        parentColumns = ["id"], childColumns = ["tripId"],
        onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["tripId"]), Index(value = ["tripId", "timestamp"])],
)
data class HealthSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String,
    val capability: String,   // wire 值（HEART_RATE / SPO2…），枚举即协议
    val timestamp: Long,      // 设备时间轴（已同步）
    val value: Double,        // 数值（**非空**：未上报的样本不进库）
)
```

- **`TripEntity` 不加列** ⇒ 详情页的汇总（平均/最高/最低）在**查询时聚合** ⇒ 迁移只 = `CREATE TABLE` + 两条索引
  ⇒ 风险最低（既有 `MIGRATION_3_4` 建 `blind_walk` 表就是这个形态，`Migrations.kt:78-97`）
- DAO 照抄 `core/database/.../dao/BlindWalkDao.kt:12-35`（`@Insert(ABORT)` + `@Query` 的 suspend/Flow 两份 + `deleteOf(tripId)`）
- 随行程删除自动跟随（FK CASCADE；仓库层删除见 `TripRepository.kt:71-79`）

### 8.2 Room 迁移（v6 → v7）

- `GhDatabase.kt:49` `version = 6` → **7**；`entities = [...]`（:36-48）加新实体；加 `abstract fun healthSampleDao()`（:53-60）
- `Migrations.kt` 加 `MIGRATION_6_7`（照 `MIGRATION_3_4` 的 `CREATE TABLE IF NOT EXISTS` + `CREATE INDEX IF NOT EXISTS`），注册进 `MIGRATIONS` 数组（:136）
- **必须先提交 `core/database/schemas/com.gohiking.core.database.GhDatabase/7.json`**（`exportSchema = true` 生成，MigrationTestHelper 需要旧版 schema 文件）
- **必须补插桩 `MigrationTest`**：`core/database/src/androidTest/.../MigrationTest.kt:21` 加 `6 → 7` 一段
  ⇒ ⚠️ **CI 默认禁用 instrumentation job**（D-67 缺口）⇒ **本次要把插桩 `MigrationTest` 在 CI 启用**，
  否则这次迁移仍是不可验证的 —— v2.3 拒绝落库的理由（怕「不可验证的迁移发到用户手上」），
  现在靠「**把它变成可验证的**」来解决，而不是靠「不落库」

### 8.3 采样与降采样（纯逻辑，可 JVM 单测）

设备心率约 1 Hz；逐点落库会让一次 2 小时行程产生 7000+ 行。**降采样到每 10 秒一条**
（心率变化以分钟计，10 秒足够画曲线），落库节奏照既有批量刷（`TrackPoint` 的 10 点 / 5 秒）。

```kotlin
/** 采样落库策略（纯逻辑）。 */
object HealthSamplingPolicy {
    const val DEFAULT_INTERVAL_MS = 10_000L

    /** 同一能力相邻两条样本的最小间隔。 */
    fun shouldPersist(lastPersistedAtMs: Long?, nowMs: Long,
                      intervalMs: Long = DEFAULT_INTERVAL_MS): Boolean =
        lastPersistedAtMs == null || nowMs - lastPersistedAtMs >= intervalMs

    /** 值不可信（null / 非有限）不进库 —— 领域侧 `value` 可空，库里非空。 */
    fun isPersistable(value: Double?): Boolean = value != null && value.isFinite()
}
```

### 8.3.1 落库时机（⚠️ 硬约束，不是风格选择）

**`trip` 行在记录进行中并不存在** —— `RecordingSession.save()`（`core/data/recording/RecordingSession.kt:679-694`）
是在**停止时**才 `insert(trip)`（这正是 `track_point` **故意不建外键**的原因：记录期 trip 行尚未创建）。
而 Room 会自动开 `PRAGMA foreign_keys` ⇒ **记录期直接写 `health_sample` 必然 `FOREIGN KEY constraint failed`**。

⇒ **落库时机（DEV §9.3 D-83）**：

1. 记录期：样本进**内存缓冲**（已按 10 秒降采样 ⇒ 2 小时约 720 条、≈29 KB）；
2. `RecordingSession.save()`：与 `trip` / `markers` / `blindWalk` **同事务批量 insert**；
3. `RecordingSession.discard()`：丢弃缓冲（不落库）。

**为什么这么选**：保留 `health_sample` 的 **FK → trip CASCADE**（删除行程自动清理，
不必在 `TripRepository.deleteById` 与 `RecordingSession.discard` 两处手动补删）、
复用 `save()` 的既有事务（不会出现「trip 已存但样本没存」的半截状态）、
写入量比「每 10 秒一次 insert」更小（一次批量）。

⚠️ **已知限制（必须知情）**：**记录过程中进程被杀 ⇒ 该段健康样本丢失**
（**轨迹点不丢** —— 它们本来就分批落库）。健康数据是**辅助指标**而非记录主体，
这个取舍可接受；但**不要把它当成「健康数据是崩溃安全的」**。

**三条配套口径（DEV §9.3 D-85）**

1. **降采样基准用手机时钟（`receivedAtMs`），落库时间戳用设备时间轴（`measuredAtMs ?: receivedAtMs`）**
   —— 降采样管的是**写频率**，那是真实流逝时间的事，必须用不受设备时钟偏差影响的那只钟；
   设备时钟只用于**展示与排序**。若拿设备时间轴算间隔，设备时钟**回拨**会让
   `now - last` 变负 ⇒ 该能力被**静默吞掉**直到时钟追上。
2. **只落心率与血氧**（`HEART_RATE` / `SPO2`）—— 白名单**一处定义**在采样缓冲里。
   电量等属**设备属性**不是**运动指标**：详情页只展示心率/血氧，落了电量的记录
   导出来会出现「用户看不到、也不解释」的行。⚠ 能力模型里 **`BATTERY` 仍然存在**
   —— 记录页的设备卡片要显示实时电量（F-WEAR-09），它只是**不落库**。
3. **崩溃恢复后继续采集**（但**不恢复**已丢的缓冲）—— 崩溃前的缓冲在内存里，本来就丢了；
   恢复后继续采至少能得到**恢复之后那一段**。完全不采 = 用户又走了一小时却一点数据都没有，
   **比半截曲线更糟**。代价：曲线只覆盖恢复后的那一段（x 轴是时间轴，用户看得出它从恢复时刻开始）。

### 8.4 导出与备份

- **JSON 导出**：`IoModels.kt` 新增 `HealthJson`（照 `BlindWalkJson:158` 的形状：**独立段**，不往 trip 里塞列），
  并在 `TripJson:175` 加可空字段 `health: HealthJson? = null`；
  `TripJsonExporter.export(...)`（:24）多一个 `health` 参数，字段映射在 :79-106
- **装配点**：`IoRepository.tripEnvelope()`（:357）取 `db.healthSampleDao().byTripId(tripId)` 传给 exporter（:371）
- **ZIP 备份**：`BackupBuilder.putEntry("trips/${id}.json", TripEnvelope)`（:144-149）**自动带上**；
  只需改 `DEFAULT_README`（:265）的说明文案 + `BackupCounts`（`IoModels.kt:234`）若要计条数
- **GPX 不放**（无标准扩展位）
- **导入侧**：`ImportEngine.toTripBundle()` → `RoomImportSink.putTrip()`（:42，写入点在 :53-57）补写 health_sample
- **必须更新的测试**：`TripJsonRoundTripTest.kt:16`（导出 DTO 往返）；模板照同目录 `BlindWalkJsonRoundTripTest.kt`

---

## 9. 界面设计（可穿戴健康设备）

> 本节面向 **Android Compose 实施**：每个屏给出目的/入口、布局区块树、组件清单、状态矩阵、文案表（中文 + English）、交互要点、ASCII 线框。
> 视觉基线取自 `prototype/`（P-01~P-21）+ `core/designsystem`（`GhTheme` / `GhTypography`）+ `feature/recording/RecordingScreen.kt` + `feature/settings/SettingsScreen.kt`。**不新增视觉语言。**

### 9.0 全局约定

#### 9.0.1 硬约束

| # | 约束 | 落地位置 |
| --- | --- | --- |
| 1 | 记录页「设备指标」卡：心率（大字）+ 血氧（次要）+ 电量 + 连接状态。**没有设备就不画这张卡** | §9.1；采集开关关闭同样不画 |
| 2 | 断链 → 指标显示「—」+ 独立状态行「重连中」，**不显示冻结值** | §9.1 状态矩阵；§9.0.4 占位符规则 |
| 3 | 时钟未同步 → 指标显示「—」+ 状态行「正在同步设备时间」 | §9.1 状态矩阵 |
| 4 | 指标过期 → 显示「—」 | §9.0.4（心率 10 s / 血氧 30 s / 电量走快照策略） |
| 5 | 设置 → 健康设备：设备列表、配对/解绑、**能力明细（只列已映射的健康能力，显示「已支持 N 项」）** | §9.2 / §9.4 |
| 6 | 设置 → 隐私：健康数据采集开关 + **保存到运动记录**开关 + 设备标识说明 | §9.6 |
| 7 | **无空状态卡**；设备没连上时页面照常工作 | §9.0.5 离线优先 |
| 8 | **不用设备自述的「充电中」当事实**（该字段在某些固件上恒为错） | 本功能**不展示充电状态**；将来要展示必须标「不可靠」 |
| 9 | 单位在 UI 层由枚举映射（core 不放 `"bpm"` 这类字符串） | §9.4「单位映射」 |
| 10 | 文案进 `core/resources` 现有两份 `strings.xml`（en + `values-zh-rCN`），三段式 `wear_*` | §9.0.6 文案总表 |
| 11 | 离线优先 | §9.0.5 |
| 12 | 不用颜色表达「好/坏」以外的意义；低电量/未同步用**文字 + 图标** | §9.0.3 色彩纪律 |
| 13 | 遵守 DEV §1.6：**core 层不放文案** | §9.0.7 映射落位 |

#### 9.0.2 视觉基线（只复用既有体系）

| 元素 | 取值 | 来源 |
| --- | --- | --- |
| 卡片 | `Surface`，`RoundedCornerShape(12.dp)`，`color = colorScheme.surface`，水平外边距 **12dp**，卡间垂直间距 **8dp** | `RecordingScreen.kt` 的 `recstats` 卡 |
| 设置页分组卡 | `Surface` + `BorderStroke(1.dp, outlineVariant)` + 12dp 圆角；组标题 13sp Medium `onSurfaceVariant`；行标题 15sp `onSurface`；行高 ≥ 48dp；行间 `HorizontalDivider(outlineVariant)` | `SettingsScreen.kt` 的 `SettingsGroupCard` |
| 主色 / 危险 / 警告 | `primary #2F80ED` / `error #E24B4A` / `tertiary #639922`（低电量用 `tertiaryContainer`） | `GhColors` |
| 中性 | `surface / surfaceVariant / onSurface / onSurfaceVariant / outline / outlineVariant` | `GhTheme` |
| 圆角 | 卡片/按钮 12dp，小标签 10dp，状态胶囊 6dp，大胶囊 999dp | `--r-card / --r-btn` |
| 字号阶梯 | 心率数值 **32sp ExtraBold**；血氧/电量数值 **20sp SemiBold**；单位 **11–12sp Normal onSurfaceVariant**；指标标签 **11sp onSurfaceVariant**；设备名 **14sp Medium**；状态行 **12sp onSurfaceVariant**；状态胶囊 **11sp SemiBold** | 对齐 `RecordingScreen` 的 `BigStat`(32/24) / `SmallStat`(16/10) 与原型 `.recstats .big` |
| 数字 | 数值用**等宽数字**（`fontFeatureSettings = "tnum"`），避免每秒跳动时宽度抖动 | 原型 `.recstats .big` 同理 |

**深色主题纪律（重要）**

- 一律用 `MaterialTheme.colorScheme.*`，**禁止**在新代码里写 `GhColors.TagOrangeBg` / `GhColors.TagOrangeFg`。
  `GhColors.*` 是**编译期浅色常量**（`GhTheme.kt` 注释已写明），深色下不会变。仓库里 `RecordingScreen.StatusBanner` 就是这么写的 —— **新代码不要照抄这个坑**。
- 低电量用 `tertiaryContainer / onTertiaryContainer`；不可用用 `errorContainer / onErrorContainer`；已连接用 `primaryContainer / onPrimaryContainer`；其余一律中性。

#### 9.0.3 状态词汇表（**唯一口径**，三屏共用）

> 记录页状态行、设备列表行副标题、设备详情页状态行，三处**必须**用同一批 key、同一批图标。
> 实现上只允许有一份映射函数（§9.0.7）。

| 领域枚举 | 中文（状态行整句） | English | 图标 | 语气色 |
| --- | --- | --- | --- | --- |
| `READY` | 已连接，数值实时更新 | Connected, values are live | `Icons.Filled.BluetoothConnected` | 中性 |
| `IDLE` | 未连接，指标暂不可用 | Not connected, metrics unavailable | `Icons.Filled.BluetoothDisabled` | 中性 |
| `DISCOVERING` | 正在搜索设备… | Searching for devices… | `Icons.Filled.BluetoothSearching` | 中性 |
| `CONNECTING` | 正在连接… | Connecting… | `Icons.Filled.Bluetooth` | 中性 |
| `SYNCING_CLOCK` | 正在同步设备时间，完成前不显示数值 | Syncing device time, values appear once it is synced | `Icons.Filled.Schedule` | 中性 |
| `RECONNECTING` | 重连中，指标暂不可用 | Reconnecting, metrics unavailable | `Icons.Filled.Sync` | 中性 |
| `UNAVAILABLE` | 不可用：{原因} | Unavailable: {reason} | `Icons.Filled.ErrorOutline` | `error` |

**不可用原因 → 短句 + 行动句**（原因由驱动判定，UI 只负责映射；行动句 = 用户下一步该做什么）

| `DeviceReason` | 短句 | 行动句 | 图标 |
| --- | --- | --- | --- |
| `PERMISSION_MISSING` | 没有蓝牙权限 | 在系统设置里允许「附近设备」 | `Icons.Filled.Lock` |
| `ADAPTER_OFF` | 蓝牙已关闭 | 打开手机蓝牙后再试 | `Icons.Filled.BluetoothDisabled` |
| `NOT_DISCOVERABLE` | 扫不到设备 | 让设备靠近手机，并确认它已经开机 | `Icons.Filled.SearchOff` |
| `NOT_PAIRED` | 设备还没有配对 | 先在设备的官方 App 里完成配对 | `Icons.Filled.LinkOff` |
| `NOT_BOUND_TO_THIS_PHONE` | 设备绑在另一台手机上 | 先在原来那台手机上解绑 | `Icons.Filled.PhoneAndroid` |
| `HOST_OCCUPIED` | 设备正被其他应用占用 | 关掉占用它的应用后再试 | `Icons.Filled.Apps` |
| `DEVICE_NOT_POWERED` | 设备当前没有在工作 | 确认设备已开机并连接；仍不可用可能是设备故障 | `Icons.Filled.PowerOff` |
| `UNSUPPORTED` | 这个固件版本还不支持 | 在设备的官方 App 里升级固件后再试 | `Icons.Filled.ReportProblem` |
| `UNKNOWN` | 暂时用不了 | 稍后再试，或换一台设备 | `Icons.Filled.HelpOutline` |

**设备侧提示（与连接状态并列，不改连接状态）**

| 提示 | 中文 | English | 图标 | 语气 |
| --- | --- | --- | --- | --- |
| 低电量（≤ 20%） | 电量偏低，只剩 {n}% | Low battery, only {n}% left | `Icons.Filled.BatteryAlert` | `tertiary` |
| 未佩戴 | 设备没有佩戴，戴好后会自动恢复 | Device not being worn, it resumes once you put it on | `Icons.Filled.WatchOff`（无则自绘） | `tertiary` |

> 图标若当前 `material-icons-extended` 版本没有，按 `feature/recording/RecordingMarkerIcons.kt` 的既有做法自绘 `ImageVector`（该文件就是自绘图标），**不要用 emoji 或文字符号代替**。

#### 9.0.4 数值占位符规则（硬规则）

| 规则 | 说明 |
| --- | --- |
| 任何**不可信 / 过期 / 未上报 / 未同步**的数值，一律显示 `—` | 键：`wear_metric_placeholder` = `—` |
| **绝不**显示冻结的旧值、绝不显示估算值、绝不显示 0 代替缺失 | 领域侧 `HealthSample.value` 可空；UI 侧 `null → —` |
| 占位符 `—` 用 `onSurfaceVariant` 着色，**字重与字号不变** | 让「没有值」与「有值」一眼可分，且不靠颜色单独传达 |
| 与既有 `common_stat_unknown`（`--`）**分开** | 既有 `--` 用于步数等历史指标；本功能统一用单个破折号 `—`，避免同屏两种占位符 |
| 新鲜度窗口 | 心率 **10 s**、血氧 **30 s**、电量走**快照策略**（§9.2）；断链 / 停止测量 / 时钟未同步 ⇒ **立即过期** |
| 电量在记录页 | 与其它指标同规则：**未连接 / 重连中 / 时钟未同步 ⇒ 电量也显示 `—`**（旧电量是冻结值） |

#### 9.0.5 离线优先

- 设备没连上、没配对、没权限，**记录页与设置页的其余部分完全照常工作**。
- BLE 扫描/连接**不得**阻塞 UI 线程，不得让记录页出现 loading 遮罩。
- 连接会话与记录会话**解耦**（§7.3）：健康数据走独立 `StateFlow<HealthSnapshot?>`，UI 侧 `combine`。
- 记录页的设备卡**纯展示，无操作按钮** —— 徒步中不该把人引到设置页。

#### 9.0.6 文案键总表（`wear_*` 三段式）

> 命名 `<域>_<对象>_<用途>`，域固定 `wear`。**中文是默认 UI，English 是 fallback**；
> 两份 `strings.xml` 必须同一次提交（`checkStringKeys` 门禁 F-I18N-09 强制键集合一致）。

| 组 | 键前缀 | 用在 |
| --- | --- | --- |
| 页面标题 | `wear_device_page_title` `wear_device_detail_title` `wear_device_pair_title` | 各屏 appbar |
| 连接状态 | `wear_status_*`（7 个） | §9.0.3 状态表 |
| 不可用原因 | `wear_reason_*` / `wear_reason_*_fix`（9×2） | §9.0.3 原因表 |
| 设备提示 | `wear_notice_low_battery` `wear_notice_not_worn` | §9.0.3 提示表 |
| 指标 | `wear_metric_heart_rate` `wear_metric_spo2` `wear_metric_battery` `wear_unit_bpm` `wear_unit_percent` `wear_metric_placeholder` | §9.1 / §9.4 |
| 设备管理 | `wear_device_*` | §9.2 / §9.4 |
| 配对 | `wear_pair_*` | §9.3 |
| 隐私 | `wear_privacy_*` | §9.6 |

#### 9.0.7 映射落位（DEV §1.6 合规 + D-37 单一口径）

```
core:wearable/domain          DeviceConnectionState / DeviceReason / HealthCapability
        │  ← 纯枚举，无文案、无 Android 依赖
        ▼
core:wearable/ui/WearLabels.kt    ← 新增：枚举 → @StringRes（只产出资源 id，不产出文案）
        ▼
core/designsystem/component/wear/   ← 新增：Compose 视觉件
   WearStatusVisuals.kt    枚举 → ImageVector + tone
   WearStatusLine.kt       状态行
   WearStatusPill.kt       状态胶囊
   WearMetricBlock.kt      指标数值块
   WearCapabilityRow.kt    能力明细行
        ▲
 feature/recording (记录页卡)  ·  feature/settings (设备页/配对页/详情页)
```

**纪律**

- **禁止**在 `core:wearable` 里写中英文面量（DEV §1.6）。`WearLabels` 只返回 `R.string.wear_*` 的 id。
- **禁止**在 `feature:recording` 与 `feature/settings` 各写一份状态映射 —— 那是第二份口径（D-37），必须共用。
- `feature/settings` 需新增依赖 `core:data`（拿健康数据/设备仓储）与 `core:wearable`。

### 9.1 记录页 · 设备指标卡

#### 目的与入口

- **目的**：徒步中一眼看到设备的心率/血氧/电量，以及**这个数字现在能不能信**。
- **入口**：无入口 —— 记录页内的常驻卡片。
- **可见条件（三者全满足才画）**：
  1. 至少配对了一台设备；
  2. 「采集健康数据」开关为开；
  3. 记录会话已开始（`SessionState.Active`）。

  任一不满足 ⇒ **整张卡不画**（不留空状态占位、不留占位灰块）。

#### 布局结构

```
记录页纵向栈（既有顺序不变，本卡插在第 2 与第 3 块之间）
┌ 地图（weight 1f，浮层 appbar 胶囊 + 异常状态行 + 暂停胶囊）
├ recstats 卡（主区 2 项 + 次区 6 宫格）        ← 既有
┣ ★ 设备指标卡                                    ← 本次新增
│ ┌──────────────────────────────────────────┐
│  │ [状态图标 16dp] 设备名 14sp Medium (weight 1f) │
│  │  ───────────────────────────────────────  │  ← 1dp outlineVariant 分隔线
│  │  心率块        血氧块        电量块          │  ← 3 列等宽
│  │  32sp/EB      20sp/SB       20sp/SB         │
│  │  bpm          %             %               │
│  │  心率          血氧          电量             │
│  │  ───────────────────────────────────────  │  ← 分隔线（仅在有状态行时画）
│  │  [图标 14dp] 状态行 12sp                      │  ← 永远存在
│  └──────────────────────────────────────────┘
├ 关联计划 / 校准海拔 / 轨迹点数 行                ← 既有
└ recctrl 四键控制条 ← 既有
```

**关键尺寸关系（比例，不写死像素）**

- 设备卡高度 ≈ recstats 卡的 **55%~70%**；三列等宽，靠 `weight(1f)` 均分。
- 心率数值 ≈ 血氧/电量数值的 **1.6 倍**（32 : 20）；单位字号 ≈ 数值的 **0.35~0.4 倍**，与数值**基线对齐**（不是底部对齐）。
- 设备名与状态行之间、指标行与状态行之间各一条 1px `outlineVariant` 分隔线。
- 卡片外边距与 recstats 卡一致：水平 12dp，卡间 8dp。

**状态行永远存在**（刻意设计：避免用户看到「三个破折号」却不知道为什么）。
内容 = §9.0.3 的**整句**。例外：`READY` 时仍显示「已连接，数值实时更新」（一句话交代数据是活的）。

#### 组件清单

| 组件 | 位置 | 职责 | 复用/新增 |
| --- | --- | --- | --- |
| `WearDeviceCard` | `feature/recording` | 记录页设备指标卡 | **新增** |
| `WearMetricBlock` | `core/designsystem/component/wear` | 指标块：数值 + 单位 + 标签；`null` 显示 `—` | **新增**（不直接复用 `RecordingScreen` 的 private `BigStat`/`SmallStat`，但**沿用其字号阶梯**） |
| `WearStatusLine` | 同上 | 状态行：图标 + 文案 + 语气色 | **新增**（**不要**复用 `RecordingScreen.StatusBanner` —— 它写死 `GhColors.TagOrangeBg`，深色不跟随；且语义是「采集异常」而非「设备状态」） |
| `WearStatusVisuals` | 同上 | 枚举 → 图标 + 语气 | **新增** |
| 既有 `Surface` / `HorizontalDivider` / `Icon` / `Text` | Material3 | — | **复用** |
| 既有 `core:data` 的 `HealthSnapshot` | `core:data` | 状态 + 最新样本来源 | **复用**（§7.3 已定） |

#### 状态矩阵

> **「—」= 该指标此刻不可信**。所有非 `READY` 状态 ⇒ 三个指标全部 `—`（电量的旧读数同样是冻结值）。

| 状态 | 指标（心率/血氧/电量） | 状态行文案 | 图标 | 可用操作 |
| --- | --- | --- | --- | --- |
| 未连接 `IDLE` | `—` / `—` / `—` | 未连接，指标暂不可用 | BluetoothDisabled | 无（纯展示） |
| 扫描中 `DISCOVERING` | `—` / `—` / `—` | 正在搜索设备… | BluetoothSearching | 无 |
| 连接中 `CONNECTING` | `—` / `—` / `—` | 正在连接… | Bluetooth | 无 |
| **正在同步设备时间** `SYNCING_CLOCK` | `—` / `—` / `—` | 正在同步设备时间，完成前不显示数值 | Schedule | 无 |
| **已连接可用** `READY` | 实时值 / 实时值 / 实时值 | 已连接，数值实时更新 | BluetoothConnected | 无 |
| **重连中** `RECONNECTING` | `—` / `—` / `—` | 重连中，指标暂不可用 | Sync | 无 |
| 不可用（原因 R） | `—` / `—` / `—` | 不可用：{R 短句} | ErrorOutline | 无（去设置页处理） |
| 已连接 + 低电量 | 正常值 | 状态行**下追加第二行**：电量偏低，只剩 68% | BatteryAlert | 无 |
| 已连接 + 未佩戴 | 正常值（若设备仍在上报）／未上报则 `—` | 状态行**下追加第二行**：设备没有佩戴，戴好后会自动恢复 | WatchOff | 无 |
| 采集开关关闭 | **整卡不画** | — | — | — |
| 无设备 | **整卡不画** | — | — | — |

> 状态行最多 **2 行**（连接状态 + 一条设备侧提示）。两条设备侧提示同时出现时，只显示更严重的一条（低电量 > 未佩戴）。

#### 文案表

| 键 | 中文 | English | 备注 |
| --- | --- | --- | --- |
| `wear_metric_heart_rate` | 心率 | Heart rate | |
| `wear_metric_spo2` | 血氧 | Blood oxygen | 不用 SpO₂，避免术语 |
| `wear_metric_battery` | 电量 | Battery | |
| `wear_unit_bpm` | bpm | bpm | |
| `wear_unit_percent` | % | % | |
| `wear_metric_placeholder` | — | — | 占位符（**不是** `--`） |
| `wear_status_ready` | 已连接，数值实时更新 | Connected, values are live | |
| `wear_status_idle` | 未连接，指标暂不可用 | Not connected, metrics unavailable | |
| `wear_status_discovering` | 正在搜索设备… | Searching for devices… | |
| `wear_status_connecting` | 正在连接… | Connecting… | |
| `wear_status_syncing_clock` | 正在同步设备时间，完成前不显示数值 | Syncing device time, values appear once it is synced | |
| `wear_status_reconnecting` | 重连中，指标暂不可用 | Reconnecting, metrics unavailable | |
| `wear_status_unavailable` | 不可用：%1$s | Unavailable: %1$s | %1$s = 原因短句 |
| `wear_notice_low_battery` | 电量偏低，只剩 %1$d%% | Low battery, only %1$d%% left | 阈值 ≤20% |
| `wear_notice_not_worn` | 设备没有佩戴，戴好后会自动恢复 | Device not being worn, it resumes once you put it on | |

#### 交互要点

- **卡片整体不可点**。徒步中不把用户引到设置页。
- 数值随流刷新（心率约 1 Hz），刷新**不得**引起卡片高度跳动（等宽数字 + `maxLines=1`）。
- 状态切换时**只换文案与图标**，不重排布局（状态行预留 1 行 + 可选第 2 行）。
- 用户停止记录 ⇒ 卡片随会话消失，不残留。
- 设备在记录中途断开 ⇒ 立刻切到 `RECONNECTING`，三个指标**同时**变 `—`（不允许心率还停在那里）。

#### ASCII 线框

```
┌──────────────────────────────────────────────────────────┐
│ ╭──────────────────────────────────────────────────────╮ │
│ │  地图（红色轨迹 / POI / 定位按钮）                     │ │
│ │  ╭────────╮  线路名 03/04              提醒: 开      │ │
│ │  │ 🔍    │                                         │ │
│ │  ╰────────╯  ⚠ 正在搜索 GPS 信号…                   │ │
│ ╰──────────────────────────────────────────────────────╯ │
│ ╭──────────────────────────────────────────────────────╮ │
│ │  3.24                  01:12:05                       │ │
│ │  距离(km)               运动时长                        │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │  +820     96     112     2.4 12:40    8.1        │ │
│ │  累计爬升  海拔   速度    配率    轨迹点    坡度         │ │
│ ╰──────────────────────────────────────────────────────╯ │
│ ╭──────────────────────────────────────────────────────╮ │
│ │  ⌚  智能手环 A5                                         │ │  ★ 设备指标卡
│ │ ──────────────────────────────────────────────────── │ │
│ │      72            97            68                   │ │
│ │      bpm           %             %                     │ │
│ │      心率          血氧          电量                   │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │  ⟳  重连中，指标暂不可用                                │ │
│ ╰──────────────────────────────────────────────────────╯ │
│  关联计划线路   校准海拔                      轨迹点 142   │
│ ╭─────────┬─────────┬─────────┬─────────╮               │
│ │  打点   │  暂停   │  登顶   │  停止   │               │
│ ╰─────────┴─────────┴─────────┴─────────╯               │
└──────────────────────────────────────────────────────────┘

没配对设备 / 采集开关关闭 → 上面这张卡整块不存在（地图直接接 recstats）
```

### 9.2 设置 → 健康设备（设备管理列表）

#### 目的与入口

- **目的**：管理已配对的设备：看状态、加设备、进详情、解绑。
- **入口**：设置页新增分组「健康设备」→ 分组卡内一行「健康设备」→ 进本页。返回回设置页。

#### 布局结构

```
appbar：‹ 返回 ｜ 标题「健康设备」
├ [采集关闭提示条]（仅当「采集健康数据」为关时出现；一行说明 + 「去开启」）
├ 设备列表卡（每台设备一个列表行；无设备时整块换成空状态）
│   └ 设备行（对齐原型 .list-item）
│       ┌ 图标块 46dp 圆角 10dp（surfaceVariant 底 + 通用设备图标）
│       ├ 主区（weight 1）
│       │   ├ 设备名 15sp SemiBold（maxLines 1）
│       │   ├ 状态行 12sp（图标14dp + §9.0.3 整句）      ← 与记录页同一句
│       │   └ 摘要行 12sp onSurfaceVariant：「型号 X · 固件 1.8 · 电量 68%」
│       └ 右箭头 18dp onSurfaceVariant
├ 空状态块（仅当无设备时替换上面的列表卡）
│   └ 图标 64dp ｜ 标题 16sp SemiBold ｜ 说明 13sp ｜ 两个按钮
└ 底部操作区（.acts 两列等宽网格；有设备时出现）
    「添加设备」(pri，整行)
```

**关键尺寸关系**

- 设备行高 ≥ **64dp**（比设置页普通行高，因为有三行文字）；行内左右内边距 13–14dp，行间距 12dp。
- 状态行字号 12sp —— 与摘要行同字号，靠**图标 + 文字**区分，不靠颜色。
- 摘要行最多 3 个字段，超出用 `·` 分隔并允许换行。

#### 组件清单

| 组件 | 位置 | 职责 | 复用/新增 |
| --- | --- | --- | --- |
| `SettingsGroupCard` / `GroupDivider` | `feature/settings/SettingsScreen.kt` | 分组卡骨架 | **复用**（需把 `private` 提升为 `internal`） |
| `SettingsActionRow` | 同上 | 「带右箭头的行动行」 | **复用**（提升为 `internal`） |
| `WearDeviceListItem` | `feature/settings` | 设备列表行 | **新增** |
| `WearStatusLine` | `core/designsystem/component/wear` | 状态行（**与记录页同一件**） | **复用** |
| `WearStatusPill` | 同上 | 状态胶囊（列表行右侧用胶囊版；记录页用整句版） | **新增** |
| 既有 `Surface` / `Icon` / `Text` / `KeyboardArrowRight` | Material3 | — | **复用** |

#### 状态矩阵

| 页面状态 | 呈现 | 文案 | 可用操作 |
| --- | --- | --- | --- |
| **没有任何设备** | 空状态块（图标 + 标题 + 说明 + 一个按钮）；底部操作区**不出现** | 见文案表 | 添加设备 |
| 有设备，全部正常 | 列表卡；每行状态行 = 「已连接，数值实时更新」 | — | 点行进详情 |
| 有设备，某台不可用 | 该行状态行 = 「不可用：{原因}」+ 行动句作为第二行（12sp onSurfaceVariant） | — | 点行进详情 |
| 有设备，某台重连中 | 该行状态行 = 「重连中，指标暂不可用」 | — | 点行进详情 |
| **采集开关关闭** | 顶部提示条 + 列表照常显示（配对 ≠ 采集）；行内摘要不显示电量 | 「健康数据采集已关闭」 | 去开启（跳隐私分组） |
| 电量从未读到过 | 摘要行「电量 —」 | — | 点行进详情 |
| 电量是旧读数 | 摘要行「电量 68%」+ 末尾「· 读取于 14:32」 | — | — |
| **没有任何可用能力** | 列表照常显示该设备；摘要行「已支持 0 项」；详情页显示能力空状态 | — | 点行进详情 |

> **电量在列表页的特殊规则**：列表页显示的是「**最近一次读到**的电量」，与记录页的实时口径不同。
> 因此必须**带读取时间**（`· 读取于 14:32`），超过快照有效期（建议 **30 分钟**）或从未读到 ⇒ 显示 `—`。
> 这样才不违反「不显示冻结的数字」：它不是伪装成实时值，而是**带时间戳的历史读数**。

#### 文案表

| 键 | 中文 | English |
| --- | --- | --- |
| `wear_settings_group` | 健康设备 | Health devices |
| `wear_settings_entry` | 健康设备 | Health devices |
| `wear_settings_entry_desc` | 配对手环、戒指或手表，把心率和血氧带进记录 | Pair a band, ring or watch to bring heart rate and blood oxygen into your hikes |
| `wear_device_page_title` | 健康设备 | Health devices |
| `wear_device_list_empty_title` | 还没有配对的设备 | No device paired yet |
| `wear_device_list_empty_desc` | 配对手环、戒指或手表，把心率和血氧带进记录。 | Pair a band, ring or watch to bring heart rate and blood oxygen into your hikes. |
| `wear_device_pair` | 添加设备 | Add device |
| `wear_device_add` | 添加设备 | Add device |
| `wear_device_model` | 型号 | Model |
| `wear_device_firmware` | 固件版本 | Firmware |
| `wear_device_battery` | 电量 | Battery |
| `wear_device_connection` | 连接状态 | Connection |
| `wear_battery_read_at` | 读取于 %1$s | Read at %1$s |
| `wear_capability_count` | 已支持 %1$d 项 | %1$d supported |
| `wear_privacy_off_notice` | 健康数据采集已关闭 | Health data collection is off |
| `wear_privacy_off_notice_action` | 去开启 | Turn on |

#### 交互要点

- 点设备行 → 进**设备详情页**（§9.4）；点右箭头同效。
- 「添加设备」→ 进**配对流程页**（§9.3）。
- 空状态下只有一个按钮「添加设备」(pri, 实心)。文案不写营销词（「一键连接」之类一律不用）。
- 采集关闭提示条：点「去开启」→ 跳隐私分组并把开关滚进视野。
- **长按**设备行**不做任何事**（避免误触解绑）。解绑只在详情页，且要二次确认。

#### ASCII 线框

```
┌──────────────────────────────────────────────────────────┐
│ ‹   健康设备                                              │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ ⓘ 健康数据采集已关闭                        [ 去开启 ] │ │  ← 仅关闭时出现
│ └──────────────────────────────────────────────────────┘ │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ ┌────┐  智能手环 A5                        已连接   › │ │
│ │ │ ⌚  │  ✓ 已连接，数值实时更新                        │ │
│ │ └────┘  型号 Smart Ring 01 · 固件 1.8 · 电量 68%      │ │
│ │         ♥ 血氧 电量                       已支持 3 项  │ │
│ ├──────────────────────────────────────────────────────┤ │
│ │ ┌────┐  运动手环                           不可用   › │ │
│ │ │ ⌚  │  ⚠ 不可用：设备绑在另一台手机上                │ │
│ │ └────┘  先在原来那台手机上解绑                        │ │
│ │         型号 Band 3 · 固件 2.1 · 电量 —   已支持 2 项 │ │
│ └──────────────────────────────────────────────────────┘ │
│                                                          │
│              （无设备时的空状态）                         │
│                     [ 表带图标 64dp ]                    │
│                  还没有配对的设备                         │
│      配对手环、戒指或手表，把心率和血氧带进记录。          │
│                 [ ＋ 添加设备 ]                           │
│                                                          │
│ ┌──────────────────────────────────────────────────────┐ │
│ │                    ＋ 添加设备                        │ │  ← 有设备时出现
│ └──────────────────────────────────────────────────────┘ │
└──────────────────────────────────────────────────────────┘
```

### 9.3 配对流程

#### 目的与入口

- **目的**：把一台手环/戒指/手表认领到本机，并在**说不清为什么失败**的时候说清原因。
- **入口**：健康设备页 → 「添加设备」。
- **形态**：**整页**（不是对话框）。扫描可能要几十秒、可能要跳系统设置，Dialog 装不下。

#### 布局结构（四个子态，同一页按状态切换内容）

```
【A 权限态】
  居中块：图标 64dp ｜ 标题 16sp SemiBold ｜ 说明 13sp ｜ 说明2 12sp
  操作区：[ 允许扫描 ](pri, 整行) / [ 去系统设置 ](ghost, 整行)

【B 扫描中】
  居中块：转圈 32dp ｜ 标题 15sp ｜ 提示 12sp
  已发现列表（每行：图标 40dp + 名称 15sp + 信号 12sp + 「配对」按钮）
  底部：[停止搜索 ](gray, 整行)

【C 配对中】
  居中块：转圈 32dp ｜ 「正在配对…」15sp ｜ 设备名 13sp ｜ 提示 12sp
  （无按钮；返回键 = 取消配对）

【D 配对失败】
  居中块：⚠ 64dp ｜ 标题「配对失败」16sp ｜ 原因 13sp ｜ 行动句 12sp
  操作区：[ 重试 ](pri) / [ 返回 ](gray)
```

**关键尺寸关系**

- 居中块上下留白 ≥ 48dp；图标 64dp 与标题间距 16dp；标题与说明间距 8dp。
- 按钮区用原型 `.acts` 的两列等宽网格；只有一个按钮时独占整行。
- 扫描列表项高度 ≥ 56dp（比设置行高，因为右侧有按钮）。

#### 组件清单

| 组件 | 位置 | 职责 | 复用/新增 |
| --- | --- | --- | --- |
| `WearPairingScreen` | `feature/settings` | 配对流程页（四个子态） | **新增** |
| `WearPairingViewModel` | `feature/settings` | 状态机：权限 → 扫描 → 配对 → 成功/失败 | **新增** |
| `WearStatusLine` / `WearStatusPill` | `core/designsystem/component/wear` | 扫描中/配对中复用同一套图标语义 | **复用** |
| 既有 `CircularProgressIndicator` / `Button` / `OutlinedButton` / `TextButton` | Material3 | — | **复用** |
| 既有 `common_action_cancel` / `common_action_retry` / `common_action_grant` / `common_action_settings` | `core/resources` | 取消 / 重试 / 去授权 / 去设置 | **复用**（不要新造同义 key） |

#### 状态矩阵

| 子态 | 呈现 | 文案 | 可用操作 |
| --- | --- | --- | --- |
| **权限请求**（`BLUETOOTH_SCAN`/`CONNECT` 未授予） | A 权限态 | 「需要蓝牙权限」+ 说明 + Android ≤30 的精确位置提示 | 允许扫描 / 去系统设置 |
| 权限被永久拒绝 | A 权限态，主按钮变成「去系统设置」 | 同上 | 去系统设置 / 返回 |
| **扫描中** | B：转圈 + 已发现列表（实时追加） | 「正在搜索附近的设备…」+「请戴上设备，并让它靠近手机。」 | 停止搜索 / 点某台设备配对 |
| **扫不到**（超时或用户停止） | B 空列表 → 空态块（图标 64 + 标题 + 说明） | 「没找到设备」+「确认设备已开机、没有被其他应用占用，然后重新搜索。」 | 重新搜索 / 返回 |
| 找到设备 | B 列表追加行 | 「找到 N 台设备」 | 点行 = 开始配对 |
| **配对中** | C | 「正在配对…」+设备名 +「如果设备有提示，请在它上面确认配对。」 | 返回 = 取消 |
| **配对失败** | D | 「配对失败」+ 原因 + 行动句 | 重试 / 返回 |
| 配对成功 | 自动返回健康设备页 + Toast「配对成功」 | — | — |
| 蓝牙关闭（扫描前检测到） | 复用 A 权限态骨架，标题换成「蓝牙已关闭」 | 「打开手机蓝牙后再试」 | 去设置（跳系统蓝牙设置）/ 返回 |

> **权限请求顺序**：Android 12+ 先弹 `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` 系统框；
> Android ≤11 还需要「精确位置」—— 教训 8（只有大致位置 ⇒ 扫不到任何设备且**无提示**）。
> 所以 A 态**必须**把这条写出来，否则用户会以为自己没操作对。

#### 文案表

| 键 | 中文 | English |
| --- | --- | --- |
| `wear_device_pair_title` | 添加设备 | Add device |
| `wear_device_pair` | 添加设备 | Add device |
| `wear_pair_permission_title` | 需要蓝牙权限 | Bluetooth permission needed |
| `wear_pair_permission_desc` | 搜索手环、戒指和手表需要「附近设备」权限。 | Searching for a band, ring or watch needs the "Nearby devices" permission. |
| `wear_pair_permission_location_hint` | 在 Android 11 及更早的系统上，定位权限要改成「精确位置」，否则扫不到任何设备。 | On Android 11 and earlier, location must be set to "Precise", or no device can be found. |
| `wear_pair_permission_allow` | 允许扫描 | Allow scanning |
| `wear_pair_permission_open_settings` | 去系统设置 | Open settings |
| `wear_pair_scanning_title` | 正在搜索附近的设备… | Searching for nearby devices… |
| `wear_pair_scanning_hint` | 请戴上设备，并让它靠近手机。 | Put the device on and keep it close to your phone. |
| `wear_pair_found_count` | 找到 %1$d 台设备 | Found %1$d device(s) |
| `wear_pair_signal` | 信号 %1$d | Signal %1$d |
| `wear_pair_stop` | 停止搜索 | Stop search |
| `wear_pair_pairing` | 正在配对… | Pairing… |
| `wear_pair_pairing_hint` | 如果设备有提示，请在它上面确认配对。 | If the device asks, confirm the pairing on it. |
| `wear_pair_failed_title` | 配对失败 | Pairing failed |
| `wear_pair_failed_hint` | 设备可能已经被另一台手机占用，或需要你先在它的官方 App 里完成配对。 | The device may be taken by another phone, or it may need to be paired in its own app first. |
| `wear_pair_empty_title` | 没找到设备 | No device found |
| `wear_pair_empty_desc` | 确认设备已开机、没有被其他应用占用，然后重新搜索。 | Make sure the device is on and not used by another app, then search again. |
| `wear_pair_success` | 配对成功 | Paired |

#### 交互要点

- 进入页面**先检查权限**，再开始扫描 —— 不做「扫了半天才弹权限」。
- 扫描到设备**实时追加**到列表，不做「扫完再一次性显示」（用户要看到进展）。
- 点设备行 ⇒ 进入「配对中」；若设备需要官方 App 确认，提示句说明这一点。
- 返回键：扫描中 ⇒ 停止扫描并回上一页；配对中 ⇒ 取消配对并回上一页。
- 配对成功 ⇒ Toast「配对成功」+ 自动回健康设备页。
- **不承诺做不到的事**：设备没开机 / 没佩戴 / 有故障时扫不到是正常的；扫不到时按 `DEVICE_NOT_POWERED` 行动句提示，不臆测原因。

#### ASCII 线框

```
【A 权限态】
┌──────────────────────────────────────────────────────────┐
│ ‹   添加设备                                              │
│                       [ 🔒 64dp ]                        │
│                    需要蓝牙权限                           │
│        搜索手环、戒指和手表需要「附近设备」权限。          │
│   在 Android 11 及更早的系统上，定位权限要改成             │
│   「精确位置」，否则扫不到任何设备。                       │
│            ┌────────────────────────────┐              │
│            │        允许扫描             │              │
│            └────────────────────────────┘              │
│                  去系统设置                              │
└──────────────────────────────────────────────────────────┘

【B 扫描中】
┌──────────────────────────────────────────────────────────┐
│ ‹   添加设备                                              │
│                      [ ⟳ 32dp ]                          │
│              正在搜索附近的设备…                          │
│            请戴上设备，并让它靠近手机。                    │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ ┌────┐  智能手环 A5          信号 -58 [ 配对 ]  │ │
│ │ └────┘                                             │ │
│ └──────────────────────────────────────────────────────┘ │
│            ┌────────────────────────────┐              │
│            │        停止搜索             │              │
│            └────────────────────────────┘              │
└──────────────────────────────────────────────────────────┘

【D 配对失败】
┌──────────────────────────────────────────────────────────┐
│ ‹   添加设备                                              │
│                       [ ⚠ 64dp ]                         │
│                      配对失败                             │
│      设备可能已经被另一台手机占用，或需要你先在它的        │
│                 官方 App 里完成配对。                     │
│      ┌────────────────┬────────────────┐                │
│      │      返回      │      重试      │                │
│      └────────────────┴────────────────┘                │
└──────────────────────────────────────────────────────────┘
```

### 9.4 设备详情页

#### 目的与入口

- **目的**：看清这台设备是什么、能读什么、现在什么状态；以及**解绑**。
- **入口**：健康设备页 → 点设备行（或右箭头）。

#### 布局结构

```
appbar：‹ 返回 ｜ 标题「设备详情」
├ 头部卡（Surface，12dp）
│ 设备名 16sp Medium ｜ 右侧状态胶囊（11sp）
│   状态行 12sp（图标 + §9.0.3 整句）      ← 与记录页同一句
│   （不可用时追加一行 12sp 行动句）
├ 设备信息卡（SettingsGroupCard 形态）
│   型号            Smart Ring 01
│   固件版本        1.8
│   连接状态        已连接
│   设备标识        只留在本机，不导出
├ 可用指标卡（SettingsGroupCard 形态）
│   标题行：可用指标                已支持 3 项
│   ├ ♥ 心率          72 bpm        实时
│   ├ 🫁 血氧          97 %          实时
│   └ 🔋 电量          68 %          按需读取 · 读取于 14:32
│   说明行（12sp onSurfaceVariant）：没有列出的指标，这台设备不支持。
└ 底部操作区：[ 解绑设备 ](error, 整行)
```

**关键尺寸关系**

- 「可用指标 N 项」与组标题**同一行**（标题左、计数右），计数 12sp `onSurfaceVariant`。
- 能力行：图标 16dp ｜ 名称 15sp（weight 1）｜ 当前值 15sp SemiBold ｜ 形态 12sp `onSurfaceVariant`。行高 ≥ 48dp。
- **电量不在设备信息卡里重复出现**（同一数值只出现一处）；它在「可用指标」的电量行里，带读取时间。

#### 组件清单

| 组件 | 位置 | 职责 | 复用/新增 |
| --- | --- | --- | --- |
| `WearDeviceDetailScreen` | `feature/settings` | 详情页 | **新增** |
| `WearCapabilityRow` | `core/designsystem/component/wear` | 能力明细行（图标 + 名称 + 值 + 形态） | **新增** |
| `WearStatusLine` / `WearStatusPill` | 同上 | 与记录页同一件 | **复用** |
| `WearMetricBlock` | 同上 | 若能力行要复用数值块样式则复用 | **复用** |
| `SettingsGroupCard` / `GroupDivider` | `feature/settings` | 分组卡骨架（提升为 `internal`） | **复用** |
| 既有 `AlertDialog` | Material3 | 解绑二次确认 | **复用** |
| 既有 `Formatters.timeText` | `core/common` | 读取时间格式化 | **复用** |

#### 状态矩阵

| 状态 | 设备信息卡 | 可用指标卡 | 底部 |
| --- | --- | --- | --- |
| 已连接可用 | 型号/固件/连接状态=已连接/设备标识 | 每项显示实时值 + 形态 | 解绑设备 |
| 未连接 | 连接状态=未连接 | 值全部 `—`，形态照常 | 解绑设备 |
| 重连中 | 连接状态=重连中 | 值全部 `—` | 解绑设备 |
| 正在同步设备时间 | 连接状态=正在同步设备时间 | 值全部 `—` | 解绑设备 |
| 不可用 | 连接状态=不可用 + **行动句行** | 值全部 `—` | 解绑设备 |
| **没有任何可用能力** | 正常 | **能力空状态**：图标 40dp + 「这台设备没有可用的健康指标」+「它能连上，但没有能读懂的健康数据。」；标题行计数写「已支持 0 项」 | 解绑设备 |
| 采集开关关闭 | 顶部追加提示条「健康数据采集已关闭」+「去开启」 | 值全部 `—` | 解绑设备 |
| 电量从未读到 | — | 电量行显示 `—`，形态「按需读取」 | 解绑设备 |
| 固件未知 | 固件版本 = `—` | — | 解绑设备 |
| 型号未知 | 型号 = `—` | — | 解绑设备 |
| 解绑确认中 | 弹窗覆盖 | — | — |

> **能力明细只列「已映射的健康能力」**（`HealthCapability` 里的 HEART_RATE / SPO2 / BATTERY / DEVICE_INFO）。
> 没列出来的能力**不是坏了，是不支持** —— 所以必须有「已支持 N 项」和那句说明。
> **表盘 / 通知 / 门禁卡等非健康能力位永远不列**（§3.1 已定）。

#### 文案表

| 键 | 中文 | English |
| --- | --- | --- |
| `wear_device_detail_title` | 设备详情 | Device details |
| `wear_device_info_section` | 设备信息 | Device information |
| `wear_device_model` | 型号 | Model |
| `wear_device_firmware` | 固件版本 | Firmware |
| `wear_device_battery` | 电量 | Battery |
| `wear_device_connection` | 连接状态 | Connection |
| `wear_device_identifier` | 设备标识 | Device identifiers |
| `wear_device_identifier_desc` | MAC、序列号等标识只留在本机，不导出也不上传。 | MAC address, serial number and similar identifiers stay on this phone. They are never exported or uploaded. |
| `wear_capability_section` | 可用指标 | Available metrics |
| `wear_capability_count` | 已支持 %1$d 项 | %1$d supported |
| `wear_capability_none_title` | 这台设备没有可用的健康指标 | This device has no health metrics |
| `wear_capability_none_desc` | 它能连上，但没有能读懂的健康数据。 | It connects, but there is no health data we can read. |
| `wear_capability_unlisted_hint` | 这里只列我们已经从这台设备读到的指标。 | Only the metrics we have read from this device are listed. |
| `wear_capability_unread_desc` | 还没读到这台设备支持哪些指标。点亮手表屏幕后再连一次。 | We have not read which metrics this device supports yet. Turn the watch screen on and connect again. |
| `wear_device_value_unread` | 未读取到 | Not read yet |
| `wear_capability_delivery_stream` | 实时 | Live |
| `wear_capability_delivery_snapshot` | 按需读取 | Read on demand |
| `wear_device_unbind` | 解绑设备 | Unbind device |
| `wear_device_unbind_confirm_title` | 解绑这台设备？ | Unbind this device? |
| `wear_device_unbind_confirm_body` | 解绑后 GoHiking 不再连接它，也不会再读到它的数据。 | GoHiking will stop connecting to it and stop reading its data. |
| `wear_device_unbind_done` | 已解绑 | Device unbound |

#### 交互要点

- **解绑是破坏性操作**，必须二次确认：`AlertDialog`，标题「解绑这台设备？」+ 说明正文（说清后果：不再连接、不再读到它的数据），确认按钮用 `error` 色「解绑设备」，取消用 `common_action_cancel`。
- 解绑成功 ⇒ Toast「已解绑」+ 回健康设备页，该设备行消失。
- 页面其它地方**不放**「解绑」快捷入口（列表行长按也不解绑）。
- 采集开关关闭时，页面上的「当前值」都变 `—`，但**能力明细照常列出**（能力是设备属性，与采不采集无关）。

#### ASCII 线框

```
┌──────────────────────────────────────────────────────────┐
│ ‹   设备详情                                              │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ ⌚  智能手环 A5                              已连接   │ │
│ │ ✓ 已连接，数值实时更新                                │ │
│ └──────────────────────────────────────────────────────┘ │
│                                                          │
│ 设备信息                                                  │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ 型号              Smart Ring 01                      │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │ 固件版本          1.8                                │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │ 连接状态          已连接                              │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │ 设备标识          只留在本机，不导出                  │ │
│ └──────────────────────────────────────────────────────┘ │
│                                                          │
│ 可用指标                                    已支持 3 项  │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ ♥  心率                     72 bpm          实时      │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │ 🫁  血氧                     97 %            实时      │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │ 🔋  电量                     68 %   按需读取·读取于14:32│ │
│ │ 没有列出的指标，这台设备不支持。                        │ │
│ └──────────────────────────────────────────────────────┘ │
│                                                          │
│ ┌────────────────────────────┐                          │
│ │        解绑设备（红）        │                          │
│ └────────────────────────────┘                          │
└──────────────────────────────────────────────────────────┘
```

### 9.5 记录详情 · 健康数据区块

> 这是**既有页面**（P-11 记录详情）上的**新增区块**，不是新页面。

#### 目的与入口

- **目的**：回看这次行程当时采到的设备数据（心率、血氧），以及数据来自哪台设备。
- **入口**：记录详情 → 概览 Tab（`feature/history/.../TripDetailScreen.kt:285` 的 `OverviewGrid(trip)` 之后）
- **可见条件**：该行程**有健康样本** ⇒ 没有任何样本 ⇒ **整块不出现**（不留空壳、不显示「—」）

#### 布局结构

复用详情页既有的指标形态（`TripDetailScreen.kt:715-766` `OverviewGrid`）：
一个 `Surface(tonalElevation = 2.dp, RoundedCornerShape(12.dp))`，内含

- 标题行：「健康数据」+ 右侧「来源：{设备名}」12sp `onSurfaceVariant`
- 指标行：每行两个（label 12sp `onSurfaceVariant` / value 14sp SemiBold），与 `OverviewGrid` 同款
  - 心率：平均 / 最高 / 最低（bpm）
  - 血氧：平均 / 最低（%）
- 曲线行（有序列时）：复用 `feature/history/.../Charts.kt` 的 **Vico** 形态
  （`AltitudeChartCard:49` 同款：`CartesianChartModelProducer` + `lineSeries` + `CartesianChartHost`，高 180.dp），
  x = 时间，y = bpm；无数据用 `ChartEmpty()`（:161）

> 汇总值由**查询时聚合**得出（AVG/MIN/MAX），`TripEntity` 不加列 ⇒ 不改动既有表结构（见 §8.1）。

#### 状态矩阵

| 情况 | 呈现 |
|---|---|
| 有心率 + 血氧 | 指标行 + 心率曲线 |
| 只有心率 | 指标行（心率三项）+ 曲线；**血氧行不出现**（不是显示「—」） |
| 有样本但值全不可信 | **整块不出现** |
| 该行程记录时「保存到运动记录」是关的 | **整块不出现**（没有样本可显示） |
| 设备后来解绑 | **不影响**已记录的数据（样本属于行程，不属于设备） |

#### 文案表

| 键 | 中文 | English |
|---|---|---|
| `wear_detail_health_title` | 健康数据 | Health data |
| `wear_detail_health_source` | 来源：%1$s | From %1$s |
| `wear_detail_health_hr_avg` | 平均心率 | Avg heart rate |
| `wear_detail_health_hr_max` | 最高心率 | Max heart rate |
| `wear_detail_health_hr_min` | 最低心率 | Min heart rate |
| `wear_detail_health_spo2_avg` | 平均血氧 | Avg blood oxygen |
| `wear_detail_health_spo2_min` | 最低血氧 | Min blood oxygen |
| `wear_detail_health_chart` | 心率变化 | Heart rate over time |

#### 交互要点

- **纯展示，不可编辑**（健康样本是观测数据，不是用户输入）
- 曲线随数据量自适应；样本极少（< 3 点）时**不画曲线**，只显示指标行
- 深色主题走 `MaterialTheme.colorScheme.*`（同 §9.7.2 纪律）
- 朗读顺序：标题 → 来源 → 各指标；指标朗读形如「平均心率 82 bpm」

### 9.6 隐私开关（健康数据采集）

#### 目的与入口

- **目的**：让用户能**一键关掉**健康数据采集，并且看得懂「关了之后会怎样」「数据存在哪」。
- **入口**：设置页新增分组「隐私」。**不放在健康设备页** —— 隐私归隐私、设备归设备，避免一页两种心智。
- 联动：健康设备页在开关关闭时显示顶部提示条「健康数据采集已关闭」+「去开启」。

#### 布局结构

```
设置页新增分组（放在「数据」之后、「其他」之前）
隐私
┌──────────────────────────────────────────────────────┐
│ 采集健康数据                          [ 开关 Switch ]  │  ← 15sp + M3 Switch
│ 关闭后不再连接手环、戒指或手表，也不会采集心率和血氧。  │  ← 12sp onSurfaceVariant，紧贴开关行下方
│ ──────────────────────────────────────────────────── │
│ 保存到运动记录                        [ 开关 Switch ]  │  ← 15sp + M3 Switch（默认开）
│ 记录时把心率、血氧等设备数据写进这次运动记录，          │  ← 12sp onSurfaceVariant
│ 之后能在记录详情里查看，并随记录一起导出。             │
│ 关掉后只在 App 打开时显示，不保存。                   │
│ ──────────────────────────────────────────────────── │
│ 设备标识                                              │  ← 15sp
│ MAC、序列号等标识只留在本机，不导出也不上传。            │  ← 12sp onSurfaceVariant
└──────────────────────────────────────────────────────┘
```

> ⚠️ **两个开关是两个维度**：「采集健康数据」管**连不连设备、采不采**；「保存到运动记录」管**采到的数据写不写进行程**。
> 「采集健康数据」关闭时，「保存到运动记录」**置灰不可用**并提示「需要先开启「采集健康数据」」。

**关键尺寸关系**

- 开关行沿用设置页的 `SwitchRow`（标题 15sp + `Switch`），**说明行紧贴在开关行下方**（`start 13dp / end 13dp / bottom 10dp`），与既有 `io_gpx` 说明行的写法一致。
- 说明块行高 ≥ 48dp；说明文字 12sp，行距 1.5。
- **两个开关都默认开**（尚未配对设备时不采集任何数据；采集必然发生在用户主动配对之后）。

#### 组件清单

| 组件 | 位置 | 职责 | 复用/新增 |
| --- | --- | --- | --- |
| 设置分组「隐私」 | `feature/settings/SettingsViewModel.buildGroups` | 新增分组 | **新增分组**，用既有 `SwitchRow` + 既有说明行写法 |
| `SwitchRow` | `feature/settings/SettingsScreen.kt` | 开关行 | **复用**（提升为 `internal`） |
| 说明行 | 同上（既有 `io_gpx` 说明行写法） | 纯文字块 | **复用写法** |
| `SettingItemUi.Switch` + `repository.setHealthCollectEnabled()` | `core/datastore` | 持久化开关 | **新增**（`AppSettings` 加 `healthCollectEnabled`，默认 true） |
| 健康设备页提示条 | `feature/settings` | 关闭时的提示 + 「去开启」 | **新增** |

#### 状态矩阵

| 开关 | 记录页 | 健康设备页 | 设备详情页 | 记录详情页 | 说明行 |
| --- | --- | --- | --- | --- | --- |
| **采集 = 开** | 有设备 ⇒ 画设备指标卡 | 正常显示 | 正常显示实时值 | — | 常驻 |
| **采集 = 关** | **不画**设备指标卡 | 顶部提示条 +「去开启」 | 顶部提示条；所有当前值 `—`；能力明细照常列出 | — | 第一段加一句「当前已关闭」 |
| **保存 = 开** | 同上（采集开着时） | — | — | 该行程有样本 ⇒ **显示「健康数据」区块** | 第二段常驻 |
| **保存 = 关** | 同上（采集开着时，实时值照常显示） | — | — | 该行程**无样本** ⇒ **整块不出现** | 第二段加一句「当前已关闭，不会写进行程」 |
| 采集 关 ⇒ 保存 | — | — | — | — | **保存开关置灰** + 「需要先开启「采集健康数据」」 |
| 从开→关 | 立刻断开连接、立刻停止采集 | 立即刷新 | 立即刷新 | 已写入的历史**不受影响** | — |
| 从关→开 | 若有设备，下一次记录开始时自动连接 | 提示条消失 | 恢复实时值 | 同上 | — |

> ⚠️ **两个开关都只影响「今后」**：已经写进行程的健康样本**不会**因为事后关掉开关而消失（数据属于行程，不属于设备）。

#### 文案表

| 键 | 中文 | English |
| --- | --- | --- |
| `wear_privacy_group` | 隐私 | Privacy |
| `wear_privacy_collect` | 采集健康数据 | Collect health data |
| `wear_privacy_collect_desc` | 关闭后不再连接手环、戒指或手表，也不会采集心率和血氧。 | When this is off, GoHiking stops connecting to your band, ring or watch and collects no heart rate or blood oxygen. |
| `wear_privacy_collect_desc_off` | 当前已关闭，不会连接任何设备。 | Currently off. No device is connected. |
| `wear_privacy_retention` | 保存到运动记录 | Save to hike |
| `wear_privacy_retention_desc` | 记录时把心率、血氧等设备数据写进这次运动记录，之后能在记录详情里查看，并随记录一起导出。关掉后只在 App 打开时显示，不保存。 | While recording, write heart rate, blood oxygen and other device data into this hike so you can review it in the trip details and export it with the trip. Turn this off to see the data only while the app is open, without saving it. |
| `wear_privacy_identifier` | 设备标识 | Device identifiers |
| `wear_privacy_identifier_desc` | MAC、序列号等标识只留在本机，不导出也不上传。 | MAC address, serial number and similar identifiers stay on this phone. They are never exported or uploaded. |
| `wear_privacy_off_notice` | 健康数据采集已关闭 | Health data collection is off |
| `wear_privacy_off_notice_action` | 去开启 | Turn on |

#### 交互要点

- 开关**即时生效**（写 DataStore + 立刻断连），不搞「下次启动生效」。
- 关闭开关**不弹二次确认**（这是让用户少收集数据的开关，不是危险操作）。
- **打开**开关不弹窗（说明就在旁边）。
- 隐私说明文案写在设置页上，**可被 PRD §9.5 的隐私披露条款直接引用**（同一批 key，不另写一份）。
- 「设备标识」这段要写清：MAC / 序列号 **本地留存、永不导出**（对应领域模型 `DeviceIdentity` 的约定）。
- 「保存到运动记录」关闭时**立即停止写入**，但**不删除**已经写进历史行程的样本（数据属于行程）。

#### ASCII 线框

```
设置页（在「数据」组之后）
┌──────────────────────────────────────────────────────────┐
│ 隐私                                                      │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ 采集健康数据                              [  ●─── ] │ │
│ │ 关闭后不再连接手环、戒指或手表，也不会采集心率和血氧。 │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │ 保存到运动记录                        [  ●─── ] │ │
│ │ 记录时把心率、血氧等设备数据写进这次运动记录，          │ │
│ │ 之后能在记录详情里查看，并随记录一起导出。             │ │
│ │ 关掉后只在 App 打开时显示，不保存。                   │ │
│ │ ──────────────────────────────────────────────────── │ │
│ │ 设备标识                                              │ │
│ │ MAC、序列号等标识只留在本机，不导出也不上传。            │ │
│ └──────────────────────────────────────────────────────┘ │
└──────────────────────────────────────────────────────────┘

（采集 = 关 时，「保存到运动记录」这一行置灰并显示「需要先开启「采集健康数据」」）
```

### 9.7 跨屏一致性与无障碍

#### 9.7.1 同一状态，措辞与图标必须完全一致

| 出现位置 | 呈现形式 | 来源 |
| --- | --- | --- |
| 记录页设备指标卡 | 状态行：图标 + §9.0.3 整句 | `WearStatusLine` |
| 健康设备页 · 设备行副行 | 图标 + **同一个整句** | `WearStatusLine` |
| 设备详情页 · 头部卡 | 图标 + **同一个整句**（+行动句） | `WearStatusLine` |
| 配对页 · 扫描中/配对中 | 图标 + 配对专用短句 | `WearStatusLine` |

- **同一 key、同一图标、同一句式**。记录页写「重连中」，设备页就不能写「正在重新连接」。
- 不可用原因：状态句里嵌**短句**；行动句只出现在**设备详情页**与**配对失败面板**（列表行放不下两行时只放短句）。
- 新增状态时，**先改 §9.0.3 的表，再改实现**；不允许在某个屏里临时造词。

#### 9.7.2 深色主题

- 一律用 `MaterialTheme.colorScheme.*`；**禁止**新代码引用 `GhColors.*`（浅色编译期常量，深色不跟随）。
- 卡片底色用 `surface` / `surfaceVariant`，描边用 `outlineVariant`；不要写「白卡 + 深色字」这种深色下会翻车的组合。
- 低电量/未佩戴用 `tertiaryContainer`；不可用用 `errorContainer`；已连接用 `primaryContainer`。
- 设备图标块底色用 `surfaceVariant`，不要用固定浅灰。
- **必须验收**：深浅两套下逐屏走一遍，重点看状态行、能力行、空态说明。

#### 9.7.3 无障碍

| 项 | 规则 |
| --- | --- |
| 最小点击区 | 所有可点元素 ≥ **48dp**（列表行、设备行、能力行、按钮、空态按钮）。图标可小，命中区必须够。 |
| 图标语义 | 状态图标 `contentDescription = null`（装饰性，信息由旁边文字承担）；独立图标按钮必须有 `contentDescription`。 |
| 朗读顺序 | 设备卡：设备名 → 心率 → 血氧 → 电量 → 状态。指标块 `contentDescription` 形如「心率 72 bpm」/「心率 无数据」。 |
| 状态合并朗读 | 状态行的 `contentDescription` 合并为一句：「重连中，指标暂不可用」，避免图标被单独念出来。 |
| **数值不靠颜色单独传达** | 每个状态由「文字 + 图标」共同表达；「—」表示无值且有状态行说明原因。低电量 = 橙色图标 **+ 文字**，不是只把数字变橙。 |
| 颜色只表达好/坏 | 好 = 已连接（primaryContainer）；警告 = 低电量/未佩戴（tertiaryContainer）；坏 = 不可用（errorContainer）；其余中性。 |
| 字体放大 | 系统字号 1.3× 时：数值不截断（`maxLines=1` + 数值区可换行到 2 行）；标签允许换行；状态行允许 3 行；卡片高度随之增长。 |
| 窄屏 / 横屏 | 宽度 < 360dp：心率数值 32sp → 28sp，**仍保持 3 列等宽**。横屏记录页：设备卡改为 2 行（心率独占第一行，血氧 + 电量第二行）。 |
| 对比度 | 12sp `onSurfaceVariant` 在 `surface` 上要达 4.5:1；不足则改 `onSurface`。 |
| 动效 | 扫描/配对中的转圈用 M3 `CircularProgressIndicator`；**不做无限旋转的自绘动画**（无障碍「减弱动效」下要能停）。 |
| 无障碍动作 | 「解绑」这类破坏性操作必须可被 TalkBack 触发，不能只有长按路径。 |

#### 9.7.4 口径一致性（跨模块）

| 口径 | 唯一来源 | 其它屏 |
| --- | --- | --- |
| 设备状态 → 文案 | `WearLabels` + `WearStatusVisuals` | 全部复用 |
| 指标名称 / 单位 | `HealthCapability.labelRes()` / `.unitRes()`（bpm / %） | 全部复用；**单位不在 core 写死** |
| 能力集合 | 领域模型 `HealthCapability`（只 4 个健康能力） | 记录页不列能力；设备页只列这 4 个 |
| 电量口径 | 记录页 = 实时（未连接即 `—`）；设备页 = 快照 + 读取时间 | 两处规则不同但**都在文案里说清**，不得混用 |
| 步数 / 距离 / 爬升 | **仍然只来自既有计步链**（§11） | 健康设备**不显示**这三项 |

#### 9.7.5 本节新增的产出项（回填清单补充）

- `core/resources`：`values/strings.xml` + `values-zh-rCN/strings.xml` **同一次提交**补齐全部 `wear_*` 键（§9.0.6 索引）。
- `core/designsystem`：新增 `component/wear/`（`WearStatusVisuals` / `WearStatusLine` / `WearStatusPill` / `WearMetricBlock` / `WearCapabilityRow`）。
- `core/wearable`：新增 `ui/WearLabels.kt`（枚举 → `@StringRes`）。
- `feature/recording`：新增 `WearDeviceCard`；`RecordingScreen` 插入卡片。
- `feature/settings`：新增 `WearDeviceListItem` / `WearPairingScreen` / `WearDeviceDetailScreen`；`SettingsScreen` 加「健康设备」入口；`SettingsViewModel` 加「隐私」分组。
- `feature/io`：新增 `WearImportPreviewDialog` / `WearImportReportDialog`。
- `app`：装配 `onImportHealthFile()` 回调（与既有 `IoActions` 同构）。
- `prototype/app.js`：同步新增健康设备页；`PROTOTYPE-ALIGNMENT.md` 登记新页面行。

## 10. 不做的路（记录，避免以后又被加回来）

- **不做「导入厂商导出文件」**（所有者 2026-11-16 裁定）⇒ 接入**只有直连一条路**。
- **不新建第二条不可信输入管线** —— 即使将来要支持导入，也必须复用既有 `F-IO` 的安全模型（ZIP Slip / Zip Bomb / 流式处理 / 事务 / 校验和 / schema 版本，PRD §6.8 / F-IO-60…65 / §7.5），不得旁路。
- **不做逆向第三方 App 作为产品前提**（协议还原是可选路径，不是唯一路径）。

---

## 11. 步数与既有计步链的冲突（D-37 / F-REC-70 / F-REC-75）

- **v1 明确不做步数接入**：`HealthCapability` 的 v1 枚举里**没有 `STEPS`**，`HealthSample` 也不产出步数
- 理由：`TripStats`/`TripEntity` 已有权威的步数/距离/卡路里；再引入设备步数 = **一个指标两个口径**（D-37 修过一次的坑）
- 且 PRD `F-REC-75`（P0）写着「不引入第三方数据源」，`F-REC-70`（P0）把计步链钉成四级 ⇒ 接入设备步数需要**一次 PRD 改版**
- **终局（已定，见 BLE-RING-INTEGRATION §6）**：戒指步数成为**现有计步链的最高层**（`stepSource` 增加 wire 值 `RING`，列形状不变，来源在会话开始时冻结），**一次 PRD 批次**改：§4.5.3 四级表 / `F-REC-70` / `F-REC-74` / §7.1 `stepSource` / §7.3 导出 / `core:model.StepSource` / `BackupBuilder` README
- 本层届时只提供「设备步数」这一条数据源，**不接管计步链的判定逻辑**

---

## 12. 标准 BLE 手表：第二个品牌会立刻撞到的差异

> 这一节是「支持其他品牌」的真问题。以下每条都会让 v1.0 的模型**跑不起来**。

| # | 差异 | 模型必须怎么容纳 |
| --- | --- | --- |
| 1 | **没有设备时钟**：标准 HRS 不带时间戳 | `measuredAtMs` 可空；`ClockSyncPolicy` 支持「设备无时钟 ⇒ 跳过同步」 |
| 2 | **没有能力位图**：能力 = GATT 服务/特征值清单 | 能力来源可插拔（位图 / 服务清单 / 文件字段），统一归一成 `HealthCapability` |
| 3 | **电量 0x2A19 = 255 表示「未知」** | `value` 可空（教训 6 的另一种表现） |
| 4 | **皮肤接触检测 0x2A38**：手表会报「未接触」 | 「未接触」≠「心率 0」⇒ 不可信的样本不渲染 |
| 5 | **没有 ACK 回显** | ACK 规则是**厂商私有**，留在 JRing 驱动内部，不进通用层 |
| 6 | **发现方式不同**：手表往往不可发现，只能从 bond 列表枚举 | ⚠ **v2.11**：BLE 扫描已删除 ⇒ 发现**只剩**「已配对设备」一种来源（只读元数据，不连接）；`HealthDriver` **不再有 `discover()`**（发现是 vendor 无关的系统事实） |
| 7 | **MAC 随机化**（Android 10+） | `deviceId` = 本地 UUID（§3.4）；`identity` 单列且不导出 |
| 8 | **连接是机会性的**（GATT connect-on-demand），不是持续广播 | 状态机要允许「长时间无连接」 |
| 9 | **历史数据不在 BLE 上**（在厂商 App/云里） | 「历史」能力对多数厂商为空 ⇒ 不要在通用层承诺历史能力 |
| 10 | **单位可能是 °F** | 归一化在**驱动内**完成，UI 只认一种单位 |
| 11 | **固件版本没有语义化**（只有数字修订号） | 私有协议的「版本 → 解码器」表是**驱动私有**的；标准 BLE 不需要 |
| 12 | **测量间隔 0x2A34 是配置项**（可写），不是能力 | 能力只描述「能不能测」，配置属于驱动内部 |
| 13 | 其它指标类型（`0x1816` 骑行功率、`0x1814` RSC…） | 枚举要么容得下，要么明确排除（v1 只留 4 个） |

---

## 13. 实测陷阱清单（v1 必须防住）

见 §2 的 10 条。补充两条通用项：

| # | 陷阱 | 对策 |
| --- | --- | --- |
| 11 | **私有协议无版本协商**，固件升级改帧格式 ⇒ 静默解析错 | 驱动持有「版本 → 解码器」表；未知版本 ⇒ 降级为 `DeviceReason.UNSUPPORTED` + **用户可见提示**，不崩 |
| 12 | **ACK 与业务数据同首字节** | 厂商私有规则（按「与上次写内容相同」区分），**留在驱动内部** |

---

## 14. 里程碑

> 评审建议的排序：**先做没有硬件也能交付的东西**，把厂商驱动放到后面。

| 阶段 | 内容 | 依赖硬件 |
| --- | --- | --- |
| **M0** | 只改文档：本文 + `DEV-DESIGN §9.3` 登记 **D-75~D-80** | 无 |
| **M1** | 领域模型（短枚举 + `HealthSample` + `DeviceConnectionState`）+ `ClockSyncPolicy` + `FreshnessPolicy` + `HealthSamplingPolicy` + `FakeHealthDriver`/`FakeHealthSession`（**main 源集**，D-29）+ JVM 单测 | 无 |
| **M2** | **`StandardBleHealthDriver`**（HRS `0x180D` / 电池 `0x180F` / 设备信息 `0x180A`） | 需要一块**标准 BLE 手表**（可买可借） |
| **M3** | 记录页指标卡 + 设置页设备管理（配对/解绑/能力明细）+ 隐私组两个开关 | M2 产出真实数据后 |
| **M4** | **健康数据落库 + 记录详情「健康数据」区块 + 随记录导出**（Room v6→v7、`health_sample` 表、`HealthJson` 导出段、详情页区块） | M2/M3；⚠️ **必须同时在 CI 启用插桩 `MigrationTest`**（否则迁移不可验证） |
| **M5** | **JRing 驱动**（本次逆向成果落地） | G-F 判定通过 + **换用正常硬件**（原测机件判为个体硬件故障） |
| **M6** | 设备步数 → 既有计步链最高层 | 步数语义证明 → 一次 PRD 批次（§11） |
| **M7** | 睡眠/历史独立域（表 + 仓库 + 页面） | 睡眠语义 + 产品决策 → 一次 Room 迁移 + CI 启用插桩 `MigrationTest` |

> **M1/M2/M4 不依赖 JRing**：即使 JRing 直连最终判死，通用层与标准 BLE 驱动仍然成立 ⇒
> **架构不会因单一硬件的失败而作废** —— 这正是把「通用层」和「厂商驱动」分开的意义。

---

## 15. 回填清单（实施时必须同批次完成）

**PRD**
- [ ] §4.6 项目结构（`core/wearable`）
- [ ] §5 功能架构（新增功能域 ⇒ 「共 11 个功能域」→ 12）
- [ ] §7.1 / §7.3：v1 **落库**（`health_sample` 表 + 导出 JSON 增 `health` 段）
- [ ] §7.5 导入兼容规则：`health` 段可缺省（老备份没有它）；有则写回 `health_sample`
- [ ] §9.5 隐私：健康数据采集开关 + **「保存到运动记录」开关** + 健康数据披露条款
- [ ] §10 权限清单：BLE 三条 + `uses-feature`
- [ ] §13 编号索引重算

**DEV-DESIGN**
- [ ] §2.1 模块图（加 `core:wearable`，**含 `core:data → core:wearable` 边**）
- [ ] §2.2 接口表
- [x] §9.3 决策登记：**D-75 ~ D-79**（本文拥有）—— **2026-11-16 已登记**（DEV-DESIGN 同步升至 v1.29）；BLE-RING-INTEGRATION 从 **D-80** 起（不重复）

**CHANGELOG**：`[Unreleased]` 补条目

**i18n**：`core/resources` 现有两份 `strings.xml` 加 `wear_*` 三段式键（en + `values-zh-rCN` 同时）

---

## 16. 真机复测清单（拿到正常硬件后逐项过）

> **本清单只列 PC 上验不了的东西**。编译 / 单测 / lint / Room 迁移已由门禁覆盖（`assembleDebug` +
> `testDebugUnitTest` + `lintDebug` + `checkStringKeys` + `tools/db-verify`），这里不复述。
>
> **判定口径**：只认**肉眼可见的数值与状态**，不看代码推断。每项记录「通过 / 失败」，失败时留证据：
> `adb logcat`（按关键字 `已开启` / `重连` / `断链` / `健康设备` 过滤，本工程 Timber 无自定义 tag）
> 或 HCI 抓包（`btsnoop_hci.log`）。

**准备**：戒指戴着、不充电、电量 > 30%；手机蓝牙开、**设备已在手机蓝牙设置里配对**
（v2.11 起不再扫描 ⇒ Android 12+ 需给「附近设备」的**连接**权限，Android ≤ 11 不需要运行时权限）；
装 debug APK；官方 App 留作数值对照。

### A. 配对与握手（`F-WEAR-02` / `F-WEAR-07`）

1. **发现**：配对页列出**已配对设备**（毫秒级，不连接）。若设备**没在手机蓝牙里配对** ⇒
   走「先在官方 App 里配对」路径（§12 差异 6），不得因此判死驱动。
2. **状态序**：`CONNECTING → SYNCING_CLOCK → READY`，不跳步，不卡在 `SYNCING_CLOCK` 超过 20 s。
3. **时钟同步**：设备偏差 > 60 s 时写同步命令并**复读确认**；同步后样本 `measuredAtMs` 与手机时间差 < 60 s。
4. **时钟不可信路径**：把手机时间调快 10 分钟再连 ⇒ 样本 `measuredAtMs = null`（值仍显示，时间轴不用设备时间）。
5. **能力复核**：详情页能力集非空且至少含心率；设备自述的**非健康功能位不出现**（`F-WEAR-08`）。

### B. 开测量（D-87 ① —— 最可能第一时间暴露）

6. **READY 后 3 s 内** logcat 出现「已开启 HEART_RATE 测量」。
7. **5 s 内心率卡出现数值**（不是「—」）。⚠ 恒「—」= 失败：查 `0x14` 是否原样回显 ACK、是否有 `0x14` 数据帧。
8. **血氧**：能力集含 SPO2 时，`0x3E` 后 10 s 内有 `0x3F` 帧与血氧数值；若长期无，记录「该机型不支持实时血氧」，
   并确认界面**没有**编造数值。
9. **能力位图为空的机型**：仍应发出 `0x14`（日志「已开启」或「开启失败」都算发过）；
   **不得**因为位图为空而整段不采（这是 D-87 ① 的明确取舍）。

### C. 电量（D-87 ③ —— 旧实现在这里恒为 null）

10. **首次**进入设备详情页就显示电量，无需手动刷新；与官方 App 差异 ≤ 5%。
11. 断开再重连后再次进入仍显示（补发槽每次都生效，不是只有第一次）。

### D. 窗口续开（D-87 ②）

12. **连续停留 ≥ 7 分钟**（跨过 1 个 180 s 窗口）：心率**全程有值**，不出现整段空白。
13. logcat 约每 **150 s** 一次续开；续开那一拍电量同时刷新。
14. **停发降级**：心率停 30 s ⇒ 界面回「—」（不冻结）；电量在 5 分钟内仍显示（慢变量口径）。

### E. 断链重连（D-87 ④ —— 真机里最不可控的一段）

15. **走开 10 m / 合上金属盒** ⇒ 30 s 内状态「重连中」+ 三个指标「—」。
16. **回到范围内** ⇒ 自动恢复 READY + 数值回来（≤ 30 s），**无需手动操作**。
17. **重连后重新同步时钟**（logcat 有同步流程），能力集不变。
18. **断链超过 ~3 分钟**（10 次重试耗尽）⇒「不可用 · 设备当前没有工作」；点「重试」能连回。
19. **用户主动断开 ⇒ 不得自动重连**（`closed` 标志抑制 `Gatt.close()` 的那次回调）；状态停在未连接。
20. **记录进行中**打开设备详情页再返回：记录页心率仍连续（离屏不断连，共享同一会话）。
21. 断链期间杀 App 再启动：不崩、状态从 `IDLE` 起算（无残留「重连中」）。

### F. 记录期落库与回看（`F-WEAR-19` / `F-WEAR-20`）

22. 「保存到运动记录」开 ⇒ 结束后详情页有「健康数据」区块，采样约 **10 s 一条**，时间轴覆盖行程首尾。
23. 「保存到运动记录」关 ⇒ 记录期指标卡**仍有实时值**，结束后**无**健康数据区块。
24. **记录中途断链**：已采到的点不丢（内存缓冲已收）；结束后曲线在断点处是**缺口**，不是断成两段行程。
25. 导出 JSON 含 `health` 段；`grep -a <设备MAC> 导出文件` **无命中**（设备标识永不导出）。

### G. 稳定性与边界（决定「能不能日常用」）

26. **记录 30 分钟以上**：心率不断流、无 ANR、无 GATT 泄漏
    （`adb shell dumpsys bluetooth_manager | findstr gatt` 连接数 ≤ 1）。
27. **熄屏 + 切后台 5 分钟**：心率仍连续。若断 ⇒ 记「是否被系统冻结」，这决定是否需要前台服务（§14 M6 待定项）。
28. 开关一次手机蓝牙：状态机正确降级（不可用 / 重连），不崩溃、不卡在 `CONNECTING`。
29. 飞行模式开 → 关：能自愈，或明确给出「蓝牙关闭」原因 + 跳转（`F-WEAR-06`）。
30. **CCC 写入后立刻发命令的时序**：若首条命令 `write()` 返回 false 或首个回包丢失 ⇒ 记「需要 200–300 ms 延时」。
    当前实现**没有**这个延时（§13 陷阱清单尚未覆盖，属真机待定项）。

> **收尾**：A–G 全绿即可认定 `F-WEAR-21` 达成。任一项失败时，**把真机结论收敛成纯策略可测的常量或表**
> （如退避阶梯、超时、延时时长），先用单测锁住再改实现 —— 不要让「只改了一个 magic number」的修复
> 靠下一次真机去验证。

---

## 17. 睡眠文件与阶段自算（实现规格）

> **本章是「协议级 / 字节级」事实的权威出处**（PRD 只写产品口径，实现细节一律落在本文件与 `DEV-DESIGN.md` §9.3）。
> 对应登记：**DEV §9.3 D-124 ~ D-138**。

### 17.1 取文件的两条命令族

| 族 | 首命令 | 何时走这一族 | 块阶段命令 |
| --- | --- | --- | --- |
| **service 10** | `0x0A02`（维护参数） | 官方位图 `10.10` == true | `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`（**已确证**） |
| **service 44** | `0x2C01` | `0x0131` 回包 TLV `0x02` 的 **bit1**（`coreSleepNewFileSupport()`）== true | ⚠ **未探过** ⇒ 现实现**沿用 service 10 的块阶段命令** |

- ⚠ **文件名命令 `0x0A01` 默认关** ⇒ 生产时序不发 `0x0A01`。
  ⚠ **已裁定（2026-11-21）**：**默认不发 `0x0A01`**（官方 App 的睡眠取文件**不走**它）⇒ `0x0A01` 仅作**可注入开关**保留、默认关；**哪条路生效由 `configureSupportCoreSleepNewFile` 决定**（bit1 = 1 ⇒ service 44 / `0x2C01`；bit1 = 0 ⇒ service 10 一族）⇒ PRD ⑳ 与 ㉓ **已互相订正**（PRD v1.71）。
- ⚠ **service 44 的载荷复用既有 legacy 形状**（不臆造字节）；其块阶段命令号从未探过 ⇒ 只换首命令、块阶段不换。
- ⚠ **探针默认关**（发布版不发未确证命令），且探针**必须排在正式下载之后**、只认同 service 的回包、≤ 40 s 预算。

### 17.2 文件传输探针矩阵（16 步）

- 步超时 **2 s** × 16 步 ⇒ 最坏 **32 s**；总预算 ≤ **60 s**（硬红线，超了会挤掉当天的取数窗口）。
- ⚠ **只认同 service 的回包**（判据 = `(frame.command ushr 8) == 被探步的 serviceId`）⇒ 表的心跳 / 推送帧必须跳过并计数。
- 三态日志：**有回包** / **无回包（超时）** / **只收到别的帧（跳过 N 帧）**。
- ⚠ **全无回包 ⇒ 复位「跑过了」标志** ⇒ 表可能没醒 ⇒ **下次连接再试**；有回包 ⇒ 每个驱动实例**只跑一次**。

### 17.3 睡眠文件的格式（已实证）

- **`sleep_state.bin`** = **无文件头** + 定长 **16 字节**记录数组：
  `start:u32LE` / `end:u32LE` / `u16` / `u8` / 5 字节未用。
  ⇒ ⚠ **睡眠的「阶段」不在这个文件里** —— 它只有起止时间；逐分钟阶段由官方闭源 `libCPC.so` 算（我们**抄不了**）。
- **`sleep_data.bin`** = **无文件头** + TLV：
  - `type=1` **加速度**：长度 **u8** + `time:u32` + `status:u16`（16 格 × 4 秒体动位图，**MSB-first**）
  - `type=2` **PPG**：长度 **u16** + `time:u32` + `count:u8` + 压缩波形
  - ⚠ 未知 type ⇒ **只跳过 1 字节**。
- ⚠ **时间是绝对 UTC epoch**（不是相对偏移）⇒ 本地时刻靠**可注入的时区偏移**换算。

### 17.4 PPG 解压（逐峰，不是采样点）

- 载荷结构：`[time:u32LE 秒][count:u8][tag1][peak?:count*2][tag2][peak?:count*2]`
  - `tag = 0xBB`（**增量**编码）/ `0xAA`（**原始**编码）/ `0xFF`（**转义**）
- ⚠ **官方函数名与语义相反** —— 官方 `UnpressPeak` 解的是**幅度**、`UnpressAmp` 解的是**峰时刻**；
  ⇒ **我们的实现必须按实际语义命名**（不许沿用官方反名字）。
- ⚠ **峰时刻必须严格递增**（否则丢弃）；**相对转义**的 codec **不保证**递增 ⇒ 解出的峰时刻不严格递增时
  **自动交换两段角色再解一次**；仍不满足 ⇒ **判失败，不硬解**。
- ⚠ **解压出来的不是「等间隔波形」，而是「逐峰（心搏）列表」（时刻, 幅度）**
  ⇒ **不需要任何采样率配置**；⇒ **RR 间期直接可得 ⇒ RMSSD 可算**（⚠ SDNN 有系统偏差，**RMSSD 是主**）。

### 17.5 分夜与阶段自算

- **分夜 = 时间连通分量**（判据：重叠**或**相接）⇒ **不是**按归属日归并（按日归并会把「一夜中间醒一次」切成两夜）。
- **空夜直接丢弃**（没有有效区间的夜不落库 —— 落下来也只是「读不出来的死行」）。
- **阶段自算三条红线**（由代码保证）：
  1. 默认「**未标定**」⇒ **不产出阶段**（**不许**给「看起来合理」的默认权重 / 阈值）；
  2. **永不产 REM**（两个自有设备都没有 REM ⇒ REM 档**由数据决定**地置灰，不是写死）；
  3. **只有加速度体动位图 ⇒ 最多只分出「醒 vs 睡」两档** ⇒ **深睡必须等 PPG 解压层**。
- **已裁定（2026-11-21）**：表侧睡眠的**落库口径 = 「分钟网格级」** ⇒ `HuaweiSleepCoordinator` 改走通用层生产入口 `SleepStageResolver.resolveStagedNights`；分段按分钟切、**相邻且同阶段会合并**（连续睡眠 = 一段）；⚠ 阶段仍需真机文件标定 ⇒ 未标定时恒为 `null`（**不编数据**）
  阶段自算的生产入口产出的是**分钟网格级**分段，与既有「区间级」口径不同 ⇒ **裁定前表侧协调器不调用**该入口（零行为变化）。

### 17.6 本章的登记索引

| 内容 | DEV §9.3 登记 |
| --- | --- |
| 文件传输两族（service 10 / 44） | **D-131** |
| 睡眠夜的落库出口与两表去重键 | **D-132** |
| 华为账号 ID 的来源 | **D-133** |
| 睡眠阶段自算算法与全部阈值 | **D-127** |
| 睡眠阶段自算的生产接线 | **D-130** |
| 协议级截止时间机制 | **D-126** |

## 18. 变更记录

### V2.18 (2026-11-21)

- **变更内容**：**章节编号重排 + 基线指针同步** —— ⚠ 上一版把「睡眠文件与阶段自算」追加在**文末**且编为 **§8**
  ⇒ 与既有的「§8 持久化：健康数据落到『运动记录』上」**重号**（⇒ 两章都渲染成 §8，读者无从分辨）
  ⇒ 且位置落在「变更记录」**之后**（⇒ 变更记录不再是最后一章）⇒ **本次修正**：
  - 新章改为 **§17「睡眠文件与阶段自算（实现规格）」**，**移到「变更记录」之前**（⇒ 章号连续、不重号）；
  - 原「§17 变更记录」顺延为 **§18**；
  - 章内的 `§8.x` 子编号同步改为 `§17.x`；
  - **头部基线指针同步**：上游需求基线 PRD **v1.73 → v1.74**、工程基线 DEV-DESIGN **v1.54 → v1.55**。
- **影响**：仅**文档结构**（⚠ 无协议 / 无实现变更）；⚠ 本章内容自上一版起未变。

### V2.17 (2026-11-21)

- **变更类型**：修改（扫描作为设备发现来源 / 血压入指标体系 / 睡眠阶段按来源能力显示）
- **变更内容**：① **BLE 扫描成为第二条设备发现来源** —— 这枚戒指**无法被系统蓝牙配对**，而官方 App 走的是「**BLE 扫描 → 连接**」⇒ ⇒ 不把扫描做进产品路径就**根本连不上** ⇒ 扫描**只由用户手势触发**（12 s、**只收广播零 GATT**、**扫描与连接互斥**、多台全列不自动选、每次结果整体替换）、权限**按需索取**（`BLUETOOTH_SCAN` + `neverForLocation`；拒绝 ⇒ **降级不阻断**）、**元数据来源 = 已配对列表 ∪ 扫描缓存**（⚠ 不合并 ⇒ 扫到的设备**必然 `NOT_PAIRED`** ⇒ **一台都连不上**）、**失败原因优先级订正**（`HOST_OCCUPIED` / `DEVICE_NOT_POWERED` **胜过**「没有可用驱动」）；决策见 DEV **D-142** / **D-144**；② **设备身份口径** —— **地址优先**（实测该戒指用**全局分配的公有地址** ⇒ 稳定）+ 广播厂商数据里的 **4 位设备令牌**作校验 + **`dt=25` 的 EDR 地址**作可选加固 ⇒ ⚠ **广播名与 `customerId` 一律不得作身份**（决策见 DEV **D-143**）；③ **血压纳入指标体系**（`MetricClass` 第 **16** 项）⇒ **能力位先开、取不到就收起**（收进「N 项无数据」折叠行）⇒ ⚠ **落库不做**（双值 schema 未定）⇒ ⚠ **HRV 不进**（载荷无独立 SDNN / RMSSD）；决策见 DEV **D-145**；④ **睡眠阶段的「产得出」判据** —— 图例**恒列四档**（标准数据类别不删项）、**当前来源产不出的那档置灰标「（不可得）」**、判据 = **来源可产阶段集合**（**不是「当晚有没有数据」**）+ **数据优先**（真实数据不许被推断的声明藏起来）⇒ ⇒ **四档模型一个都不删**（华为标定落地 ⇒ 清醒自动不灰）；决策见 DEV **D-146**。

### V2.16 (2026-11-21)

- **变更类型**：新增（LuckRing 智能戒指 = **第二可穿戴来源** / **第二个厂商驱动**）
- **变更内容**：新增 **§5.8「LuckRing 智能戒指（CenewBlue K6）」**（决策全文见 `docs/DEV-DESIGN.md` **D-140** / **D-141**），
  并在 §4.1 落位清单补 `core/wearable/driver/luckring/` 与 `core/wearable/sleepflow/SleepNightSink.kt` 两行。
  ① **它是「第二个厂商驱动」** —— `vendorId = "luckring"`，与 `jring` / `standard-hrs` / `huawei-watch` **并存**；
  ⇒ **「新增一个品牌要做的事」没有变**：写一个 `HealthDriver` 实现 + 加一条 `@Binds @IntoSet`，**编排层与界面层一行不用改**。
  ② ⚠ **不要把 JRing 的结论套过来** —— **两套 SDK、两套帧格式**：JRing 是**定长 20 字节无校验帧 + App 端阈值 80/1/0**，
  LuckRing 是 **20 字节子帧（头帧 + 续帧）+ 设备固件阶段码**；载荷容量 = `10 + 19 × 总页数`；**明文、无 CRC、无加密、无 bonding 前置**；
  **协议无 txid** ⇒ 靠 `dataType` + **单飞 FIFO** 关联，**ACK 与数据帧共用 dataType ⇒ 两张挂起表分开**。
  ③ **复用通用 BLE 层、不新增 GATT 客户端**（§5.2 的边界**不重复**），**协议字节留在厂商私有包**；
  GATT 只有**一个私有 service `0000f618-0000-1000-8000-00805f9b34fb`**、**特征 UUID 运行时发现**（官方判据 `properties == 16` 精确等于 ⇒ 通知特征，其余 ⇒ 写候选、按目录顺序逐个试）；
  超时**数据 10 s / ACK 20 s（强制断连）/ 写失败不重试**，**一律走 `ProtocolDeadline.within`**、**禁用协程 `withTimeout`**；
  历史数据**协议没有区间请求命令** ⇒ 只能**全量推送 + 本地切片**；
  **「连上了但目录里没有 F618 服务」必须报 `DeviceReason.UNSUPPORTED`**（否则注册表中止整个 GATT 组 ⇒ 另一个戒指驱动永远轮不到），`claimHint = 0`。
  ④ **睡眠**：**设备固件分期**（含 REM；与表侧的「本机自研分期」**不同构**）⇒ 阶段码映射 `0` 无阶段 / `1` 浅睡 / `2` 深睡 / `3` 浅睡 / `4` **不产段** / `5` REM（⚠ 原厂常量名「体动」⇒ **物理定义待真机验证**）；
  区间 **`(t_{i-1}, t_i]` 归前一个事件的码** ⇒ 「码 1 = 入睡时刻、码 4 = 醒来时刻」**逐字成立**；
  **落库粒度 = 事件驱动的精确区间、不做分钟网格化**（不复制表侧分钟网格级落库的已知失真；`mergeSleepNights` 按端点切片 ⇒ **混合粒度安全**）；
  **未闭合会话丢弃最后一段**（那一段的终点只是「最后一个事件时刻」⇒ 留着 = 编一个没发生过的醒来）；
  **跨源仲裁规则一个字不改**（`深睡 > 浅睡 > REM > 清醒`，「无阶段」最低档、**让位但不重叠部分保留**）⇒ 今天重叠区由戒指胜出，**表侧标定落地后必须重新裁定**；
  **REM 泳道由数据驱动** ⇒ 戒指源有 REM ⇒ **自动点亮、零 UI 改动**。
  ⑤ **本轮不做**：**能力分阶段声明**（探针期一个都不声明）/ **BP 与 HRV 只解析 + 打日志 + 留原始快照**（⚠ HRV 载荷无独立数值 ⇒ 直接上报 = 量纲错误 = 编数据）/
  **「清醒（AWAKE）档不可得」**（当前无源可产 ⇒ ⇒ **按显示原则处理 ⇒ 恒列出、产不出的那档置灰 +「（不可得）」**，
  ⚠ **不删档**；**判据 = 来源可产阶段集合**）/ **不给睡眠评分** / **时区偏移必填注入** / **绝不连厂商云端**。
  ⑥ **配套搬移**：`SleepNightSink` 从 `driver/huawei/sleepflow/` 搬到中立包 `core/wearable/sleepflow/`
  （**接口体与成员逐字未改**，只多一句「与厂商无关」）—— 它是**跨厂商契约** ⇒ LuckRing 去 import 华为包会造出假的「厂商→厂商」依赖边。
  **PRD 需求正文不变**（已由 PRD v1.72 的 `F-WEAR-51 ~ F-WEAR-65` 覆盖）。

### V2.14 (2026-11-18)

- **变更类型**：新增（华为驱动与会话 + DI 接线，D2b）
- **变更内容**：新增 **§5.7「华为驱动的已知与未知边界（D2b）」**，并在 §4.1 落位清单补
  `HuaweiHealthDriver` / `HuaweiSession` 两行。① **新增 `driver/huawei/` 的驱动与会话层** ——
  `HuaweiRfcommChannel`（把 `RfcommTransport`（**字节流**）适配成 `HuaweiChannel`（**整帧**）：
  读用 `HuaweiFrameReader` 拆帧、写直接编码；⚠ **必须常驻一个收集协程** —— `incoming()` 是
  `replay = 0` 的热流，「按需 `first()`」会**丢掉两次订阅之间的字节**）、
  `HuaweiHealthDriver`（`vendorId = "huawei-watch"`、`transport = RFCOMM`、`claimHint` 名字含
  `watch`/`gt`/`band` ⇒ 100）、`HuaweiSession`（`DeviceSession` 实现）。
  ② **认领失败前必须释放传输层**（`channel.close()`）—— 否则注册表接着试别的驱动时这台设备的
  RFCOMM 连接还占着（**单连接资源**）⇒ 这是 SPI 的隐含契约。③ **原因映射**：
  **RFCOMM 连不上 ⇒ `DEVICE_NOT_POWERED`**（⚠ **不用 `NOT_BOUND_TO_THIS_PHONE`** —— 真机实测
  「已配对但离线」也走这条路，报「绑在别的手机上」会把用户**误导**）；**协议层不认识**
  （`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；地址缺失 ⇒ `NOT_PAIRED`。
  ④ **本机身份**：`authId` = `SHA-256(ANDROID_ID)` 前 16 个十六进制字符 ⇒ **跨会话稳定**
  （重连时手表要认得出同一个 peerAuthId ⇒ 不能每次随机）；⚠ 与手表已有绑定记录不一致时需换一套
  ⇒ **T3 真机复测的检查点**。⑤ ⚠ **业务命令语义仍未知**（真实载荷从未解密过）⇒ **命令表为空** ⇒
  **未知命令只记一条日志（命令字 + 长度，不记载荷内容）、不产出样本**；`startMeasurement` 对尚未确证的
  能力返回 `false` ⇒ **绝不编造数据**（PRD 红线）。⑥ **日志**（真机验证靠它，**关键字前缀固定
  `wearable.huawei.`**）：`wearable.huawei.step`（`0101 …` / `012c pinCodeLen=… decrypt=ok` /
  `0128 token=OK|MISMATCH` / `0128 returnCodeMac=OK|MISMATCH` / `done`）、
  `wearable.huawei.frame`（未知命令字 + 长度）、`wearable.huawei.fail`（`DeviceReason` + 一句话）——
  ⚠ **绝不打印密钥材料**，只打**长度**与**校验结果**。⑦ **DI**：`BluetoothModule` 增一条
  `@Binds @IntoSet @Singleton bindHuaweiHealthDriver(...)` ⇒ 编排层（`:core:data`）**一行不用改**。
  决策全文见 `docs/DEV-DESIGN.md` **D-95**。**PRD 不动**（仍 v1.33）—— 纯新增。

### V2.13 (2026-11-18)

- **变更类型**：新增（华为专有协议的鉴权流程口径，D2a）
- **变更内容**：新增 **§5.6「华为专有协议的鉴权流程口径（HiChain3，D2a）」**。① **新增协议层**
  （`core/wearable/driver/huawei/`，**全部纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测）：`HuaweiChannel`
  （**通道接口** —— D2a 用**假 channel** 离线跑全流程，D2b 只需把 `driver/rfcomm/AndroidRfcommTransport`
  接进来，**握手代码一行不改**）、`HuaweiLinkParams`（**0x0101**）、`HuaweiPinCode`（**0x012C** +
  **内置 DIGEST_SECRET**）、`HuaweiHiChain`（**0x0133** + **0x0128** JSON 四步 + message 号规则）、
  `HuaweiSessionKeys`（**KDF 链**）、`HuaweiCryptoChannel`（**加密容器**）、`HuaweiJson`（**最小 JSON**：
  本模块无 JSON 依赖，而 HiChain 报文**就是 JSON** 且**字段顺序逐步不同** ⇒ 通用 JSON 库会破坏字节一致性）、
  `HuaweiHandshake`（**流程入口**）。② **流程与两处自检**：0x0101 协商 → 0x012C 取 pin code → 0x0133 协商 →
  0x0128 四步 → KDF 派生 → **派生 token 必须与 step1 响应逐字节相同** + **returnCodeMac 必须 ==
  `HMAC-SHA256(psk, 00 00 00 00)`**。③ **pin code 由手表回传 ⇒ 用户不需要华为账号 ID**（D 步的架构前提）。
  ④ **message 号以真机为准**：op=0x02 的 step4 是 **19（0x13）而不是 20**（规格正文的 `step | 0x10`
  与它自己的表格矛盾，真机是 19）⇒ **message 号是「流程里的步序号」**。⑤ **三个易错点**：0x0133 请求 TLV 顺序
  `01 / 02 / 05 / 03 / 04 / 06 / 07`；TLV 0x01 的值是 **0x04（认证模式）而不是 operationCode**；
  **JSON 里的十六进制是大写**。⑥ **失败一律用 `DeviceConnectionException`**：协议层不认识
  （`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；其余 ⇒ `DEVICE_NOT_POWERED`。
  ⚠ **已知边界**：**真机 pin code 不在抓包里**（`inventory.json`：pin code 是「L1（源码）+ L2（**本次抓包无
  0x012C 帧**）」）⇒ 「派生 token == 真机 token」**在 PC 上无法证明** ⇒ 单测改用**自洽的假设备**
  （按规格公式独立重算）⇒ 证明**接线正确**、**不是**「真机上的绝对值一致」⇒ **D2b 拿到 pin code 后必须补
  真机回归**。决策全文见 `docs/DEV-DESIGN.md` **D-94**。**PRD 不动**（仍 v1.33）—— 纯新增。

### V2.12 (2026-11-18)

- **变更类型**：新增（华为专有协议的编解码层 + RFCOMM 传输层，D1）
- **变更内容**：新增 **§5.5「华为专有协议的帧格式 / TLV / 加密容器口径」**，并在 §4.1 落位清单补
  `core/wearable/driver/rfcomm/` 与 `core/wearable/driver/huawei/` 两行。① **新增 `driver/rfcomm/`**
  （**经典蓝牙传输层**，与 `driver/ble/` 平级）：`RfcommTransport`（接口：`connect(timeoutMs)` /
  `write(bytes)` / `incoming(): Flow<ByteArray>` / `close()`）+ `AndroidRfcommTransport`
  （`createRfcommSocketToServiceRecord` → `BluetoothSocket`；服务 UUID `82ff3820-8411-400c-b85a-55bdb32cf060`，
  **真机实测 L2**）。**超时实现在传输层内部**（8 s）；⚠ Android 的 `socket.connect()` 是**阻塞**的、
  对端离线时可能**远超 8 s** ⇒ 阻塞调用跑在**独立线程**，超时取消时从**调用方线程** `socket.close()` 打断；
  `close()` **幂等**且不抛异常；**应用层只看到干净字节流** ⇒ **拆帧缓冲在编解码层、不放传输层**。
  ② **新增 `driver/huawei/`**（**协议编解码层，厂商私有包**，全部**纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测）：
  `HuaweiFrameCodec`（5A 帧组帧 / 拆帧 / **CRC-16/XMODEM** / 字节流拆帧 / **分片重组**）、
  `HuaweiTlv`（tag + **VarInt** 长度 + value 的解析与构造）、`HuaweiCrypto`（SHA-256 / HMAC-SHA256 /
  **HKDF-SHA256** / **AES-GCM（16 字节 IV**、`aad = null`、tag 128 位**）**）。③ **三个易错点**（写进 KDoc
  且由真机向量钉住）：**length = payload 长度 + 1**（按 payload 解析会**整体错位 1 字节**）、
  **CRC16 覆盖整个帧**（含 `0x5A` 魔数、不含 CRC 自身）、**VarInt 是大端 7 位组**（`492 → 83 6c`；
  小端组会解出 13827）；**payload 前 2 字节是命令字**（`serviceId << 8 | commandId`）。
  ④ **AES-GCM 用 16 字节 IV**（华为加密容器 TLV `0x7d` 给的是 16 字节，不是常见的 12 字节）。
  ⚠ **本批次不做**：HiChain 握手流程、0x012C / 0x0133 / 0x0128 的收发、`HuaweiHealthDriver` /
  `HuaweiSession`（**D2 才做**）。⚠ **RFCOMM 阻塞 connect 的中断是本路径最大的未验证点**
  ⇒ **D2 接入真机时必须复测「对端离线时能否在 8 s 内返回」**。决策全文见 `docs/DEV-DESIGN.md` **D-93**。
  **PRD 不动**（仍 v1.33）—— 纯新增，不改任何现有行为。

### V2.11 (2026-11-18)

- **变更类型**：修改（发现来源只剩「已配对设备」+ 连接改探测认领；**删除 BLE 扫描**）
- **变更内容**：**§5 / §5.1 / §5.3 / §12 差异 6 同步**（发现来源只剩「已配对设备」）+ §4.1 落位清单同步。
  ① **SPI 改版** —— `HealthDriver` **去掉 `discover()`**（发现不再是驱动的事）、新增 `val transport: DeviceTransport`
  （GATT / RFCOMM）与 `fun claimHint(meta): Int = 0`（**只读元数据、不连接**；**只排序不过滤** —— 名字缺失 /
  改名仍要能认领；**默认实现 ⇒ 新增驱动不必实现**）；`DeviceSession` 增 `val vendorId: String`（**非空** = 认领本会话的驱动）。
  ② **注册表重写** —— `HealthDriverRegistry(drivers, lister)`：`discover()` = **只读系统 bond 列表的元数据**
  （毫秒级、**不连接**、`vendorId` 恒为 null、`deviceId` **只按地址派生** ⇒ 认领前后同一个 id）；
  `connect()` = **探测认领**：元数据 → **剪枝**（`LE_ONLY` 砍 RFCOMM 组 / `CLASSIC_ONLY` 砍 GATT 组 /
  `DUAL`·`UNKNOWN` 两组都留）→ **显式排序** `(claimHint desc, vendorId asc)`（**不依赖 Dagger `@IntoSet` 的注入
  顺序** —— 集合顺序不是契约，而这里顺序**语义承重**）→ **按传输层分组**逐组试。**三条必须守住的规则**：
  ① 同组第一个「传输层失败」即**中止该组**；② **全局阻塞**（权限 / 蓝牙关 / 未配对）**立刻中止整个探测**；
  ③ 认领成功后**强制**把会话的 `device.vendorId` 写成认领它的驱动。**失败负缓存**：同一地址 **60 s 内**
  重复请求直接返回上次结论（防手抖连点造成探测风暴），**只缓存失败**（成功必须真连）。
  ③ **传输层超时 + 幂等 close** —— `BleGattClient.connect(timeoutMs = 8 s)`（**超时实现在传输层内部** ⇒ 不会对同一个
  `BluetoothGatt` 关两次；超时后 `epoch++` 作废迟到回调）；`RingTransport.connect(timeoutMs)` 改**三态**
  （`CONNECTED` / `SERVICE_MISSING` / `TRANSPORT_FAILED`）—— 以前把「服务缺失」与「连不上」压成同一个 false。
  ④ **原因语义修正** —— JRing「GATT 连不上」由 `NOT_BOUND_TO_THIS_PHONE` 改为 **`DEVICE_NOT_POWERED`**
  （真机实测「已配对但离线」的戒指也走这条路 ⇒ 报「绑在别的手机上」会把用户**误导**去「原来那台手机解绑」，
  而手机就是这台；`NOT_BOUND_TO_THIS_PHONE` **只保留给「协议明确回报绑在别处」**，枚举留着别删）；
  HRS「连上了但没收到心率数据」由 `UNSUPPORTED` 改为 **`DEVICE_NOT_POWERED`**（报 UNSUPPORTED 会被当成
  「不是我的设备」⇒ 注册表继续试别的驱动 ⇒ 用户最后看到「没有驱动认领」而不是「设备连上了但没在测」）。
  ⑤ **删除 scan 全家桶** —— `BleScanner` / `RingBleScanner` / `BleScanHit` / `RingScanHit` / `BleDeviceMatcher` /
  `BleBondedDeviceScanner` / `BleBondedHit` / `DeviceReason.NOT_DISCOVERABLE` / `wear_reason_notfound`（+ `_fix`）/
  三处 UI 映射 / `prototype/app.js` 的原因映射表 ⇒ **BLE 扫描彻底消失**。
  ⑥ **权限收敛** —— 清单删 `BLUETOOTH_SCAN`（含 `neverForLocation`）；配对页 **Android 12+ 只要
  `BLUETOOTH_CONNECT`、Android ≤ 11 不需要任何运行时权限**（`BLUETOOTH` 是普通权限，读 bond 列表足够）。
  ⑦ **配对页文案** —— 改**既有键的值**（「还没找到设备」→「还没有已配对的设备」/「先在设备的官方 App 里完成配对，
  再回到这里」等）⇒ **未新增任何文案键**（键数 697 → **695**）。决策全文见 `docs/DEV-DESIGN.md` **D-92**。
  **PRD 不动**（仍 v1.33）。

### V2.10 (2026-11-18)

- **变更类型**：新增（已配对设备元数据层 + 数据模型改造，T2 的前置）
- **变更内容**：新增 **§5.4「已配对设备元数据层（只读、不连接）」**，并在 §4.1 落位清单补
  `core/wearable/driver/bt/`、`driver/ble/ConnectTimeouts.kt`、`driver/ble/BleGattCatalogProbe.kt` 三行。
  ① **去掉 BLE 扫描这条发现来源**（所有者决定：只管理「已在系统蓝牙配对、已被 GoHiking 绑定」的设备）
  ⇒ 新增 **`driver/bt/`（vendor 无关）**：`BondedDeviceMeta`（纯数据：地址 / 名字 / 设备类型）/
  `BondedDeviceMapper`（纯映射：`TYPE_LE→LE_ONLY` / `TYPE_CLASSIC→CLASSIC_ONLY` / `TYPE_DUAL→DUAL` /
  其它 → `UNKNOWN`）/ `BondedDeviceLister`（读 bond 列表，**只读元数据、不连接**）/ `BondedListing`（纯数据）。
  ⚠ **实测依据**：旧 `BleBondedDeviceScanner` **逐台 GATT 连接**（每台 30 s 超时）⇒ 5 台已配对 LE/DUAL 设备 =
  **150 s** ⇒ 配对页根本没法用。② **失败原因的判定顺序即语义**：权限缺失 → 蓝牙关闭（**先判这条**）→
  列表为空 ⇒ `NOT_PAIRED`（**刻意选它**：现有文案「设备还没有配对」/「先在设备的官方 App 里完成配对」
  **一字不用改**，比「扫不到设备」准确）；**不过滤非 LE 设备**（将来 RFCOMM 驱动需要它们），
  `UNKNOWN` 时两组传输层都保留。③ **通用层补两块能力** —— `driver/ble/ConnectTimeouts`（**连接超时的唯一
  口径**：GATT / RFCOMM 各 **8 s**）/ `driver/ble/BleGattCatalogProbe`（连一次取目录立刻断开，**复用**
  `AndroidBleGattClient`；⚠ **绝不能挂在列表渲染 / `discover()` 路径上**；**本批次只提供能力，不接调用方**）。
  ④ **数据模型** —— `HealthDevice.vendorId` 改 **`String?`**（null = **尚未认领**）；`DeviceSession` 增
  **`val vendorId: String`**（**非空** = 认领本会话的驱动）；`DeviceReason` 增 **`NO_SUPPORTED_DRIVER`**
  （**没有任何驱动认领这台设备**；`NOT_DISCOVERABLE` 本批次不删，T2 再删）。⑤ **文案** —— 新增
  `wear_reason_nodriver` / `wear_reason_nodriver_fix`（中英各一对，**键数 695 → 697**）+ designsystem 的
  两处 `when` 与图标分支。⑥ **编译面连带**（vendorId 可空 ⇒ **逐处显式收口、行为不变**）：
  `HealthRepositoryImpl`（未认领 ⇒ **提前判空** ⇒ `NO_SUPPORTED_DRIVER`；登记与绑定改用**会话认领的**
  `DeviceSession.vendorId`）、`WearPairingScreen`（副标题**提前判空**，**不用 `?: ""` 掩盖空值**）、
  两个会话各自返回自己驱动的 `vendorId`（驱动与会话共用 `VENDOR_ID` 常量，避免第二份字面量）。
  ⚠ **本批次只加层、不改行为**：现有 JRing / HRS 驱动的发现与连接逻辑**一行不改**；`discover()` **不删**、
  `HealthDriverRegistry` 行为**不改**（T2 才重写）。决策全文见 `docs/DEV-DESIGN.md` **D-91**。**PRD 不动**
  （仍 v1.33）。

### V2.9 (2026-11-18)

- **变更类型**：新增（第一个标准 BLE 服务驱动 + 一块通用能力）
- **变更内容**：新增 **§5.3「标准 BLE 服务驱动的口径（HRS：无设备时钟 / 无电量 / 不需要开测量窗口）」**，
  并在 §4.1 落位清单补 `core/wearable/driver/standard/` 与 `core/wearable/driver/ble/BleBondedDeviceScanner.kt` 两行。
  ① **第一个标准 BLE 服务驱动** —— **心率服务 HRS**（`0x180D` / 心率测量 `0x2A37`，`vendorId = "standard-hrs"`），
  落位 `core/wearable/driver/standard/`：`HrsMeasurementParser`（纯 Kotlin 解析 `0x2A37` 帧）/
  `StandardHrsDriver`（实现 `HealthDriver`）/ `HrsSession`（实现 `DeviceSession`）/
  `StandardHrsDiscovery`（纯逻辑：两源合并去重 + 失败原因定因）。② **通用层补一块能力：已配对设备枚举**
  （`BleBondedDeviceScanner` + 纯数据类 `BleBondedHit`）—— SPI 要求「发现要支持**扫描 + 已配对枚举**两种来源」，
  这对**每个驱动都有用**（标准 BLE 手表通常**不可发现**）⇒ 做成通用层能力而不是每个驱动各写一遍；
  **必须逐个连完就断**（BLE 单连接，连着不放会把 JRing 挤掉），**只试 LE / DUAL 设备**（纯 BR/EDR 的耳机 / 音响 /
  车机连了也白连）。③ **⭐ 附带产出（关键取证）**：枚举到的每个设备都打一行**关键字固定为 `wearable.gatt.catalog`**
  的日志（`device=… name=… service=… chars=…`）—— **手表暴露的全部 GATT 服务就在这里** ⇒ 据此判定华为专有协议
  （FE86）走 **GATT**（GoHiking 保持 BLE-only）还是 **RFCOMM**；真机取法 `adb logcat -d` 过滤该关键字。
  ④ **标准服务的三条口径**：**无设备时钟** ⇒ 样本 `measuredAtMs` 恒为 null（D-77 ③）；**无测量窗口** ⇒
  `measurementRenewalMs = null`、不启续开协程（D-87 ②）；**不谎报能力** ⇒ HRS 没有电量 ⇒ **不声明 `BATTERY`**
  （D-76 ③ / D-85 ②）。⑤ **解析口径**：**非法帧直接丢弃**（不用 null 值样本占位）；**心率 0 bpm 是合法数据**
  （与「帧里没有心率字段」区分开）；**接触检测位在 bit2 = 0 时必须忽略**；**多个 RR 值是正常情况**；
  **多字节字段一律小端**（Bluetooth Core Spec）。⑥ **DI** —— `di/BluetoothModule` 增一条 `@Binds @IntoSet`
  ⇒ 编排层（`:core:data`）一行不用改。⑦ **注册表聚合由「依次」改为「并发」**（DEV §9.3 D-90 / v1.39 订正，
  并同步订正 §5.1 的聚合规则第 1 条）：多驱动下串行 ⇒ 配对页等待 = **各驱动扫描时长之和**（JRing 12 s +
  HRS 8 s + 已配对枚举 ≈ 20 s+），**用户无法接受**；并发后总耗时 ≈ **max(各驱动)** ≈ 12 s，**与单驱动时持平、
  不劣化**；`StandardHrsDriver.discover()` 内部的「扫描」与「已配对枚举」同样改并发。**异常隔离与取消语义
  不变**（单个驱动抛异常仍降级 `UNKNOWN` + Timber 记日志、不影响其它驱动；`CancellationException` 仍直接
  向上抛）；**结果顺序仍按驱动注册顺序**（`awaitAll` 按索引返回 ⇒ 「去重先到先得」= 「注册顺序靠前」，
  口径稳定、测试可预期）。**有意接受的取舍**：并发时扫描与 GATT 连接会互相争抢射频（可能让某一路慢一点）
  —— 总耗时远好于串行，单路慢几百毫秒不影响可用性。⚠ **另按 Bluetooth Core Spec 订正两处**：HRS 多字节
  字段**一律小端**（任务书向量 #5/#6 把 RR 写成 `04 00` 却是大端读法、与同表向量 #4 的小端自相矛盾 ⇒
  实现取小端，任务书**字面字节**的解码结果另有单测钉住）；能量消耗的单位是 **kJ**（Spec 标称单位，字段名
  `energyExpendedKj`）。决策全文见 `docs/DEV-DESIGN.md` **D-90**。**PRD 不动**（仍 v1.33）——
  纯新增，不改任何现有行为。

### V2.8 (2026-11-18)

- **变更类型**：新增（传输层上提的边界裁定）
- **变更内容**：新增 **§5.2「通用 BLE 层与厂商驱动的边界（协议字节留在厂商私有包，传输层上提）」**，
  并在 §4.1 落位清单补 `core/wearable/driver/ble/` 一行。① **上提的只是传输层**（GATT 连接 / 服务发现 /
  特征定位 / 读写 / 订阅 / 写 CCC / 断链事件 / 关闭），**协议字节布局仍留在厂商私有包**、**不做通用编解码
  SPI**（§5 的纪律）—— 通用层只认「特征 UUID + 读写 / 订阅动作 + 字节数组」，**不出现「20 字节帧」
  「JRing UUID」「华为 5A 帧」** 这类协议语义；② **接口与纯数据类零 Android 依赖** ⇒ 可 JVM 单测，
  真机实现（`AndroidBleGattClient`）另立文件；③ **厂商指纹**用 `BleDeviceMatcher` 表达，通用层只给通用
  积木（广播名片段 / 广播服务 / 厂商数据 companyId / `anyOf` / `allOf` / `fingerprint(...)`），
  **厂商私有知识由厂商驱动在自己的私有包里组装**；④ **三处 API 分支原样搬运**（API 33+ 写特征值返回状态码
  int / 旧系统 `setValue(bytes)`；写 CCC 在 API 33+ 用 `writeDescriptor(desc, byte[])`、旧系统**反射**调
  `setValue(String)`；旧系统取字节**逐字节** `getIntValue(FORMAT_UINT8, i)`），判定抽成纯函数
  `BleApiLevel.*Strategy(sdkInt)`，分界点（API 33）由单测锁住 —— 真机只有一条分支能命中，另两条
  永远走不到也验不到；⑤ **断链语义沿用既有做法**：主动 `close()` **不触发** `linkLost`（`closed` 标志），
  另加**连接代次**作废迟到的旧回调。**本步不改 JRing** —— `driver/jring/` 一行未动，JRing 仍用自己那套
  （迁移是后续独立步骤），两层并存且 JRing 侧不向新层加任何引用。决策全文见 `docs/DEV-DESIGN.md`
  **D-89**。**PRD 不动**（仍 v1.33）—— 纯新增，不改任何现有行为。

### V2.7 (2026-11-18)

- **变更类型**：新增（多品牌接入的实现层落地）
- **变更内容**：新增 **§5.1「厂商驱动注册表」**，并在 §4.1 落位清单补 `core/wearable/driver/HealthDriverRegistry.kt`
  与 `core/wearable/di/` 两条。① 编排层（`:core:data`）**不再直接持有某一个 `HealthDriver`**，改为持有
  `HealthDriverRegistry`：**发现走注册表聚合、连接按设备 `vendorId` 路由**（查不到该厂商 ⇒ `UNSUPPORTED`）；
  ② `di/BluetoothModule` 改 abstract class，各厂商驱动走 `@Binds @IntoSet`，注册表由 `@Provides` 收集集合；
  ③ 聚合规则（依次发现 / 单驱动异常不中断整体并降级 `UNKNOWN` / 设备按 `deviceId` 去重先到先得 / 失败原因按
  `PERMISSION_MISSING > ADAPTER_OFF > HOST_OCCUPIED > NOT_DISCOVERABLE > NOT_PAIRED > NOT_BOUND_TO_THIS_PHONE >
  DEVICE_NOT_POWERED > UNSUPPORTED > UNKNOWN` 取优先级最高者 / 全空 ⇒ `NOT_DISCOVERABLE`）**原样写进注册表 KDoc**，
  属行为契约。决策全文见 `docs/DEV-DESIGN.md` **D-88**。**PRD 不动**（仍 v1.33）——纯实现层重构，
  **不新增任何用户可见功能**。

### V2.6 (2026-11-17)

- **变更类型**：新增（补充验证材料）
- **变更内容**：新增 §16「真机复测清单」—— 30 项**只能在真机上判定**的验收点，按 A 配对与握手 / B 开测量 /
  C 电量 / D 窗口续开 / E 断链重连 / F 落库与回看 / G 稳定性与边界 分组，每项给出可观察的期望现象与
  失败时的取证方式（logcat / HCI）。其中 B / C / D / E 直接对应 **D-87** 的四个实现口径，是本轮改动
  在真机上的验收依据；§16 明确「编译 / 单测 / lint / Room 迁移不复述」。原 §16 变更记录顺延为 §17。

### V2.5 (2026-11-17)

- **变更类型**：修改（补齐连接维持的实现口径）
- **变更内容**：① §5 的 `DeviceSession` 补 `measurementRenewalMs` / `linkLost` 两个成员与其理由；
  ② §6.2 新增「实现口径（D-87）」—— 开测量是连接的一部分（位图空集仍试开心率）、续开间隔由驱动给出
  （JRing 150 s）、电量新鲜度独立 5 分钟、握手期快照必须补发（`frames` 无 replay）、退避 1/2/4/8/15/30 s
  封顶且最多 10 次（≈180 s）耗尽置 `UNAVAILABLE` + `DEVICE_NOT_POWERED`、主动断开由 `closed` 标志抑制且
  迟到回调按代次作废。决策全文见 `docs/DEV-DESIGN.md` v1.35 的 **D-87**。

### V2.4 (2026-11-16)

- **变更类型**：修改（所有者要求：健康数据要能记录到运动记录里，并在记录详情里看得见）
- **变更内容**：**推翻 v2.3 的「v1 不落库不导出」**：
  ① §8 重写为「**健康数据落到运动记录上**」—— 新增 `health_sample` 表（FK → trip CASCADE，**只加表不加列**）、
     Room v6→v7 迁移（含 `schemas/7.json` + 插桩 `MigrationTest`），**并要求在 CI 启用插桩测试**
     （用「把它变成可验证的」来解决 v2.3 担心的问题，而不是靠「不落库」）；
  ② 新增 §8.3 **采样降采样策略**（设备 1 Hz → 每 10 秒一条，纯逻辑可单测）；
  ③ 新增 §8.4 **导出与备份**（`HealthJson` 独立段 + `TripJson.health` 可空字段 + `BackupBuilder` 自动带上 +
     `TripJsonRoundTripTest` 同步；GPX 不放 —— 无标准扩展位）；
  ④ 新增 §9.5「**记录详情 · 健康数据区块**」（既有 P-11 页上的新增区块，复用 `OverviewGrid` 指标形态 +
     Vico 曲线；无样本 ⇒ 整块不出现）；
  ⑤ §9.6 隐私组：「保留与导出」说明块 ⇒ **「保存到运动记录」开关**（默认开）；与「采集健康数据」是**两个维度**
     （前者管连不连，后者管数据去哪），后者关闭时前者**置灰**；两个开关都只影响「今后」，
     已写进行程的样本不删除；
  ⑥ §14 里程碑新增 **M4「健康数据落库 + 记录详情区块 + 导出」**，M5 起顺延；
  ⑦ §15 回填清单更新（PRD §7.1/§7.3/§7.5/§9.5、DEV-DESIGN §9.3 D-80）。

### V2.3 (2026-11-16)

- **变更类型**：修改（砍掉一条设计线）
- **变更内容**：**所有者 2026-11-16 裁定「不用设计导入这种方式」** ⇒ **删除「导入厂商导出文件」整条线**：
  ① 删除 §9.5「导入官方导出文件」屏（预览/进度/结果三段对话框）与相关文案键（`wear_import_*`）、
     健康设备页的「导入官方导出文件」入口（空状态次按钮 + 底部操作区第二格 + 线框）；
  ② §10 改为「**不做的路（记录）**」—— 接入**只有直连一条路**；并留一条约束：
     即便将来要支持导入，也**必须复用 `F-IO` 的安全模型**，不得旁路新开不可信输入口；
  ③ `SampleOrigin` 去掉 `IMPORTED_FILE`，只剩 `DEVICE_STREAM` / `DEVICE_SNAPSHOT`；
  ④ 里程碑删除 M4「文件导入」，M4 起顺延为 M4=JRing 驱动 / M5=步数 / M6=睡眠历史；
  ⑤ 解绑确认文案去掉「已导入的记录不受影响」（v1 不落库，没有这类记录）。

### V2.2 (2026-11-16)

- **变更类型**：修改（口径改写）
- **变更内容**：**所有者 2026-11-16 裁定 ——「不用再测电池了，应该是硬件问题；设计时按正常硬件来，不考虑这个出问题的硬件」**：
  ① §2 教训 #2 由「设备只有插线才开 BLE」改写为「**实测那枚机件的个体硬件故障**，不作为协议结论、也不作为品类通例；
     本设计按**正常可穿戴硬件**（戴着、不充电、可连续工作与测量）设计」；
  ② `DeviceReason.DEVICE_NOT_POWERED` 的语义由「仅充电时上电的型号」改为通用的「**设备当前没有工作（未开机 / 故障）**」，
     对应文案同步改为通用表述；
  ③ 配对页「不承诺做不到的事」改为通用口径（不臆测原因）；
  ④ §14 里程碑 M5 的门禁由「双重门禁（含电池结论）」改为「G-F 判定通过 + **换用正常硬件**」，
     产品形态按**正常可穿戴**设计（连续连接 + 实时流 + 测量会话），§10 的设计线**全部保留**。

### V2.1 (2026-11-16)

- **变更类型**：修改（并入界面设计）
- **变更内容**：§9 由原来的「UI 契约」表替换为完整的**界面设计规格**（@designer 出稿）：
  ① §9.0 全局约定（13 条硬约束落地表、视觉基线与深色主题纪律、**跨屏统一的状态词汇表**、
     9 种不可用原因 × 短句/行动句、数值占位符规则、离线优先、wear_* 文案键索引、映射落位与单一口径纪律）；
  ② §9.1 记录页设备指标卡（区块树、比例约束、组件清单、**12 行状态矩阵**、中英文案表、交互要点、线框）；
  ③ §9.2 设置→健康设备列表（设备行三行结构、**电量快照带读取时间**的特殊规则、空状态、线框）；
  ④ §9.3 配对流程（四子态：权限/扫描/配对中/失败，含 **Android ≤30 精确位置提示**，线框）；
  ⑤ §9.4 设备详情（设备信息 + 能力明细「已支持 N 项」+ 解绑二次确认，线框）；
  ⑥ §9.5 导入官方导出文件（**复用 F-IO 的对话框体系**，预览/进度/结果三段，含「不挂行程」告知，线框）；
  ⑦ §9.6 隐私开关（采集开关 + 保留与导出说明 + 设备标识不导出说明，线框）；
  ⑧ §9.7 跨屏一致性、无障碍（最小点击区 48dp、朗读顺序、字号放大 1.3×、窄屏/横屏、深色验收）、口径一致性表；
  ⑨ §9.7.5 本节新增的产出项（文案键、designsystem 组件、各 feature 屏、app 装配回调、prototype 同步）。

### V2.0 (2026-11-16)

- **变更类型**：修改（架构评审后的重构）
- **变更内容**：
  ① **删掉约两层推测性抽象** —— 去掉通用 `FrameCodec` SPI、`IntegrationPath` 四层枚举、
     `CapabilityDescriptor`（降为 `HealthCapabilitySpec` 两字段）、`Prerequisite`/`UnavailableReason`
     （并入 `GhError.DeviceUnavailable` + `DeviceReason` 枚举）、`HealthRecord`（推迟到 M7）、`core/model/health` 新包；
  ② **v1 不进 Room、不导出健康数据**（不可验证的迁移不能发到用户手上）；
  ③ **文件导入并入 `F-IO` 的来源类型**，不新开不可信输入口，复用 F-IO-60…65 的安全模型；
  ④ **首个驱动改为标准 BLE 手表**（唯一今天可交付的），JRing 驱动排到 M5 并加双重门禁；
  ⑤ 修 3 处内部矛盾（冻结值 vs「—」、unit 放 core、`value` 非空导致无法表达「未上报」）；
  ⑥ 补 §12「标准 BLE 手表的 14 条差异」并让模型容纳（无设备时钟/能力来源可插拔/发现方式/MAC 随机化等）；
  ⑦ 按 DEV §1.6 把面向用户的文案移出 core（`GhError` + `ErrorTextMapper`）；
  ⑧ 枚举补 `wire()`/`fromWire()`/`UNKNOWN`（DEV §3.3）；`deviceId` 改本地 UUID 且 `identity` 永不导出（PRD §9.5）；
  ⑨ 步数不进 v1 枚举，终局改为「并入既有计步链最高层」并对齐 BLE 文档 §6；
  ⑩ 依赖图补 `core:data → core:wearable`（DEV §2.1 / D-59）；
  ⑪ 里程碑重排 M0~M7；D 编号与 BLE 文档去重（本文 D-75~D-79，BLE 从 D-80 起）；
  ⑫ BLE 清单与 `uses-feature` 统一放 `app` 清单（保持 `core:data` 是唯一有模块清单的模块）。

### V1.0 (2026-11-16)

- **变更类型**：新增
- **变更内容**：初版。基于 JRing `Smart_Ring_01_18` 的协议逆向与实机验证（L3），提出厂商无关的可穿戴健康设备接入层：
  领域模型与能力模型、驱动 SPI、连接状态机与强制时间同步、能力自描述与降级链、权限合规、UI 契约、
  12 条实测陷阱、新品牌接入 checklist、五阶段里程碑。


---