# 更新日志（CHANGELOG）

所有对外可感知的变更记录在此。格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，
版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

> 本文件只记录**做了什么**。变更的原因、背景与实现方案见 `docs/PRD.md`、`docs/DEV-DESIGN.md`
> 与 `docs/archive/`，此处不重复。

## 版本管理规则（2026-09-20 建立）

1. **版本号唯一来源**：`gradle.properties` 的 `gohiking.versionName` / `gohiking.versionCode`。
   `app/build.gradle.kts` 只读取，不硬编码——升版本**只改这一处**。
2. **语义化版本** `MAJOR.MINOR.PATCH`：
   - `0.x.y` = 开发期（首个正式发布为 `1.0.0`）；
   - MINOR 位对应里程碑批次（0.1.0=M0 骨架 / 0.2.0=M1 记录 / 0.3.0=M2 计划线路）；
   - PATCH 位用于开发期内的修复回填。
3. **升版本必做**：
   - 改 `gradle.properties`；
   - 在本文件 `[Unreleased]` 下补条目（发布时改为版本号 + 日期）；
   - 若 PRD 7.3 的 `generator.versionName` 引用应用版本，随 release 同步。
4. **versionCode**：每次对外分发的 APK 递增 +1；开发期本地构建不递增。
5. 里程碑定义见 `docs/PRD.md` §10 路线图；文档修订另见各文档自身的版本记录。
6. 打 `v*` tag 推送后，CI 自动提取本文件对应版本小节生成 GitHub Release 说明。

## [Unreleased]

### Added
- **「数据仲裁」配置界面**（`feature/settings`，PRD `F-WEAR-39` / `F-WEAR-41`）：设置 → 健康设备 → **数据仲裁** 子页。① **两套场景互不影响**（运动 SPORT / 日常 AMBIENT，各自独立）；② **逐项指标**（按指标全集 15 项分组）：**策略 / 优先级 / 掉线判定（滞回）/ 输出颗粒度**（**只有 1 分钟 / 30 分钟**）+ **当前生效源**；③ 改过的项标「**已改**」并可**单项恢复缺省**，顶部「**全部恢复缺省**」是破坏性操作 ⇒ **二次确认**；④ **设备属性类**（电量 / 设备信息 / 睡眠）**只读**并说明为什么不可改；⑤ ⚠ **颗粒度只对之后新采的数据生效**，切换场景**不重算历史**。⑥ **视觉**：复用既有 wear 组件、**不新增视觉语言**（PRD `F-WEAR-09`）；命名一律「**连接**」不用「配对」。
- **设备详情页「请点亮手表屏幕」提示条**（`feature/settings` + `core/resources`，真机实证「**表息屏 ⇒ 业务命令一律不回包**，但握手仍通」）：触发条件 = 已连接 + 三个实时值全空 + 会话内无样本 + 设备声称支持至少一项指标 ⇒ 明确告诉用户去点亮屏幕，而不是让用户以为 App 坏了。

### Fixed
- **华为协议：握手截止时间 + 帧独占 + 真的接上周期取数**（`:core:wearable` 的 `driver/huawei/`，PRD `F-WEAR-50` 续 + `F-WEAR-48` ④）：① **握手阶段 3 处残留 `withTimeout`** ⇒ 也接到 `HuaweiDeadline`（握手与会话**共用同一根守护定时线程**）⇒ 表息屏时握手**按预算返回**，不再随全局定时线程一起挂（`HuaweiHandshake` 增构造参数 `deadline`，由驱动注入）。② **帧读取独占**（一把**协程 `Mutex`**，⚠ **不用 `synchronized`** —— 协程里用 monitor = 阻塞调度器线程）：取数 / 收尾 / 能力位图探针**整轮持有**；样本流**每读一帧取一次** ⇒ ⚠ **有订阅者时取数，回包不会被订阅流领走**（否则 `await` 永远等不到 ⇒ 又是一个挂死）；⚠ 样本流**绝不「拿着锁去阻塞等一帧」**（表息屏时那一等就是几分钟 ⇒ 取数会被饿死）⇒ 改成「**看一眼**（`tryReceive`，不阻塞）⇒ 没有就**静默等 200 ms**（不占锁）⇒ 再看一眼」。③ **`F-WEAR-48` ④ 周期取数接线** —— ⚠ 真机查实的缺口：驱动**没覆盖** `supportsSnapshotRefresh` ⇒ 编排层的取数循环**直接 return** ⇒ **一次失败 = 之后再也不会自动重试**（只有用户手动重连）⇒ 编排层写好的「睡到计划时刻 → 触发一次 → **不论成败**都推进计划 → 睡下一轮」**白写了** ⇒ 现在 `supportsSnapshotRefresh = true` + 实现 `refreshSnapshot()`：**只取自上次以来的新块**（**块级水位线** = 已取到的最新块起点秒；⚠ **分钟块是 48 分钟窗口、最新那块永远是「半块」** ⇒ 只按块判会把半块后半段的新数据整个丢掉 ⇒ 另设**记录级水位线** = 已产出的最新一条分钟记录时刻）、**失败返回 `false` 不抛**、**单轮有界**（`HuaweiDeadline` + 墙钟预算）、**与连接阶段那次取数同一把锁**（同一台设备**同一时刻只有一轮命令在飞**）。④ 新增 **8 条** JVM 单测（握手按预算返回 2 条 + 帧独占 2 条 + 周期刷新 4 条）；⚠ **反向验证**：临时摘掉帧独占的锁 ⇒ 3 条相关用例**全部失败** ⇒ 确属有效回归测试。⑤ 模块 **660 条**测试全绿。
- **华为协议超时不再依赖全局定时器线程**（`:core:wearable` 的 `driver/huawei/`，PRD `F-WEAR-50`）：① **根因** —— kotlinx 1.9.0 的 `withTimeout` / `withTimeoutOrNull` 把定时任务挂在**上下文的 `ContinuationInterceptor`** 上，而 `Dispatchers.IO` / `Dispatchers.Default` **都不是 `Delay`** ⇒ 统一回落到**全局唯一**的 `kotlinx.coroutines.DefaultExecutor` 线程；真机实证那根线程被高德 SDK 的 ART dex 校验卡住 **342.903 秒** ⇒ **全 App 的超时一起失效**（20 s 超时迟了 **343.5 秒**才触发）⇒ 表息屏时连接流程挂 **5 分 43 秒**、取数也挂 ⇒ 违反 PRD `F-WEAR-48`「取不到就等下个周期、**不阻塞**」。② **新增 `HuaweiDeadline`**（`driver/huawei/HuaweiDeadline.kt`）—— 协议级截止时间**自带一根守护定时线程**（`ScheduledExecutorService`，线程名 `wearable-huawei-deadline`）⇒ **与任何派发器 / 主线程 / 全局线程无关**；到点时用**专属标记异常**取消 `block` 正在等的挂起点（**不泄漏协程**），且 `CancellationException` **原样透传**（**绝不当成「超时」吞掉**）；⚠ **可注入**（`HuaweiSession` / `HuaweiHealthDriver` 增构造参数 `deadline`，默认行为不变）⇒ 单测能注入**虚拟时钟**实现。③ **替换 5 处**（语义等价：超时从「抛异常」改成「返回 null」⇒ 调用点按「无响应」处理）：会话层 `awaitResponseOrNull`（单步等回包）、会话层 `runAssociation`（整串上限）、驱动层**收尾外层兜底**（20 s）、驱动层**能力位图**（12 s）、驱动层**取数整轮**（90 s）。④ **墙钟预算自检**（**不依赖任何定时器** ⇒ 进程被冻结 / 定时线程被占住时也能自救）：关联收尾与取数循环各算一条 `deadlineNs`，**每一步之前 + 每一步之后**各查一次 ⇒ 超了**立刻**放弃这一轮（收尾：剩余步骤记「整串超时未执行」、**不再往下发命令**；取数：记 `fetch done blocks=N …` 并返回**已取到的**块 ⇒ **不编造、不丢弃**）；墙钟 `nowNs` **可注入**（单测能把它「跳 10 分钟」）。⑤ **每个截止时间补自证日志**（`wearable.huawei.deadline …`）—— ⚠ **必须打「实际等了多久」**（如 `cmd=0137 等待 1503 ms（预算 1500 ms）⇒ 超时`）⇒ 真机再出现分钟级停顿时，一眼能分清「表没回包（等了 1.5 s）」与「定时器没被调度（等了 343 s）」。⑥ 新增 **8 条** JVM 单测（`HuaweiDeadlineTest`，**全部用真实时钟** —— ⚠ 既有的 `runTest` 里 `TestDispatcher` **实现了 `Delay`** ⇒ 虚拟时钟**证明不了真机行为**）：含「**全局定时器线程被占住时超时仍按期返回**」（用反射占住 `DefaultExecutor` ⇒ 旧实现必失败、修完必过）与「旧实现的定时器确实会被全局线程拖住」的**回归证明**；既有虚拟时钟测试（`HuaweiAssociationTailSequentialTest`）**注入虚拟时钟截止时间**继续全绿 ⇒ 模块 **652 条全绿**。
- **设备详情页「型号 / 固件版本 / 设备标识 / 可用指标」全空 + 「请点亮手表屏幕」永不出现**（`:core:wearable` + `:feature:settings` + `:core:data`，2026-11-19 真机验收）：① **根因不在协议** —— 驱动**已经**验证出 7 项能力（心率 / 血氧 / 电量 / 步数 / 距离 / 卡路里 / 设备信息），但 `HealthRepositoryImpl.connectAndBind()` 用 `BoundHealthDevice(...)` **整个替换**了登记对象 ⇒ 能力集被清成**空集** ⇒ 界面「可用指标」恒空 ⇒ 「请点亮手表屏幕」的第 4 个条件（设备**声称支持**至少一项指标）**恒不成立** ⇒ 提示条**永远不出现** ⇒ 补 `capabilities = opened.device.capabilities`（首次连接路径上 `bindSession` 那次 `copy` 因 `_boundDevice` 此刻还是 null 而**空操作** ⇒ 能力只能在这里补；⚠ 只带**真的验证过的**能力 ⇒ 不谎报）。② **`0x0107` 的响应此前只被当成「回过包」的标记、从不解析** ⇒ 三行恒空 ⇒ 新增纯函数解析器，字段含义**逐条对齐华为官方 App 自己的解析器** `defpackage/mlm.java`（`0x07`=固件版本 / `0x09`=序列号 / `0x0A`=型号 ⇒ 真机值：型号 `Odin-B19S`、固件 `4.0.0.120(C00M08)`、标识 `DBXBB24415100441`）⇒ ⚠ **查不到含义的 tag 一律不进模型**（不猜）。③ **可用指标改成三源并集**（契约层发布 ∪ 驱动验证过 ∪ 本次会话真收到过样本）⇒ 任一条通就有内容；⚠ **只放真的支持的**。④ **唤醒提示**的第 4 个条件改成「**已验证的 ∪ 设备声称支持的**任一非空」⇒ ⚠ 因为**表息屏 ⇒ 业务命令一条都不回包**（含 `0x0103` 官方位图）⇒ 只看「验证过的」在息屏时**必然为空** ⇒ 永远不提示；「声称支持」用官方位图映射 ∪ 华为表静态档案兜底 ⇒ **息屏时也确定**；⚠ **声称能力只用于这一条判定**，**绝不**进「可用指标」列表。⑤ 读不到时三行**如实显示「未读取到」**（新键 `wear_device_value_unread`）；空集不再谎报「这台设备没有可用的健康指标」，改成给下一步动作（新键 `wear_capability_unread_desc`）；⚠ 顺手订正 1 处**假话**文案（列表非空时原文案「没有列出的指标，这台设备不支持」⇒ 改成「这里只列我们已经从这台设备读到的指标」）。⑥ 新增 **11 条** JVM 单测（`:core:wearable` 6 条用**真机 252 字节明文夹具**、`:feature:settings` 5 条）；文案 **799** 键对齐（+2）。

- **健康页「派生量没曲线 / 数值不对 / 没显示单位」三条反馈的根因修复**（`:feature:health` + `:core:designsystem`，PRD `F-WEAR-36` ⑤ / `F-WEAR-44` ⑨，2026-11-19 真机验收）：① **单位没显示** —— `WearMetricRow`（健康页用的组件）**压根没渲染 `entry.unit`**（同文件的 `WearMetricTile` **有**渲染 ⇒ 共享组件里两套形态不一致）⇒ 照它的形态补上（**值 + 小号单位、同一基线**，读起来是「73 bpm」不是「73bpm」）；⚠ **有值才显示单位**、没值不显示；单位**只取** `MetricClass.unitRes()` ⇒ **零新增资源键**；共享组件影响面已核（记录详情页心率/血氧/海拔/爬升/配速/速度的值里**已含单位**、`unit = null` ⇒ 不会重复；只有**步数那行多出「步」** ⇒ 正是要修的）。② **派生量数值不对** —— ⚠ 根因是**两种口径被混在一起求和**：驱动层对步数 / 距离 / 卡路里报的是**会话累计值**（表侧每分钟增量累加成累计），而**窗口行的 `value` 才是窗口增量**；老版本落下的**原始行**里也是累计值 ⇒ 旧口径把两类行一起 `sum()` ⇒ 「**累计值之和**」⇒ **完全错**（用户看到的「不是当天数据、像整库数据」）⇒ ⇒ **当天合计 = Σ 该天的窗口行**；原始行**一律不参与**；⚠ 一个窗口行都没有 ⇒ **不给值**（宁可空白，也**绝不把累计值当增量**）；心率 / 血氧**不动**（仍取最后一条）。③ **派生量画不出曲线** —— 旧口径把**分钟级原始行**与**30 分钟窗口行**混进同一张图（桶内「取最后一条」取到的是分钟值 ⇒ 与落库口径不一致），而派生量当天**只有 1 个窗口有数据** ⇒ 凑不齐 3 个点 ⇒ 不画线 ⇒ ⇒ **有窗口行 ⇒ 曲线只用窗口行**（且只用与步长同长度的那一组）；**没有窗口行** ⇒ 才回退原始行（步长 1 分钟、**断线保留**）。④ 新增 **18 条** JVM 单测（`:feature:health` 52 条、`:core:designsystem` 4 条）；⚠ **诚实预期**：今天步数确实只有 11:00 一个窗口有数据 ⇒ **当天曲线可能仍只有 1 个点 ⇒ 仍不画**（**数据不足**，不是缺陷）。
- **常态落库少数据：去重键撞键**（`:core:database` + `:core:data`，PRD `F-WEAR-42` ⑤，2026-11-19 真机查实）：去重键 =（能力，来源，`timestamp`），而**新窗口行的 `timestamp` = 窗口起点** ⇒ **老版本落下的原始行**（`timestamp` = 那一分钟的**分钟头**）**撞键** ⇒ 把同分钟起点的窗口行**挡在门外** ⇒ 那个窗口的聚合行**永远落不进去**。⚠ **零例外实证**：日志产出今天心率 **11** 个窗口，库里只有 **8** 个 ⇒ 差的 3 个（**11:00 / 11:30 / 12:00**）**正好都有同分钟的原始行**；而**全部落进去的窗口**都**没有**同分钟原始行 ⇒ ⇒ **去重只认窗口行**（`windowStartMs IS NOT NULL`）⇒ 老原始行**原样留在库里**（**不删、不回填、不写迁移**）；「**同一窗口不重复落**」的防护**保留**（华为每次重连都会重拉同一批历史 ⇒ 库不会膨胀）。新增 **9 条** JVM 单测（`:core:database` 5 条用 Robolectric + Room in-memory **真库真 SQL**；`:core:data` 4 条用**生产规划器**的行 × **生产去重函数**）；⚠ **未改表结构** ⇒ Room 仍是 `user_version=9`、**不需要迁移**。

- **华为表取数方向 + 关联收尾回包（`:core:wearable`）**：① **🔴 取数方向写反了** —— 真机实测**块号 = 时间升序**（184 块：块 0 = 11-12 13:13、块 183 = 11-19 13:26 ⇒ **块号越大越新**），而我们原本**升序**取 ⇒ 先啃最旧的 ⇒ **表只要中途不应答，手里就只剩最旧那批**：真机 14:00 那轮表在块 48 起不应答 ⇒ 只拿到 7 天前、且那时表没戴的空块 ⇒ **样本 0 条** ⇒ **健康页整页空白、「指标后面的来源信息」也跟着不显示**（13:29 那轮表全答 184 块 ⇒ 样本 860 条，正常）⇒ **改降序取**（先取最新的）；「连续 3 块无响应就放弃」在降序下 = 放弃**更旧**的块 ⇒ 语义正好。② **⭐ 表是「按请求次数」限量，不是「按块号」断** —— 表亮屏那轮实测它答了**最旧的**块 0..53（54 块 ≈ 1.8 天）后开始不应答 ⇒ 限额与块号新旧**无关** ⇒ **降序一定拿到最近的那批**（此前被列为风险，实测排除）。③ **⚠ 样本仍按时间升序产出** —— 步数/卡路里/距离在驱动层是累加出来的累计值、仲裁层 `SUM_DELTA` 按相邻差算增量 ⇒ 顺序反了会算出**负增量**。④ **🔴 关联收尾把回包丢了** —— 原实现前 5 条命令（`0x0107`/`0x0105`/`0x0102`/`0x0103`/`0x0137`）在 4 ms 内**连发**、之后才去等 `0x0137` ⇒ 表侧**每条都回了**、但那些回包被当成「非响应帧」**丢弃** ⇒ `tail done steps=13 ok=0` **恒为 0** ⇒ 收尾的成功判定**完全失真** ⇒ **改逐条发、逐条等**（官方时序本就是「请求→响应」链）；单步超时 **1.5 s**、整串上限 **18 s**（外层兜底 20 s）⇒ **表息屏时每步都等满也不会超上限、也不阻断连接**；`0x013E` 官方明确不回包 ⇒ 仍不等待。⑤ 新增 **7 条** JVM 单测（取数方向 3 + 收尾逐条等 4）⇒ 模块全量 **626 条全绿**；新增日志 `fetch done … range=183..xxx … newestMs=…` 与 `tail start … stepTimeout=…ms totalTimeout=…ms` 供真机自证方向。

- **华为官方能力位图（`0x0103`）：真机闭环 + 汇总日志可见性**（`:core:wearable`）：① **`0x0103` 回包结构已在真机确证** —— 表侧回的是 `81 <varint>` 容器**内部** `0x02`(serviceId) / `0x04`(位图) **兄弟交替**，位图是**每字节 1 个 commandId** 的原始字节（`0x00`/`0x01`），⚠ **不是**规格文档写的「每个子 TLV 内含 0x02+0x04」⇒ 解析层必须认这一形态（`HuaweiCapabilityMap` 的容器展开路径恰好覆盖 ⇒ **解析逻辑零改动**）。② **官方 commandId 顺序表被真机独立验证** —— service 1 位组数 **30**、service 7 **27**，**恰好等于**官方表长度 ⇒ 「**位图第 i 组 ↔ `ORDER[svcId][i]`**」映射正确 ⇒ 解出的关键位 `1.7`/`1.8`/`7.19`/`7.23`/`7.28`/`7.36`/`7.37` **全是 true**，与「**要到了就算支持**」的经验判定（电量 / 心率 / 血氧）**交叉一致** ⇒ 官方位图由「反编译抄来的表」升级为「**真机回包验证过的表**」（⚠ 官方位图**仍只做诊断与交叉验证、不发布到界面** —— 界面「可用指标」继续只认「**真的取到了东西**」，不谎报能力）。③ 新增 **6 条 JVM 单测**，夹具是**真机 69 字节明文、逐字节取自设备 logcat**（不是手抄 ⇒ 位序错了立刻会红）。④ ⚠ **修「能力位图汇总日志根本抓不到」** —— `Timber.i` 原本写在 `withTimeout {}` 的 **suspend lambda** 里 ⇒ Timber 的 tag 取自「调用栈里第一个非 timber 帧」⇒ 那一帧是**合成的 lambda 类**（形如 `HuaweiHealthDriver$connect$2`）⇒ logcat 的 tag **不是** `HuaweiHealthDriver` ⇒ 用 `adb logcat -s HuaweiHealthDriver:V` **永远抓不到** ⇒ 曾误判成「这行没打」⇒ 现把日志挪到 `connect()` 方法体里（**tag 稳定、异常时也照打**）。
- **⚠ 全局修 Timber 的 logcat tag**（`:core:common` 新增 `logging/GhTimberTree.kt`，**一处改动覆盖全仓**）：Timber 的 tag 取自「调用栈里第一个非 Timber 帧」⇒ 凡是写在**非 inline lambda** 里的 `Timber.*`，tag 都变成**合成 lambda 类名** ⇒ **按外层类名过滤抓日志会把它们全部静默丢掉**。① **影响面**：全仓 **34 处**命中（**真丢 30 处**），其中**协议诊断最致命** —— `HuaweiSession.samples()`（`frame cmd=%04x len=%d` / `读取帧结束` / `先发缓冲样本`）、`HuaweiSession.awaitResponseOrNull()`（`跳过非响应帧 cmd=%04x（等 %04x）` / `解密失败 ⇒ 本步无响应`）、`HuaweiRfcommChannel`（`wearable.huawei.raw cmd=%04x …`）⇒ **排查协议时最该看的那几行一条都看不到**（本轮因此误判过一次「samples 流没抢帧」）。② **解法不是逐个改**：Timber 5.0.1 留了唯一扩展点 `createStackElementTag(element)`（`javap` 实证可覆盖）⇒ 自定义 Tree 只覆盖 **tag 计算** ⇒ tag 一律取**外层类名**（`HuaweiSession$samples` → `HuaweiSession`）⇒ `GhApplication` 只改种树那一行。③ 纯逻辑抽成 `stableTag()` 纯函数 ⇒ **5 条 JVM 单测**（零 `android.*` 依赖）。④ ⚠ **副作用（预期）**：同一外层类里不同 lambda 的日志**合并到同一 tag**（靠消息文本区分）；显式 `Timber.tag("X")` 优先级更高、不受影响。⑤ 配套纪律：「**日志抓不到 ≠ 日志没打**」—— 先查 tag（`adb logcat -d | grep 前缀`，**不要带 `-s`**），再查缓冲区 / APK 一致性 / 异常分支；抓 logcat 到文件要先设 `[Console]::OutputEncoding = [System.Text.Encoding]::UTF8`（否则中文按 GBK 落盘全成乱码），更好的抓法是 `adb logcat -d -v time --pid=$(adb shell pidof -s com.gohiking.app)`。

## [v0.9.0] - 2026-11-19

> 本版主线：**华为手表业务层打通**（自写客户端完成关联收尾 / 业务命令加密下发）、**指标全集 + 每项来源**落到界面、
> **数据仲裁从规则层接到数据层**，并新增底部主导航的**「健康」板块**。

### Added
- **华为手表业务命令层 + 关联收尾执行器**（`:core:wearable` 的 `driver/huawei/`，**纯新增**）：握手能连上之后，官方 App 还会发一串「**关联收尾**」业务命令 —— 我们此前**一条都没发**，这正是手表一直停在「打开华为运动健康，扫描手表上的二维码添加设备」配对界面的直接原因。① **载荷层** `HuaweiBusinessCommand` —— 逐条按官方抓包实现明文载荷构造：设备信息 `0x0107` / 设置设备时间 `0x0105` / 支持服务 `0x0102` / 能力查询 `0x0103` / 扩展位图请求 `0x0137` / **账号下发 `0x1A05`** / 设置位图 `0x0131` / 联动信息 `0x0135` / **主设备 `0x013E`** / 穿戴状态 `0x013D` / 电量 `0x0108` / 自动心率 `0x0717` / 自动血氧 `0x0724`。⚠ **`0x013E` 的长度字段是 VarInt 不是定长 BE**（反编译 `ego.d(int)`）⇒ 用仓库既有的 VarInt TLV 构造器；官方明文 33 B ⇒ 设备名 25 字符 + varintLen 1 ✔（按定长推会得出 12.5 字符 ⇒ 被证伪）⇒ 这条算术校验写进了单测注释。② **业务命令全部走加密容器** —— 自 `0x0107` 起所有命令都是加密帧（信封 `cmd ‖ 7C 01 01 ‖ 7D ‖ 7E`，tag 在尾部，IV 16 字节随机，`aad = null`）；`HuaweiCryptoChannel.encrypt` 补齐出站方向，**IV 每次用 `SecureRandom` 重新生成**（不复用）。③ **收尾执行器** `HuaweiAssociationTail` + `HuaweiSession.runAssociation()` —— 严格按官方时序 `0x0107 → 0x0105 → 0x0102 → 0x0103 → 0x0137 → 0x1A05 → 0x0131 → 0x0135 → 0x013E → 0x013D` 逐条发送并等回包（每步 3 s 超时、整段 20 s 上限）。④ ⚠ **账号是「可选增强」不是前置** —— 官方在**没有账号时照样发** `0x1A05`（空账号形态 `1A 05 01 00 03 01 01`）⇒ **未录入账号也照发**；`0x1A01`（登录后账号下发）则**空账号不发**。⑤ ⚠ **拿不到的数据不编造**：`0x0131` 的位图**必须来自 `0x0137` 的响应**，拿不到就**跳过这条并记日志**（不塞假值）；`0x0130`（三组同意子 TLV）语义未确证 ⇒ **直接跳过**。⑥ ⚠ **收尾失败绝不阻断连接** —— 任何一步失败（写失败 / 解密失败 / 超时）只记日志继续往下，握手成功就照常返回会话（**收到数据比收尾成功更重要**）。⑦ 日志前缀 `wearable.huawei.tail` / `wearable.huawei.tx`，**只打命令字与长度，绝不打印密钥 / pin / authCode**
- **华为账号 ID 校验器**（`:core:wearable` 的 `driver/huawei/HuaweiAccountId.kt`，**纯新增**）：要填的是 **HMS 账号的 `uid`**（官方 App 内叫 `huid`）。⚠ **长度不固定**（真机实测 13~16 字符不等）⇒ **禁止写死「17 位数字」**；校验 = **去空白 + 长度 4~32 + 拒绝哨兵值**（`0` / `0000000000` / `com.huawei.health`）；**原样透传**（不转大小写）。⚠ 账号属**敏感凭据** ⇒ 只存本机、不导出、不上传、不进日志（与设备长期密钥同等处置）
- **华为分钟级健康数据解析**（`:core:wearable` 的 `driver/huawei/HuaweiMinuteData.kt`，**纯新增**）：分钟位掩码解析 —— 逐位判断该分钟是否有有效读数。⚠ 用**官方抓包向量逐字节复算**验证（20 条单测）⇒ 位序 / 字节序任何一处写反都会立刻暴露
- **数据仲裁 A2：接线到数据层 + 健康样本带来源**（`:core:data` 新增 `arbitration/` 包，**纯新增**）：A1 立了规则底座，这一版把它接到真实数据上。① `HealthSources`（手机侧候选源：`PhoneHealthSources` / `deviceHealthSource`）+ `HealthArbitrationSession`（仲裁会话）—— ⚠ **手机侧有多条传感器链**（气压计 / 计步器 / GPS / 融合海拔），只按「设备」分会把它们混成一个源 ⇒ 源身份必须带 `channel`。② **`health_sample` 表加 `sourceId` / `sourceName` 两列**（`sourceId` = 仲裁层 `DataSourceId` 的 wire 串，**不含 MAC / 序列号**）+ **第三个索引** `tripId + capability + sourceId`；`sourceName` 存**写样本那一刻的显示名快照** ⇒ 解绑 / 改名**不影响已写入的样本**。③ ⚠ **多源并存时统计不得混算** —— 聚合分组键从 `capability` 改成 **`capability + sourceId`**（同一个源的心率与另一个源的心率是两个组），否则平均心率是两个来源平均出来的伪数据。④ 新增 24 条单测
- **底部主导航新增「健康」板块（第 5 个 Tab）**（**新建 `feature/health` 模块**，PRD `F-WEAR-36` / 页面 `P-25`）：在「记录」与「我的」之间插入「健康」Tab，页面展示**指标全集**。① **13 项指标一项不少**（口径 = 仲裁层 `MetricClass.entries`，**不是**「设备这次报了什么」——缺项也要出行）；② **每项显示来源**（有值时；⚠ **没有数据就不显示来源** —— 来源描述的是「这个数哪来的」，没有数就没有来源，**绝不写「未知来源」**）；③ **有数据的项直接铺开**（分「当前数据」区），**没数据的项收进一条折叠行**（默认收起、可展开）⇒ 展开后**逐项写明「无数据」**（不是「—」：一行「—」读起来像「数值是 —」，而这里要说的是「这项压根没有数」）；④ ⚠ **非 `READY` 时设备侧值一律不出**（不显示冻结值，§9.0.4）；⑤ **常态采集开关是禁用态** —— 后台常驻采集需要前台服务（尚未实现）、`AppSettings` 里也没有对应设置项 ⇒ **画禁用开关 + 说明「为什么不可用 / 下一步是什么」，不假装能用**。⚠ 9/13 项目前**必然显示「无数据」**（体温 / 压力 / 睡眠 / 设备信息 / 气压 / 海拔 / 爬升 / 配速 / 速度还没有数据源）—— 这是**已知现实**，不编造数值
- **华为账号的「密码登录」路线评估结论**（**文档决策，不产生代码改动**）：所有者问「除了用 HMS uid，能否用账户密码登录」。**结论：技术上可行，但我们不做。** ① 华为账号的密码模式属 **HMS Account Kit**：**密码在华为自有登录页输入**，App 不经手明文，拿到的只是 `authorization code → access token → openId/uid`；前置条件（AGC 建应用 + appId/API key + 开通「华为账号」服务 + `openid` scope + 签名指纹登记）与「一键授权」**完全相同** ⇒ **它不省任何事，只换交互形态**。② **没有「用户名密码直换 uid」的公开接口** —— 那需要 client secret + 华为侧白名单；App 自建账密表单再把密码发往华为，本质是**逆向登录接口**，与「账号只存本机、不导出、不上传、不进日志」直接冲突 ⇒ **明确不做**。③ 真正的解法是**先把账号从关键路径上摘掉**：`0x1A05` 空账号照发 ⇒ 关联收尾**不需要账号**；空账号无效时才走「手动录入 uid」；HMS 登录排最后。详见 `docs/PRD.md` v1.41 / `docs/DEV-DESIGN.md` **D-113**
- **华为手表直连支持（经典蓝牙 RFCOMM + HiChain3，首配与会话建立真机全通）**：在手机**系统蓝牙已配对**的前提下，GoHiking 可**直接连接**走经典蓝牙的华为手表（实测机型 **HUAWEI WATCH GT 3 Pro**），**不需要华为运动健康、不导入厂商导出文件**。① 走**经典蓝牙 RFCOMM**（该机型**不暴露 BLE GATT 服务**，实测连接 30 s 超时、服务目录全空）⇒ 服务 UUID 用**标准 SPP**（`00001101-…`）回落；② **HiChain3 握手**全部自实现并**真机逐字节验证**：`0x0101` → `0x0116` → `0x0133` → `0x012C`（取 pin code）→ `0x0128` **op=0x01 首配四步**（token / returnCodeMac / GCM 交换拿到长期密钥 / GCM 确认）→ `0x0128` **op=0x02 认证三步** ⇒ 拿到会话密钥；③ **本 App 以自有 peer 身份建立自己的分组**，与厂商官方 App **互不影响**。⚠ **首次连接前需先在厂商官方 App 里解除绑定该设备**（手表会静默拒绝已在官方分组里的第三方 peer）⇒ 配对页已给**可操作的解绑指引**与「首次连接须知」。⚠ **健康数据（心率 / 血氧）尚不可用** —— 业务命令层（设备信息 / 能力位图 / 开测量 / 取数据）**未实现**，本条**只代表能连上**。实现细节见 `docs/DEV-DESIGN.md` §9.3 **D-88 ~ D-108**
- **数据仲裁模块 A1：规则模型 + 缺省规则表 + 纯逻辑仲裁引擎**（`:core:wearable` 新增 `arbitration/` 包，**纯 Kotlin、零 Android 依赖、不依赖 `core:location`** ⇒ 可 JVM 单测，**48 条**）：把「所有对外显示 / 落库的量都是唯一出口」这件事的**规则底座**先立起来。① **数据类** `MetricClass`（13 项）+ `MetricFamily`（共享量 / 设备属性）—— **不复用也不修改** `domain.HealthCapability`（能力 =「设备声称能报什么」，数据类 =「这个量归哪条仲裁规则」，两件事）。② **源身份** `DataSourceRef`（kind / vendorId / deviceId / deviceName / channel / displayName）+ `DataSourceId`（稳定 wire 标识 + `fromWire` 反解）—— ⚠ **手机侧有多条传感器链**（气压计 / 计步器 / GPS / 融合海拔），只按「设备」分会把它们混成一个源 ⇒ 源身份必须带 `channel`。③ **规则模型** `ArbitrationRule`（metric / strategy / priority / sourcePreference / switchDebounceMs / minHoldMs / freezeOnFirstValid / fusionAllowed）+ `ArbitrationStrategy`（`FALLBACK` / `MEDIAN_FUSE` / `EXCLUSIVE` / `PER_DEVICE`）+ `SourcePreference`（**候选源类别偏好**）。④ **输出模型** `ArbitratedValue` —— **必带来源**（样本级 / 数据类级 / 切换事件三个粒度），且 `value = null` **绝不写 0 冒充**（PRD 红线）。⑤ **缺省规则表** `DefaultArbitrationRules` —— **逐条照抄**设计文档 §5.1：心率 10 s / 60 s、血氧 30 s / 120 s、体温 60 s / 120 s、压力 120 s / 300 s、睡眠 `EXCLUSIVE`、电量 / 设备信息 `PER_DEVICE`、**气压 / 海拔 / 配速 / 速度 = 手机优先**（手表戴手腕上会加热气压计 ⇒ 读数系统性偏高）、**爬升 / 步数 = 整个记录期冻结源 + 禁止融合**（可累加量两源相加 = 重复计数，中途换源会让累计值跳变）。⑥ **仲裁引擎** `ArbitrationEngine.arbitrate(metric, candidates, rule, nowMs, state)` —— **纯同步函数、时间一律由参数传入**（不读系统时钟 ⇒ 可确定复现），实现 `switchDebounceMs`（掉线判定）/ `minHoldMs`（切换后最少保持，防抖）/ `freezeOnFirstValid`（记录期锁源）/ 中位数融合 / `PER_DEVICE` 按设备分组不合并。⚠ **缺省优先级不写死 deviceId** —— 真机实测**目标手机没有气压计** ⇒「手机气压计」这个候选源在该设备上**不存在** ⇒ 用**类别偏好**表达，由引擎在**当次实际存在的候选源集合**上排序。⚠ **本批次只做 A1（纯逻辑核心）**：**A2 起的接线尚未做** —— 手机链 / 设备源喂入仲裁、`health_sample` 来源列、设置页「数据仲裁」子页都还没有 ⇒ **用户可见的规则设置入口尚不存在**。⚠ **既有链一律不重算**（D-37）：`StepSourcePlan` / `AltitudeFuser` / GPS 链的输出作为「手机侧候选源」进仲裁，仲裁**只选源、不碰公式**
- **健康设备「添加设备」页：设备分「已连接 / 离线」两组，离线收进折叠分组（默认收起）**（`:core:wearable` + `feature:settings` + `core:resources`）：设备列表按**系统蓝牙链路**状态分成两组 —— **已连接**的**平铺在上方**，**离线**的收进一个**可展开的折叠分组**（标题带数量「离线设备（N）」，**默认收起**，**一个设备都不删**，展开即见）。⚠ **离线判定是「尽力而为」**：公开 API **查不到经典蓝牙（SPP / RFCOMM，华为手表走的路）的链路状态** —— 系统**没有公开的 SPP profile 常量**，`BluetoothDevice.isConnected(profile)`（**不在公开 SDK 里**）对它无效 ⇒ 只能把三条证据合并：① **ACL 连接 / 断开广播**（`ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED`，protected 广播、第三方 App 可收，**实时**、覆盖 BR/EDR 与 LE）；② **GATT profile 状态**（`BluetoothManager.getDevicesMatchingConnectionStates(GATT, STATE_CONNECTED)`，**实时**、只覆盖 LE）；③ **本地登记**（本 App 此前成功连接过这台设备 —— **复用 `:core:datastore` 已有的绑定登记** `wearDeviceId`，设备 id 由蓝牙地址派生 ⇒ 认领前后一致，**不另起炉灶**）。合并口径抽成**纯函数** `DeviceLinkResolver`（**实时证据优先于历史记录**：见过它断开就不许再用历史记录说它连着）⇒ 有单测钉死。⚠ **已知局限（公开 API 的硬限制，不是 bug）**：**冷启动会错过 ①** —— ACL 连接事件只发生在链路刚建立的那一刻，若手机与手表早就连着而本 App 进程此刻才起来，就**收不到**那条广播 ⇒ 该设备会落进「离线」折叠组（**展开仍可见**）；③ 只能部分兜底（**本 App 连过它**才放回「已连接」组）⇒ 折叠组里另有一行小字说明判定依据有偏差。新增 `BluetoothLinkTracker`（`:core:wearable` 的 `driver/bt/`，**vendor 无关的系统事实层**，与 `BondedDeviceLister` 做邻居；`BluetoothModule` 加一条 `@Provides @Singleton`）—— **不改任何 build 文件**。⚠ **权限**：读地址 / 查 GATT 状态在 Android 12+ 需要 `BLUETOOTH_CONNECT`（清单已声明）⇒ 所有调用都兜住 `SecurityException`，缺权限时**降级为「查不到」**、绝不崩
- **华为专有协议驱动与会话 + DI 接线**（`:core:wearable` 的 `driver/huawei/`，**纯新增，不改任何现有行为**）：在编解码层与握手流程之上把「**驱动**」补齐，让注册表**能认领**它、真机**能连上表**。① `HuaweiHealthDriver`（`vendorId = "huawei-watch"`、`transport = RFCOMM`、`claimHint` 名字含 `watch`/`gt`/`band` ⇒ 100）+ `HuaweiSession`（`DeviceSession` 实现）+ `HuaweiRfcommChannel`（把 RFCOMM 的**字节流**适配成**整帧**：读用 `HuaweiFrameReader` 拆帧、写直接编码；⚠ **必须常驻收集协程** —— `incoming()` 是 `replay = 0` 的热流，「按需 `first()`」会**丢掉两次订阅之间的字节**）。② **认领失败前必须释放传输层**（`channel.close()`）—— 否则注册表接着试别的驱动时这台设备的 RFCOMM 连接还占着（**单连接资源**）。③ **原因映射**：**RFCOMM 连不上 ⇒ `DEVICE_NOT_POWERED`**（⚠ **不用「绑在别的手机上」** —— 真机实测「已配对但离线」也走这条路，旧文案会把用户**误导**）；**协议层不认识**（`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；地址缺失 ⇒ `NOT_PAIRED`。④ ⚠ **业务命令语义仍未知**（真实载荷从未解密过）⇒ **命令表为空** ⇒ **未知命令只记一条日志（命令字 + 长度）、不产出样本**，`startMeasurement` 对未确证的能力返回 `false` ⇒ **绝不编造数据**（PRD 红线）。⑤ **日志关键字前缀固定 `wearable.huawei.`**（真机验证靠它；**绝不打印密钥材料**，只打长度与校验结果）。⑥ **DI**：`BluetoothModule` 增一条 `@Binds @IntoSet` ⇒ 编排层一行不用改
- **华为 HiChain3 握手流程（协议层）**（`:core:wearable` 的 `driver/huawei/`，**纯新增，不改任何现有行为**）：把「连上表 → 鉴权 → 进入加密数据通道」的**协议全流程**实现出来，并在 PC 上用**真机抓包的原始字节**做已知答案向量（KAT）钉死。① **流程**：0x0101 协商 → 0x012C 取 pin code → 0x0133 安全协商 → 0x0128 deviceAuth 四步（op=0x01 首配 / 0x02 绑定复连）→ KDF 派生 → **两处自检**（派生 token 必须与 step1 响应**逐字节相同**；`returnCodeMac` 必须 == `HMAC-SHA256(psk, 00 00 00 00)`）。② **pin code 由手表回传 ⇒ 用户不需要华为账号 ID**（也不需要 APK 签名校验）。③ **KDF 链**：`key = SHA-256(ASCII(hex(ASCII(pinCode))))` → `psk = HMAC(key, seed)` → `token = HMAC(psk, message)` → `sessionKey` / `dataKey`（HKDF-SHA256，info 分别为 `hichain_iso_session_key` / `hichain_return_key`）。④ **通道接口 `HuaweiChannel`** ⇒ 握手由通道驱动，**D2b 只需把 RFCOMM 传输层接进来，握手代码一行不改**。⑤ **三个易错点**（写进 KDoc 且由真机向量钉住）：0x0133 请求 TLV 顺序 `01/02/05/03/04/06/07`、TLV 0x01 的值是 **0x04（认证模式）而不是 operationCode**、**JSON 里的十六进制是大写**；**op=0x02 的 step4 的 message 是 19（0x13）而不是 20**（规格正文与它自己的表格矛盾 ⇒ 以真机为准）。⚠ **已知边界**：**真机 pin code 不在本次抓包里** ⇒ 「派生 token == 真机 token」在 PC 上无法证明 ⇒ 单测改用**自洽的假设备**（按规格公式独立重算）⇒ 证明**接线正确**、**不是**「真机上的绝对值一致」⇒ **D2b 拿到 pin code 后必须补真机回归**
- **华为专有协议驱动：编解码层 + RFCOMM 传输层**（`:core:wearable` 新增 `driver/huawei/` 与 `driver/rfcomm/` 包，**纯新增，不改任何现有行为**）：目标机 **HUAWEI Watch GT 3 Pro** 实测**在 BLE GATT 上不可用**（连接 30 s 超时、服务目录全空）⇒ 走**经典蓝牙 RFCOMM**（服务 UUID `82ff3820-8411-400c-b85a-55bdb32cf060`）。① **编解码层**（`driver/huawei/`，**厂商私有包**，全部**纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测）：`HuaweiFrameCodec`（5A 帧组帧 / 拆帧 / **CRC-16/XMODEM** / 字节流拆帧 / 分片重组）+ `HuaweiTlv`（tag + VarInt 长度 + value）+ `HuaweiCrypto`（SHA-256 / HMAC-SHA256 / **HKDF-SHA256** / **AES-GCM（16 字节 IV**、`aad = null`、tag 128 位**）**）。**三个易错点已写进 KDoc 并由真机向量钉住**：**length = payload 长度 + 1**（按 payload 解析会**整体错位 1 字节**）、**CRC16 覆盖整个帧**（含 `0x5A` 魔数、不含 CRC 自身）、**VarInt 是大端 7 位组**（`492 → 83 6c`；写成小端组会解出 13827）。② **RFCOMM 传输层**（`driver/rfcomm/`，与 `driver/ble/` 平级）：`RfcommTransport` 接口 + `AndroidRfcommTransport`；**超时实现在传输层内部**（8 s）—— Android 的 `socket.connect()` 是**阻塞**的、对端离线时可能远超 8 s ⇒ 阻塞调用跑在独立线程、超时时从另一线程 `socket.close()` 打断；`close()` 幂等；**应用层只看到干净字节流**（拆帧缓冲在编解码层）。③ **单测全部用真机抓包原始字节做 KAT**（34 条）：4 帧整帧的 CRC / 往返字节一致 / 命令字 / payload 长度、RX 0x0101 的 8 个 TLV 逐个对上、VarInt 六个边界值、HKDF 的 RFC 5869 case 1、AES-GCM 的 NIST case 1 + **16 字节 IV**（向量由独立的 Python `cryptography` 生成）+ 错密钥被 tag 拒绝。⚠ **本批次只做编解码与传输层，握手流程 D2 才做**
- **探测认领机制**（`:core:wearable`，**纯新增**）：新增 `driver/DeviceTransport.kt`（驱动走哪条传输层：GATT / RFCOMM）与 `driver/bt/BondedDeviceSource.kt`（已配对设备来源的**接口** —— 让注册表可 JVM 单测）。注册表新增 `connect(device)`：**已认领** ⇒ 按 `vendorId` 直连快路径；**未认领** ⇒ **探测认领**（元数据 → 剪枝 → 显式排序 → 按传输层分组逐个试），并**强制**把认领成功的会话 `device.vendorId` 写成认领它的驱动
- **已配对设备元数据层**（`:core:wearable` 新增 `driver/bt/` 包，**vendor 无关**，**纯新增**）：`BondedDeviceMeta`（纯数据：地址 / 名字 / 设备类型）/ `BondedDeviceMapper`（纯映射：`TYPE_LE→LE_ONLY` / `TYPE_CLASSIC→CLASSIC_ONLY` / `TYPE_DUAL→DUAL` / 其它 → `UNKNOWN`）/ `BondedDeviceLister`（读系统 bond 列表，**只读元数据、不连接**）/ `BondedListing`（纯数据）。**去掉 BLE 扫描这条发现来源** —— 只管理「已在系统蓝牙配对、已被 GoHiking 绑定」的设备；⚠ 实测依据：旧实现**逐台 GATT 连接**（每台 30 s 超时）⇒ 5 台已配对设备 = **150 s**，配对页根本没法用 ⇒ 元数据读取**不连接**（毫秒级）。失败原因判定顺序**即语义**：权限缺失 → 蓝牙关闭（先判）→ 列表为空 ⇒ `NOT_PAIRED`（现有文案一字不用改）；**不过滤非 LE 设备**（将来 RFCOMM 驱动需要）
- **通用层补两块能力**（`:core:wearable`）：`driver/ble/ConnectTimeouts`（**连接超时的唯一口径**：GATT / RFCOMM 各 **8 s** —— 真实连接 1~3 s 留足余量，把每台 30 s 压下来）与 `driver/ble/BleGattCatalogProbe`（连一次、取服务目录、**立刻断开**；**复用** `AndroidBleGattClient` 不重复写 GATT 逻辑；⚠ **绝不能挂在列表渲染 / 发现路径上**；**本批次只提供能力，不接调用方**）
- **第一个标准 BLE 服务驱动：心率服务 HRS**（`:core:wearable` 新增 `driver/standard/` 包，`vendorId = "standard-hrs"`，服务 `0x180D` / 心率测量 `0x2A37`，**纯新增，不改任何现有行为**）：建在上一步的通用 BLE 层之上 —— `HrsMeasurementParser`（纯 Kotlin 解析 `0x2A37` 心率测量帧：flags bit0 心率格式 uint8/uint16、bit1 接触检测到、bit2 支持接触检测、bit3 能量消耗、bit4 RR 间隔；**HRS 所有多字节字段一律小端**，能量消耗单位 **kJ**）/ `StandardHrsDriver`（发现走**扫描 + 已配对枚举**两源合并；连接走「连接 → 服务发现 → 找 `0x180D`/`0x2A37` → 订阅（写 CCCD）→ **等首帧**」）/ `HrsSession` / `StandardHrsDiscovery`（合并去重 + 失败原因定因）。**标准服务的三条口径**：**无设备时钟** ⇒ 样本 `measuredAtMs` 恒为 null；**无测量窗口** ⇒ 不启续开协程；**HRS 没有电量 ⇒ 不谎报 `BATTERY` 能力**。**解析口径**：非法帧直接丢弃（不用 null 值样本占位）、心率 0 bpm 是合法数据、接触检测位在不支持时必须忽略、多个 RR 值是正常情况。**DI**：`BluetoothModule` 增一条 `@Binds @IntoSet` ⇒ 编排层一行不用改
- **通用层补「已配对设备枚举」能力**（`:core:wearable` 新增 `driver/ble/BleBondedDeviceScanner` + 纯数据类 `BleBondedHit`）：SPI 要求「发现要支持**扫描 + 已配对枚举**两种来源」，这对**每个驱动都有用**（标准 BLE 手表通常**不可发现**）⇒ 做成通用层能力而不是每个驱动各写一遍；**必须逐个连完就断**（BLE 单连接，连着不放会把 JRing 挤掉），**只试 LE / DUAL 设备**。⭐ **附带产出（关键取证）**：枚举到的每个设备都打一行关键字固定为 **`wearable.gatt.catalog`** 的日志（`device=… name=… service=… chars=…`）—— **手表暴露的全部 GATT 服务就在这里** ⇒ 据此判定华为专有协议（FE86）走 **GATT**（GoHiking 保持 BLE-only）还是 **RFCOMM**；真机取法 `adb logcat -d` 过滤该关键字
- **厂商无关 BLE 层**（`:core:wearable` 新增 `driver/ble/` 包，**纯新增，不改任何现有行为**）：把 BLE 的**机械活**（GATT 连接 / 服务发现 / 特征定位 / 读写 / 订阅 / 写 CCC / 断链事件 / 关闭）从 JRing 私有包**上提**成通用层，为**第二个品牌（华为手表）**与**标准 BLE 服务驱动（标准心率 HRS `0x180D`）**铺路 —— 此前这些活全写在 `driver/jring/` 里且写死了 JRing 的 UUID 与 20 字节帧语义，每接一个品牌就得复制一遍传输层。**边界**：**协议字节布局仍留在厂商私有包，不做通用编解码 SPI**（通用层只认「特征 UUID + 读写 / 订阅动作 + 字节数组」，不出现「20 字节帧」「JRing UUID」这类协议语义）；厂商私有指纹由各厂商驱动在自己的私有包里组装。**接口与纯数据类零 Android 依赖 ⇒ 可 JVM 单测**（新增 5 个测试文件 / **35 条**用例：服务目录解析 / 特征定位与选择规则 / 厂商指纹判定 / API 分支判定 / 扫描命中数据）。**三处 API 分支原样搬运**（API 33+ 写特征值返回状态码 int vs 旧系统 `setValue(bytes)`；写 CCC 在 API 33+ 用 `writeDescriptor(desc, byte[])` vs 旧系统**反射**调 `setValue(String)`；旧系统取字节**逐字节**取无损值），判定抽成**纯函数** `BleApiLevel.*Strategy(sdkInt)`，分界点（API 33）由单测锁住 —— 真机只有一条分支能命中，另两条永远走不到也验不到。**主动关闭不触发断链回调**（沿用 `closed` 标志，另加连接代次作废迟到的旧回调）。**本步不改 JRing** —— `driver/jring/` 一行未动，JRing 仍用自己那套（迁移是后续独立步骤）

### Changed
- **记录页设备指标卡：列全指标全集 + 每项标来源；空项写「无数据」；手机侧五项不再重复列**（`core:designsystem` + `feature:recording` + `feature/history`，**界面改造**）：① **列全 13 项指标全集**（口径 = 仲裁层 `MetricClass.entries`）—— 原来只列心率 / 血氧 / 电量三项，采集不到的项目**根本不出现**（用户无从知道「这个 App 支持体温，只是现在没采到」）；现在**有数据的直接显示、没有数据的收进折叠行**（默认收起、可手动展开）⇒ 展开后**逐项写明「无数据」**，不再是「—」（一行「—」读起来像「数值是 —」，而这里要说的是「这项压根没有数」）。⚠ 空态用**次要色 + 正常字重 + 小一号**，**不用错误 / 警示色** —— 没有数据是**正常状态**，不是故障。② **每项显示来源**（设备名 / 「本机计步器」…）—— ⚠ **没有数据就不显示来源**：来源描述的是「这个数哪来的」，没有数就没有来源，**绝不写「未知来源」**。③ ⚠ **记录页不再重复列手机侧那几项** —— 气压 / 海拔 / 爬升 / 配速 / 速度 已经在下方「本次记录数据」区块展示过一遍，指标卡再列一次是同一屏两份同样的数 ⇒ 由调用方通过 `hiddenMetrics` 声明「别处已展示」，本卡不渲染。⚠ **但步数不隐藏**：手机没随身带时手表有步数也要能显示 ⇒ **候选不能跟着删** —— 「参与仲裁的候选」（`phoneCandidates`）与「要渲染哪些项」（`hiddenMetrics`）是**两件事**，代码里分开两个参数说清楚，否则后人很容易把手机候选一起删掉、让步数在「表没报步数」时凭空变成「无数据」。④ 选源仍**直接引用仲裁层的缺省规则表**，不在 UI 层另写一套优先级（一份口径，D-37）
- **健康设备界面不再用「配对」，一律说「连接」（术语订正）**（`core:resources` + `feature:settings`）：**理由**（所有者 2026-11-18 裁定）—— 系统蓝牙层面**早已配对并连通**，本 App 做的是**应用层会话** ⇒ 界面继续说「配对」，是把**系统层**的事说成了本 App 的动作。改动覆盖**中英双语**：`正在配对… → 正在连接…`、按钮 `配对 → 连接`、`配对失败 / 配对成功 → 连接失败 / 连接成功`、`已配对 N 台设备 → 找到 N 台设备`、`设备还没有配对 → 设备还没有连接`、`如果设备有提示，请在它上面确认配对 → 如果设备上有提示，请按提示确认`（**不再说「确认配对」**），以及设备空态、设置入口描述与「不可用原因」三条文案。⚠ **键名一律不改**（`wear_pair_*` 只是历史键名，改名会波及全部引用面）⇒ **文案键 695 → 700**（只新增 5 个分组用的新键，中英一一对齐，`checkStringKeys` 通过）
- **发现改为「已配对设备」+ 连接改「探测认领」（probe & claim）**（`:core:wearable` / `:core:data` / `:core:designsystem` / `feature:settings`，**实现层改造**）：**去掉 BLE 扫描这条发现来源**（所有者的决定）—— 只管理「已在系统蓝牙配对、已被 GoHiking 绑定」的设备。① **发现** = **只读系统 bond 列表的元数据**（地址 / 名字 / 设备类型，**不连接**、毫秒级）⇒ 实测依据：旧实现**逐台 GATT 连接**（每台 30 s 超时）⇒ 5 台已配对设备 = **150 s**，配对页根本没法用。② **连接**不再是「按 `vendorId` 找驱动」—— 认领标志（服务目录里有没有 `0x180D` / `000056ff` / `0xFE86`）**只有连接并服务发现之后才知道** ⇒ **`vendorId` 是认领的*结果*、不是连接的*输入***：注册表按「元数据 → 剪枝（按设备类型砍掉不可能的传输层组）→ 显式排序 `(claimHint desc, vendorId asc)` → 按传输层分组」逐个试，驱动用**自己的服务指纹**认领（`UNSUPPORTED` = 「不是我的设备」⇒ 试下一个；传输层失败 ⇒ 中止本组；权限 / 蓝牙关 / 未配对 ⇒ 立刻中止整个探测）。③ **顺序用显式排序键**：Dagger 的 `@IntoSet` 集合顺序**不是契约** ⇒ 不依赖注入顺序。④ **传输层超时 8 s**（`ConnectTimeouts` 唯一口径；**超时实现在传输层内部** ⇒ 不会对同一个 `BluetoothGatt` 关两次）+ **幂等 close**；`RingTransport.connect` 改**三态**（连上了 / 服务缺失 / 连不上）。⑤ **原因语义修正**：JRing「GATT 连不上」由「绑在别的手机上」改为「**设备当前没有在工作**」（真机实测「已配对但离线」的戒指也走这条路 ⇒ 旧文案会把用户**误导**去「原来那台手机解绑」）；HRS「连上了但没收到数据」同样改为「设备没在工作」（报「不支持」会被当成「不是我的设备」⇒ 用户最后看到「没有驱动认领」）。⑥ **失败负缓存**：同一地址 60 s 内重复请求直接返回上次结论（防手抖连点造成探测风暴），只缓存失败。⑦ **权限收敛**：清单删 `BLUETOOTH_SCAN`（不再扫描）—— Android 12+ 只要「附近设备」的**连接**权限，Android ≤ 11 不需要任何运行时权限。⑧ **删除 scan 全家桶**（扫描器 / 扫描数据类 / 匹配器 / 旧枚举器 / `NOT_DISCOVERABLE` 原因 / 对应文案与 UI 映射 / 原型映射表）；**文案键 697 → 695**（配对页文案改既有键的值，未新增键）
- **`HealthDevice.vendorId` 改为可空 + 新增「无驱动认领」原因**（`:core:wearable` / `:core:data` / `:core:designsystem`，**实现层改造，行为不变**）：`HealthDevice.vendorId` 由 `String` 改 **`String?`**（`null` = **尚未认领** —— 只出现在「从已配对列表里选、还没认领」的候选设备上）；`DeviceSession` 增 **`val vendorId: String`**（**非空** = 认领本会话的驱动，一个会话只可能来自一个驱动）；`DeviceReason` 增 **`NO_SUPPORTED_DRIVER`**（**没有任何驱动认领这台设备**；与 `UNSUPPORTED` 分开：前者是「没人认识这台设备」，后者是「协议 / 固件版本不认识」）。**认领是结果不是输入** —— 认领标志只有连接并完成服务发现之后才知道。连带：`HealthRepositoryImpl` 未认领时**提前判空** ⇒ `NO_SUPPORTED_DRIVER`，登记与绑定改用**会话认领的** `DeviceSession.vendorId`；配对页副标题**提前判空**（不用 `?: ""` 掩盖空值）；两个现有会话各自返回自己驱动的 `vendorId`。**新增文案** `wear_reason_nodriver` / `wear_reason_nodriver_fix`（中英各一对，**键数 695 → 697**）
- **多驱动发现改为「并发」聚合**（`:core:wearable`，**修 UX**：配对页等待时间从 20 s+ 降到 ~12 s）：`HealthDriverRegistry.discover()` 由「按注册顺序**依次**调各驱动」改为 **`coroutineScope { async + awaitAll }` 并发** —— 串行时配对页要等**各驱动扫描时长之和**（JRing 12 s + 标准 HRS 8 s + 已配对枚举 ≈ 20 s+），**用户无法接受**；并发后总耗时 ≈ **max(各驱动)** ≈ 12 s，**与只有 JRing 时持平、不劣化**。`StandardHrsDriver.discover()` 内部的「扫描」与「已配对枚举」同样改并发（本驱动自身 = max(8, 10) 而非 18 s）。**异常隔离与取消语义不变**（单个驱动抛异常仍降级 `UNKNOWN` + 记日志、不影响其它驱动；`CancellationException` 仍直接向上抛）；**结果顺序仍按驱动注册顺序**（`awaitAll` 按索引返回 ⇒ 「去重先到先得」= 「注册顺序靠前」，口径稳定、测试可预期）。**有意接受的取舍**：并发时扫描与 GATT 连接会互相争抢射频（可能让某一路慢一点）—— 总耗时远好于串行，单路慢几百毫秒不影响可用性
- **多厂商驱动注册表**（`:core:wearable` / `:core:data`，**纯实现层重构，不新增用户可见功能**）：新增 `HealthDriverRegistry` —— 持有全部厂商驱动，**发现走注册表聚合**（各驱动依次扫描，设备取并集并按 `deviceId` 去重；单个驱动异常不中断整体，降级为 `UNKNOWN`；失败原因按「权限缺失 / 蓝牙关闭优先，其余越具体越优先」取优先级最高者），**连接按设备 `vendorId` 路由**到对应驱动（查不到该厂商 ⇒ `UNSUPPORTED`）。`di/BluetoothModule` 改 abstract class，各厂商驱动经 `@Binds @IntoSet` 进集合；`HealthRepositoryImpl` 的注入参数由单个 `HealthDriver` 改为注册表。新增 `HealthDriverRegistryTest` 15 条 JVM 单测（含「单驱动时与直接调驱动完全一致」的回归保证）。**新增一个品牌 = 一个实现类 + 一条 `@Binds @IntoSet`**，编排层与界面层不用改

### Fixed
- **升级到 v0.9.0 后 App 启动即崩溃（Room 身份哈希对不上）**（`:core:database`，**阻断性 bug**，2026-11-19 真机实测）：`health_sample` 表本轮要加来源两列（`sourceId` / `sourceName`）+ 第三个索引 + `tripId` 改可空，实现时**直接改了 v7**（注释里写「v7 尚未发布 ⇒ 直接改 v7」）—— ⚠ **但 v7 已随 v0.8.0 发布并装在用户机上** ⇒ 老库的 v7 形状与新代码的 v7 不一致 ⇒ Room 启动即抛 `Room cannot verify the data integrity`（**一打开 App 就崩**）。**修复**：① **把 v7 恢复成已发布的形状**（`tripId TEXT NOT NULL`、无来源两列、2 条索引，身份哈希 `019955…`）；② 新增 **MIGRATION_7_8** 做 v7 → v8；③ 库版本升 **8** 并注册迁移。⚠ **`tripId` 由 NOT NULL 改可空必须重建表** —— SQLite 不能用 `ALTER TABLE` 去掉 NOT NULL（minSdk 26 = SQLite 3.19，连 `RENAME COLUMN` 都没有）⇒ 走「建新表 → 抄数据 → 删旧表 → 改名」四步。⚠ **旧样本的来源不编造** ⇒ `sourceId` 一律写哨兵 `'unknown'`、`sourceName` 留 null（**不倒推**一个设备名上去）。⚠ `MIGRATION_6_7` 的注释同步改回「v7 的真实形状」，免得下一个人再踩。**教训**：「尚未发布 ⇒ 直接改版本」这条推理**只在版本确实没发出去时成立** —— 本仓库 v7 是上一个版本发出去的，动手前必须先对一下 CHANGELOG 的定版记录。已由 `tools/db-verify/verify_room_migrations.py` 复现 Room 的逐项比对（**7 个迁移全过**）+ 插桩测试（3 条 7→8 用例）覆盖
- **仲裁引擎把「类别偏好」和「滞回」混成一条闸门 ⇒「手机优先」在设备先报时静默失效**（`:core:wearable` 的 `ArbitrationEngine`，**实现口径修正**）：气压 / 海拔 / 配速 / 速度的缺省优先级是**手机 > 设备**（手表戴在手腕上会加热气压计 ⇒ 读数**系统性偏高**），但引擎的换源闸门是「当前源已判定掉线 **或** 距上次切换已过保持期」⇒ **设备先报 1 秒，手机随后上报，也要等 120 s 才切过去** ⇒ 用户会看到一段**系统性偏高**的读数（那比数值抖一下更糟）。**澄清两者的语义**：`SourcePreference`（类别偏好）= **谁更准**（静态的质量判定，**常驻规则**）⇒ 更优类别一出现就**立即生效**；`minHoldMs`（最小保持时长）= **同类别两个源交错上报时的防抖** ⇒ 只管同类别竞争。⇒ 换源闸门改为「**更优类别出现 || 掉线判定 || 保持期已过**」。⚠ **同类别竞争的行为完全不变**（戒指↔手表的来回切仍被保持期挡住）；「更劣类别出现时**不**立即降级」也不变（手机还活着就不因为设备冒头而降级）—— 只放开「跨类别择优」这一条。新增两条引擎单测钉死。口径订正见 `docs/PRD.md` v1.42（`F-WEAR-24` 补注，需求总数不变）与 `docs/DEV-DESIGN.md` **D-114**
- **「添加设备」页不再把「不知道」说成「离线」**（`:core:wearable` + `feature:settings` + `core:resources`）：**真机反馈** —— 华为手表在**系统蓝牙设置里明明是「已连接」**，界面却把它标成了「离线」。根因（已用 `javap` + `appops` + `dumpsys` 核实，**不是猜的**）：**经典蓝牙（SPP / RFCOMM，华为手表走的路）查不到链路状态** —— 系统**没有公开的 SPP profile 常量**，`BluetoothDevice.isConnected(profile)` **没有可传的 profile 常量** ⇒ 第三方 App 查不到 BR/EDR 链路；`BLUETOOTH_CONNECT` 权限是**已授予**的、`getDevicesMatchingConnectionStates(GATT, …)` 也**没被拒** —— 手表是 `[ DUAL ]` 但手机**没与它建 LE 链路** ⇒ GATT 查询返回空 ⇒ 状态只能是「**没有实时证据**」。⇒ 旧口径 `DeviceLinkResolver.isLinked(realTime, appConnectedBefore)` 在 `UNKNOWN` 时返回 `appConnectedBefore`（本 App 从没成功连过 ⇒ false）⇒ 手表被判「离线」⇒ **假陈述**。**改成三态**（`DeviceLinkResolver.classify` ⇒ `DeviceLinkGroup`）：`CONNECTED`（**有实时证据**：ACL 连接广播 / GATT 已连接）/ `DISCONNECTED`（**有实时证据**：ACL 断开广播）/ `UNKNOWN`（**没有任何实时证据**）⇒ 界面分**三组**：① **已连接的设备**（平铺在上方）；② **连接状态未确认**（平铺，**每行标「未确认」**，组下一行说明「系统没有向 App 公开这类设备的蓝牙链路状态（经典蓝牙没有公开的查询方式），只能标『未确认』。实际状态以手机『设置 → 蓝牙』里显示的为准」）；③ **离线设备（N）**（折叠、**默认收起**，沿用上一轮交互）。⚠ **「本 App 此前连过这台设备」不再参与分组**（历史事实 ≠ 当前状态 —— 拿它说「它现在连着」同样是断言）⇒ 降级成**辅助提示**（组 2 里那一行小字「本 App 此前连过这台设备」）。⚠ **组 2 里不出现「离线 / 已断开 / 未连接」这类断言性字眼**；组 1 也只收**真的有实时证据**的设备。`DeviceLinkResolverTest` 改写为**三态口径 8 条**（含「`UNKNOWN` ⇒ 不判离线」「弱证据不改分组」「穷举三种证据各对应唯一分组」）⇒ 全过。⚠ **界面改了既有键的值**：`wear_device_offline_hint` 改为「『离线』表示手机收到过蓝牙断开通知。实际状态以手机『设置 → 蓝牙』里显示的为准」（**键名不变**）以匹配新口径。**新增 4 个文案键** `wear_device_unconfirmed_group` / `wear_device_unconfirmed_badge` / `wear_device_unconfirmed_hint` / `wear_device_unconfirmed_prev_linked`（中英一一对齐，键数 700 → **704**，`checkStringKeys` 通过）
- **重新进入「添加设备」页会被直接弹回设备列表**（`feature:settings`）：连接流程的子态在连接成功后停在 `Done` ⇒ 再次进入本页时「已连接 ⇒ 回设备列表」的副作用**立刻**触发 ⇒ 用户**根本看不到设备列表**（连不上也看不到，只能反复被弹走）。新增 `WearPairingViewModel.reset()`，进入本页时复位到「权限」起点（子态 / 已找到的设备 / 计数一起清）

## [v0.8.0] - 2026-11-18

> 本版主线：可穿戴健康设备接入（JRing 私有协议直连、健康数据落库与回看、断链自动重连），并补齐记录期采集链路与 Room v7 迁移。

### Added
- **设计预案**：新增 `docs/BLE-RING-INTEGRATION.md` —— 蓝牙指环（BLE 直连，不经云）接入的架构裁定与任务分解。**可行性闸门 G-F 已于 2026-11-16 通过**：逆向侧达成 L3（自写 bleak 客户端在 Windows 上完成「连接 → 服务发现 → 订阅 → 发命令 → 收响应」闭环，全程不依赖厂商 SDK / 官方 App / 云账号 / 任何 MITM-hook）；实测确认数据通道 `000033f3`(write) / `000033f4`(notify)、20 字节帧格式、设备对写命令原样回显即 ACK，以及两个必做项（**连接保活需自写**：手机侧每 ~6 s 断链；**必须强制时间同步**：设备时钟实测偏差 ≈ 16.8 天）。实现尚未启动，开工时回填 DEV-DESIGN §2.1/§2.2/§9.3 与 PRD §4.6/§10 后归档
- **可穿戴健康设备接入层**：新增 `docs/WEARABLE-HEALTH-DEVICE.md`（v2.4）—— **厂商无关**的接入层设计（戒指/手环/手表通用）：领域模型与能力模型、驱动 SPI、连接状态机与强制时间同步、能力来源可插拔、权限合规、**§9 界面设计**（记录页设备指标卡 / 健康设备列表 / 配对流程 / 设备详情 / **记录详情「健康数据」区块** / 隐私开关，含跨屏统一的状态词汇表与无障碍纪律）、以及 **12 条实测陷阱清单**（设备时钟偏差 16.8 天、仅充电时在线、ACK 回显、需先开测量、能力自描述缺失、非健康功能位、无版本协商、字段未上报≠0、≤30 需精确定位、单主机绑定、高频落库、多厂商差异）。关键取舍：**健康数据落到「运动记录」上**（新增 `health_sample` 表、Room v6→v7、导出带 `HealthJson` 段、详情页可回看），落库由**「保存到运动记录」开关**控制（默认开）；**不做「导入厂商导出文件」**（只有直连一条路）；v1 不进 Room → 改为「进 Room 但把迁移变成可验证的（CI 启用插桩 MigrationTest）」。**首个驱动为 JRing 私有协议驱动**（2026-11-16 所有者裁定：按已侦测到的真实协议实施，并按「这枚设备是正常的」设计；标准 BLE 手表驱动作为后续补充）
- **PRD v1.32 · 新增功能域 `F-WEAR`「可穿戴健康设备接入」**：需求总数 313 → 333（P0 155→174 / P1 137→138 / P2 21 不变；§13 索引按同一口径逐行脚本重算复核）。新增 `F-WEAR-01 ~ 20` 共 20 条与 **§6.11** 章节（连接状态词汇表 + 验收标准）；**§7.1** 补 `health_sample` 表与两条索引；**§7.3** 补 `trip.health` 段（可选、无数据时为 `null`、`schemaVersion` 保持 `"1.0"`）；**§7.5** 补 4 条导入兼容规则；**§8.1** 新增 P-22 健康设备列表页 / P-23 设备详情页 / P-24 设备配对页；**§9.5** 隐私补 5 条（数据本地留存 / 两个开关可关闭 / 设备标识不外传 / 健康数据归属行程 / 可回看可带走）；**§10** 补 BLE 权限（`BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` / Android 11 及以下的定位权限），写明不进首启引导页、**不需要身体传感器权限**；**§11** 新增 M6 里程碑；**§3.2** 澄清「不手表端」指不提供 Wear OS 客户端
- **DEV-DESIGN §2.1 / §2.2 回填**：`:core:wearable` 写进模块清单与依赖方向图（core 模块 10 → 11 个），新增 **§2.1.3** 模块说明（**只依赖 `:core:common`**，**不依赖 `:core:database`** —— 健康样本落库由 `:core:data` 编排，与 D-59 一致），§2.2 公开接口表补 `:core:wearable` 一行
- **JRing 驱动实测档案**：新增 `docs/BLE-RING-INTEGRATION.md`（**v1.6**）—— 20 字节私有帧、60+ 命令码与参数布局、回包解析、96 位能力画像。目标：支持"用户自带硬件"，单一直连失败不作废整体架构。**⚠️ v1.6 订正**（实现期用案卷真实帧复核）：`0x0C` 回包尾部 4 字节**不是 CRC-32**（59 条真实帧 × 8 子区间 × 6 变体 ⇒ 0 条通过，更像 nonce）；`0x20` 功能位图区间是 `frame[1..12]`（无独立 result 字节），旧口径 `frame[2..13]` 会把「不支持 ECG 的机型」映射成支持；`0x03` 时间戳十进制写错（`0x6AFB6EE5` = 1794862821）
- **可穿戴健康设备接入层实现**：新增 `:core:wearable` 模块（**厂商无关**，戒指 / 手环 / 手表通用）—— `domain/`（能力模型 `HealthCapability`、样本 `HealthSample`、汇总 `HealthSummary`、连接状态 `DeviceConnectionState` 含独立的 `SYNCING_CLOCK`、不可用原因 `DeviceReason`）、`session/`（`ClockSyncPolicy` / `FreshnessPolicy` / `HealthSamplingPolicy` 三个纯策略）、`driver/`（厂商驱动 SPI + `FakeHealthDriver`）、`driver/jring/`（**JRing 私有协议驱动**：20 字节组帧 / **ACK 回显判定** / 厂商 CRC-32 / 12-bit 心电 / 96 位功能位图 / 设备时间同步握手 / BLE 传输按 API 分支处理通知与 CCC）、`di/`（Hilt 绑定）。**94 条 JVM 单测全绿**，编译零警告、lint 零告警
- **健康设备接入契约层**：`:core:data` 新增 `HealthRepository`（**连接的���一主人** —— 记录页 / 健康设备页 / 配对页共用一个会话，避免互相踢掉 BLE 连接）+ `HealthConnection` / `HealthSnapshot` / `BoundHealthDevice` / `HealthResult` + Hilt 绑定与实现；`:core:datastore` 新增两个隐私开关（「采集健康数据」/「保存到运动记录」，默认开、从属置灰）与设备绑定登记（**设备身份本地留存、永不导出** —— 备份映射是显式白名单）；`core:data → core:wearable` 依赖边（用 `api`：公开签名暴露了领域类型）

- **健康设备界面四件事**：① **记录页设备指标卡**（`F-WEAR-09/10/11`）—— 显示心率 / 血氧 / 电量 + 连接状态行；**没有绑定设备或「采集健康数据」关闭 ⇒ 整张卡不画**；非 `READY` 状态三个指标**一律显示「—」**（不显示冻结值），状态行永远存在。② **设置页「健康设备」三屏**（列表 P-22 / 设备详情 P-23 / 配对流程 P-24）—— 空态说明、能力明细、解绑二次确认、扫描与配对全流程，配对失败给**可读且可行动**的原因（权限缺失给跳转系统设置）；三屏是 `feature:settings` 内部的局部切页 + `BackHandler`，**不改 app 层接线**。③ **隐私组两个开关**（`F-WEAR-12/13`）——「采集健康数据」（主）/「保存到运动记录」（从属），主开关关闭时从属项置灰并提示先开主开关；关闭即时断连，不弹二次确认。④ **记录详情「健康数据」区块**（`F-WEAR-16`）—— 心率平均 / 最高 / 最低、血氧平均 / 最低、来源设备名 + 心率曲线（Vico，样本 < 3 点不画），**无样本时整块不出现**。跨屏状态与原因文案共用 `core:designsystem` 的 `WearStatusLine` / `WearStatusPill` / `WearMetricBlock` / `WearCapabilityRow`（同一状态同一句话同一图标）；中英双语文案由 `checkStringKeys` 门禁覆盖（键 571 → 695）
- **健康设备连接维持（开测量 / 续开 / 电量）**：READY 后按能力集**主动开测量**（心率 `0x14` / 血氧 `0x3E`，此前从未被调用 ⇒ 设备一条数据都不推），并按 `DeviceSession.measurementRenewalMs`（JRing = **150 s** = 180 s 窗口 × 5/6）**周期续开**、顺带刷新电量；**握手期电量回包显式补发**（`frames` 是 `replay = 0` 热流 ⇒ 这是「电量永远为 null」的根因）；电量新鲜度单独放宽到 5 分钟（心率 / 血氧仍 30 s，冻结值禁令不变）
- **健康设备断链自动重连**：`RingTransport` / `DeviceSession` 新增 `linkLost`（**主动断开由 `closed` 标志抑制**）；`HealthRepositoryImpl` 收到后指标立刻置空 + `RECONNECTING`，按 `ReconnectPolicy`（1/2/4/8/15/30 s 封顶、最多 10 次 ≈ 180 s）退避重连，成功后重新同步时钟 / 复核能力 / 重新开测量，耗尽置 `UNAVAILABLE` + `DEVICE_NOT_POWERED`；`sessionEpoch` 让迟到的旧回调与旧重连协程作废；`connectBound()` 已连同一台设备时直接复用；设备详情页打开时**按需连一次**、**离屏不断连**（记录期共享同一会话）
- **健康设备真机复测清单**：`docs/WEARABLE-HEALTH-DEVICE.md` 升至 **v2.6**，新增 **§16 真机复测清单（30 项）** —— 只列 PC 上验不了的项（A 配对与握手 / B 开测量 / C 电量 / D 窗口续开 / E 断链重连 / F 落库与回看 / G 稳定性与边界），每项给可观察的期望现象与失败取证方式（logcat 关键字 / `btsnoop_hci.log`）；B/C/D/E 即 D-87 四个口径的真机验收依据。DEV-DESIGN 同步升至 **v1.36**（仅文档，设计与需求无变化）
### Changed
- **健康数据的记录期采集链路**：记录开始时按「采集健康数据」开关连接设备、按「保存到运动记录」开关把样本收进**内存缓冲**（10 秒降采样 + 值可信度闸门）；`save()` 时与行程**同事务批量落库**（排在 `insert(trip)` 之后，满足外键），`discard()` 丢弃缓冲。⚠️ **落库时机是硬约束**：`trip` 行在记录进行中并不存在（`save()` 停止时才插入），而 Room 自动开 `PRAGMA foreign_keys` ⇒ 记录期直接写必然外键失败。三条配套口径：**降采样基准用手机时钟**（设备时钟回拨否则会静默吞样本）、**只落心率与血氧**（电量是设备属性，不落库也不出现在导出的健康数据段）、**崩溃恢复后继续采集**（崩溃前的缓冲已丢，但恢复后那一段仍要采）
- **健康数据落库与导出（`:core:database` / `:core:data`）**：新增 `health_sample` 表（FK → `trip` CASCADE，两条索引）+ `HealthSampleDao`（含 `GROUP BY capability` 的聚合投影，**汇总在查询时聚合 ⇒ `trip` 主表不加列**）；Room **v6 → v7**（`MIGRATION_6_7` 只做「建表 + 建索引」），提交 `schemas/7.json`；导出 / 导入新增 **`HealthJson` 独立段**（`TripJson.health` 可空字段，**无数据时整段为 `null` 而不是空数组**），`BackupBuilder` 的 ZIP 自动带上并计入 `counts.healthSamples`；**GPX 不承载**健康数据（无标准扩展位）
- **CI 启用 Room 迁移的插桩验证**：新增 `room-migration-test` job（模拟器只跑 `:core:database:connectedDebugAndroidTest`，**不动**既有 `instrumentation` job —— 它挂着 app 侧缺失依赖的 `:app:connectedDebugAndroidTest`）—— **push 到 main/develop 阻断、PR 只报告不阻断**（共享 runner 模拟器有 flaky 风险）

### Fixed
- **记录开始时可能整段不采健康数据（静默）**：`RecordingSession.startHealthCollection()` 原用 `healthRepository.boundDevice.value == null` 预判「有没有绑定」，而它是**异步填充的 StateFlow** —— 冷启动紧接着开始记录时可能还没发出 ⇒ 直接 `return`，整段行程一条健康样本都不采、只留一条 info 日志。改为不再预判：`connectBound()` 自己会判「没绑定」并返回明确的 `NOT_PAIRED` 原因，失败仍按「静默降级、不打断记录」处理
- **`MIGRATION_3_4` 漏建索引**（既有 bug，会导致用户升级即崩溃）：该迁移建了 `blind_walk` 表却漏建 `index_blind_walk_tripId`，而 `schemas/4.json` 声明了该索引 ⇒ Room 的迁移校验（`TableInfo` 逐项比对 indices）判定不通过 ⇒ **v3 库升级即抛 "Migration didn't properly handle"**；同时 CI 的 `room-migrations` 校验 job（比对 index 集合）**本来就是红的**。补一条**幂等** `CREATE INDEX IF NOT EXISTS` 后两者均转绿
- **插桩迁移测试从 assets 读不到 schema**：`core/database/build.gradle.kts` 补 `androidTest` 的 `assets.srcDir(schemas)` —— 仓库未接 Room Gradle 插件，`MigrationTestHelper` 从 assets 读 schema，不挂这行**既有的**插桩测试从来就跑不起来（不是只有新增的那条）
- **`:core:common` / `:core:location` 库清单缺权限声明（D-71 遗留，全量 `lintDebug` 因此红）**：`GhHaptics` 调 `Vibrator.vibrate` 需 `VIBRATE`、`DeviceStatus` 读 `ConnectivityManager` 需 `ACCESS_NETWORK_STATE`，此前只写在 `app/src/main/AndroidManifest.xml`；lint 按**模块自己的合并清单**检查 ⇒ `:core:common:lintDebug` / `:core:location:lintDebug` 报 `MissingPermission`，根级 `gradlew lintDebug`（CI 的 `lint` job）阻断。现补两个库模块的 `src/main/AndroidManifest.xml` 声明所需权限（清单合并与 app 侧同名声明去重，不重复）
- **两处 `NewApi` 阻断全量 `lintDebug`（既有，minSdk 26）**：① 「关于」页用 `PackageInfo.longVersionCode`（API 28）读版本号 ⇒ 低于 28 退回 `versionCode`；② `values-night/themes.xml` 的 `android:windowLightNavigationBar`（API 27）⇒ 标 `tools:targetApi="27"`（更低版本会忽略未知主题属性，无需 `v27` 变体）

## [v0.7.0] - 2026-11-14

> **本节含 2026-11-15 的补充**（设置页分块 `F-SET-09`、8 处「有开关没功能」补齐、深色主题适配、**深色主题下的地图夜间样式与底色/弹层跟随主题**）。
> v0.7.0 **尚未对外分发**（无 tag、无 GitHub Release），故这些改动直接并入本节，未另起补丁版本。

### Added
- **计划链路**：五步向导补齐候选方案名（最优 / 最短 / 缓坡 / 备选）、爬升 / 最高点 / 时长估算与难度分级、计划复制 / 重命名、从计划直达记录；计划列表可链接到历史记录
- **记录链路**：统计区补累计下降 / 速度 / 平均配速，定位无解 / 离线 / 低电量 / 前台服务异常四类告警与电量提示
- **盲步**：沿规划路线导航（前方引导点 + 转向提示）、偏离路线提示、目标不可达兜底 / 更改目标、罗盘缺失降级、路线保存与骑行提示
- **回顾与导出**：诊断日志导出、GPX 1.1（恒 WGS-84）导出、批量导出所选、系统分享 / 从其他 App 分享导入、ZIP 备份可选含媒体、历史列表真轨迹缩略图、详情页关联计划与盲步目标
- **发布工程化**：`tools/verify_16kb_alignment.py`（ELF `p_align` 复核，含 `unittest` 自测）、`tools/check_test_baseline.py`（JVM 用例数下限门禁）、CI 新增 `16kb-check` 与 `instrumentation`（默认禁用）job、`test` job 补 `:core:resources:checkStringKeys`
- **架构清理**：`feature:home` 不再作为空壳（本轮落地）；`feature:blindwalk` / `feature:profile` 补入模块清单
- **打点震动**（`F-REC-35`）：新增 `GhHaptics`（登顶两下短震 + 90 ms 提示音、手动标记与提醒打点各一下），清单加回 `VIBRATE`；三处打点在会话层统一消费设置项 `alert_vibrate`
- **无气压计说明**（`F-REC-62`，P0）：无气压计设备**首次开始记录**时弹一次说明（明确「海拔为 GPS 估算、建议阈值 ≥30 m」），确认后落 DataStore，不再重复打扰
- **手动海拔校准**（`F-REC-64`）：记录页「海拔校准」入口，输入已知海拔即校正后续读数（不追溯修改已累计爬升）
- **计步估算提示**（`F-REC-71`）：降级到加速度计自研算法时显示「步数为算法估算，耗电增加」，确认后只提示一次
- **自动暂停**（`F-REC-10`）：连续 60 s 累计位移 < 5 m 且瞬时速度 < 0.5 m/s 自动暂停，再移动 ≥ 5 m 自动恢复（手动暂停不自动恢复）
- **记录页计划进度**（`F-PLAN-45` / `F-PLAN-48`）：关联计划后显示「沿计划剩余」，横向偏离 > 200 m 用警示色高亮

### Fixed
- **PRD `F-BLIND-05` 口径订正为「沿路线剩余（导航口径）」**：盲步行走页主数字取沿规划路线的剩余距离，直线距离降为副行；此前「剩余直线距离」的表述与导航语义不一致
- `CHANGELOG.md` 补上 `## [v0.6.3]` / `## [v0.7.0]` 版本节 —— CI 按 `## [vTAG]` 提取 Release 说明，此前该节缺失会取到空内容
- **设置页打开时自动滑到底端，首屏看到的是「恢复默认」**（`F-SET-09`）：`LazyListState` 带 Saver，复用组合槽位会带回上一份滚动位置；`groups` 首帧为空、DataStore 回填后整批到达时锚点也会漂移。现改为显式 `rememberLazyListState()` + `weight(1f)`，并在**组合首帧**与**分组数据首次就绪**各钉顶一次（只钉这两个时机，不影响用户后续滚动）
- **设置页「数据」标题在同一页出现两次**：设置项一组（坐标系 / GPX / 备份内容 / 冲突策略）+ 壳层注入的导出 / 备份 / 导入一组，用户无法判断两者关系。现按 `SettingGroupUi.key` 识别「数据」组，把三条动作行与换机备份提示**并入同一张卡**
- **6 个设置开关没有任何业务读者（拨了不起作用）**：`map_type` / `map_track_width` / `map_show_media_cluster` 三项地图设置、`record_background_enabled`、`record_auto_pause`、`alert_vibrate` —— 只写 DataStore，代码里**无一处读取**。现全部接线：地图三项经 `MapDisplayProvider` 下发到首页/记录页/详情页/盲步页/照片地图；「后台记录」关闭后退到后台即暂停（回前台不自动恢复）；自动暂停与震动见上方 Added
- **三个持久位既无读也无写**：`barometer_hint_shown` / `step_algorithm_warn_accepted` / `manual_altitude_calibration_m` —— 字段建好了但没有任何代码读写，导致「只提示一次」实际不生效。现随 F-REC-62 / F-REC-71 / F-REC-64 一并接通
- **设置页卡片在深色主题下是白卡 + 深色字**：颜色写死 `GhColors.Surface/TextPrimary`，与 `GhTheme` 跟随系统的深浅色不匹配。现统一改 `MaterialTheme.colorScheme`（`surface` / `onSurface` / `onSurfaceVariant` / `outlineVariant`）
- **设置页没有深色 / 浅色入口**（`F-SET-10`）：此前 `GhTheme` 只 `isSystemInDarkTheme()`，配色只能跟着系统走。现「通用」组增加「主题」下拉（跟随系统 / 浅色 / 深色），经 DataStore `theme_mode` 持久化、`MainActivity` 实时读取传给 `GhTheme`，并用 `WindowInsetsControllerCompat` 同步状态栏 / 导航栏图标明暗对比度
- **深色主题下 `tertiary` 是 Material 默认粉紫色**：`DarkColors` 只显式给了 `primary` / `error` 与中性色，`secondary*` / `tertiary*` / `errorContainer` 全部退回 `darkColorScheme()` 默认值 —— 而代码里 `tertiary` 承载「成功 / OK / 跳过」语义（导入结果、设置诊断入口等 8 处），深色模式下会被渲染成粉紫。现补齐 11 个角色色（`tertiary` = `#9BC97A` 绿），**浅色配色一行未改**
- **品牌角标未适配深色**：`GhColors.TagBlueFg`(`#1B4F9C`) 被直接当图标色画在 `surfaceVariant`(`#242932`) 上（历史列表多选勾选图标，对比度约 1.3:1，几乎不可见）；首页推荐项选中底色仍是浅蓝 `TagBlueBg`，而文字走默认 `onSurface`（深色为近白）→ 白字压浅蓝。现蓝 / 红 / 绿角标分别改走 `primaryContainer` / `errorContainer` / `tertiaryContainer` 成对角色（浅色下与原值完全一致，深色下自动反转）；橙色角标无对应 M3 角色，保留品牌原值
- **计划向导「出向方案已过期」提示在深色下几乎读不出**：`TagRedFg`(`#B23A39`) 画在深色卡片上对比度约 2:1，改 `colorScheme.error`
- **深色主题下地图底图纹丝不动**（PRD 8.4「地图底图在深色主题下切换为高德的夜间样式」）：此前全仓**没有**「主题 → 地图样式」的桥接，九处地图里只有首页/记录页设过 `mapType`，首页那个「夜间图层」还是手动、临时、不落盘的视图。现新增 `AmapMapType.of(深色, 卫星)` 映射（标准→夜间 / 卫星→夜间卫星），**九处地图全部接入**（首页 / 记录页 / 照片地图 / 记录详情 / 计划选点 / 计划详情 / 计划向导 / 盲步行走页 / 盲步揭晓缩略图），主题一变即换样式
- **首页图层菜单选了不生效**：`mapType` 状态只被写、从未应用到地图。现拆成「设置项事实源 / 本页当前底图 / 本次查看的临时覆盖」——「夜间 / 导航」为临时覆盖（不落盘），「标准 / 卫星」跟随主题与设置项派生
- **设置页背景在深色主题下仍是浅色**：设置页根容器没铺背景，透出 Android 窗口底色，而窗口主题恒为浅色（无 `values-night` 变体）。现补三层：页面根容器铺主题底色、应用根在 `GhTheme` 内铺主题底色、新增 `values-night` 窗口主题与深色窗口色；设置页三个弹窗（主题下拉 / 恢复默认确认 / 语音试听）容器色显式跟随主题
- **深色主题下状态栏图标看不见**：`isAppearanceLightStatusBars = darkTheme` 与该 API 语义相反（true = 底色浅 → 用深色图标），改为 `= !darkTheme`
- **首页地图上的白色 chip 在深色下是两块亮白斑**：改为跟随主题容器色与文字色（浅色下观感不变）

### Changed
- 字符串键 **500 → 571**（`core:resources` 两份 `strings.xml` 中英对齐，`checkStringKeys` 门禁覆盖）
- **深色主题全链路适配**（PRD §8.4「浅色/深色同时支持，跟随系统」）：`GhTheme` 早就给了 dark color scheme，但 14 个 feature 文件里 **265 处写死 `GhColors` 浅色常量**，深色下等于没适配。现统一改为 `MaterialTheme.colorScheme`（`surface` / `onSurface` / `onSurfaceVariant` / `outlineVariant` / `error` …）；地图折线、轨迹红、计划蓝等**语义色与原生 MapView 覆盖物颜色保持不变**
- **设置页统一分块卡片**（`F-SET-09`）：所有分组改走 `SettingsGroupCard`（分组标题 + `RoundedCornerShape(12dp)` + **1 dp `outlineVariant` 描边**，此前只有底色没有描边、浅色底上分组边界几乎不可见）；诊断组与「其他」组不再是无标题孤儿卡片；`SettingItemUi` 各行的行内边距统一为 13 dp（`SwitchRow` 此前无横向内边距，与 `SelectRow` / `NumberRow` 不对齐）
- 应用版本 `0.6.3` → **`0.7.0`**、`versionCode` 10 → **11**（`gradle.properties` 单一事实源）
- README / README_EN 版本、功能特性表、工程结构与「16 KB 页对齐」复核用法同步更新

### Tests
- 插桩测试基线：`core/database/src/androidTest` 补 6 条（Room v5→v6、v3→v5 迁移；盲步筛选 DAO 查询、FINISHED 过滤、`walkType` 汇总一致性、媒体索引复合主键）—— **已补齐，尚未在真机 / 模拟器执行**
- `app/src/androidTest` 新增 `SmokeUiTest`（隐私门同意后可见底部 Tab）；`ui-test-junit4` / `ui-test-manifest` / `androidx.test.ext:junit` 已通过 version catalog 接入，`assembleDebugAndroidTest` 编译通过，**用例未在真机 / 模拟器运行**
- 16 KB 检查脚本内嵌 `unittest` 自测（手工构造 4 KB / 16 KB ELF64 program header，7 例）
- `PolylineSimplifierTest` 的墙钟断言改为 JIT 预热后取 3 次最小耗时，消除全量门禁并行执行时的冷启动抖动，**200ms 预算语义不变**
- **全量门禁通过**：`:core:resources:checkStringKeys`、`:app:assembleDebug`、`:app:assembleDebugAndroidTest`、`testDebugUnitTest`（378 条）、`:app:lintDebug` 全绿；lint `UseTomlInstead` 三项已改用 version catalog

### Verified
- `:app:assembleRelease` 成功：`app/build/outputs/apk/release/GoHiking-release-v0-7-0.apk`（38 MB），`:app:verifyReleaseAssets` 通过（高德 assets 172 条 ≥ 170 下限，8 个锚点齐全）
- 16 KB 页对齐脚本对真实 release APK 实测：10 个 `.so` 中 8 个合规，**2 个高德 `.so`**（`libAMapSDK_MAP_v10_0_700.so`，arm64-v8a / armeabi-v7a）`p_align` 仍为 4 KB —— 上游 SDK 未修复，CI 用 allow-list 只报告不阻断，**不是本版本修复项**

### Docs
- `docs/PRD.md` → **v1.30**（新增 `F-REC-77` 后台记录开关语义、`F-PLAN-48` 沿计划剩余；§10 权限清单**加回 `VIBRATE`**，§13 重算 **310 → 312**）；`docs/DEV-DESIGN.md` → **v1.26**（§9.3 新增 **D-71**）
- `docs/PRD.md` → **v1.29**（新增 `F-SET-09`；§6.7 补登 v0.7.0 已实现但未登记的**盲步** / **诊断**分组，「关于」标注已迁至「我的」页；§13 重算 **309 → 310**，P2 18 → 19）；`docs/DEV-DESIGN.md` → **v1.25**（§9.3 新增 **D-56 ~ D-70**）
- `docs/PROTOTYPE-ALIGNMENT.md`：订正 P-03~P-06 的对标状态（旧单页已废弃）与 P-19「剩余距离」口径
- `docs/archive/README.md`：遗留台账第 2 / 3 / 4 / 8 条按本轮进展更新（真机实测、插桩用例、TTS 链路、assets 根因均未冒充已闭环）
- `CHANGELOG.md`：定版 `v0.6.3`、新增 `v0.7.0`，Release 说明可从 `## [vTAG]` 正确提取

## [v0.6.3] - 2026-11-14

### Fixed
- **盲步底图看不到自己的位置，也没有手动定位按钮**（`F-BLIND-07`）：当前位置改用**高德原生蓝点**（与首页同款），图层开关移到**视图挂到窗口之后**开启（原写法在视图 attach 之前就开，整层没起来）；右下角新增**「定位」按钮** —— 一键回到自己身上并恢复自动跟随，尚无定位时给出可读提示
- **盲步底图没有实时定位、已走轨迹只剩开图后的一个点**（`F-BLIND-07`）：地图现在**持续显示当前位置**（蓝点 + 精度圈，与首页同款），相机**实时跟随**（1 Hz，站着不动也更新；手动拖过地图后暂停跟随 8 秒，再自动恢复）；**已走轨迹**改用页面全程累积的路径 —— **打开底图之前走过的路段也在**，暂停/继续之间不连线
- **盲步方向箭头改为沿规划路线指引**（`F-BLIND-06`）：箭头指向路线**前方 25 m 的引导点**，走到岔路口不再指向围墙或对岸；新增「直行 / 左转 / 右转 / 掉头」转向提示与「前方 xx 米」距离（`blind_turn_*`）
- **盲步「已走」距离恒为 0、轨迹画不出来、地图不跟随当前定位**（`F-BLIND-05`）：三处都挂在 `quality==0` 这个条件上，而户外整段定位精度可能一直 > 50 m（`quality=1`）。现在「已走」取**沿路线前进量**（与定位质量门无关），轨迹绘制纳入低精度点、相机随每个点跟随并固定缩放级别；盲步落库距离取 `max(distanceM, 沿路线前进量)`，页面与历史同源
- **盲步偏离路线没有任何提示**：横向偏离 > 35 m 时显示「已偏离路线 xx 米」

### Added
- `BlindTarget.pathPoints` / `BlindContext.pathPoints`：规划折线随盲步上下文一起保存，崩溃恢复后继续沿原路线导航
- `RouteFollower`（`core:location/geo`）：沿路线剩余距离 / 已走距离 / 横向偏离 / 前方转弯的纯几何实现，不依赖任何 SDK，含单测
- 新增字符串 `blind_turn_straight|slight_left|left|sharp_left|slight_right|right|sharp_right|uturn`、`blind_turn_ahead`、`blind_off_route`（中英键对齐）

## [v0.6.2] - 2026-11-10

### Fixed
- **照片地图页在几千张照片下崩溃**：地图上改为只显示带数量的圆形气泡，不再为每张照片解码缩略图；地图气泡数设上限，超限时自动放大聚合粒度，照片一张不丢（`F-MEDIA-16` / `F-MEDIA-17`）
- **照片扫描改为分批落库**，中途失败或进程被杀时已扫过的部分保留，再次进入只补未完成的条目（`F-MEDIA-08`）
- 照片扫描读 EXIF 改为只读文件头，不再把整张照片读进内存
- 媒体索引的删除同步改为批量删除
- **盲步揭晓面板补上「累计爬升」与「平均配速」**（`F-BLIND-11`）：统计区由 1×2 改为 2×2 —— 距离 / 运动时长 / 累计爬升 / 平均配速，距离 < 50 m 时配速显示「--」
- **平均配速口径收敛为唯一实现**：新增 `TripStatsCalculator.avgPaceSecPerKm(distanceM, movingSec)`，记录落库 / 本地重算 / 分段统计 / 盲步面板四处改为调用同一处（DEV §9.3 D-37）
- **盲步揭晓面板的爬升改取 `SessionState.Active.ascentM`**，与落库的 `trip.totalAscentM` 同源
- **照片地图读不到照片经纬度**：新增独立的「精确位置」权限申请通道；EXIF 读取改走 `MediaStore.setRequireOriginal(uri)`；扫描缓存新增可信标记 `media_index.scanTrusted`（Room v5 → v6）；空态与权限态分开展示
- **盲步行走页「结束本次」按钮去掉内嵌小字**「长按 1.5 秒直接结束」，两个并排按钮恢复等高
- **计步权限判定改为查真实授权状态**，无 `ACTIVITY_RECOGNITION` 时降级为加速度计自研算法，注册监听被系统拒绝时同样降级
- **只授「大致位置」不再被当作定位已授权**：不开始记录，提示并引导到系统设置改为「精确位置」
- 定位授权回调改为查真实授权状态，不再按回调结果里「有大致位置就算数」判定
- 定位权限被拒后补授权成功时，直接接着开始记录，不用再点一次「开始记录」
- **关闭大图后下方的缩略图条被一并关掉**：现在缩略图条保留，可继续点开其他照片（`F-MEDIA-26`）
- **大图查看器左右滑动切不动**：未放大时左右拖动改为翻页，放大后才拖动图片本身（`F-MEDIA-32`）
- **「我的」页设置昵称后点保存不生效**：保存后页面立即显示新昵称，关掉页面重进仍在
- **「我的」页的累计统计不刷新**：改为昵称 / 汇总 / 单位三源合并，任意一项变化都重算（DEV §9.3 D-45）
- **所有页面的地图都不显示**（release 包）：根因是 release 产物丢失了高德 SDK 的 `assets/`（3D 样式 / 图标 / 离线底图 / 粒子，共 170 条）—— 缺了它们地图渲染不出任何内容。修复：release 关闭资源裁剪 + **新增出包门禁**（每次出包自动校验高德 assets 齐全，缺一条即构建失败，「地图白屏包」不会再流出去）（DEV §9.3 D-48 / D-50 / §7.7.1）。代价：APK 比开裁剪时大约 2.9 MB（体积本非瓶颈：84.7% 是高德 `.so`）
- **点「测试语音播报」面板一打开就崩溃**：`TextToSpeech` 的构造函数可能同步回调 `onInit`，此刻引擎状态字段还没初始化 → 空指针。修复：把被 `onInit` 触达的状态字段全部提前到引擎实例之前声明（DEV §9.3 D-49 / §6.5.2）
- **语音测试提示「本机没有可用的语音引擎」**：根因是 App **未在 manifest 声明 `<queries>` 的 `TTS_SERVICE`** —— Android 11+ 起包可见性过滤会把语音引擎服务**静默拦截**，引擎绑定不上、`onInit` 直接回调 ERROR，而**设备上的引擎其实是好的**。修复：补声明（DEV §9.3 D-51 / §6.5.3）
- **语音测试里音色选项会同时选中多个**：语音引擎给的音色**名**可能重复（真机：三个音色的 name 都是 `zh`，只有语言不同）→ 改用「音色名 + 语言」复合标识做选中与匹配（DEV §9.3 D-52 / §6.5.4）
- **语音测试里选择哪个风格听起来都一样**：原音调 / 语速相对基准只有 ±8~15% 的偏差，短句上人耳分辨不出 → 幅度加大到 ±20~25%（沉稳 0.78/0.80、轻快 1.25/1.22），并在面板上显示实际参数值（DEV §9.3 D-52）
- **语音播完后「正在播放…」提示一直挂着**：原提示依据的是「已交给引擎」而非「正在播放」→ 新增独立的播放状态，播完自动清除（DEV §9.3 D-52）

### Added
- **设置页新增「测试语音播报」**：播放一段固定文案，可切换**语音风格**（正常 / 沉稳 / 轻快，即音调与语速）与**本机可用音色**试听对比；引擎未就绪、语言包缺失、音色不可用等异常都会明确提示，不会点了没反应（`F-SET-07`）
- **新增个人信息页（P-21）**：本机昵称（可编辑，仅存本机）+ 累计统计（已完成次数 / 总里程 / 总爬升 / 总时长）+ 底部「设置」入口（`F-PROF-01` ~ `F-PROF-05`）
- 新增 `feature:profile` 模块
- 新增 `profile_nickname` 设置项（限长 24 字符）
- 照片地图页新增「需要照片位置权限」说明卡、右上角「↻ 重新扫描」按钮、空态「重新扫描」入口
- `media_index` 新增 `scanTrusted` 列，配套 `MIGRATION_5_6`
- `MediaScanner.canSkipExifRead()` 纯函数 + 5 条 JVM 单测
- `MigrationTest` 新增 v5 → v6 用例
- 文案：新增 `prof_nickname_default` / `prof_nickname_hint` / `prof_nickname_label` / `prof_edit_nickname` / `prof_stat_trips` / `prof_stat_distance` / `prof_stat_ascent` / `prof_stat_duration` / `prof_empty_stats`
- 文案：新增 `set_voice_test` / `set_voice_test_title` / `set_voice_test_sample_label` / `set_voice_test_style_label` / `set_voice_style_normal` / `set_voice_style_calm` / `set_voice_style_bright` / `set_voice_test_voice_label` / `set_voice_test_play` / `set_voice_test_playing` / `set_voice_test_engine_initializing` / `set_voice_test_engine_ready` / `set_voice_test_engine_unavailable` / `set_voice_test_err_not_ready` / `set_voice_test_err_language` / `set_voice_test_err_voice` / `set_voice_test_err_failed` / `tts_test_sample`（中英双语）
- 文案：新增 `set_voice_test_voice_item` / `set_voice_test_voice_item_network`（试听面板的音色条目文案，中英双语；原为 Kotlin 里硬编码的中文「需联网」）

### Changed
- **语音测试面板现在显示当前使用的引擎与每个风格的实际音调/语速值**，并注明「部分引擎会忽略音调与语速」；音色列表下补一句「音色数量取决于本机已装的语音引擎与语言包」—— 便于判断「风格没变化」是引擎不支持还是 App 的问题（DEV §9.3 D-52）
- **语音测试在引擎不可用时给出「可操作」的出路**：列出**本机已安装的语音引擎**、允许**改选引擎**（默认引擎坏了但别的能用时立刻能出声）、并提供**跳转系统「文字转语音输出」设置**的入口 —— 不再只丢一句「不可用」（`F-SET-07` 口径补强，DEV §9.3 D-51）
- **新增 release 出包门禁 `:app:verifyReleaseAssets`**：每次 `assembleRelease` 后自动校验 APK 内高德 SDK 的 `assets/` 是否齐全（条目总数 ≥ 170 + 8 个锚点条目），缺一条即**构建失败**并打印缺失清单 —— 杜绝「地图白屏包」流到用户手上（DEV §9.3 D-50）。CI 走同一条 `assembleRelease`，自动生效
- **首页底部操作区去掉「计划线路」按钮**，只保留「盲步」与「开始记录」（`F-MAP-09` / `F-PLAN-01`）
- **「我的」Tab 由设置页改为个人信息页**，设置页降为其子页，返回键回到个人信息页
- 照片地图的单点簇改为显示带数量（1）的气泡；视频播放角标移到缩略图条里
- 媒体扫描的跳过判定新增第二个条件：文件未变更**且**上次扫描的位置结论可信
- **首启引导页（P-01）不再索取媒体读取权限**，只列定位 / 通知 / 计步三项
- 权限提示弹窗按「只授了大致位置」与「完全没授」给不同入口：「去设置」/「去授权」
- 文案：删除 `blind_end_hint` 与 `plan_entry`；新增 `photo_map_empty_hint` / `photo_map_need_location` / `photo_map_need_location_hint` / `photo_map_grant_location` / `photo_map_rescan`；改写 `photo_map_empty`（中英双语）
- 文案：`set_group_about` → `set_group_other`（改名，键总数不变）；新增 `prof_nickname_counter`
- 移除 `WAKE_LOCK` 与 `VIBRATE` 权限声明
- **「关于」入口从设置页迁到「我的」页**，放在「设置」按钮下方，点击进关于页（`F-PROF-04`）；设置页末组改名为「其他」，只保留「恢复默认」
- 昵称输入框限长 24 字符并显示字数

### Tests
- `StepSourcePlan.decide()` 纯函数 + 6 条 JVM 单测（core:location）
- `normalizeNickname()` 纯函数 + 5 条 JVM 单测（core:datastore）
- `TtsStyle` / `TtsStylePreset` 纯函数 + 8 条 JVM 单测（core:common）

### Docs
- `docs/archive/README.md`（归档台账）：「未关闭遗留」更新 —— **第 4 条订正性质**（`TtsSpeaker` 链路不是「跨边界回归」，而是**从未绑定成功、从未出声**）；**第 2 条**标注 A-11 现在才具备验证条件；**新增第 7 条**（语音播报测试面板已定稿）与**第 8 条**（release 包丢高德 assets 的根因未收敛）
- `docs/PROTOTYPE-ALIGNMENT.md`：D8 补「面板经三轮真机反馈扩展后，原型依然不复刻该行」的说明
- `docs/PRD.md` → **v1.24**：`F-SET-07` 补强三条验收口径（音色唯一单选 / 风格差异可辨 / 播放提示随结束清除）；需求总数 **305 条不变**
- `docs/DEV-DESIGN.md` → **v1.20**：新增 §6.5.4「试听面板的三条真机反馈订正」；新增 **D-52**
- `docs/PRD.md` → **v1.23**：`F-SET-07` 的可见反馈口径补强为「可见**且可操作**」（列引擎 / 可改选 / 可跳转系统设置）；需求总数 **305 条不变**
- `docs/DEV-DESIGN.md` → **v1.19**：新增 §6.5.3「TTS 引擎的包可见性与可诊断性」；新增 **D-51**；修订 **D-47** 的引擎维度
- `docs/DEV-DESIGN.md` → **v1.18**：新增 §7.7.1「release 包丢高德 assets → 所有页面地图白屏」事故复盘、§6.5.2「`TextToSpeech` 构造期同步回调 `onInit` → NPE」事故复盘；新增 **D-48 / D-49 / D-50**
- `docs/PRD.md` → **v1.22**：新增 `F-SET-07`「语音播报测试」；§6.7 设置表「提醒」分组补测试入口；需求总数 304 → 305
- `docs/DEV-DESIGN.md` → **v1.17**：新增 §6.5.1「语音风格与音色」（音调 / 语速 / 音色 / 引擎四个维度的平台能力边界）、§2.2 补 5 个公开接口；新增 **D-47**
- `docs/PRD.md` → **v1.21**：新增 `F-MEDIA-26`；订正 `F-PROF-04`；§8.1 P-14 / P-21 入口；§6.4.6 / §6.10.2 验收标准补强；需求总数 303 → 304
- `docs/DEV-DESIGN.md` → **v1.15**：新增 §9.3 **D-42** ~ **D-45**；§2.1.2 状态契约；§4.6 「重建后保持选中」；§5.2 P-21 契约补 `onOpenAbout`
- `docs/PROTOTYPE-ALIGNMENT.md`：P-14 / P-21 行更新，D7 补「关于」入口迁移与昵称编辑弹窗
- `docs/PRD.md` → **v1.20**：新增 `F-PROF` 个人信息域与 `F-MAP-09` / `F-MEDIA-16` / `F-MEDIA-17`；订正 `F-MEDIA-08` / `F-MEDIA-11` / `F-MEDIA-14` / `F-MEDIA-15` / `F-PLAN-01`；新增 P-21；需求总数 295 → 303
- `docs/DEV-DESIGN.md` → **v1.14**：新增 §2.1.2 `:feature:profile`、§5.2 P-21 契约、§4.6 聚合上限与「地图不加载照片」规格、§3.1.1 扫描落库纪律；新增 **D-40** 与 **D-41**
- `docs/PROTOTYPE-ALIGNMENT.md`：P-02 / P-12 / P-14 行更新，新增 P-21 行与 D7
- `docs/archive/盲步功能设计.md`：§6.2 / §7.2 / §15.2 同步长按提示行的删除
- `docs/archive/README.md`：未归档表的 PRD / DEV-DESIGN 版本号同步
- `prototype/app.js`：新增 P-21 个人信息页，「我的」Tab 指向 P-21；首页底部按钮同步；P-19「结束本次」按钮去掉长按提示行；P-01 去掉媒体权限行（zh/en 的 `p01_media` 一并删除）
- `prototype/app.js`：「我的」页加「关于」入口进 P-15；设置页删「关于」组；P-21 补昵称编辑弹窗（限长 24 + 字数计数）

> ✅ **2026-11-11 真机复测通过**：关闭大图后缩略图条保留；大图左右滑动能切图；「我的」→「关于」→ 返回的路径正常且设置页不再有「关于」；昵称保存后立即显示、重进仍在；7000 张照片进照片地图页稳定（再次进入亦稳定）。
> ⛔ 仍待真机复测：气泡数上限生效时照片是否一张不少（未逐张点数核对）；「我的」→ 设置 → 返回的路径；授权「精确位置」后带 GPS 的照片能否上图、`setRequireOriginal` 是否正常返回原图、Room v5 → v6 升级路径；拒绝计步权限后开始记录是否正常（步数走加速度计估算）、只授「大致位置」时是否给出改精确位置的引导。

## [v0.6.1] - 2026-11-10

### Changed
- **盲步行走页底图默认关闭**（`blind_show_map` 默认 true → **false**），可在设置 → 盲步 →「行走时显示底图（会暴露位置）」显式打开
- 无底图时新增说明行「盲行模式 · 只显示方向和距离」
- **「结束本次」点击即生效**：点击弹「保存 / 丢弃」确认框（F-REC-07），长按 1.5 秒跳过确认直接结束
- 「结束本次」按钮内新增长按提示「长按 1.5 秒直接结束」

### Fixed
- 结束按钮点击与长按共用同一套手势判定，长按抬手不再重复触发点击
- 长按提示文案在轻点时不再闪烁

### Docs
- `docs/archive/盲步功能设计.md`：§6.2 / §6.4 / §7.2 / §15.2 同步本次变更

## [v0.6.0] - 2026-11-10

### Added
- **盲步入口**：首页地图底部操作区新增「盲步」按钮，选择距离档位（短途 500–1200 m / 中途 1200–3000 m / 长途 3000–6000 m）与运动方式（步行 / 骑行）
- **盲步目标生成**：圆环采样 + 高德步行路径规划可达性校验（路径/直线 ≤ 1.8），重试 ≤ 10 次，POI 类目词兜底
- **P-19 盲步行走页**：96dp 方向箭头、48sp 剩余距离、已走距离与时长、底图只画已走轨迹；暂停/继续、语音开关
- **P-20 盲步揭晓面板**：地点名（POI 名 → 逆地理 → 「未知地点」）、坐标、目标缩略图、本次统计、「再走一个 / 结束并保存 / 存为计划线路」
- **罗盘支持**：`TYPE_ROTATION_VECTOR` 取设备朝向，三级降级（相对箭头 → 绝对方位角 + 文字方向 → 只显示距离）
- **语音播报**：剩余 200 m / 50 m、到达、方向提示（30 s 节流 + 45° 阈值），可独立开关
- **盲步记录类型**：`trip.walkType` 区分普通与盲步记录，历史列表新增「盲步」角标与筛选芯片
- **盲步设置项**：默认距离档、默认运动方式、语音开关、行走页是否显示底图
- **导出导入**：JSON 新增 `blindWalk` 段与 `walkType` 字段，备份 ZIP 同步包含
- **崩溃恢复**：记录中杀进程后恢复，目标点不变、播报节点不重复播报

### Changed
- `TtsSpeaker` 由 `feature/recording` 上移至 `core/common`
- `GeoMath` 新增 `bearingDeg` / `destinationPoint` / `normalizeBearingDeg`
- `RouteSearchClient` 新增 `walkRoute`
- 前台服务通知区分盲步标题，只显示已走距离
- `pendingServiceStart` 上移到 Activity 根组合

### Database
- Room v3 → **v5**：`MIGRATION_3_4` 新增 `trip.walkType` 与 `blind_walk` 表及索引；`MIGRATION_4_5` 新增 `blindContextJson` / `blindSpokenMarksJson` 两列

### Tests
- 新增 41 个 JVM 单测（`GeoMathBearingTest` 11 / `BlindTargetResolverTest` 19 / `BlindVoiceEngineTest` 7 / `BlindWalkJsonRoundTripTest` 4）
- 新增仪器化测试：`MigrationTest` 3 例 + `TripDaoFilterTest` 3 例

### Docs
- 新增 `docs/archive/盲步功能设计.md`（v2.0）

## [v0.5.3] - 2026-09-22

### Added
- **新建计划向导**：五步向导可任意往返；智能规划与手动规划双模式；返程四方式；手动途经点上限 50
- **P-15 关于页**：品牌头 / 运行时版本 / 描述 / 仓库与 Issue 入口
- **P-02 首页**：定位蓝点常显、定位按钮居中（8s 超时）、图层菜单（标准/卫星/夜间/导航）、开始记录弹窗列出计划并按定位推荐最近一条
- **计划详情编辑页**：拖动起终点、重新规划去程/返程/原路返回、添加途经点，保存重评爬升并同事务替换 legs
- **计划列表**：条目美化 + 独立改名按钮，条目点击进详情编辑

### Changed
- P-11 记录详情改 5-Tab，地图固定 170dp，操作栏常驻
- P-10 记录列表：四列汇总卡、行程行缩略图、空态
- P-14 设置：分组卡重构；新建计划入口改指向向导
- `RouteSearchClient` 过滤 steps/polyline 为空的「假成功」路径

### Fixed
- 向导渲染竞态：折线与 marker 互相清除
- 地图点选回显：无名称点显示坐标
- 记录页轨迹渲染连带清掉计划蓝线
- 计划详情页同款 clear 竞态与拖动起终点后相机跳走
- 三处 `runCatching` 吞掉协程取消

### Docs
- 新增 `docs/archive/新建计划-交互设计.md`

## [v0.5.2] - 2026-09-21

### Added
- **底部 Tab 导航**：地图 / 计划 / 记录 / 我的 四主 Tab，主 Tab 页常驻、子页隐藏，系统返回在非地图 Tab 先回地图 Tab
- **P-01 权限引导页**：首次同意隐私后展示一次，逐项说明用途，支持单项授权与一键授权（定位仍由开始记录流程兜底，F-REC-53 不变）
- **P-15 关于页**
- **P-04 候选卡方案名**：A·最优 / B·最短 / C·缓坡
- **P-02 图层菜单**：标准 / 卫星 / 夜间 / 导航

### Changed
- 主题对齐 PRD 8.4 与 `prototype/styles.css` 色板
- **P-02 首页**：搜索条、照片地图入口、底部「计划线路 / 开始记录」双按钮
- **P-03~P-06 计划流**：起终点互换、候选卡、手动打点、保存对话框
- **P-07 计划列表**：整页重写
- **P-08 / P-09 记录页**：胶囊、大数字统计卡、四键控制条、保存确认 2×2 汇总
- **P-10 记录列表**：四列汇总卡 + 行程行缩略图
- **P-11 记录详情**：地图固定 170dp + 五 Tab
- **P-14 设置**：按原型分组卡重构

### Docs
- 新增 `docs/PROTOTYPE-ALIGNMENT.md`：18 页对标状态与 D1~D4 形态偏离裁定

## [v0.5.1] - 2026-09-21

> 第二轮深度审查修复落地：LOW 18 项 + 三处门禁加固（i18n 键对齐、CI Release 说明、备份完整性校验）。

### Fixed — 《docs/archive/GoHiking-代码审查报告-2026-09-21.html》（第二轮深度审查）

**阻断级（CRITICAL）**
- N-01 冷启动后点「开始记录」必崩（隐私同意状态未持久化回灌）
- N-02 行程详情页分段表嵌套滚动容器，有真实数据的行程打开即崩

**高危（HIGH）**
- N-03 崩溃恢复后无气压计设备海拔永久为空
- N-04 距离统计被 GPS 跳变点污染
- N-05 计步预热阈值写死，轻步态下步数恒为 0
- N-06 主源定位不可用时切备源的通路未接通
- N-07 单位/配速设置切换后历史列表不刷新
- N-08 / N-09 高德路径规划与搜索吞掉协程取消
- N-10 照片地图 marker 永不渲染
- N-11 targetSdk 35 强制 edge-to-edge，7 个页面补安全区内边距
- N-12 设置页持有 Activity 回调，导致泄漏与语言切换失效
- N-14 CI 产出的 release APK 高德 Key 为空
- N-15 `gradle-wrapper.properties` 提交了开发者本机路径
- N-16 高德搜索 SDK 合规接口未调用
- N-17 `RecordingSession` 可变状态无同步
- N-18 单次距离跳变引发提醒风暴
- N-19 5 处 MapView 生命周期补 `pause → destroy` 配对
- N-27 / N-45 / N-46 高德客户端改持 `applicationContext`、补输入提示校验、`core:map` 补日志
- N-28 `ACTIVITY_RECOGNITION` 已声明却从未动态申请
- N-29 首页返回键改为 2 秒内连按两次退出
- N-31 `TtsSpeaker` 音频焦点泄漏
- N-33 详情页行程不存在时永久停在「加载中…」
- N-38 `AltitudeFuser.current()` 每个定位点被调用两次
- N-41 watchdog 协程无异常兜底

**中危（MEDIUM）**
- N-20 ZIP 解压不再整体读入内存
- N-21 导入无坐标标记不再写成 `(0,0)`
- N-22 导入重算距离改为跨段累加
- N-23 媒体权限判定三套口径归一
- N-23 媒体扫描逐表独立容错，查询失败时跳过删除同步
- N-24 Android 14「部分照片访问」判成拒绝，导致授权死循环
- N-25 ViewModel 协程补异常兜底
- N-26 「屏幕常亮」死设置改为跟随设置即时生效
- N-30 崩溃恢复补回标记
- N-32 `START_STICKY` 重启后服务自动恢复继续采集
- N-34 `trip` 表加索引（Room 迁移到 v3）
- N-35 新增 Room 迁移校验脚本（Python + sqlite3，无需 Android SDK），接入 CI 与提交前门禁
- N-36 `PolylineJson` 改用 kotlinx.serialization，解码逐元素容错且不再抛异常
- N-37 折线编解码收敛为单一实现
- N-39 高程批量查询分块（规避 Android ≤ 11 的变量上限）
- N-40 高程部分可用时按已知段累计并标注 partial
- N-42 无 `DATE_TAKEN` 的照片可关联到行程
- N-44 导入校验记录状态，非 FINISHED 记录不再显示「导入成功」
- N-47 折线抽稀加扫描预算上界，补最坏用例
- N-52 移除零使用、零申请的 `ACCESS_BACKGROUND_LOCATION`
- N-53 `versionCode` 由恒为 1 改为 3
- N-54 清理 `gradle.properties` 重复定义
- N-55 记录通知距离跟随「距离单位」设置
- N-56 行程详情页删除后再次打开秒退
- N-57 照片地图扫描异常时 `scanning` 永久为 true
- N-58 计划页搜索框清空后 `searching` 不复位

**低危（LOW）**
- L-02 定位客户端在 `stop()` 时释放
- L-04 崩溃恢复后暂停时长口径统一
- L-05 `start()` 先置位 Active 再启动采集
- L-06 导入缺名线路改用中性哨兵值，由 UI 本地化
- L-07 单条导入不再吞掉协程取消
- L-08 非数据目录的 JSON 不再进入导入失败列表
- L-09 完整性校验覆盖 `settings.json` / `README.txt`，缺失时显式报 `CHECKSUM_UNVERIFIED`
- L-10 导出结果 manifest 与包内 manifest 一致
- L-11 `TripJson.legs` 实际导出
- L-12 恢复默认保留 `app_language` 与 `privacy_agreed`
- L-13 导出完成对话框标题修正
- L-14 搜索无结果与删除弹窗标题文案修正
- L-15 无障碍：返回按钮补描述，停止按钮补等效无障碍动作
- L-16 历史列表补 item key
- L-19 硬编码占位符改走资源
- L-21 `checkStringKeys` 门禁剥离注释并检测重名键
- L-22 `FormattersTest` 补英制与配速显示偏好用例
- L-24 CI Release 说明不再包含 `[Unreleased]` 段
- L-25 校验脚本硬编码路径改为自动定位

### Changed
- `RouteMetrics` 新增 `elevationPartial`（默认 false）
- `MarkerDao` 新增 `upsert` / `upsertAll`
- Room 数据库版本 2 → 3（`MIGRATION_2_3`：trip 表三个索引）
- 通知文案 `rec_notif_distance` 改为单位占位符
- `MediaDao.inTimeRange` 时间口径改为 `COALESCE(dateTakenMs, dateModifiedMs)`
- `PolylineJson` 的 `decode` 入参改为可空且不再抛异常
- `IoCodecs` 折线编解码改为委托 `PolylineJson`
- `TripDetailViewModel.deleted` 改为一次性事件流
- `PolylineSimplifier.simplify` 引入扫描预算上界
- `BackupBuilder.Result.manifest` 与包内 manifest 为同一实例
- `BackupReader` 校验和核验范围扩大到 `settings.json` / `README.txt`
- `resetToDefault()` 保留 `app_language` 与 `privacy_agreed`
- 导入缺名线路的落库值改为中性哨兵 `UNNAMED_ROUTE_PLACEHOLDER`
- `AmapLocationSource.stop()` 释放定位客户端
- `Formatters.formatTime` 改为 `@Composable` 并走资源

### Added
- 字符串 `io_done_title` / `history_no_result` / `history_delete_title` / `plan_unnamed_route` / `imp_warn_checksum_unverified` / `hist_detail_not_found` / `hist_detail_back`（中英双语）
- `UNNAMED_ROUTE_PLACEHOLDER`（core:database 跨模块哨兵值）
- `ImportWarningCode.CHECKSUM_UNVERIFIED`
- README「已知限制：16 KB 页对齐设备」小节
- `tools/db-verify/verify_room_migrations.py`
- CI 新增 `room-migrations` job；`CONTRIBUTING.md` 补「改 Room 必须跑迁移校验」

### Tests
- `RouteEvaluatorTest` 断言改为「按已知段累计并标注 partial」
- `TripJsonRoundTripTest` 断言改为「跨段累加」
- `PolylineSimplifierTest` 新增「最坏输入仍在预算内」与「预算不改变正常轨迹输出」
- `MediaTripMatcherTest` 新增「无 dateTaken 且在窗口外仍应拒绝」
- 新增 `PolylineJsonTest`（core:common）
- 新增 `PolylineInteropTest`（core:data）
- `BackupSecurityTest` 新增 3 条
- `FormattersTest` 新增 4 条英制与配速用例，并补 `resetToMetric()` 防单例污染
- `checkStringKeys` 门禁负向验证

## [v0.5.0] - 2026-09-21

### Added
- 导入体积超限确认（F-IO-64，DEV §9.3 D-27）：> 500 MB 时预览页先提示体积与预估耗时，确认按钮改为「仍要导入」
- 高程缓存精确回配（文档审阅 D3）：消除笛卡尔积造成的跨点错配，补 4 条单测（D-28）
- `AltitudeFuser` 接口化 + 测试替身（文档审阅 H-3 / D10）（D-29）

### Changed
- 计划线路爬升标注「估算」（F-PLAN-46）：P-04 / P-06 / P-07 三处补 `(估算)` / `(est.)`
- `avgPaceSecPerKm` 明确为派生字段（文档审阅 X7）（D-30）

### Fixed
- 《docs/archive/GoHiking-代码审查报告-2026-09-20.html》修复落地：保存失败白屏、崩溃恢复未接线、定位 SDK 隐私合规 Gate、系统返回键分发（C-01~C-04）
- 导入冲突 ASK 决策真正生效、单位/体重死设置、定位降级可恢复、计步监听配对注销（H-01~H-04）
- 高程不可用时写 `null` 不写 0、core 层硬编码中文改「原因码 + 参数」、坐标转换系数修正（H-06 / H-09 / H-10）

## [v0.4.0] - 2026-09-20

### Added
- 计划线路方向箭头（F-PLAN-37）：候选/选定/返程/手动线沿线 chevron 箭头，记录页关联蓝线同步（D-23）
- 记录中关联计划线路（F-PLAN-44）：蓝线与红线同屏对比，可更换/取消关联；关联后未命名记录采用计划名（F-REC-08）
- 提醒触发引擎（F-ALERT-01~26）：距离/海拔打点与上下山判定，三基线随 `recording_state` 持久化
- TTS 语音播报（F-ALERT-40~44）：跟随系统语言、音频焦点让行、未就绪静默；记录页提醒开关指示（F-ALERT-04）
- 设置页 + DataStore 设置存储（F-SET-01~06）：6 分组 27 键即时读写，阈值范围与步进校验（F-ALERT-12、F-SET-05）、无气压计海拔间隔下限 30 m 提示（F-REC-63）、语言切换重启生效（F-I18N-11）、恢复默认（F-SET-03）
- 导出/导入引擎 + 设置页数据操作入口（PRD 7.2~7.5）：批量导出 JSON、全量 ZIP 备份（manifest + SHA-256 校验和 + settings.json）、GPX 1.1 恒 WGS-84 导出（F-IO-04/14/15）；导入支持预览、四种冲突策略、逐条事务、结果报告（F-IO-20~31/40~44）；ZIP Slip / Zip Bomb / 流式解压三道安全防线（F-IO-60~63）；settings.json 默认不导入（F-IO-36/37）
- 计划线路单文件导出（F-PLAN-43）：单条线路导出为 JSON
- 详情页图表与分段表（F-HIS-23~25）：海拔曲线 + 每公里配速柱状图 + 公里/爬升分段表
- 详情页照片条（F-HIS-28 / F-MEDIA-40~43）：媒体库扫描缓存（MediaStore + EXIF GPS，WGS-84 → GCJ-02），增量比对 + 删除同步
- 照片地图页（P-12，F-MEDIA-10~15/20~23/25/30~34）：网格聚类气泡、缩略图条、全屏查看器、媒体权限进页按需申请
- 详情页单条记录导出按钮（F-IO-01 / F-HIS-30）
- CI：打 `v*` tag 自动构建 release APK 并创建 GitHub Release，说明取自本文件对应小节；含 test / lint 阻塞门禁

### Changed
- 日期格式化统一迁移到 `java.time.format.DateTimeFormatter`
- 图表库由 Vico 3.3.1 降为 2.1.4

## [v0.3.0] - 2026-09-20

- 选点与搜索（P-03）：地图点选 / 输入联想 / 底图 POI / 当前位置为起点（F-PLAN-01~09）
- 自动推荐 3 条步行线路（P-04）：候选折线三色渲染、点击高亮、选定落库（F-PLAN-10~16）
- 爬升与难度估算：高程三级降级，50m 重采样 + 10m 爬升阈值 + 难度评级（D-18）
- 计划确认态：去程/返程两段、全程汇总、两段同事务落库（F-PLAN-30/34/35/36/38/40）
- 手动打点兜底（P-05）：途经点、直线虚线/路径吸附、撤销/拖动/删除、上限 50（F-PLAN-20~29）
- 计划列表管理（P-06）：列表展示、重命名、删除（F-PLAN-41/42）
- 高德 SDK 切换官方三合一包 `3dmap-location-search`（D-17）

## [v0.2.0] - 2026-09-20 — M1 记录与历史（已完成）

- 记录页：开始/暂停/继续/结束、实时折线与配速、前后台服务
- 统计：距离/时长/配速/爬升（气压计可选，五级降级）/卡路里 MET 估算
- 历史列表与详情（P-10）：Room 持久化、按 segment 抽稀渲染
- 数据层：`recording_state` 每 10 秒持久化（D-01）、`track_point.distanceM`（D-03）

## [v0.1.0] - 2026-09-19 — M0 工程骨架（已完成）

- 18 模块工程（10 core + 7 feature + app）、Hilt / KSP / Room 基线
- 高德地图接入：隐私合规门、地图语言切换、POI 与空白点选回调
- 构建基线锁定：AGP 8.7.3 + Gradle 8.9 + JDK 17 + Kotlin 2.1.0（DEV §7.1.1）
- 单元测试基线（core:common / core:location / core:data）
