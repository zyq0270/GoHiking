# 蓝牙指环接入 · 设计预案（GoHiking）

| 项目 | 内容 |
| --- | --- |
| 文档名称 | 蓝牙指环接入设计预案 |
| 文档版本 | v1.6 |
| 文档状态 | **协议层已达成 L3（自写客户端独立跑通完整闭环）；驱动可按正常硬件推进**。2026-11-16 实测：协议（20 字节帧 / 命令码表 / 回包字段 / 96 位功能表）**全部还原并实机验证**；⚠️ **2026-11-17 实现期用真实帧复核，订正两处**（设备信息尾部 4 字节**不是 CRC**、`0x20` 位图区间差一字节）—— 详见 **§1.3 实测订正**。⚠️ 实测那枚戒指「只有插着充电线才开 BLE」，经所有者 2026-11-16 判定为**该枚设备的个体硬件故障**，**不构成协议结论、也不作为品类通例** ⇒ 本文与通用层均按**正常可穿戴硬件**设计（戴着、不充电、可连续连接与测量）。另：实测中该固件的**充电标志位恒为 1**（厂商缺陷，官方 App 因此永远显示「充电中」）⇒ 该字段不作为事实展示。 |
| 最后更新 | 2026-11-16 |
| 上游需求基线 | [docs/PRD.md](./PRD.md) **v1.31** |
| 工程基线 | [docs/DEV-DESIGN.md](./DEV-DESIGN.md) **v1.28** |
| 逆向案卷 | `C:\Users\hxzha\.local\share\android-reverse\cases\20261116-ring` |
| 文档用途 | 实施前的架构裁定 + 任务分解。**实施时必须回填 DEV-DESIGN §2.1/§2.2/§9.3 与 PRD §4.6/§10，本文随即归档到 `docs/archive/`** —— 避免与 DEV-DESIGN 形成两份口径（教训 D-37/D-53）。 |
| 配套文档 | **[docs/WEARABLE-HEALTH-DEVICE.md](./WEARABLE-HEALTH-DEVICE.md)** —— **厂商无关**的可穿戴健康设备接入层设计（本文是它的第一个驱动实现）。JRing 直连若最终不可行（充电前提 / 绑定墙 / 电池问题），通用层仍然成立。 |
| 归属 | 模块 `core:wearable`、领域模型、连接状态机、时间同步策略、UI 契约 **由通用层拥有**；本文只负责 **JRing 驱动（通用层的 M5）**。DEV-DESIGN §9.3 编号：通用层 **D-75 ~ D-79**，本文 **D-80 起**（不重复）。 |

---

## 1. 结论摘要

> **闸门 G-F 已通过（2026-11-16）** —— 直连路线**判定为可行**，逆向侧已达 **L3**（自写客户端独立跑通完整闭环）。
> 证据见案卷 `cases\20261116-ring\EVIDENCE.md`（41 行 / 21 条 L3）与 `01-fingerprint\feasibility.md`。
> 下方结论与任务分解在此结论下解冻。

1. **新建模块 `:core:wearable`**，依赖只允许 `core:model` + `core:common`；**禁止依赖 `core:location`**（会拖进 AMap+GMS）。
2. **协议层（帧格式 / 命令集 / 载荷解析 / 历史批量拉取状态机）一律不预先设计** —— 那是逆向输出的产物，提前写等于写一份会被整体推翻的虚构规格。
3. **只建「缝」**：`RingDataSource` 接口 + 纯判定函数 + 假实现 + DI 绑定 + 会话接线。逆向出证据后，**只在其下插入实现，上面一行不动**。
4. **戒指数据不进 `SessionState.Active`、不进 `TripEntity`、不动 Room**。`RecordingSession` 单独暴露 `StateFlow<RingMetrics?>` / `StateFlow<RingStatus>`，由 UI 侧 `combine`。
5. **不动 `RecordingService` 的前台服务类型**（不加 `connectedDevice`），避免「撤销邻近设备权限 ⇒ 记录服务崩溃」的 P0 回归。
6. **计步源冲突**：完全不动计步链。等逆向证明戒指步数的语义后，再把戒指提升为**计步链最高层**（`stepSource` 增加 wire 值 `RING`），并以 PRD 批量改版的方式一次性落地。
7. **睡眠数据不进记录会话**（"哪一晚"在会话里没有语义），它属于独立域（独立表 / 独立仓库 / 独立页面）。

### 1.1 实测确认的协议事实（设计输入）

| 项 | 实测结论 | 对设计的影响 |
|---|---|---|
| GATT | 服务 `00001800`(Generic Access) / `00001801`(Generic Attribute) / `0000fef5`(厂商，9 个 128-bit 特征值) / **`000056ff`(厂商数据服务)**；数据通道 **`000033f3`(write) / `000033f4`(notify)**；CCC = `00002902`（写 `01 00` 开通知） | UUID 直接写死即可，**不需要**运行时下发 |
| 帧格式 | 固定 **20 字节**；`byte[0]`=命令/回包码；`byte[1..]`=字段（多为小端 16/32 位）；未用字节补 0；**常规命令无校验字节**（sum8 仅历史同步帧 `0xA3`） | 编解码器是纯函数，可 JVM 单测 |
| ACK | 设备对每条写命令**原样回显同字节** | 回包须按首字节区分「ACK 回显」与「业务数据」，否则会把 ACK 当数据 |
| 已验证命令 | `0x01` setDeviceTime / `0x0C` getDeviceInfo / `0x0B` getDeviceBatery / `0x03` getCurSportData / `0x04` sendVibrationSignal | 这 5 条就够撑起 v1 的最小闭环 |
| 已读到的真实值 | 固件版本 `0x94`(148)、MAC、**电量 99%**、设备时间戳 | |
| **没有标准心率服务** | 实机 GATT 表**无 `0000180d`** | ⛔ 心率**不能**靠标准 HRS 白拿，必须解私有帧（`0x03`/`0x13`/`0x20` 家族）⇒ `RingMetrics` 的心率来源要等帧语义解完 |
| 广播指纹 | companyId `0x4A59`('JY') + MAC + 固件版本 + 标志；广播 service UUID = `0000fef5` / `00001812` | 不用连上就能识别型号与固件版本 |
| 鉴权 | **完全不需要**：无设备端密钥握手，`validate_sdk`/`gear_auth` 都是厂商 App 的客户端侧判定 | 客户端零凭据、零联网 |

### 1.2 两个实测出来的必做项（原计划里没有，现在补上）

1. **连接保活状态机（自写）** —— 手机侧实测连接**每 ~6 秒**就被断（`CONNECTION_TIMEOUT` → `CONNECTION_FAILED_ESTABLISHMENT`），
   而 Windows 侧直连期间稳定。断链来自官方 App 的会话层与「同厂设备抢链路」，**不是设备协议层**。
   ⇒ GoHiking 侧必须自写：连接状态机（`CONNECTING`/`CONNECTED`/`RECONNECTING`）+ 退避重连 +
   **重连后重新做时间同步** + 把状态暴露给 UI。
2. **连接后强制时间同步** —— 设备自带时钟实测偏差 **≈ 16.8 天**（同步前回包时间戳 1793382629 vs 真实 1794834118）。
   ⇒ 任何带时间戳的数据（心率历史、睡眠分块、步数时段）在同步前**都是错的**，而且错得很隐蔽（数值看着合理、时间整体偏）。
   ⇒ **连接成功的判据必须包含「时间同步已确认」**，不能只看 GATT 连上了。
3. ⚠️ **（2026-11-16 实测，仅此一枚）该戒指的 BLE 只在插着充电线时可用** ——
   拔线后 20 秒内连接断开、25 秒扫描完全扫不到（不广播），**即使电池读数 100%、且戒指戴在手指上**。
   ⇒ **所有者 2026-11-16 判定：该枚机件为硬件故障**（不再追查电池），**这不构成协议结论、也不作为品类通例**。
   ⇒ §10 的「持续连接 + 实时心率流 + 测量会话」设计线**保留**，按**正常可穿戴硬件**实现；
   本文与通用层的验证都应**换用正常硬件**复测。
   ⇒ 保留一条**通用**结论：「**设备当前没有工作**」必须是一个可解释的失败原因（`DeviceReason.DEVICE_NOT_POWERED`），
   但它指的是设备未开机 / 故障这类**个案**，不是品类约束。
   ⚠️ 实测中「戒指自带 WiFi AP + FTP」在**故障机件**上同样不可用（所有者 2026-11-16 指出它也要求插线才有电）；
   在**正常硬件**上它是可用的第二通路。
   ⇒ **不做「导入厂商导出文件」**（所有者 2026-11-16 裁定）⇒ 接入只有直连一条路。

### 1.3 实测订正（2026-11-17，**实现期用真实帧复核后改写**）

本文 v1.5 及更早版本记录的三条协议事实，经 2026-11-17 用案卷**真实帧重新计算**后被推翻或修正。
**旧版本文档写错了，已按本节为准**（保留旧说法是为了让后来的读者知道「为什么会踩这个坑」）。

#### ① `0x0C` 回包尾部 4 字节**不是 CRC-32**（旧文档：「含厂商 CRC-32 自校验」）

- 复核方法：取案卷 `03-traffic/probe-*.json` 里 **59 条真实 `0x0C` 回包**，
  按 SDK 算法（poly `0xEDB88320` / init `0xB5A650AA` / 反射 / xorout `0xFFFFFFFF`）
  穷举 **8 种子区间 × 6 种 CRC 变体**（反射 / 非反射、两种 init、去 / 留 xorout、LE / BE 存储序），
  与尾部 4 字节逐帧比对。
- 结果：**0 / 59 通过**（任何子区间、任何变体都无一例命中）。
  ⇒ 尾部 4 字节**不是这个 CRC**，更像**随机量 / nonce**（`05-impl/CAPABILITIES.md §2.1` 亦称尾部为「随机量」）。
- 旁证：真实 `0x0C` 帧尾部第 3 字节**恒为 `0x19`**，而旧文档举例的那条帧是 `0x0D` ⇒ 那条**不是实机帧**。
- **实现口径**：`RingCrc32` 仍按 SDK 算法实现（算法本身有用，单测用自造正确帧验证），
  但**驱动不再把 `crcOk` 当作准入条件**（否则会丢掉**全部**设备信息），只记日志。
  ⇒ **不要**在代码里写「校验 CRC 通过才接受设备信息」。

#### ② `0x20` 功能位图的字节区间是 `frame[1..12]`，**没有独立的 result 字节**（旧文档：「b1=result，b2..b13=96 位」）

- 复核方法：把实机 `0x20` 回包按两种口径展开 96 位，比对该机型的已知画像
  （心率=1、血氧=1、心率自动间隔=1、ECG=0、离线血氧=0）。
- 结果：

  | 口径 | 心率(6) | 血氧(5) | ECG(9) | ECG_XT(21) | 心率自动间隔(18) | 离线血氧(81) |
  | --- | --- | --- | --- | --- | --- | --- |
  | **`frame[1..12]`（采纳）** | 1 ✅ | 1 ✅ | 0 ✅ | 0 ✅ | 1 ✅ | 0 ✅ |
  | `frame[2..13]`（旧说法） | 1 | 1 | **1 ❌** | **1 ❌** | **0 ❌** | 0 |

  ⇒ 旧口径与机型画像**三处矛盾**。
- 旁证：SDK 的分发器（`BluetoothLeService.smali`）是把响应的**第 1..12 个 hex 段**各展开 8 位
  （掩码 `{1,2,4,8,10,20,40,80}`，**bit0 在前**），且 `onGetBandFunction(result, …)` 的 result 是**常量 1**、**不来自帧**。
- **实现口径**：`BandFunctionFlags` 按 `frame[1..12]` 展开；单测用「28 个置位 + ECG=0」把两种口径钉死。

#### ③ `0x03` 时间戳的十进制写错了

- 旧文档写 `1792364261`，但 `0x6AFB6EE5` 实际 = **1794862821**（旧值对应的是 `0x6AD54EE5`，另一个数）。
- **实现一律用十六进制**，无歧义。

---

## 2. 前提与边界

| 项 | 值 | 来源 |
| --- | --- | --- |
| 拓扑 | **直连戒指 BLE GATT 设备本体，不经云** | 所有者明示 2026-11-16；案卷 `00-input/topology.md` |
| 目标等级 | **L3**（自写客户端跑通，设备接受） | 案卷 `case-init.ps1 -TargetLevel L3` |
| 合规 | 设备自有 | 同上 |
| 协议 | **未知**（帧头/命令/校验/UUID 全部待逆向） | 案卷 S2 未起跑：缺 APK 与设备 |
| 目标用户价值 | 心率 / 血氧 / 睡眠 /（可能的）戒指步数 | 案卷 `references/health-ring.md` B7 最小验证集 |

**不在本案范围**：官方 App 的破解、绕过厂商鉴权、任何第三方设备的生产流量。

### 2.1 闸门 G-F：可行性判定（先于一切 App 侧工作）

> 判定清单的可执行版在案卷：`cases\20261116-ring\00-input\feasibility-gate.md`。
> 判定结果写进 `cases\20261116-ring\01-fingerprint\feasibility.md`（含证据引用与结论）。

**F1 / F2 / F3 三条必须同时成立**，否则判定「不可行」：

| # | 判定项 | 怎么判（可执行，不靠感觉） | 不通过时的处置 |
| --- | --- | --- | --- |
| **F1** | **直连可达** | nRF Connect **不开官方 App** 能连上戒指；能枚举到 service / characteristic UUID；能看到持续 notify 数据流 | 先在官方 App 解绑后重试（单主机绑定墙）；仍连不上 ⇒ 不通过 |
| **F2** | **协议可还原** | snoop log 中至少取出一条「App→设备写」与一条「设备→App 通知」；能对齐出帧布局（帧头 / 命令 / 长度 / 校验）；**时间同步可验证**；历史数据能解出 ≥2 条、时间戳连续、生理值合理（40–200） | 帧每次会话都变且密钥不可复现 ⇒ 不通过 |
| **F3** | **不被厂商锁死** | 静态分析确认：数据路径**不依赖**「云端按账号下发的配对密钥」；首次使用不强绑云账号 | 云端下发密钥且无解绑 / 取 token 途径 ⇒ 天花板 L2 ⇒ **GoHiking 直连不可行 ⇒ 放弃** |

**辅助判据**（不单独定生死，但决定工作量与性价比）：

- S2 形态指纹：Flutter / RN 友好；**加固壳 + 核心在 native + 白盒加密 ⇒ 3 天以上 ⇒ 需重新评估性价比**
- 帧是否明文：明文 ≈ 1 天；应用层固定密钥 ≈ 1–2 天；白盒 + 云下发 ⇒ 直接走放弃路径
- 是否需要解绑/重置设备（放仓长充复位等）—— 若复位流程不可得，调试成本会失控

**判定为「不可行」时的动作（必须真的什么都不做）**：

1. **GoHiking 侧零改动** —— 不建 `:core:wearable`、不改 `AndroidManifest.xml`、不动 `gradle.properties`、不回填 PRD/DEV
2. 案卷里写下判定结论与证据（**不许写「该功能不存在」**，只写「实测不可行 + 证据 + 尝试过什么」）
3. 走**替代路径**：官方 App 导出 JSON / CSV → GoHiking 既有的 `F-IO` 导入通道。
   代价是失去实时性；换来零逆向、零协议维护、零厂商固件变更风险。**这个替代路径本来就存在，不需要额外开发。**

**判定为「可行」时的动作**：按 §10 的 T0→T9 顺序开工，并把 G-F 判定记录贴进 DEV-DESIGN §9.3 的决策行。

---

## 3. 架构裁定

### 3.1 被否决的原提案（及理由）

| 原提案 | 裁定 | 理由 |
| --- | --- | --- |
| 预先设计 `protocol/RingFrame`、`RingFrameCodec`、`RingCommand` | **否决** | 帧布局、字节序、校验、命令集都是逆向输出。现在写 = 写一份会被整体推翻的规格，还附赠锁死虚构的测试 |
| 预先设计 `RingHistoryStateMachine` | **否决** | 连协议有没有 ACK / 分页 / 结束标记都不知道，状态机是纯投机 |
| `transport/BleTransport` + `transport/GattSession` 两层 | **合并** | GATT 客户端**就是**传输层，不存在第二个实现来证明这个缝有价值 |
| `consent/BluetoothConsent` 独立同意对象 | **否决** | BLE 的门是**运行时权限** + 已有的 P-01 政策同意。两个可变全局量 = 两份「用户是否同意」的真相 |
| 新增 `SessionState.Active` 字段（HR/血氧/步数/来源） | **否决** | 两个时钟写进同一个 `copy()`；GPS 热路径会反复重发戒指的旧值；且制造「Active 里一份、戒指流里一份」的双份基准 |
| 新增 `TripEntity` 列 + Room v6→v7 迁移 | **否决（slice 1）** | 迁移的 `MigrationTest` 是仪器化测试，CI 默认禁用 ⇒ 不可验证的迁移会被发出去；还会波及 PRD 7.1/7.3、导出 JSON、备份 README |
| 给 `RecordingService` 加 `foregroundServiceType="connectedDevice"` | **否决** | `startForeground` 要求**每个**已声明类型的先决条件；用户在记录中撤销「邻近设备」⇒ `SecurityException` ⇒ **记录服务直接死**。这是无关权限牵连主链路的 P0 回归 |
| 给 `BLUETOOTH_SCAN` 加到 P-01 权限引导页 | **否决** | PRD §10 规定「何时申请」是**唯一**申请点；D-39 当初就是因此把媒体权限从 P-01 摘掉 |
| slice 1 就做戒指 UI | **否决** | 会做出一个「戒指已连接」却永远收不到数据的界面 —— D-53 的失败形态 |

### 3.2 前提纠错（评审中发现的既有事实）

| 原以为 | 实际 | 影响 |
| --- | --- | --- |
| 只有一个 core 模块自带 `di/` 包 | **三个**：`core/data`、`core/database`、`core/elevation` | 模块内 `di/` 有先例，可照抄 `ElevationModule` |
| `core:location` 是纯逻辑层 | **不是**。DEV §2.2 写明其内容含「传感器」，`StepSources.kt` 直接用 `Context`/`SensorManager` | 戒指属于「设备源」语义，不算越界，但目录名 `location` 装不下 BLE ⇒ 独立模块仍是对的 |
| 照抄 `core/location/build.gradle.kts` | 它带 `amap.combined` + `play.services.location`（D-15/D-17 重复类地雷） | 照抄 `core/elevation/build.gradle.kts`，并**删掉**它的 `core:location`/`core:database` 依赖 |
| `core:model.StepSource` 与 `core:location.StepWire` 已有重复 | 确实重复（两处步数 wire 值） | 戒指 wire 值**只放一处**，不再造第三份 |

---

## 4. 目标模块与文件计划

### 4.1 Slice 1 —— **G-F 通过之后**才建（当前暂缓）

> ⚠️ 本节整表**当前不执行**。T0–T9 被闸门 G-F 挡住：先证明「能直连 + 协议可还原 + 不被厂商锁死」，再回头动这些文件。理由与放弃路径见 §2.1。

| 路径 | 职责 + 关键公开 API |
| --- | --- |
| `settings.gradle.kts` | **由通用层负责**（见 WEARABLE §4.1：在 `:core:*` 组内按字母序插入 `include(":core:wearable")`） |
| `core/wearable/build.gradle.kts` | 以 `core/elevation/build.gradle.kts` 为模板；依赖仅 `core:model` + `core:common` + coroutines + hilt + ksp + timber + junit4 + coroutines-test；**不引 amap / play-services** |
| `core/wearable/driver/jring/RingDataSource.kt` | 唯一的缝：`interface RingDataSource { val metrics: Flow<RingMetrics>; val status: Flow<RingStatus>; fun pause(); fun resume(); fun close() }`（镜像 `StepSource`） |
| `core/wearable/driver/jring/RingMetrics.kt` | 仅实时值：`data class RingMetrics(val heartRateBpm: Int?, val spo2: Int?, val deviceBatteryPct: Int?, val receivedAtMs: Long)` —— **无步数、无睡眠** |
| `core/wearable/driver/jring/RingStatus.kt` | 运行时状态：`enum RingStatus { CONNECTED, CONNECTING, DISCONNECTED, UNSUPPORTED, UNAVAILABLE, UNKNOWN }` |
| `core/wearable/driver/jring/RingAvailability.kt` | 选择期判定：`enum RingAvailability { AVAILABLE, UNSUPPORTED, UNAVAILABLE }` |
| `core/wearable/driver/jring/RingSourcePlan.kt` | 纯判定：`object RingSourcePlan { fun decide(hasPermission: Boolean, hasBleAdapter: Boolean, hasBleFeature: Boolean): RingAvailability }` |
| `core/wearable/driver/jring/RingSourceFactory.kt` | `interface RingSourceFactory { fun create(ctx: Context, hasPermission: Boolean): RingDataSource }` + `AndroidRingSourceFactory`（slice 1 只做能力检查，不碰 `BluetoothGatt`） |
| `core/wearable/driver/jring/UnavailableRingDataSource.kt` | `object`，镜像 `UnavailableStepSource` |
| `core/wearable/driver/jring/FakeRingDataSource.kt` | 放 **main 源集**（镜像 `FakeAltitudeFuser`）：合成 HR/血氧/电量 + 状态迁移 |
| `core/wearable/driver/jring/RingMetricsRules.kt` | 纯规则：`fun isFresh(metrics: RingMetrics?, nowMs: Long, maxAgeMs: Long): Boolean` —— 过期显示「—」，绝不冻结一个数字 |
| `core/wearable/di/BluetoothModule.kt` | `@Provides @Singleton fun provideRingSourceFactory(): RingSourceFactory` |
| `core/wearable/src/test/.../RingSourcePlanTest.kt` | 中文反引号测试名、一断言一条，镜像 `StepSourcePlanTest` |
| `core/wearable/src/test/.../RingMetricsRulesTest.kt` | 新鲜度边界用例 |
| `core/data/build.gradle.kts` | 增 `implementation(project(":core:wearable"))` |
| `core/data/.../recording/RecordingSession.kt` | 注入 `RingSourceFactory`（**不给默认参数**，同 `compassProviderFactory` 的理由）；`start()` 里逐场创建、`releaseRingSource()` 镜像 `releaseStepSource()`；暴露 `val ringMetrics: StateFlow<RingMetrics?>` 与 `val ringStatus: StateFlow<RingStatus>`；**不动** `SessionState.Active`、**不动** `TripEntity` |
| `app/src/main/AndroidManifest.xml` | 见 §8 |
| `core/location/.../PrivacyConsent.kt` | 消息去「AMap」前缀（2 行），AMap 调用点自带 `AMap …` 前缀 |
| `docs/DEV-DESIGN.md` | §2.1 模块图 + §2.2 接口表 + **§9.3 新增 D-80** + §10 修订记录行 |
| `docs/PRD.md` | §4.6 项目结构 + §10 权限行（档=按需）+ §9.5 隐私健康数据条款 + §13 编号索引重算 + 修订记录行 |
| `gradle.properties` | `gohiking.versionName` 0.7.0 → **0.8.0**（新增模块 = 新功能 = Minor）；`versionCode` 仅在对外分发时 +1 |
| `CHANGELOG.md` | `[Unreleased]` 下 `### Added` 条目 |

### 4.2 延后 —— 有逆向证据 + 有硬件才建

| 路径 | 内容 | 依赖的证据类别 |
| --- | --- | --- |
| `core/wearable/driver/jring/RingTransport.kt` | `interface RingTransport { suspend fun connect(); suspend fun write(b: ByteArray); val incoming: Flow<ByteArray>; fun disconnect() }` | 形状现在可定，实现要 UUID |
| `core/wearable/driver/jring/AndroidBleRingTransport.kt` | `BluetoothLeScanner`/`BluetoothGatt` 实现，UUID 由构造参数注入 | GATT service/characteristic UUID、notify vs write、是否需配对绑定、MTU |
| `core/wearable/driver/jring/RingProtocol.kt` | `interface RingProtocol { fun parse(frame: ByteArray): RingMetrics?; fun encode(cmd: RingCommand): ByteArray }` | 帧布局 |
| `core/wearable/driver/jring/VendorRingProtocol.kt` | 按证据实现 | 帧布局 + 命令集 |
| `core/wearable/driver/jring/RingFrame.kt` / `RingFrameCodec.kt` / `RingCommand.kt` / `RingPayloadParser.kt` / `RingHistoryStateMachine.kt` | 帧头/字节序/校验/分片；命令集；HR/血氧/电量/时间戳载荷布局；历史批量拉取的 ACK/分页/结束语义 | 全部 |
| `core/wearable/driver/jring/RingRepository.kt` + `RingDayEntity.kt` | **睡眠/历史数据独立域**：独立表、独立仓库、独立页面 | 睡眠的夜界、时区、聚合口径、夜归属由设备还是手机决定 |
| `core/data/src/main/AndroidManifest.xml` | 若需要后台同步：`RingSyncService`，`foregroundServiceType="connectedDevice"` + `FOREGROUND_SERVICE_CONNECTED_DEVICE` | 需求（后台拉睡眠）成立 |

**已知的实现陷阱（写实现时必须记住）**：
- `BluetoothGatt` 实例在 `disconnect()` 后**不可复用**（Android 经典坑）；重建必须新实例。
- 并发 GATT 操作约 10 个会被系统限流。
- 回调落在 binder 线程，解析与状态迁移必须切到协程。
- Doze 下扫描会被压制。
- 权限被撤销时抛的是 `SecurityException`，且**发生在 connect/reconnect/write 运行时**，不只是构造时 ⇒ 每个 BLE 入口都要兜。

---

## 5. 数据流与节拍（为什么戒指数据不进 `SessionState`）

```
戒指 (BLE notify, ~1 Hz)
   │  RingDataSource.metrics: Flow<RingMetrics>
   ▼
RecordingSession.ringMetrics: StateFlow<RingMetrics?>      ← 独立时钟，独立流
   │
   └── UI 侧 combine(session.state, ringMetrics, ringStatus)  ← 消费侧合并（D-45 的既有做法）
```

理由：

1. `SessionState.Active` 由 `onSample` 按 **GPS 定位点**驱动；每次心率 notify 都重建这个类，等于让 GPS 热路径和戒指热路径抢同一个对象（它还带着 `distanceM`/`pointCount`/`markers`）。
2. 合进 `state` 会产生**两份真相**（`Active` 里一份、戒指流里一份），可以互相矛盾 —— 这正是 D-35 立规矩要避免的「两份基准」。
3. 合并后，戒指的旧值会被**每个 GPS tick 重新发布一次**（省电模式下可能滞后 3 秒）。
4. 既有先例：`RecordingSession.keepScreenOn: StateFlow<Boolean>`、`blindVoiceEnabled: StateFlow<Boolean>` 都是独立 `StateFlow`，UI 侧 `combine`（D-45 的 `ProfileUiState` 三源合并）。

**新鲜度规则**：以戒指自己的时钟 `receivedAtMs` 为准判定过期（不是 GPS 时钟）；过期则 UI 显示「—」，**绝不显示一个冻结的数字**（PRD 7.1「绝不编造」）。

---

## 6. 计步源冲突（唯一需要 PRD 改版的一项）

**不碰计步链（G-F 之前与之后的第一版都不碰）。**

- 戒指步数的语义**尚未证明**：只在佩戴时计？佩戴时是否清零？是会话相对增量还是当日累计？
- 加一个并列的 `ringStepCount`，会让记录页/详情页/历史列表/统计/导出 JSON/备份 README **每一处都出现两个步数**，而没有任何 PRD 规则说谁说了算 —— 这正是 D-37 为配速修掉的「两份口径」陷阱。
- PRD §4.5.3 已把计步链钉成四级（`F-REC-70` 为 P0），PRD §4.5.5 还写着「步数不是核心指标……**不为步数引入重方案**」。一枚 BLE 指环正是「重方案」。

**逆向证明之后的决策（现在就记下来，届时一次性落地）**：

> 把戒指提升为**现有计步链的最高层**（在 `SENSOR_COUNTER` 之上），`steps`/`stepSource` 两列**形状不变**，`stepSource` 增加一个 wire 值 `RING`。
> 理由：一次行程 = 一个步数 = 一个来源；佩戴时戒指数据严格更优（PRD §4.5.5 的「手机不在身上 → 计的是设备的步数」caveat 直接消失）；且能复用全部既有管道（PRD 7.1 `stepSource`、7.3 导出、`F-REC-74` 详情页标注步数来源、`core:model.StepSource`）。

必须同时定下的两条硬规则：

1. **来源在会话开始时冻结** —— 记录中戒指断开**不得**中途换成手机计步链（否则步数在行程中途跳变）。行为对齐 `F-REC-72`：步数冻结在最后值，UI 提示「戒指已断开，步数停止更新」。
2. **这是一次 PRD 改版**，不是零散改动：§4.5.3 四级表、`F-REC-70`、§7.1 `stepSource` 注释、§7.3 `stepSource`/`stepSourceNote`、`core:model.StepSource` 枚举、`BackupBuilder` 的 README 枚举 —— **一个批次一起改，并升 PRD 版本**。

---

## 7. 睡眠数据的归属

`sessionMinutes` 挂在一次行程上语义不通（「哪一晚？」）。睡眠是**按夜批量的离线数据**，属于独立域：

- 独立表（`RingDayEntity`：夜界、时区、各段睡眠、心率摘要、血氧摘要）
- 独立仓库（`RingRepository`）+ 独立页面
- 不进 `SessionState`、不进 `TripEntity`、不进 v1 的导出格式（导出 schema 变更会波及 `IoModels`/`ImportEngine`/`BackupBuilder`/`TripJsonRoundTripTest`）

---

## 8. 权限与同意模型（G-F 通过后才动）

### 8.1 manifest 增量（写进 `app/src/main/AndroidManifest.xml`，按仓库注释文化）

```xml
    <!-- 蓝牙指环（PRD §10 权限清单，档=按需）：BLE GATT 直连。
         BLUETOOTH_SCAN/CONNECT 为 Android 12(API 31) 起运行时权限；
         BLUETOOTH_SCAN 标 neverForLocation —— 本 App 不从 BLE 推导位置。
         API ≤30 的扫描仍要求 ACCESS_FINE_LOCATION（已有，见上）。
         legacy 的 BLUETOOTH/BLUETOOTH_ADMIN 仅为 ≤30 兼容。 -->
    <uses-permission android:name="android.permission.BLUETOOTH_SCAN"
        android:usesPermissionFlags="neverForLocation" />
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
    <uses-permission android:name="android.permission.BLUETOOTH"
        android:maxSdkVersion="30" />
    <uses-permission android:name="android.permission.BLUETOOTH_ADMIN"
        android:maxSdkVersion="30" />

    <uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />
```

### 8.2 同意

- **不新增同意对象**。BLE 的门 = 运行时权限 + 已有的 P-01 政策同意。
- 健康数据（心率/血氧/睡眠）属于敏感数据 ⇒ 走 **PRD §10 权限行 + 隐私政策条款 + `strings.xml` 条目**，不是一个可变全局布尔量。
- `PrivacyConsent.assertAgreed(component)` 的文案硬编码了 `"AMap $component"` ⇒ **泛化为调用方自带文案**（AMap 调用点传 `"AMap LocationClient"`）。**不得**让 `core:wearable` 依赖 `core:location`（会把 AMap+GMS 拖进来）。

### 8.3 申请时机

- 复用**机制**（`rememberLauncherForActivityResult(RequestMultiplePermissions)` + `ContextCompat.checkSelfPermission`），**不复用 P-01 那个页面**（PRD §8.1 的行是定死的，D-39 当初就是把媒体从 P-01 摘掉的）。
- 只声明、不申请（声明但从不申请是无害的；塞进 P-01 反而违反 PRD §10 的「唯一申请点」规则）。申请点放在未来的「戒指」入口页。

### 8.4 扫描与位置权限的耦合（必须显式处理，不能静默）

| API | 扫描所需权限 | 处理 |
| --- | --- | --- |
| ≤30 | 运行时 `ACCESS_FINE_LOCATION`（只有「大致位置」⇒ 扫不到任何设备） | 落到 `UNAVAILABLE` **并带原因**，**禁止静默** |
| 31+ | `BLUETOOTH_SCAN`（`neverForLocation` ⇒ 不需要位置） | 正常路径 |

`BLUETOOTH_CONNECT` 在 31+ 上是 `connectGatt` 的独立前提，与位置无关。

---

## 9. 前台服务裁定

- **不动 `RecordingService`**，不新增前台服务类型。理由：戒指的连接生命周期**就是**记录的时长，不需要额外的前台服务来保活；前台服务管的是「凭什么在前台跑」，不是「能调哪些 API」。
- **将来需要后台拉睡眠**时：独立 `RingSyncService`，`foregroundServiceType="connectedDevice"` + `FOREGROUND_SERVICE_CONNECTED_DEVICE`（安装态权限），**声明在 `core/data` 的模块清单**（仓库里唯一有模块清单的地方），**不要**新建第二个模块清单。
- `connectedDevice` 类型的先决条件已满足：它要求 `FOREGROUND_SERVICE_CONNECTED_DEVICE` **加** CHANGE_NETWORK_STATE / CHANGE_WIFI_STATE / BLUETOOTH_SCAN / BLUETOOTH_CONNECT / … / **INTERNET** 之一，而 `INTERNET` 已声明。
- **与 N-52 无冲突**：`connectedDevice` 不要求也不重新引入 `ACCESS_BACKGROUND_LOCATION`；N-52 的移除依然成立（戒指不是位置源，记录仍只在前台用位置型前台服务）。新增的只是 Play 侧的「connected device」前台服务类型申报 —— 写进 PRD §12 风险表，不让它成为意外。

---

## 10. 任务分解（WBS）

> ⚠️ **本文的任务已归位到通用层**：模块 `core:wearable`、领域模型、连接状态机、时间同步策略、UI 契约
> 全部由 **[WEARABLE-HEALTH-DEVICE.md](./WEARABLE-HEALTH-DEVICE.md)** 拥有（其 §14 里程碑 M0–M7）。
> **JRing 是它的一个驱动实现 = M5**，本文只保留 JRing 特有部分。
> ⚠️ M5 门禁：① G-F 判定通过；② **换用正常硬件**（原测机件经所有者 2026-11-16 判定为**个体硬件故障**）。
> —— 通用层（M1–M4）不依赖本硬件，照旧推进。

| # | 任务 | 归属 | 前置 | 产出 | 验收 |
| --- | --- | --- | --- | --- | --- |
| **G-F** | 可行性判定 | **闸门** | 戒指 + APK | 案卷 `01-fingerprint/feasibility.md` | ✅ **协议层全绿、逆向侧 L3**；⚠️ 硬件层（供电前提）待结论 |
| **M0–M4** | 通用层：领域模型 / 标准 BLE 驱动 / UI / 文件导入（并入 `F-IO`） | 通用层 | 无硬件 | 见 WEARABLE §14 | 见 WEARABLE §14 |
| **M5** | **JRing 驱动**（本文内容） | 通用层 M5 | G-F + 正常硬件 | `core/wearable/driver/jring/` | 见下表 J1–J8 |
| **M6** | 戒指步数 → 既有计步链最高层 | 通用层 | 步数语义 | 一次 PRD 批次 | §6 的两条硬规则落地 |
| **M7** | 睡眠/历史独立域 | 通用层 | 睡眠语义 + 产品决策 | 独立表 + 页面 | 夜界/时区/聚合口径明确 |

### M5 · JRing 驱动特有任务

| # | 任务 | 前置 | 产出 | 验收 |
| --- | --- | --- | --- | --- |
| J1 | 帧编解码（**驱动私有类**，不做通用 SPI）：20 字节定长、`byte[0]`=命令码、**常规命令无校验字节**、ACK 回显按「与上次写内容相同」区分 | 协议证据（已 L3） | `RingFrameCodec` | 往返单测 + 与官方 App 逐字节对拍 |
| J2 | 命令码表（~60 条）与参数布局 | 同上 | `RingCommand` + 各 builder | 与 SDK 静态布局一致 |
| J3 | 回包解析：设备信息、运动数据、心率、血氧、电量、体温、ECG、功能位图 | 同上 | `RingResponseParser` | 与实机帧逐条对齐（**⚠ 设备信息尾部 4 字节不是 CRC，见 §1.3①**） |
| J4 | 能力映射：96 位位图 → `HealthCapability`（**只映射健康数据**；表盘/通知/门禁卡/隐藏开关等位**不映射**） | J2 | 位图映射表 + 单测 | 映射项数与实测一致；未映射位标「不支持」而非「未知」 |
| J5 | **时间同步**（`0x01`，载荷 = epoch 秒小端 + 时区小时）→ 接入通用层 `ClockSyncPolicy` | 通用层 M1 | 驱动内同步步骤 + **复读确认** | 同步前后设备回包时间戳偏差 16.8 天 → 0 |
| J6 | 测量会话：`0x14`(开，window 180 s) / `0x15`(关) 心率；`0x23` 血压血氧；`0x2A` 在线心电 | J2 | 测量会话状态机 | 开测量后收到首帧；关闭后不再有帧 |
| J7 | 连接前置条件判定：设备未开机 / 故障 → `DeviceReason.DEVICE_NOT_POWERED` | 硬件结论 | 原因判定 + 提示文案 | 未开机或故障时给出明确原因，而不是「连接失败」 |
| J8 | 充电标志位**不可信**（该固件 `statu` 恒为 1）→ **不作为事实展示** | 静态证据 | 不映射该能力 | UI 不显示可能错误的充电态 |

---

## 11. 风险清单

### 技术

| # | 风险 | 缓解 |
| --- | --- | --- |
| T1 | **不可验证的代码**：现在写的 transport/protocol 无法对着设备编译验证、无法单测（无 Robolectric/mockk），且会被整体重写 | 只建缝 + 假实现；实现等证据 + 硬件；**整体被 G-F 挡住** |
| T2 | **BLE 是敌意状态机**：`BluetoothGatt` disconnect 后不可复用、并发操作被限流、回调在 binder 线程、Doze 压制扫描 | 收进单类封装；**先观察真实断连再写重连策略** |
| T3 | **撤权即崩**：`BLUETOOTH_CONNECT` 被撤销 ⇒ 运行时抛 `SecurityException`，不只在构造时 | 每个 BLE 入口都兜；降级为 `UNAVAILABLE`，绝不崩 |
| T4 | **前台服务类型耦合** ⇒ 记录服务被无关权限拖死 | 不加 `connectedDevice`；将来用独立服务 |
| T5 | **扫描依赖位置权限**：API ≤30 只有「大致位置」时静默扫不到 | `neverForLocation` + 显式 `UNAVAILABLE` 带原因 |
| T6 | **写放大**：1 Hz notify ⇒ 1 次/秒落库 | 按通用层 §8.3 **降采样到每 10 秒一条**落库；批量刷按记录既有的 5 秒/10 点 |
| T7 | **Room 迁移不可验证**：v6→v7 的 `MigrationTest` 是仪器化测试，CI 默认禁用 | 第一版不动 Room；将来把所有戒指列**合并进一次**迁移 |
| T8 | **导出/导入 schema 变动**：牵连 PRD 7.3、`IoModels`、`ImportEngine`、`BackupBuilder` 的 README 枚举、`TripJsonRoundTripTest` | v1 导出不含戒指数据 |

### 产品

| # | 风险 | 缓解 |
| --- | --- | --- |
| P1 | **与 PRD 冲突**：§4.5.3 钉死四级计步链、`F-REC-70` 为 P0；§4.5.5 写着「不为步数引入重方案」 | 戒指的立身之本是 **心率/血氧/睡眠**，不是步数；计步链只在证据之后经 PRD 改版动 |
| P2 | **半成品上线**：「戒指已连接」却收不到数据的界面（D-53 形态） | 不做 UI；戒指入口与协议可用同一个版本发布；App 无后端 ⇒ 没有远端开关，只能用本地/构建期开关 |
| P3 | **健康数据隐私**：P-01 引用的隐私政策没有健康数据条款；心率序列若落库会进导出 ZIP/JSON | G-F 通过后立即加 PRD §10 行 + 政策条款；戒指数据在条款覆盖前不进导出 |
| P4 | **无云 ⇒ 无服务端协议协商**：厂商固件升级改帧格式，App 没有服务端兜底路径 | 显式携带**协议/格式版本**常量；未知帧按 `UNKNOWN` 降级，不崩（沿用 `core:model` 枚举的约定） |
| P5 | **功耗预算**：PRD 9.2 有后台功耗目标（≤前台的 60%）；常连 BLE 外设与 GPS 射频竞争 | 默认开启前先实测；考虑只在记录期间连接 |
| P6 | **沉没成本**：为一条可能不成立的功能写了文档/模块/版本号 | **G-F 前零实现零改动**；判定不过即作废，本文归档即可 |

### 仓库约定

| # | 风险 | 缓解 |
| --- | --- | --- |
| C1 | 新 `core:*` 模块没登记进图谱（DEV §2.1 图、§2.2 表、PRD §4.6、README 树） | 同一批次四处一起改 |
| C2 | 照抄 `core/location/build.gradle.kts` 会拖进 AMap+GMS（D-15/D-17 重复类地雷） | 照抄 `core/elevation` 的，并删掉 location/database 依赖 |
| C3 | wire 值的第三份副本 | 戒指 wire 值只放一处；顺带建议后续清理 `core:location.StepWire` 与 `core:model.StepSource` 的重复 |
| C4 | 测试约定：中文反引号名、一断言一条、纯函数外提、假实现放 main 源集 | 严格照抄 `StepSourcePlanTest` / `FakeAltitudeFuser` |
| C5 | i18n：状态文案必须 en + `values-zh-rCN` 同时进 `core/resources`，`snake_case <域>_<对象>_<用途>`，wire 值不翻译 | 第一版无用户可见文案；将来加 `ring_*` 键，两份同一次提交 |
| C6 | `lint { warningsAsErrors = true }` + Kotlin 2.1：新模块任何告警都红 CI | **模块尽早建，别留到最后** |
| C7 | 版本纪律：新增模块 = Minor | G-F 通过后：`gradle.properties` 0.7.0 → 0.8.0；`CHANGELOG [Unreleased]`；PRD/DEV 修订记录行；`versionCode` 仅对外分发时 +1 |
| C8 | 第二个模块清单（若给 `core:wearable` 加服务） | 服务放 `core/data` 的清单（或 `app`），保持 `core/data` 是唯一有模块清单的模块 |

> 另记：DEV §2.1 声称「CI 用 `import` 静态检查强制模块依赖规则」，但仓库里 `tools/` 只有 `check_test_baseline.py`、`verify_16kb_alignment.py`、`m0-verify/*`、`db-verify/*`，`.github/workflows/build.yml` 里也没有 import 检查步骤 ⇒ **该门禁实际不存在**。新模块的依赖方向目前只能靠 review 保证。

---

## 12. 验收标准

**逆向侧（案卷门禁）**：`validate-case.ps1` 的 C1–C10 全绿，且 `EVIDENCE.md` 矩阵出现 L3 行（L3 非空 ⇒ L1/L2 必须非空，不许跳级）。**只有 L3 能写「已还原」**。

**可行性闸门**：§2.1 的 F1/F2/F3 各有明确结论与证据引用，写入 `01-fingerprint/feasibility.md`。**判定不过 ⇒ 立即停止，GoHiking 侧零改动。**

**App 侧（仅在 G-F 通过后适用）**：

- T0–T9 全绿：`./gradlew :core:wearable:testDebugUnitTest` + 全量 `testDebugUnitTest` + `assembleDebug` + `:app:lintDebug` + `:core:resources:checkStringKeys` + `python tools/check_test_baseline.py` 全通过（**新模块必须零 lint 告警**）。
- 接上真实戒指后：读取到的心率/血氧与官方 App 显示一致；时间同步后设备侧时间戳随之改变；关掉官方 App 与抓包工具后仍能独立复现。

---

## 13. 文档回填与归档（防「两份口径」）

**G-F 通过、实施 slice 1 时必须同批次完成**：

- [ ] `docs/DEV-DESIGN.md`：§2.1 模块图、§2.2 公开接口表、**§9.3 新增 D-80**、§10 修订记录行（文档版本 v1.28 → v1.29）
- [ ] `docs/PRD.md`：§4.6 项目结构、§10 权限行（按需）、§9.5 隐私健康数据条款、§13 编号索引重算、修订记录行（v1.31 → v1.32）
- [ ] `README.md` 模块树
- [ ] `gradle.properties` 0.7.0 → 0.8.0、`CHANGELOG.md` `[Unreleased]`
- [ ] 本文档 → `docs/archive/`（或就地标记「已实施，规格以 DEV-DESIGN 为准」）

> **真源唯一**：`DEV-DESIGN.md` 是实现规格真源，`PRD.md` 是需求真源。本文档只是**预案**，实施即并入真源，不得长期与真源平行存在。

---

## 14. 变更记录

### V1.6 (2026-11-17)

- **变更类型**：修改（**实测订正** —— 实现期用案卷真实帧重新计算，推翻旧文档两处协议事实）
- **变更内容**：
  ① **新增 §1.3 实测订正**：① `0x0C` 回包尾部 4 字节**不是 CRC-32**（59 条真实帧 × 8 子区间 × 6 变体 ⇒ **0 条通过**；更像 nonce）—— 驱动**不再把 `crcOk` 当准入条件**，否则会丢掉全部设备信息；② `0x20` 功能位图的字节区间是 **`frame[1..12]`**（无独立 result 字节）—— 与机型画像逐位吻合，旧口径 `frame[2..13]` 有三处矛盾；③ `0x03` 时间戳十进制写错（`0x6AFB6EE5` = **1794862821**）。
  ② 文档状态与 §10 的 J3 验收项同步改写（去掉「CRC 自校验通过」这个不存在的验收点）。

### V1.5 (2026-11-16)

- **变更类型**：修改（与通用层对齐）
- **变更内容**：随通用层「**健康数据落到运动记录上**」（`WEARABLE-HEALTH-DEVICE.md` v2.4 / `DEV-DESIGN` D-78、D-80）同步：
  ① §11 风险 **T6（写放大）** 的对策由「第一版不落库」改为「按通用层 §8.3 **降采样到每 10 秒一条**」；
  ② 本文 §1.2 第 3 条已按 v1.4 改写为「个体硬件故障」，不再与通用层的「正常硬件」设计冲突。

### V1.4 (2026-11-16)

- **变更类型**：修改（口径改写）
- **变更内容**：**所有者 2026-11-16 裁定 ——「不用再测电池了，应该是硬件问题；设计时按正常硬件来，不考虑这个出问题的硬件」**：
  ① 文档状态由「直连暂按不可行、实现不启动」改为「**协议层 L3 达成，驱动可按正常硬件推进**」；
  ② §1.2 第 3 条由「⛔ 最致命 · 否决整条设计线」改为「⚠️ **仅此一枚**的**个体硬件故障**」，并明确
     **§10 的「持续连接 + 实时心率流 + 测量会话」设计线保留**；
  ③ M5 门禁由「双重门禁（含电池结论）」改为「G-F 判定 + 换用正常硬件」；
  ④ J7 由「仅充电时上电」改为通用的「设备未开机 / 故障」判定；
  ⑤ **保留**一条通用结论：「设备当前没有工作」必须是可解释的失败原因（`DEVICE_NOT_POWERED`）；
  ⑥ **保留**「充电标志位不可信」（该固件 `statu` 恒为 1，厂商缺陷，与电池故障无关，仍不作为事实展示）。

### V1.3 (2026-11-16)

- **变更类型**：修改（归位对齐通用层）
- **变更内容**：架构评审后与通用层对齐，消除两份口径：
  ① 模块名 `core:bluetooth` → **`core:wearable`**（全局替换，驱动私有包收敛到 `core/wearable/driver/jring/`）；
  ② §10 任务表由 T0–T15 改为**通用层 M0–M7 + 本文的 M5 专属 J1–J8**（帧编解码/命令码表/回包解析/
     96 位能力映射/时间同步接入/测量会话/充电前提判定/充电位不可信不展示）；
  ③ D 编号去重：通用层占 **D-75~D-79**，本文从 **D-80** 起（原先两文都写 D-75）；
  ④ `settings.gradle.kts` 行改为「由通用层负责」；
  ⑤ 文档状态与「一句话结论」改写：协议层 L3 但**硬件层否决**（只有插着充电线才开 BLE）；
  ⑥ 明确「戒指自带 WiFi AP + FTP 同样依赖充电线，**不是替代方案**」（所有者 2026-11-16 指出）。

### V1.2 (2026-11-16)

- **变更类型**：修改
- **变更内容**：**闸门 G-F 通过（逆向侧达 L3），实现解冻**。① 文档状态由「暂缓」改为「解冻」；
  ② 新增 §1.1 **实测确认的协议事实**（GATT 全表、20 字节帧、ACK 回显机制、5 条已验证命令、
  **无标准心率服务 ⇒ 心率必须解私有帧**、广播指纹、鉴权为零）；
  ③ 新增 §1.2 **两个实测出来的必做项**：连接保活状态机（手机侧每 ~6 s 断链，Windows 侧稳定）
  与「连接后强制时间同步」（设备时钟偏差 ≈ 16.8 天，不 sync 则历史数据全错）；
  ④ §10 WBS 解冻档位 A，新增 **T-A 连接保活状态机**、**T-B 强制时间同步** 两项，并要求排在 T6 之前。

### V1.1 (2026-11-16)

- **变更类型**：修改
- **变更内容**：所有者裁定 **「先摸清真实协议与可行性；不可行则整体不做」** ⇒ ① 新增 §2.1 **闸门 G-F**（F1 直连可达 / F2 协议可还原 / F3 不被厂商锁死，各带可执行判据与不通过时的处置），并写明判定不过时 **GoHiking 侧零改动** + 替代路径（官方 App 导出 → 既有 `F-IO` 导入通道，零开发）；② §4.1 / §10 的 T0–T9 全部标注**暂缓**，被 G-F 挡住；③ §11 增 P6「沉没成本」风险并以 G-F 前零实现作为缓解；④ 文档版本 v1.0 → v1.1。

### V1.0 (2026-11-16)

- **变更类型**：新增
- **变更内容**：初版。基于 `@oracle` 架构评审（2026-11-16）落定：① 新建 `:core:wearable` 模块，依赖仅 `core:model`+`core:common`；② 否决预置协议层与历史批量拉取状态机（等逆向证据）；③ 戒指数据走独立 `StateFlow`，不进 `SessionState`/`TripEntity`/Room；④ 不改 `RecordingService` 前台服务类型；⑤ 计步链不动，证据之后一次性 PRD 改版把戒指提升为最高层；⑥ 睡眠独立成域；⑦ 权限用 `neverForLocation`，不新增同意对象，泛化 `PrivacyConsent` 文案；⑧ 产出 T0–T15 任务分解与「现在可做 / 必须等证据」分界。
