# 更新日志（CHANGELOG）

所有对外可感知的变更记录在此。格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，
版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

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

## [Unreleased]

> 本节用于记录尚未定版的变更。任何改动先写在这里，发布时改为版本号 + 日期。

## [v0.6.2] - 2026-11-10

> **本版两批真机反馈修复**：
> ① **盲步揭晓面板补齐统计项** —— 文档归档时登记的未闭环遗留之一
> （`docs/archive/盲步功能设计.md` §15.2 差异 13、`docs/archive/README.md` 归档遗留表第 1 条）：
> 揭晓面板只显示距离与用时，设计稿 §6.3 线框与 `F-BLIND-11` 要求的**爬升**与**均配速**
> 没有渲染。统计口径与记录页（P-08）同源同口径。
> ② **照片地图读不到照片经纬度** —— 用户手机里每张照片都有 GPS，扫完全部照片后却提示
> 「未找到带位置信息的照片或视频」。根因是权限从未真正申请等 4 处叠加，**与用户的照片无关**。

### Fixed
- **盲步揭晓面板补上「累计爬升」与「平均配速」**（`F-BLIND-11` 闭环）：
  统计区由 1×2 扩为 **2×2** —— 距离 / 运动时长 / 累计爬升 / 平均配速；
  距离 < 50 m 时配速按既有口径显示「--」
- **平均配速口径收敛为唯一实现**：新增 `TripStatsCalculator.avgPaceSecPerKm(distanceM, movingSec)`。
  记录落库、本地重算、分段统计、盲步揭晓面板此前各写一份同式公式，现统一走这一处
- 盲步揭晓面板的爬升直接取 `SessionState.Active.ascentM` —— 它与落库 `trip.totalAscentM`
  是**同一个** `statAccumulator` 累加器，杜绝「面板数值与最终保存的记录不一致」
- **照片地图读不到照片经纬度**（首页右上角照片地图入口）：真机扫完全部照片后提示
  「未找到带位置信息的照片或视频」——**这是错的**，手机里拍照的图片都有经纬度。
  根因是 4 处叠加，不是用户的照片有问题：
  1. **`ACCESS_MEDIA_LOCATION` 从未真正申请过** —— 该权限只写在 `AndroidManifest.xml` 里，
     运行期从未请求。Android 10+ 分区存储下，未授权时系统**直接隐藏**照片位置
     （`MediaStore` 的经纬度列取不到、EXIF 的 GPS 标签被抹掉），扫出来自然是「没有位置」；
  2. **读 EXIF 未调 `MediaStore.setRequireOriginal(uri)`** —— 即使授权，Android 11+ 也可能
     返回被抹掉位置的脱敏副本；
  3. **增量扫描把「无位置」缓存永久冻结** —— 跳过条件只看 `dateModifiedMs`，
     首扫的错误结论会被后续扫描一直沿用，且没有任何重建索引的入口；
  4. **空态文案甩锅用户** —— 把「我们没拿到权限」说成「你的照片没有位置」，且不给任何补救路径。

  本次修复：新增独立的照片位置权限申请通道（`ACCESS_MEDIA_LOCATION` 与媒体读取权限分开申请，
  进入页面时若媒体已授权但精确位置未授权则自动申请一次）；EXIF 读取改走
  `MediaStore.setRequireOriginal`（无权限时降级并记日志）；新增 `media_index.scanTrusted` 列
  （Room v5 → v6 + `MIGRATION_5_6`）标记「本次扫描是否真的拿到了位置」，
  **旧行一律视为不可信 → 升级后首扫自动全量重读**，顺手完成历史缓存的一次性自愈；
  空态与权限态分开表述，并提供「授权 / 重新扫描」入口。
- **盲步行走页「结束本次」按钮内常驻的小字「长按 1.5 秒直接结束」已去掉**：
  该行让并排的「结束本次 / 再走一个」两个按钮底边不齐。长按仍是快捷结束路径，
  点击照常有效且是默认路径，按钮内不再常驻文字说明。原型 `prototype/app.js` 同步删除。

### Added
- 照片地图页右上角新增「↻ 重新扫描」按钮；新增「需要照片位置权限」说明卡
  （「授权照片位置」+「重新扫描」两个按钮），空态同样给「重新扫描」入口
- 照片地图空态文案区分为「媒体本身没有位置」与「没拿到位置权限」两种，不再笼统甩锅

> ⚠ **本版真机复测待做**：授权「精确位置」后带 GPS 的照片能否上地图；`MediaStore.setRequireOriginal`
> 是否正常返回未脱敏原图；Room v5 → v6 迁移在真机升级路径上是否无异常
> （`MigrationTest` 属仪器化测试，本机无设备，JVM 门禁跑不到）。

### Changed
- `core/resources` 文案：删除 `blind_end_hint`；新增 `photo_map_empty_hint` /
  `photo_map_need_location` / `photo_map_need_location_hint` / `photo_map_grant_location` /
  `photo_map_rescan`；改写 `photo_map_empty`（中英同步，446 键对齐）

### Docs
- `docs/DEV-DESIGN.md` → **v1.11**：§4.12 补唯一实现落点、§5.2.1 补 P-19/P-20 契约与统计区、
  §9.3 新增 **D-37**
- `docs/PROTOTYPE-ALIGNMENT.md`：P-20 行补统计区说明，D6 条目去掉「尚未渲染爬升与均配速」的待补说明
- `docs/archive/盲步功能设计.md`：§15.2 差异 13 标记为已闭环，§12.5 补 v0.6.2 段
- `docs/archive/README.md`：归档遗留表第 1 条由 ⛔ 改为 ✅ 已闭环
- **PRD 不动** —— `F-BLIND-11` 的需求正文本就是对的，本次只是让实现追上需求
- `docs/PRD.md` → **v1.18**：订正 `F-MEDIA-04`（精确位置须单独申请）、
  `F-MEDIA-05`（未授权是**根本没有位置**，不是「模糊位置 ~1km」——原表述写错）、`F-MEDIA-09`
  （不可信的行必须重读），§7 权限表同步降级描述；需求条数 295 不变
  （属「已实现但写错的事实」订正，非新增需求）
- `docs/DEV-DESIGN.md` → **v1.12**：§3.1 版本 6、§3.1.2 补 `MIGRATION_5_6` 与迁移自测、
  §3.1.1/§3.2 补 `scanTrusted` 列与 DAO 投影、§9.3 新增 **D-38**
- `docs/PROTOTYPE-ALIGNMENT.md`：P-12 行补权限前置态与重扫入口，D1 补权限偏离说明，
  D5 补「长按提示行已删除」
- `docs/archive/盲步功能设计.md`：§6.2 / §7.2 / §15.2 同步长按提示行的删除
- `prototype/app.js`：P-19「结束本次」按钮去掉长按提示行，与 App 保持一致

## [v0.6.1] - 2026-11-10

> **盲步真机实测修复**。v0.6.0 的盲步功能在真机上试玩后暴露两个体验级问题，
> 本版按真机反馈修订玩法内核与交互。

### Changed
- **盲步行走页底图默认关闭**（`blind_show_map` 默认 true → **false**）：
  底图会同时暴露「当前位置」与「已走轨迹」，叠加地图上的道路名即可推断所在街区，
  「不知道目的地」当场失效 —— 显示底图就不算盲步。现在默认只呈现
  方向箭头 + 剩余距离 + 已走距离三项；想要底图的用户可在
  设置 → 盲步 →「行走时显示底图（会暴露位置）」显式打开
- **无底图时新增说明行**「盲行模式 · 只显示方向和距离」，避免「看不到地图」被误读为功能缺失
- **「结束本次」点击即生效**：点击弹「保存 / 丢弃」确认框（与记录页 F-REC-07 同款），
  长按 1.5 秒改为跳过确认直接结束；两种触发方式共存
- **「结束本次」按钮内常驻长按提示**「长按 1.5 秒直接结束」——
  v0.6.0 只认长按、点击无任何反应且无提示，真机试用时被判定为「按钮坏了」

### Fixed
- 结束按钮点击与长按共用同一套手势判定：长按抬手**不再**重复触发点击（结束流程只跑一遍）
- 长按提示文案在轻点时不再闪烁（按满 300 ms 才切换为「继续按住…」）

### Docs
- `docs/archive/盲步功能设计.md`：§6.2 底图与结束交互、§6.4「不剧透」硬规则增补「默认不显示底图」、
  §7.2 字符串清单增补 3 条、§15.2 登记本次两条实现差异及其原因

## [v0.6.0] - 2026-11-10

> **盲步**功能批次：GoHiking 的特色玩法 —— 随机生成一个未知但可达的目的地，
> 只显示方向箭头与剩余距离，到达后揭晓。设计文档 `docs/archive/盲步功能设计.md`（v2.0）。

### Added
- **盲步入口**：首页地图底部操作区新增「盲步」按钮（与「开始记录」并列），点击弹出入口
  对话框选择距离档位（短途 500–1200 m / 中途 1200–3000 m / 长途 3000–6000 m）与
  运动方式（步行 / 骑行），选完直接进入行走页
- **盲步目标生成**：圆环采样 + **高德步行路径规划可达性校验**（路径/直线 ≤ 1.8），
  失败重试 ≤ 10 次 → POI 类目词兜底 → 均不可用时给出可读原因
- **P-19 盲步行走页**：96dp 方向箭头（旋转罗盘相对角）、48sp 剩余距离（单位随设置）、
  已走距离与时长、底图只画已走轨迹；暂停/继续、语音开关、长按 1.5 秒结束
- **P-20 盲步揭晓面板**：地点名（POI 名 → 逆地理 → 「未知地点」三级兜底）、坐标、
  目标位置缩略图（目标标记 + 实际足迹）、本次统计、「再走一个 / 结束并保存 / 存为计划线路」
- **罗盘支持**：`TYPE_ROTATION_VECTOR` 旋转向量 → 设备朝向；屏幕旋转重映射 + 角度环绕
  插值；三级降级链（相对箭头 → 绝对方位角 + 文字方向 → 只显示距离）
- **语音播报**：剩余 200 m / 50 m 节点、到达、方向提示（30 s 节流 + 45° 阈值），
  可独立开关，引擎不可用时静默降级
- **盲步记录类型**：`trip.walkType` 区分普通记录与盲步记录；历史列表新增「盲步」角标与
  「全部 / 盲步」筛选芯片（列表与汇总统计同源同口径）
- **盲步设置项**：默认距离档、默认运动方式、语音开关、行走页是否显示底图
- **导出导入**：JSON 新增 `blindWalk` 段与 `walkType` 字段（坐标随 `crs` 一起转换，
  往返一致）；备份 ZIP 同步包含
- **崩溃恢复**：记录中杀进程后恢复，**目标点不变**、200 m / 50 m 播报节点**不重复播报**

### Changed
- `TtsSpeaker` 由 `feature/recording` 上移至 `core/common`（`:feature:*` 之间零依赖）
- `GeoMath` 新增 `bearingDeg` / `destinationPoint` / `normalizeBearingDeg`
- `RouteSearchClient` 新增 `walkRoute`（单条路径封装，供可达性校验使用）
- 前台服务通知标题区分盲步（「盲步进行中」），**只显示已走距离**，不显示剩余距离与目标
- `pendingServiceStart` 从首页地图上移到 Activity 根组合，避免页面离开组合后
  前台服务启动 effect 被提前销毁

### Database
- Room v3 → **v5**（两次独立迁移，禁止 `fallbackToDestructiveMigration`）：
  - `MIGRATION_3_4`：`trip.walkType` 列 + `blind_walk` 表 + `(walkType, startTime)` 索引
  - `MIGRATION_4_5`：`recording_state` 增 `blindContextJson` / `blindSpokenMarksJson` 两列

### Tests
- 新增 41 个 JVM 单测（`GeoMathBearingTest` 11 / `BlindTargetResolverTest` 19 /
  `BlindVoiceEngineTest` 7 / `BlindWalkJsonRoundTripTest` 4）
- 新增仪器化迁移测试（`core/database/src/androidTest`）：`MigrationTest` 3 例 +
  `TripDaoFilterTest` 3 例

### Docs
- 新增 `docs/archive/盲步功能设计.md`（v2.0，15 章）：产品定位、算法规格、数据模型与迁移、
  页面契约、测试计划、接入清单、实现差异登记

## [v0.5.3] - 2026-09-22

> 计划功能批次：新建计划向导 + 计划详情编辑 + 首页定位蓝点与计划选择弹窗，
> 外加两处渲染层修复。关联文档 `docs/archive/新建计划-交互设计.md`（交互规范 v0.2）。

### Added
- **新建计划向导**：五步（起点/终点/去程/返程/保存）步骤条可任意往返；草稿态不落库，
  步骤⑤统一保存；起终点变更触发失效联动（旧线半透明 + 提示，原路返程自动跟随反向）；
  智能规划（多备选候选 chips 可切换 / 有途经点时串行多段）与手动规划（吸附逐段失败回退
  直线 / 直线连接，点地图加途经点上限 50、可拖动/点删/撤销/清空）双模式；返程四方式
  （原路返回/智能/手动/单程跳过）；【完成】完整性校验；手动途经点落 `planned_waypoint` 表
- **P-15 关于页**：品牌头 / 运行时版本 / 描述 / 仓库与 Issue 入口
- **P-02 首页**：定位蓝点常显（`MyLocationStyle` 高德 App 同款样式，定位源桥接全局
  LocationProvider 避免双定位链）；定位按钮居中（8s 超时）；图层菜单（标准/卫星/夜间/导航）；
  开始记录弹窗列出计划并按定位推荐最近一条，可不关联计划随意命名记录
- **计划详情编辑页**：地图显示去返程折线，拖动起终点、重新规划去程/返程/原路返回、
  添加途经点，保存重评爬升并同事务替换 legs（`PlannedRouteDao.replaceLegsAndSave`）
- **计划列表**：条目美化（缩略图底框 / kv 图标化）+ 独立改名按钮；条目点击进详情编辑

### Changed
- P-11 记录详情改 5-Tab（概览/图表/分段/标记/照片），地图固定 170dp，操作栏常驻
- P-10 记录列表：四列汇总卡、行程行缩略图、空态「开始记录」
- P-14 设置：按原型分组卡重构；路由入口（新建计划）改指向向导
- `RouteSearchClient`：过滤 steps/polyline 为空的「假成功」路径（过短/不可步行起终点），
  转显式规划失败提示

### Fixed
- 向导渲染竞态：折线与 marker 分属两个 LaunchedEffect 且 `aMap.clear()` 互相清除 →
  合并为单一渲染 effect + 自持 overlay 引用；交互监听独立注册经 `rememberUpdatedState` 读最新状态
- 地图点选回显：无名称点显示坐标而非恒显「未设置」
- 记录页轨迹 effect 的 `aMap.clear()` 连带清掉 F-PLAN-44 计划蓝线 → 改自持轨迹引用
- 计划详情页同款 clear 竞态 + 拖动起终点后相机跳走 → 相机仅随路线内容变化 fit
- 向导/首页三处 `runCatching` 包挂起定位调用吞 `CancellationException`（N-08 同类）→ 显式传播

### Docs
- 新增 `docs/archive/新建计划-交互设计.md`（v0.2 完善版）与原稿入库
## [v0.5.2] - 2026-09-21

> UI 原型对标批次：按 `prototype/` 交互原型（P-01 ~ P-18）完成 18 页页面级对齐与底部
> Tab 导航，两批提交（`ecffc6a` + `8adc865`）。打 `v0.5.2` tag 推送后，CI 自动提取本节
> 生成 GitHub Release 说明。

### Added
- **底部 Tab 导航**：地图 / 计划 / 记录 / 我的 四主 Tab（原型 tabbar），主 Tab 页（P-02/07/10/14）常驻、子页隐藏；系统返回在非地图 Tab 先回地图 Tab
- **P-01 权限引导页**：首次同意隐私后展示一次，逐项说明用途，单项/一键授权；定位仍由开始记录流程兜底（F-REC-53 不变）
- **P-15 关于页**：品牌头 / 运行时版本 / 描述 / 仓库与 Issue 入口（可点击）/ Apache-2.0
- **P-04 候选卡方案名**：方案 A·最优 / B·最短 / C·缓坡 / 备选（DEV §4.8 语义；爬升为异步补齐字段，补齐后自动刷新）
- **P-02 图层菜单**：标准 / 卫星 / 夜间 / 导航四种底图；定位按钮复用全局 LocationProvider（8s 超时取首个 fix 居中，防抖 + 失败提示）

### Changed
- **主题**：Material 色板整体对齐 PRD 8.4 与 `prototype/styles.css`（主色 #2F80ED、中性/标签色全套、12dp 圆角，深色 scheme 推导），全部页面自动继承
- **P-02 首页**：搜索条（→选点）、照片地图入口、底部「计划线路 / 开始记录」双按钮；M0 地图验证壳退役，点击冲突回归观测保留为提示 chip
- **P-03~P-06 计划流**：appbar（返回/标题/起终点互换）+ 起终点 seg + 候选纵向卡（选中描边/对勾/难度标签）+ 手动打点 pickbar + 保存对话框（名称/备注/全程汇总，note 落库）
- **P-07 计划列表**：整页重写（appbar 新建 + 缩略图卡列表 + 难度 + 空态插画）
- **P-08/P-09 记录页**：appbar 胶囊（记录名 + 提醒标签）、暂停顶部胶囊、大数字统计卡、四键控制条（标记/暂停·继续/登顶/长按停止）；保存确认改 2×2 汇总 + 名称/备注可编辑
- **P-10 记录列表**：四列汇总卡、行程行轨迹缩略图 + 箭头、空态「开始记录」
- **P-11 记录详情**：地图固定 170dp + 概览/图表/分段/标记/照片 五 Tab，操作栏常驻底部；分段/标记/照片空态独立文案
- **P-14 设置**：按原型分组卡重构（通用/提醒/记录/单位/地图/数据/关于），数据操作行式入口

### Docs
- 新增 `docs/PROTOTYPE-ALIGNMENT.md`：18 页对标状态总览与 D1~D4 形态偏离裁定（P-12 装饰项、P-13 Dialog 形态、P-14 设置项分期、P-16/17/18 对话框承载）
## [v0.5.1] - 2026-09-21

> 第二轮深度审查的**打磨项**收尾批次：LOW 18 项 + 三处门禁加固（i18n 键对齐、CI Release 说明、
> 备份完整性校验）。无新功能、无里程碑。打 `v0.5.1` tag 推送后，CI 自动提取本节生成 GitHub Release 说明。

### Fixed — 《docs/archive/GoHiking-代码审查报告-2026-09-21.html》（第二轮深度审查）修复落地

**阻断级（CRITICAL）**
- N-01 首次同意隐私政策后的**每一次冷启动**点「开始记录」必抛异常：`PrivacyConsent` 是进程内内存态，冷启动必复位，而持久化的同意状态从不回灌 → 定位 SDK 初始化在 `assertAgreed()` 处崩溃
- N-02 行程详情页分段表嵌套 `LazyColumn`，任何有真实数据的行程打开即崩：改回 `Column`（纵向 LazyColumn 的 item 以 `maxHeight = Infinity` 测量，内层再放 LazyColumn 命中 Compose 断言；`userScrollEnabled=false` 绕不过）

**高危（HIGH）**
- N-03 崩溃恢复后无气压计设备海拔永久 null（`restoreRef` 未回灌 `confirmedAlt`、未预热中值窗口）
- N-04 距离统计被 GPS 跳变点污染（`quality≠0` 的点只拦了入边，出边仍参与累加）
- N-05 计步级③预热阈值写死 0.8，轻步态/背包放置时预热永不完成、步数恒为 0（改为自适应 + 20s 时间兜底）
- N-06 主源不可用切备源的两条通路同时断开（`onPrimaryUnavailable` 从未接线；watchdog 判据用「回调时间」而非「有效定位时间」）
- N-07 单位/配速设置切换后历史列表不刷新（`DisplayUnits` 由 `@Volatile var` 改为 `StateFlow`，ViewModel 订阅重算）
- N-08/N-09 `runCatching` / `catch(Exception)` 吞掉 `CancellationException`（高德路径规划与搜索）
- N-10 照片地图 marker 永不渲染（缺「数据就绪」触发 + 相机去重只看 zoom 不看 target）
- N-11 targetSdk 35 强制 edge-to-edge，7 个页面补 `statusBarsPadding()` / `navigationBarsPadding()`
- N-12 `SettingsViewModel` 持 Activity 回调（泄漏 + 第二次语言切换静默失效）→ 改一次性事件流
- N-14 CI 产出的 release APK 高德 Key 为空 → 新增 Key 注入步骤 + 构建期断言（`-PamapKeyOptional=true` 可豁免）
- N-15 `gradle-wrapper.properties` 提交了开发者本机 `file:///` 路径 → 改回官方地址
- N-16 高德搜索 SDK 合规接口 `ServiceSettings` 从未调用
- N-17 `RecordingSession` 可变状态无同步（`bufferLock` / `markersLock` + 采集链异常兜底）
- N-18 单次距离跳变引发「提醒风暴」（基准一次性 `floor()` 对齐到档位）
- N-19 5 处 MapView 生命周期补 `pause → destroy` 配对
- N-27/N-45/N-46 高德客户端改持 `applicationContext`、`inputTips` 校验 `rCode`、`core:map` 补日志
- N-28 `ACTIVITY_RECOGNITION` 已声明却从未动态申请 → 计步静默失效
- N-29 首页返回键被拦截为 `moveTaskToBack`，改为 2 秒内连按两次退出
- N-31 `TtsSpeaker` 音频焦点泄漏（忽略 `speak()` 返回值、未覆写 `onStop`）
- N-33 详情页行程不存在时永久停在「加载中…」→ 补 not-found 终态 + 返回按钮
- N-38 `AltitudeFuser.current()` 每个 fix 被调用两次且有副作用
- N-41 watchdog 协程无异常兜底

**中危（MEDIUM）**
- N-20 ZIP 解压把 `media/` 条目整体读入内存（只用到文件名）→ 改为只推进流不落内存
- N-21 导入把无坐标标记写成 `(0,0)` → 跳过并记日志
- N-22 导入重算 `distanceM` 每段清零，与记录链路全局累加口径不一致
- N-23 媒体权限判定三套口径归一到 `MediaRepository.hasMediaAccess`
- N-24 Android 14「部分照片访问」（`READ_MEDIA_VISUAL_USER_SELECTED`）判成拒绝 → 授权死循环
- N-25 ViewModel 协程普遍无异常兜底（设置写入/详情页读写失败会崩溃）
- N-26 「屏幕常亮」（P0）等死设置：记录页改为跟随设置即时生效
- N-30 崩溃恢复不恢复标记 → 标记即时落库 + 恢复时读回（配套 `MarkerDao.upsert`）
- N-32 `START_STICKY` 重启后服务立即自杀 → Idle 且有快照时自动恢复继续采
- N-34 `trip` 表加索引（Room 迁移到 v3）
- N-39 高程批量查询 `IN` 参数超限（Android ≤ 11 变量上限 999）→ 分块查询
- N-40 单批高程请求超时即全量否决整条线路 → 按连续已知段累计 + `elevationPartial` 标注
- N-23 媒体扫描无逐表容错：任一表查询失败会连累另一表，**且**删除同步会把仍存在的
  媒体索引全部清掉（最坏清空整张 `media_index`）→ 逐表独立容错 + 查询失败时跳过删除同步
- N-42 无 `DATE_TAKEN` 的照片永远关联不上（截图/下载图/不写 EXIF 的相机）：DAO 的
  `dateTakenMs BETWEEN ? AND ?` 在 SQL 三值逻辑下对 NULL 求值为 NULL，行直接被过滤，
  `MediaTripMatcher` 的 `dateModifiedMs` 兜底成了死代码 → 改为 `COALESCE(dateTakenMs, dateModifiedMs)`
- N-35 Room 迁移零测试覆盖（`MIGRATION_1_2` 此前无任何验证，`MIGRATION_2_3` 同理）：
  新增 `tools/db-verify/verify_room_migrations.py`，用 Python + sqlite3 复现 Room 的
  schema 校验（按 N-1.json 建库 → 执行迁移 SQL → 与 N.json 逐项比对），
  **不需要 Android SDK**，已接进 CI 与提交前门禁
- N-36 `PolylineJson` 无法编写测试且 `decode` 无防御：改用 kotlinx.serialization（纯 Kotlin，
  脱离 Android 框架可单测），解码逐元素容错（坏点不连累好点），调用点从此不会因损坏数据崩溃
- N-37 同一份 `polylineJson` 磁盘格式存在两套独立编解码（`IoCodecs` 与 `PolylineJson`），
  且服务于同一条数据的两端（导入写库 / 记录页读库）→ `IoCodecs` 改为委托到 `PolylineJson`，单一实现
- N-44 导入未校验 `status`：非 FINISHED 的记录「导入成功」却永远不可见
- N-56 `TripDetailViewModel` 以 `tripId` 为 key 常驻，删除后的 `deleted=true` 是粘性状态：
  再次打开同一行程会命中同一实例并被历史事件立刻触发导航 → **页面秒退**。改为一次性事件流
- N-47 `PolylineSimplifier` 的「10000 点 < 30ms」性能门禁是空转的：测试输入恰好让 DP 去掉
  99% 的点且切分平衡，永远测不出最坏 O(n²)。→ 加扫描量上界（1024n）作为防掉帧安全网，
  并按区间长度优先处理以保证降级时形状均匀；测试补上真正触发 n² 的用例
- N-52 移除零使用、零申请的 `ACCESS_BACKGROUND_LOCATION`
- N-53 `versionCode` 恒为 1，而 `v0.3.0` 已打 tag 对外分发 → 旧版用户无法覆盖升级（改为 3）
- N-54 `gradle.properties` 中 `org.gradle.caching` 重复定义
- N-55 记录通知距离硬编码 km → 跟随「距离单位」设置
- N-57 `PhotoMapViewModel` 扫描无 try/finally，异常时 `scanning` 永久 true
- N-58 计划页搜索框清空后 `searching` 不复位

**低危（LOW）**
- L-02 `AmapLocationSource.release()` grep 零命中 → `AMapLocationClient` 的原生资源与后台定位线程从不释放，`stop()` 时销毁
- L-04 崩溃恢复后 state 里的 `accumulatedPausedMs` 用快照值、内部字段用已结算值，两者不一致：暂停期间崩溃会让运动时长偏大
- L-05 `start()` 先启动采集后置位 Active：首点回写的 `distanceM` 被随后的 `Active(0.0)` 覆盖、该点触发的提醒标记丢失（恢复路径同样问题）
- L-06 导入缺名计划线路时 core 层硬编码英文 `"Imported route"`（与「core 只产出码」相悖）→ 落中性哨兵 `UNNAMED_ROUTE_PLACEHOLDER`，由 UI 本地化
- L-07 单条导入的 `catch (Throwable)` 吞掉 `CancellationException` → 取消后仍返回报告并凭空多一条 FAILED
- L-08 包内**任意** `*.json` 都被当待导入文件，无关 JSON 以 `SCHEMA_UNKNOWN` 出现在「失败」列表（自有测试名写着 ignored 却从未断言）
- L-09 完整性校验可被绕过：条目缺失即 `continue`，且 `settings.json` / `README.txt` 的校验和从未被核验（只查了 `trips/` `planned_routes/`）
- L-10 `BackupBuilder.Result.manifest` 比包内 manifest 多一项自身校验和，用它做重放比对永远对不上 → 只构造一次并取 `checksums` 快照
- L-11 `TripJson.legs` 声明但从不导出，与 PRD 7.3 schema 不符 → 复用 `LegSplitter` 填充（无登顶点或无海拔样本时保持 null，不编造）
- L-12 `resetToDefault()` 清空 `privacy_agreed` → 设备态同意记录被一并抹掉（合规证据丢失 + 重新撞隐私门），与 `EXCLUDED_KEYS` 同口径保留
- L-13 导出完成对话框标题复用「正在处理…」，与正文「完成，共处理 N 项」自相矛盾 → 新增 `io_done_title`
- L-14 搜索无结果显示「还没有已完成的行程」；删除弹窗标题误用底部 tab 名「记录」→ 新增 `history_no_result` / `history_delete_title`
- L-15 无障碍：历史列表与详情页返回按钮 `contentDescription = null`；记录页停止按钮只有长按手势，TalkBack 完全不可达 → 补描述与等价的无障碍动作
- L-16 历史列表 `items(grouped.size)` 未用 key（同项目 `PlanListScreen` 已有正确先例）→ 改 `items(items, key = …)`
- L-19 硬编码 `"—"` / `"?"` 与资源约定 `common_stat_unknown` 不一致（PhotoMapScreen 两处、PlanScreen POI 无名）
- L-21 `checkStringKeys` 门禁可被静默绕过：注释掉的键仍会被正则匹配 → 先剥离 XML 注释，并新增重名键检测
- L-22 `FormattersTest` 6 用例 32 断言全在默认公制下，H-02 新增的英制分支零测试（`resetToMetric()` 标注「仅供测试」却无人调用）
- L-24 CI 的 awk 分支 A 会把 `[Unreleased]` 段一起写进 Release 说明（实测 25 行输出，首行即 `## [Unreleased]`）→ 两分支统一按 tag 定位小节
- L-25 `tools/m2-verify/verify_amap_arrow.py` 硬编码本机绝对路径 → 改为参数/环境变量/Gradle 缓存自动定位；失效的一次性脚本 `stage2_fix.py` 加显式护栏

### Changed
- `RouteMetrics` 新增 `elevationPartial`（默认 false）：高程部分可用时爬升为「按已知段累计」的下界，界面需标注不完整
- `MarkerDao` 新增 `upsert` / `upsertAll`（`REPLACE`）：支持标记即时落库且保存时幂等覆盖
- Room 数据库版本 2 → 3（`MIGRATION_2_3`：trip 表三个索引）
- 通知文案 `rec_notif_distance` 由 `距离 %1$.2f km` 改为 `距离 %1$s`（单位由格式化器决定）
- `MediaDao.inTimeRange` 的时间口径改为 `COALESCE(dateTakenMs, dateModifiedMs)`（N-42）
- `PolylineJson` 由 `org.json` 改为 kotlinx.serialization；`decode` 入参改为可空 `String?`，
  且**不再抛异常**（N-36）。`IoCodecs.encodePolyline/decodePolyline` 现为委托实现（N-37）
- `TripDetailViewModel.deleted`（state 字段）移除，改为 `deletedEvent: SharedFlow<Unit>`（N-56）
- `PolylineSimplifier.simplify` 引入扫描量上界 `SCAN_BUDGET_FACTOR = 1024n`：预算未耗尽时
  输出与改动前**逐点一致**（DP 的 keep 结果与处理顺序无关），仅在最坏 O(n²) 输入下生效
- `BackupBuilder.Result.manifest` 现在是**包内 manifest 的同一个实例**（取 `checksums` 快照），
  可用于「导出后重放比对」；此前它比包内多一条 `manifest.json` 自身校验和（L-10）
- `BackupReader` 的校验和核验范围扩大到 `settings.json` / `README.txt`；`manifest.json`
  自指无法核验（结构性限制，见源码注释），其余条目缺失时显式报 `CHECKSUM_UNVERIFIED`（L-09）
- `resetToDefault()` 保留 `app_language` 与 `privacy_agreed`（与 `SettingsBackupMapper.EXCLUDED_KEYS` 同口径）（L-12）
- 导入缺名线路的落库值由英文 `"Imported route"` 改为中性哨兵 `UNNAMED_ROUTE_PLACEHOLDER`（L-06）
- `AmapLocationSource.stop()` 现在会 `release()` 掉 `AMapLocationClient`（L-02）
- `Formatters.formatTime`（PhotoMapScreen）改为 `@Composable`，占位符走资源（L-19）

### Added
- 字符串 `io_done_title` / `history_no_result` / `history_delete_title` / `plan_unnamed_route` /
  `imp_warn_checksum_unverified`（中英双语）
- `UNNAMED_ROUTE_PLACEHOLDER`（core:database）：跨模块共用的「线路无名称」哨兵值
- `ImportWarningCode.CHECKSUM_UNVERIFIED`：manifest 声明了校验和但包内条目缺失
- 字符串 `hist_detail_not_found` / `hist_detail_back`（中英双语，详情页 not-found 终态）
- README「已知限制：16 KB 页对齐设备」小节：高德 SDK native 库未 16KB 对齐，App 侧无法补救
- `tools/db-verify/verify_room_migrations.py`（N-35）：Room 迁移校验脚本，纯 Python 无需 Android
- CI 新增 `room-migrations` job；`CONTRIBUTING.md` 补「改 Room 必须跑迁移校验」

### 测试
- `RouteEvaluatorTest`：原「部分点缺失视为不可用」断言固化的是 N-40 缺陷，改为「按已知段累计并标注 partial」+ 新增「已知点太少仍判不可用」
- `TripJsonRoundTripTest`：原「distanceM recomputed per segment」固化的是 N-22 缺陷，改为「跨段累加」
- `PolylineSimplifierTest`：新增「最坏 O(n²) 输入仍在预算内」与「预算不改变正常轨迹输出」（N-47，原性能用例是空转的）
- `MediaTripMatcherTest`：新增「无 dateTaken 且在窗口外仍应拒绝」，并注明该纯函数测试**守不住** N-42（坑在 DAO 的 SQL，需插桩/真机验证）
- 新增 `PolylineJsonTest`（core:common）：往返、历史整数格式兼容、15 种损坏输入不抛异常、
  坏点不连累好点（N-36，此前该模块结构下根本无法测试）
- 新增 `PolylineInteropTest`（core:data）：两套 API 对同一份字节的解释必须一致、
  导入写入的数据必须能被记录页读出（N-37）
- `BackupSecurityTest` 新增 3 条：返回值 manifest 与包内 manifest 逐项一致（L-10）、
  条目缺失时显式报 `CHECKSUM_UNVERIFIED`（L-09）、非数据目录的 JSON 不进失败列表（L-08，
  原用例名写着 ignored 却只断言了 `trips.size`）
- `FormattersTest` 新增 4 条英制与配速显示偏好用例（L-22），并补 `@After resetToMetric()`
  防止进程内单例污染同批次其它用例
- `checkStringKeys` 门禁负向验证：把中文侧某个键注释掉后门禁确实失败（L-21，修复前会被静默放过）

## [v0.5.0] - 2026-09-21

> **两轮审查报告的修复收尾批次**（代码审查 2026-09-20 + 文档审阅 2026-09-19），**不含新里程碑**——
> M0~M4 的交付内容已全部完成，本版是把它修到「可真机回归」的状态。打 `v0.5.0` tag 推送后，CI 自动提取本节生成 GitHub Release 说明。

### Added
- 导入体积超限确认（F-IO-64，文档审阅 X3）：导入 > 500 MB 时预览页先提示体积与预估耗时，确认按钮改为「仍要导入」（DEV §9.3 D-27）
- 高程缓存精确回配（文档审阅 D3）：配对逻辑抽纯函数 `ElevationCacheMatcher`，消除 `IN(lat) AND IN(lng)` 笛卡尔积造成的跨点错配，补 4 条单测（D-28）
- `AltitudeFuser` 接口化 + 测试替身（文档审阅 H-3 / D10）：`AltitudeFusion` 接口与 Real/Fake 工厂，`RecordingSession` 每场新建实例（D-29）

### Changed
- 计划线路爬升标注「估算」（文档审阅 X8 / F-PLAN-46）：原型 P-04 推荐列表、P-06 保存页汇总、P-07 计划线路列表三处的爬升值补 `(估算)` / `(est.)`；P-11 记录详情页为实测值，保持原样
- `avgPaceSecPerKm` 明确为派生字段（文档审阅 X7）：DEV §4.12 注明其由 `movingDurationSec` 与 `distanceM` 派生、随汇总统计落库、`< 50 m` 写 `null`（D-30）

### Fixed
- 《docs/archive/GoHiking-代码审查报告-2026-09-20.html》修复落地：保存失败不再留白屏（C-01）、崩溃恢复真正接线（C-02）、定位 SDK 隐私合规 Gate（C-03）、系统返回键分发（C-04）
- 导入冲突 ASK 决策真正生效、单位/体重设置不再是死设置（H-01/H-02）、定位降级可恢复（H-03）、计步监听配对注销（H-04）
- 高程不可用时写 `null` 不写 0（H-06，配套 Room 迁移到 v2）；core 层硬编码中文改为「原因码 + 参数」（H-09）；坐标转换系数修正，14 城实测偏差降到 13.4 m 以内（H-10）

## [v0.4.0] - 2026-09-20

> M3 提醒与数据交换 + M4 照片地图与打磨里程碑。打 `v0.4.0` tag 推送后，CI 自动提取本节生成 GitHub Release 说明。

### Added
- 计划线路方向箭头（M2 补录，F-PLAN-37）：候选/选定/返程/手动线沿线 chevron 箭头指示行进方向；记录页关联蓝线同步（D-23）
- 记录中关联计划线路（M2 补录，F-PLAN-44）：蓝线与红线同屏对比，可更换/取消关联；关联后未命名记录采用计划名（F-REC-08）
- 提醒触发引擎（M3-A，F-ALERT-01~26）：距离/海拔打点与上下山判定，三基线随 recording_state 持久化，进程被杀恢复后不重复触发（DEV §4.9）；同时修复 `RecordingSession.start()` 未置 Active 导致记录页永不进入的 P0 缺陷
- TTS 语音播报（M3-B，F-ALERT-40~44）：跟随系统语言、音频焦点让行、未就绪静默；记录页提醒开关指示（F-ALERT-04）
- 设置页 + DataStore 设置存储（M3-C，F-SET-01~06）：6 分组 27 键即时读写，阈值范围/步进校验（F-ALERT-12/22、F-SET-05）、无气压计海拔间隔下限 30m 提示（F-REC-63）、语言切换重启生效（F-I18N-11）、恢复默认（F-SET-03）
- 导出/导入引擎 + 设置页数据操作入口（M3-D，PRD 7.2~7.5）：批量导出全部记录 JSON（SAF 选目录）、全量 ZIP 备份（manifest + SHA-256 校验和 + settings.json）、GPX 1.1 恒 WGS-84 导出（F-IO-04/14/15）；导入 JSON/ZIP 多选，预览（数量/冲突/坐标系转换告知）、四种冲突策略、逐条事务、结果报告（F-IO-20~31/40~44）；ZIP Slip / Zip Bomb / 流式解压三道安全防线（F-IO-60~63）；settings.json 默认不导入（F-IO-36/37）
- 计划线路单文件导出（M3-E，F-PLAN-43）：计划列表页每条线路可导出为 gohiking.planned_route JSON（含两段折线与途经点，坐标系随导出设置）
- 详情页图表与分段表（M4-A，F-HIS-23~25）：海拔曲线（降采样 ≤600 点）+ 每公里配速柱状图 + 公里/爬升分段表（Vico 2.1.4——3.3.1 需 Kotlin 2.4，与构建基线冲突，修订 T-10）
- 详情页照片条（M4-B1，F-HIS-28 / F-MEDIA-40~43）：媒体库全量扫描缓存（MediaStore + EXIF GPS，WGS-84→GCJ-02 入库一次转换，ACCESS_MEDIA_LOCATION 未授标记模糊；±30min + 500m 同系判距，增量比对 + 删除同步）
- 照片地图页（M4-B2，P-12，F-MEDIA-10~15/20~23/25/30~34）：网格聚类聚合气泡（zoom 防抖 150ms 重建、四级直径、单点缩略图）、BottomSheet 缩略图条（拍摄时间 + 逆地理位置，离线「—」）、选择定位地图、全屏查看器（双指缩放/双击放大/翻页/序号时间）；媒体权限进页按需申请（F-MEDIA-04/05）；视频系统播放器
- 详情页单条记录导出按钮（F-IO-01/F-HIS-30）
- CI：GitHub Actions 打 `v*` tag 自动构建 release APK 并创建 GitHub Release，Release 说明自动取自 CHANGELOG 对应小节（参照 NASMusicTV）；另含 test / lint 两个阻塞门禁 job

### Changed
- 日期格式化统一迁移到 `java.time.format.DateTimeFormatter`（替代 `ThreadLocal<SimpleDateFormat>`，消除 K2 可空接收者告警）
- 图表库由 Vico 3.3.1 降为 2.1.4（Kotlin metadata 2.4.0 与 §7.1.1 Kotlin 2.1.0 基线不兼容，编译失败实测）

## [v0.3.0] - 2026-09-20

> M2 计划线路里程碑。打 `v0.3.0` tag 推送后，CI 自动提取本节生成 GitHub Release 说明。

- 选点与搜索（P-03）：地图点选 / 输入联想 / 底图 POI / 当前位置为起点，POI 气泡与拖动调整（F-PLAN-01~09）
- 自动推荐 3 条步行线路（P-04）：候选折线三色渲染、点击高亮、选定落库（F-PLAN-10~16）
- 爬升/难度估算：`core:elevation` 高程三级降级（内存/DB 缓存 → DEM 瓦片占位 → Open-Meteo 远程批量），`RouteEvaluator` 50m 重采样 + 10m 爬升阈值 + 难度评级（D-18）
- 计划确认态：去程/返程两段（返程默认原路返回、可独立重新规划），全程汇总，两段同事务落库（F-PLAN-30/34/35/36/38/40）
- 手动打点兜底（P-05）：依次加途经点、直线虚线/路径吸附、撤销/拖动/删除、上限 50、同样评估（F-PLAN-20~29）
- 计划列表管理（P-06）：列表展示、重命名、删除（F-PLAN-41/42）
- 高德 SDK 切换官方三合一包 `3dmap-location-search`（D-17）

## [v0.2.0] - 2026-09-20 — M1 记录与历史（已完成）

- 记录页：开始/暂停/继续/结束、实时折线与配速、`RecordingSession` 单一状态源、前后台服务
- 统计：距离/时长/配速/爬升（气压计可选，五级降级）/卡路里 MET 估算
- 历史列表与详情（P-10）：Room 持久化、按 segment 抽稀渲染
- 数据层：`recording_state` 每 10 秒持久化（D-01）、`track_point.distanceM`（D-03）

## [v0.1.0] - 2026-09-19 — M0 工程骨架（已完成）

- 18 模块工程（10 core + 7 feature + app）、Hilt/KSP/Room 基线
- 高德地图接入：隐私合规门（同意后才初始化）、地图语言切换、POI/空白点选回调实测
- 构建基线锁定：AGP 8.7.3 + Gradle 8.9 + JDK 17 + Kotlin 2.1.0（DEV §7.1.1）
- 单元测试基线（core:common / core:location / core:data）
