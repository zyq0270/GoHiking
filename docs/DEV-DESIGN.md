# 去爬山 · GoHiking 开发设计文档（TDD）

| 项目 | 内容 |
| --- | --- |
| 文档名称 | 去爬山 GoHiking 开发设计文档 |
| 文档版本 | v1.58 |
| 文档状态 | 初稿（**§9.2 的可 PC 化项已实测完成**，见 §9.2.1；其余 15 行分列 §9.2.2「缺 Key / 构建产物」与 §9.2.3「必须真机」；§9.5 的 C 类已全部裁定，D 类已全部落地 PRD） |
| 最后更新 | 2026-11-23 |
| 上游需求基线 | [docs/PRD.md](./PRD.md) **v1.76**（v0.7.0 全量补齐 + 设置页分块 `F-SET-09` + 设置项全部接线 + 主题模式 `F-SET-10` + 可穿戴健康设备 `F-WEAR-01~20` + 连接维持与自动重连 `F-WEAR-21` + **数据仲裁 `F-WEAR-22~30`** + **设备能力与活动量 `F-WEAR-31~47`** + **睡眠统一结构 / 区间仲裁 / 落库两表 / 阶段自算 / REM 不可得 / 多段多来源与图表窗口 `F-WEAR-44` ㉔–㊱** + **周期取数与协议级截止时间 `F-WEAR-48~50`** + **第二可穿戴来源：LuckRing 智能戒指 `F-WEAR-51~65`**（两套协议并存 / 固件分期 / 精确区间落库 / 区间仲裁 / 分阶段能力声明 / 探针纪律）+ **BLE 扫描发现来源 / 设备身份口径 / 失败原因优先级 `F-WEAR-66~67`**（用户主动扫描 / 12 s 上限 / 扫描与连接互斥 / 权限按需索取 / 地址优先+令牌校验 / 原因优先级订正）；§13 重算 **382** 条） |
| 相关文档 | [docs/FEASIBILITY-TERRAIN.md](./FEASIBILITY-TERRAIN.md) v1.2 · [docs/WEARABLE-HEALTH-DEVICE.md](./WEARABLE-HEALTH-DEVICE.md) v2.17（可穿戴健康设备接入层，§16 含真机复测清单）· [docs/BLE-RING-INTEGRATION.md](./BLE-RING-INTEGRATION.md) v1.6（JRing 驱动实测档案） |
| 代码仓库 | https://github.com/hxzhang2000/GoHiking |
| 文档用途 | 实现规格 / 编码依据 / 代码评审基准 |

---

## 0. 文档边界与使用方式

### 0.1 本文档与 PRD 的分工

| 文档 | 回答的问题 | 变更频率 | 变更流程 |
| --- | --- | --- | --- |
| **PRD.md** | **做什么**（需求、范围、验收标准） | 低 | 先改 PRD → 升版本号 → 再改代码 |
| **DEV-DESIGN.md（本文档）** | **怎么做**（模块、接口、算法、参数） | 高（随编码演进） | 直接改本文档 → 同步改代码 |

**硬规则**：

1. **本文档不复制 PRD 的需求正文**，一律用需求编号引用（如「实现 `F-REC-05`」）。需求描述的权威来源永远是 PRD。
2. 如果实现中发现需求有问题，**改 PRD，不要在本文档里绕开**。
3. 如果本文档与 PRD 冲突，**以 PRD 为准**，并必须提 Issue 修正本文档。
4. 本文档可以补充 PRD 未涉及的**实现层决策**（新增表、新增接口、算法参数），但不得新增或削减功能。补充项统一在 §9.3 登记。

### 0.2 文档结构导航

| 章节 | 内容 | 什么时候看 |
| --- | --- | --- |
| §1 | 全局约定与工程基线（依赖、风格、隐私合规时序） | 开工第一天 |
| §2 | 模块与分层落地 | 建工程 / 加模块时 |
| §3 | 数据层设计（Room 版本、DAO、事务） | 写数据读写时 |
| §4 | 关键算法规格与参数表 | 写坐标/海拔/计步/抽稀/聚类时 |
| §5 | 页面 × ViewModel 契约 | 写任何一个界面时 |
| §6 | 平台能力实现（前台服务、定位、传感器、地图、TTS） | 接系统能力时 |
| §7 | 构建与 CI | M0 / 发版 |
| §8 | 测试计划 | 每个里程碑收尾 |
| §9 | 需求映射、待办、**隐含假设与待裁定清单** | 排期 / 复盘 / **动手前必读** |

### 0.3 标记约定

| 标记 | 含义 |
| --- | --- |
| `⚠ TODO(M0)` | 需在 M0 里程碑用真机实测或查证后回填，**不得凭猜测定稿** |
| `[待定]` | 尚未决策，需在对应里程碑开始前拍板 |
| `＋设计补充` | PRD 未要求、由本文档补充的实现层设计，已登记在 §9.3 |

---

## 1. 全局约定与工程基线

### 1.1 包名、模块名与命名约定

| 项 | 约定 |
| --- | --- |
| 应用包名 | `com.gohiking.app`（PRD 7.3 的 `generator.packageName` 已固定为此值，**不得更改**） |
| 模块命名 | `:app`、`:core:<name>`、`:feature:<name>` |
| 包结构 | `<模块>/src/main/kotlin/com/gohiking/<模块名>/`，如 `com.gohiking.core.database` |
| 类命名 | ViewModel `XxxViewModel`；UiState `XxxUiState`；UiEvent `XxxEvent`；UiEffect `XxxEffect`；Repository 接口 `XxxRepository`，实现 `DefaultXxxRepository`；数据源 `XxxDataSource` |
| 资源命名 | 字符串 `core/resources`（`<域>_<对象>_<用途>`，见 PRD 9.7.2）；Compose 组件 `XxxScreen` / `XxxSheet` / `XxxDialog` |
| 常量 | 全部集中在 `core/common/constant/` 或各模块 `XxxDefaults`，**禁止在 UI 里写字面量阈值**（阈值一律来自 DataStore 设置） |
| 日志 | Timber，Tag 用类名；`Timber.d` 仅 Debug；Release 关闭（PRD 4.1） |

### 1.2 代码规范与静态检查基线

| 项 | 取值 | 说明 |
| --- | --- | --- |
| 代码风格 | ktlint（官方 `ktlint-gradle`）+ Android Studio 默认 Kotlin 风格 | CI 强制 |
| 最大行宽 | 120 | |
| 缩进 | 4 空格，不用 Tab | |
| 类型显式声明 | 公开 API 必须显式声明返回类型 | |
| `!!` 操作符 | **禁用**（`detekt` 规则 `UnsafeCallOnNullableType`） | 用 `?:` / `requireNotNull` |
| 可变全局状态 | **禁用** `object` 单例中的可变字段（除 Holder 模式，见 §2.4） | |
| detekt | 启用 `complexity` / `potential-bugs` / `naming` 三组规则 | M0 落地 |

> ⚠ **本轮已真正接线**（审查修复 **STD-4-03** —— 以前这里只写在文档里，仓库里**没有任何** `detekt.yml` / ktlint 插件 / CI job ⇒ 违规**无人拦截**）：
>
> - **detekt**：`io.gitlab.arturbosch.detekt` **1.23.8**（最后一批 1.x 稳定版；2.x 线插件 id 变成 `dev.detekt` 且要求 Gradle 9.x ⇒ 不采用）⇒ 根 `build.gradle.kts` 对**所有**子模块 apply，配置见 `config/detekt/detekt.yml`；
>   ⚠ **只开 `complexity` / `potential-bugs` / `naming` 三组**（= 本节声明的范围）；⚠ `potential-bugs` 的 `UnsafeCallOnNullableType`（禁 `!!`）**默认排除测试树** ⇒ 已把 `excludes` **清空**，**测试树同样禁 `!!`**；
>   ⚠ CI 必须跑 **`detektMain`**（**带类型解析**）—— `UnsafeCallOnNullableType` 是 `@RequiresTypeResolution` 规则 ⇒ 只跑无类型解析的 `detekt` 它**根本不执行**；
> - **ktlint**：`org.jlleitschuh.gradle.ktlint` **14.2.0** + ktlint CLI **1.5.0**（CLI 内嵌的 Kotlin 恰好是 **2.1.0**，与本仓 Kotlin 对齐）⇒ 规则集配置见仓库根 `.editorconfig`；
>   ⚠ 本仓代码风格与 ktlint `ktlint_official` 的格式约定不一致 ⇒ **只放开 `max-line-length` 这条**（其余格式规则暂关，避免纯格式告警淹没真问题）⇒ **行宽只由 ktlint 独家负责**（detekt 的 `style` 组已关 ⇒ 不会重复告警）；
> - **CI**：`.github/workflows/build.yml` 新增 `static-analysis` job（`detektMain` + `ktlintCheck`，**均为阻塞**）。

### 1.3 依赖版本基线

> ⚠ 本表是 `gradle/libs.versions.toml` 的**内嵌副本**（版本号**唯一来源是 toml**）⇒ 改依赖先改 toml，再回填本表。


> **⚠ 2026-09-19 更新：下表 20 个版本号已全部到真实仓库核实（脚本 `tools/m0-verify/01_maven_versions.py`），结论是「全都存在，但整体偏旧」。**
> 它们落在 **2024 年末 ~ 2025 年初**；而各仓库当前最新为 **AGP 9.4.1 / Kotlin 2.4.20 / Compose BOM 2026.09.00 / Hilt 2.60.1 / Room 2.8.5 / Vico 3.3.1**。
> 因此 M0 需要先做一次决策：**「用这套旧稳定基线起步」还是「整体起新版本」**（起新版本要连带改 §7.1 的若干写法，见 T-19 结论）。决策完再逐个锁死。
> 锁定后不得随被动升级（PRD 无「持续升级依赖」要求，稳定性优先）。
>
> 特别容易出错的组合：`ksp` 的版本号必须与 `kotlin` **精确匹配**（形如 `<kotlin>-<ksp>`）；`kotlin-compose` 插件版本必须与 `kotlin` **完全一致**。这两个写错会直接编译失败。

**`gradle/libs.versions.toml`**

```toml
# GoHiking 依赖版本基线（docs/DEV-DESIGN.md §1.3，M0 锁定方案 A）
# ✅ 版本号已全部核实真实存在（tools/m0-verify/01_maven_versions.py，T-14/B1）。
# ⚠ ksp 版本必须与 kotlin 精确匹配（<kotlin>-<ksp>）；kotlin-compose 插件版本必须与 kotlin 完全一致。
[versions]
agp = "8.7.3"
kotlin = "2.1.0"
ksp = "2.1.0-1.0.29"
composeBom = "2024.12.01"
hilt = "2.53.1"
room = "2.6.1"
datastore = "1.1.1"
serialization = "1.7.3"
coil = "3.0.4"
timber = "5.0.1"
coroutines = "1.9.0"
navigation = "2.8.5"
junit = "4.13.2"
vico = "2.1.4"           # ⚠ 3.3.1 需 Kotlin 2.4（metadata 2.4.0），与 §7.1.1 Kotlin 2.1.0 基线冲突（M4-A 实测）；锁定 2.1.4（2025-09-17，Kotlin 2.1 时代编译，Cartesian API 同名）
amapCombined = "10.0.700_loc6.4.5_sea9.7.2"  # ✅ 官方三合一（3dmap 10.0.700 + location 6.4.5 + search 9.7.2），Maven Central 已核实存在（2026-09-20）
playServicesLocation = "21.3.0" # Fused 备源（DEV D-08）；GMS 不可用时运行时降级
javaxInject = "1"
# 静态检查基线（审查修复 STD-4-03）：DEV §1.2 声明的 ktlint + detekt **真正接线**
# ⚠ detekt 1.23.8 = 最后一批 1.x 稳定版；2.x 线插件 id 变成 dev.detekt 且要求 Gradle 9.x ⇒ 不采用
# ⚠ ktlint CLI 1.5.0 内嵌的 Kotlin 恰好是 **2.1.0**（与本仓 Kotlin 版本对齐）
detekt = "1.23.8"
ktlintPlugin = "14.2.0"
ktlint = "1.5.0"

[libraries]
androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
androidx-compose-ui-tooling = { group = "androidx.compose.ui", name = "ui-tooling" }
androidx-compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
androidx-runtime-saveable = { group = "androidx.compose.runtime", name = "runtime-saveable" }
androidx-compose-material-icons-extended = { group = "androidx.compose.material", name = "material-icons-extended" }
androidx-navigation-compose = { group = "androidx.navigation", name = "navigation-compose", version.ref = "navigation" }
androidx-room-runtime = { group = "androidx.room", name = "room-runtime", version.ref = "room" }
androidx-room-ktx = { group = "androidx.room", name = "room-ktx", version.ref = "room" }
androidx-room-compiler = { group = "androidx.room", name = "room-compiler", version.ref = "room" }
androidx-room-testing = { group = "androidx.room", name = "room-testing", version.ref = "room" }
androidx-test-runner = { group = "androidx.test", name = "runner", version = "1.6.2" }
androidx-test-core = { group = "androidx.test", name = "core", version = "1.6.1" }
androidx-test-ext-junit = { group = "androidx.test.ext", name = "junit", version = "1.2.1" }
androidx-compose-ui-test-junit4 = { group = "androidx.compose.ui", name = "ui-test-junit4" }
androidx-compose-ui-test-manifest = { group = "androidx.compose.ui", name = "ui-test-manifest" }
androidx-datastore-preferences = { group = "androidx.datastore", name = "datastore-preferences", version.ref = "datastore" }
androidx-appcompat = { group = "androidx.appcompat", name = "appcompat", version = "1.7.0" }
androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version = "1.15.0" }
androidx-activity-compose = { group = "androidx.activity", name = "activity-compose", version = "1.9.3" }
androidx-lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version = "2.8.7" }
androidx-lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version = "2.8.7" }
androidx-exifinterface = { group = "androidx.exifinterface", name = "exifinterface", version = "1.3.7" }
hilt-android = { group = "com.google.dagger", name = "hilt-android", version.ref = "hilt" }
hilt-compiler = { group = "com.google.dagger", name = "hilt-android-compiler", version.ref = "hilt" }
javax-inject = { group = "javax.inject", name = "javax.inject", version.ref = "javaxInject" }
play-services-location = { group = "com.google.android.gms", name = "play-services-location", version.ref = "playServicesLocation" }
kotlinx-serialization-json = { group = "org.jetbrains.kotlinx", name = "kotlinx-serialization-json", version.ref = "serialization" }
kotlinx-coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "coroutines" }
kotlinx-coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }
coil-compose = { group = "io.coil-kt.coil3", name = "coil-compose", version.ref = "coil" }
coil-video = { group = "io.coil-kt.coil3", name = "coil-video", version.ref = "coil" }
timber = { group = "com.jakewharton.timber", name = "timber", version.ref = "timber" }
vico-compose-m3 = { group = "com.patrykandpatrick.vico", name = "compose-m3", version.ref = "vico" }
junit4 = { group = "junit", name = "junit", version.ref = "junit" }
# ⚠ Robolectric：在 JVM 单测里跑**真实的 android.database.sqlite**（Room in-memory 真库真 SQL）。
#   用它是因为本仓库的 DAO 口径（常态落库去重）必须用**真实 SQLite** 验证，
#   而 androidTest（插桩）要真机 / 模拟器 ⇒ CI 与本地都跑不动。
robolectric = { group = "org.robolectric", name = "robolectric", version = "4.11.1" }
# 高德三合一：地图 + 定位 + 搜索。单独引 3dmap/search 会重复类冲突（com.amap.apis.utils.core.api.*，D-17）
amap-combined = { group = "com.amap.api", name = "3dmap-location-search", version.ref = "amapCombined" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
android-library = { id = "com.android.library", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
hilt = { id = "com.google.dagger.hilt.android", version.ref = "hilt" }
# 静态检查基线（审查修复 STD-4-03）
detekt = { id = "io.gitlab.arturbosch.detekt", version.ref = "detekt" }
ktlint = { id = "org.jlleitschuh.gradle.ktlint", version.ref = "ktlintPlugin" }
```

**关键约束**

| 约束 | 说明 |
| --- | --- |
| Compose 编译器 | Kotlin 2.0+ 起由 `kotlin-compose` 插件提供，**版本必须与 `kotlin` 完全一致**，不再是独立的 `composeOptions.kotlinCompilerExtensionVersion` |
| 注解处理 | Room 与 Hilt 统一走 **KSP**，不用 KAPT（编译速度） |
| 高德 SDK 是**四件套**，不是一个包 | M0 已核实（§9.2.1 T-01）：`3dmap`（地图，含 `AMap`/`MapsInitializer`）／`location`（定位，含 `AMapLocationClient`）／**`search`（搜索 + 路径规划，含 `PoiSearch`/`Inputtips`/`RouteSearch`/`RouteSearchV2`）**／`navi-3dmap`（导航，选配）。**`PoiSearch`、`Inputtips`、`RouteSearch` 都不在地图包里**——项目一开始必须把 `search` 一起引上，否则 PRD 6.2.1 的搜索选点与 PRD 6.2.2 的线路规划都做不了 |
| 高德 SDK 引入方式（已查清） | 公网 Maven **只有 jar、没有 aar**（已实测 `3dmap-10.0.600.aar` 返回 404，`.jar` 正常）。两个后果必须在 M0 处理：① **jar 不带 `AndroidManifest.xml`，权限与 `com.amap.api.v2.apikey` 的 `meta-data` 必须由 App 自己声明**；② **jar 内没有任何 proguard 规则**（见 T-17），Release 混淆规则必须手写。若改用官网 aar 则反之（aar 带清单、但仍不带混淆规则） |
| 导航 SDK 的版本号编码了地图 SDK 版本 | `navi-3dmap` 的版本形如 `10.0.800_3dmap10.0.800`——**它绑定了配套的地图 SDK 版本**。若引入导航 SDK，地图 SDK 必须与它成对锁定，不能各自取最新 |
| 图表库 | **Vico 2.1.4**（M4-A 实测修订：3.3.1 需 Kotlin 2.4 metadata，与 §7.1.1 Kotlin 2.1.0 基线冲突；2.1.4 为 v2 稳定线末版）——**不准备 MPAndroidChart 兜底**（PRD 4.1 的备选仅再议） |
| minSdk / targetSdk | 26 / 35（PRD 4.1） |
| 新增依赖的核实结论 | 见 §9.2.1 T-01 / T-10 / T-11 / T-14：20 个版本号全部存在但整体偏旧；**Vico 直接用 3.3.1**；**高德必须引四个坐标** |
| `robolectric` | `4.11.1` | 支撑 JVM 内**真 Room 库**（`android.database.sqlite`）+ 真实 SQL 的 DAO 断言（不依赖 androidTest / 模拟器） |

### 1.3.1 T-14 依赖版本最终锁定（2026-11-21 核实完成）

> ⚠ **AGP / Gradle / JDK 三者组合**（**唯一出处** = `gradle/libs.versions.toml` + `gradle-wrapper.properties` + 各模块 `jvmTarget`）：

| 项 | 锁定值 | 出处 |
|---|---|---|
| AGP | **8.7.3** | `libs.versions.toml` 的 `agp` |
| Gradle | **8.9** | `gradle/wrapper/gradle-wrapper.properties` 的 `distributionUrl` |
| JDK（编译字节码 / jvmTarget） | **17** | 各模块 `sourceCompatibility` / `targetCompatibility` / `jvmTarget` |
| Kotlin | **2.1.0** | `libs.versions.toml` 的 `kotlin`（`ksp` = `2.1.0-1.0.29` **精确匹配**） |

> ✅ **「声明 = 实际解析」已用实跑核实**（2026-11-21）：
> `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` ⇒ 解析出 **263** 个坐标
> ⇒ 逐条对拍 `libs.versions.toml` 的 **20** 个 `version.ref` 条目 ⇒ **20/20 声明版本 == 实际解析版本**
> ⇒ ⇒ **无被动升级 / 无版本漂移** ⇒ T-14 收口。
>
> ⚠ **本节的 toml 代码块 = `gradle/libs.versions.toml` 的逐字副本**（⚠ 2026-11-21 已用真文件整段替换：
> 此前副本**漏了 7 个版本键与 15 个 library alias**，其中 `detekt` / `ktlint` / `robolectric` 三项**整段缺失**
> ⇒ 即「依赖基线表与实际 toml 不一致」这条老问题又犯了一次）。
> ⇒ **改依赖先改 toml、再把本块整段同步**（⚠ 唯一来源永远是 toml）。

### 1.4 构建变体与签名

**变体**：`debug` / `release`（不做 flavor，PRD 无此需求）。

| 项 | debug | release |
| --- | --- | --- |
| `applicationIdSuffix` | **无（2026-09-20 起）**：与 release 共用包名 `com.gohiking.app`，配合高德单 Key 双 SHA1 | 无 |
| 高德 Key | `AMAP_KEY_DEBUG` | `AMAP_KEY_RELEASE`（单 Key 方案下与 debug 同值） |
| 签名 | debug keystore | release keystore（`keystore.properties`） |
| minify | 关 | 开（R8），保留高德与 serialization 规则 |
| Timber | 开 | 关 |

**Key 注入（PRD 4.2 的落地方式）**

`local.properties`（已在 `.gitignore` 中）：

```properties
AMAP_KEY_DEBUG=你的debug key
AMAP_KEY_RELEASE=你的release key
```

`app/build.gradle.kts`：

```kotlin
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val amapKey = localProps.getProperty("AMAP_KEY_DEBUG").orEmpty()

android {
    defaultConfig {
        manifestPlaceholders["AMAP_KEY"] = amapKey
    }
}
```

`AndroidManifest.xml`：

```xml
<meta-data
    android:name="com.amap.api.v2.apikey"
    android:value="${AMAP_KEY}" />
```

**仓库内只保留 `local.properties.example`。`app/libs/` 下的高德 aar 若含非公开分发条款，同样不得提交，README 说明获取方式。**

### 1.5 隐私合规启动时序（**最容易被漏掉的合规红线**）

> PRD 4.2 / 9.5 要求：**必须在用户同意隐私政策之后**才初始化高德 SDK 与定位。提前初始化 = 违规采集，是下架级问题。

```
App 启动
  │
  ├─ Application.onCreate()
  │    └─ 只做：Timber 初始化、Hilt、DataStore 读取「是否已同意隐私政策」
  │       ❌ 不初始化 AMap / AMapLocationClient
  │
  ├─ 首启 → 显示隐私政策页（必读，勾选后方可继续）
  │    └─ 用户点「同意并继续」
  │         ├─ 写 DataStore: privacy_agreed = true
  │         ├─ MapsInitializer.updatePrivacyShow(context, true, true)
  │         ├─ MapsInitializer.updatePrivacyAgree(context, true)
  │         ├─ AMapLocationClient.updatePrivacyShow(context, true, true)   // 参数含义 M0 核对官方文档
  │         ├─ AMapLocationClient.updatePrivacyAgree(context, true)
  │         └─ 之后才允许创建 MapView / AMapLocationClient
  │
  └─ 非首启且 privacy_agreed = true → 直接在 Application 内完成上述 4 个 SDK 调用
```

| 规则 | 说明 |
| --- | --- |
| 所有 SDK 的 `updatePrivacy*` 调用**收口到 Gate 类** | **每 SDK 一个 Gate 类、全仓只此两处**：`core/map/AmapPrivacyGate.kt`（MapsInitializer）与 `core/location/LocationPrivacyGate.kt`（AMapLocationClient），禁止散落到第三处 |
| 未同意前 | 地图区域显示占位图 + 「请先同意隐私政策」，**记录功能仍可用**（PRD 9.6「高德 SDK 初始化失败」同款降级） |
| 权限申请 | 隐私政策同意之后才申请定位权限（PRD 10 权限清单的「何时申请」） |
| 导出的文件 | 不得含设备标识（PRD 9.5）；`generator` 段只写 app 名、包名、版本 |

### 1.6 错误处理与 Result 约定

`core/common` 提供：

```kotlin
sealed interface GhResult<out T> {
    data class Ok<T>(val value: T) : GhResult<T>
    data class Err(val error: GhError) : GhResult<Nothing>
}

sealed class GhError(val cause: Throwable? = null) {
    data class Network(val reason: String) : GhError()
    data class Permission(val permission: String) : GhError()
    data class SensorUnavailable(val sensor: String) : GhError()
    data class ElevationUnavailable(val reason: String) : GhError()
    data class ImportError(val file: String, val entry: String?, val reason: String) : GhError()
    data class StorageFull(val requiredBytes: Long) : GhError()
    data class AmapNotInitialized(val reason: String) : GhError()
    data class Unknown(val t: Throwable) : GhError(t)
}
```

> **`:core:wearable` 的位置（2026-11-16 新增，详见 §2.1.3）**
>
> - **只依赖 `:core:common`** —— 领域模型与驱动保持**纯 Android / 纯逻辑**，**不依赖 `:core:database`**。
> - **落库方向**：健康样本的**写入由 `:core:data` 编排**（`:core:data` → `:core:wearable` + `:core:database`），
>   **`:core:wearable` 不得反向依赖 `:core:database`** —— 与「只有 `:core:data` 的 Impl 做跨模块编排」一致（见 §9.3 D-59）。
> - `:core:wearable` **不依赖 `:feature:*`、不依赖 `:core:map`**（`:core:data` 也不得依赖 `:core:map`，见 §2.1）。

| 规则 | 说明 |
| --- | --- |
| 面向用户的错误文案 | 一律走 `strings_error.xml`，**必须包含可操作信息**（PRD `F-IO-34`：不许用「导入失败」四个字糊弄） |
| 错误 → 文案映射 | `core/common/error/ErrorTextMapper.kt`，`GhError` → `@StringRes` + 参数 |
| 禁止在 Repository 里弹 Toast / 打日志给用户看 | Repository 只返回 `GhResult`；提示由 ViewModel 发 `UiEffect` 决定 |

---

## 2. 模块与分层落地

### 2.1 模块清单与依赖方向

模块清单来自 PRD 4.6，本节补充**依赖方向**（PRD 未定义，属实现决策）。

```
                ┌─────────────────────────────────────────┐
                │                  :app                    │
                │   导航宿主、Application、DI 装配总入口    │
                └───────────────┬─────────────────────────┘
                                │ depends on
                ┌───────────────▼─────────────────────────┐
                │            :feature:*（10 个）             │
                │ home plan recording history media io set │
                │                blindwalk profile health  │
                └───────────────┬─────────────────────────┘
                                │ depends on
   ┌────────────────────────────▼────────────────────────────┐
   │                      :core:*（11 个）                     │
   │                                                          │
   │  model ──▶ common ──▶ resources(字符串)                   │
   │    │        └──────▶ designsystem(Compose 组件)           │
   │    ├──▶ database ──▶ datastore ──▶ data(Repository 实现)  │
   │    ├──▶ location ──▶ elevation ──▶ map                    │
   │    └──▶ wearable(可穿戴健康设备接入层)                    │
   └──────────────────────────────────────────────────────────┘
```

**依赖规则（人工评审把关 —— 无自动化检查，见 `CLAUDE.md` §3.1）**

> ⚠⚠ **订正（2026-11-23）**：本节标题此前写作「CI 用 `import` 静态检查强制」，
> 但**仓库里没有那个检查脚本**，CI 的 8 个 job 里也没有依赖检查 ⇒ 是**假陈述**。
> 现状：违规时**构建照样绿**，只能靠评审发现。若要真正强制，需要补一个
> `tools/check_module_dependencies.py`（解析各 `build.gradle.kts` 的 `project(":...")`）并挂进 CI。

| 规则 | 说明 |
| --- | --- |
| `:core:*` **不得**依赖 `:feature:*` | 单向，违反即架构破坏 |
| `:feature:*` **之间不得互相依赖** | 跨 feature 通信走 `:core:data` 的 Repository 或导航参数 |
| `:feature:*` **不得**直接依赖 `:core:wearable` 的**驱动实现类**（厂商私有包 `driver.huawei.*` 等）| 设备详情信息一律经 `:core:data` 的**仓储接口**取（**厂商中立** ⇒ App 侧只认能力，不认品牌）| 审查修复 STD-7-03 / SPC-7-12 |
| `:core:model` **不得**依赖任何其他 core 模块 | 它是依赖图的最底层，只放纯 Kotlin 数据类 |
| `:core:common` 只依赖 `:core:model` | 工具与扩展函数，无 Android UI 依赖（`Context` 扩展除外） |
| 只有 `:core:data` 的 Impl 做跨模块编排 | 上层只依赖 Repository **接口**（接口放 `:core:data` 的 `repository/` 包，实现放 `impl/`） |
| `:core:resources` 依赖 `:core:designsystem` 的方向 | 资源（strings/color/dimen）→ 设计系统组件引用资源，单向 |

#### 2.1.1 盲步功能模块 `:feature:blindwalk`（盲步 F-BLIND-01，＋设计补充）

盲步是 v0.6.0 上线的**独立 feature 模块**（v0.6.1 真机实测修复、v0.6.2 补齐揭晓面板统计项），路径 `feature/blindwalk`，包名 `com.gohiking.feature.blindwalk`。

| 项 | 说明 |
| --- | --- |
| 模块 | `:feature:blindwalk`（路径 `feature/blindwalk`） |
| 依赖方向 | **只依赖 `core:*`，不依赖任何 `feature:*`**（本节「`:feature:*` 之间不得互相依赖」硬规则的直接后果） |
| 职责 | 盲步入口对话框（距离档位 + 运动方式）、盲步行走页（P-19）、到达揭晓面板（P-20） |

**依赖清单**（`feature/blindwalk/build.gradle.kts`）

| 依赖 | 用途 |
| --- | --- |
| `:core:model` | `BlindTarget` / `WalkType` |
| `:core:resources` | `blind_*` 字符串与字符串数组（`core/resources`） |
| `:core:data` | 复用 `RecordingSession`（盲步 = 普通记录 + 一个「隐藏目标」上下文） |
| `:core:common` | `Formatters`（距离 / 时长格式化）+ `TtsSpeaker`（语音播报） |
| `:core:database` | `BlindWalkEntity` / `BlindWalkDao`（另用 `TripEntity` / `PlannedRouteDao`） |
| `:core:map` | `RouteSearchClient` / `AmapSearchClient`（目标生成与逆地理） |
| `:core:location` | `CompassProvider`（设备朝向）/ `GeoMath`（距离与方位） |
| `:core:datastore` | `SettingsRepository`（4 个 `blind_*` 设置项） |
| `:core:designsystem` | `GhColors` / `GhTheme` 等设计系统组件 |
| `libs.amap.combined` | 高德三合一（行走页底图与揭晓缩略图；`blind_show_map` 关闭时**不创建 `MapView`**，省内存与 GPU） |

**同时新增的一条 core 依赖**：`core/map/build.gradle.kts` 增加 `implementation(project(":core:location"))` —— 目标生成器要用 `GeoMath.destinationPoint` / `bearingDeg`。这与本节依赖图「location → elevation → map」的方向一致（**map 依赖 location**），让代码向目标图靠拢（见 §9.3 D-32）。

> ⚠ **模块数以 `settings.gradle.kts` 为准（当前 app 1 + core 11 + feature 10 = 22 个 include）**，
> 不在图内硬编码个数的历史快照。

#### 2.1.2 个人信息模块 `:feature:profile`（个人信息 F-PROF-01，＋设计补充）

「我的」Tab 的落地页是**个人信息页**（P-21），不是设置页 —— 设置页（P-14）由 P-21 里的按钮进入。个人信息页是 v0.6.2 新增的**独立 feature 模块**，路径 `feature/profile`，包名 `com.gohiking.feature.profile`。

| 项 | 说明 |
| --- | --- |
| 模块 | `:feature:profile`（路径 `feature/profile`） |
| 依赖方向 | **只依赖 `core:*`，不依赖任何 `feature:*`** —— 设置页 P-14 住在 `:feature:settings`，本模块**不能**依赖它；「进设置页 / 进关于页」由 app 壳层（`:app`）用 `onOpenSettings` / `onOpenAbout` 两个回调接上 |
| 职责 | 个人信息页（P-21）：本机用户信息区（默认头像 + 可编辑昵称）、累计统计（已完成次数 / 总里程 / 总爬升 / 总时长）、「设置」入口回调（P-14）、**「关于」入口回调（P-15，v1.15 由设置页迁入）** |

**依赖清单**（`feature/profile/build.gradle.kts`）

| 依赖 | 用途 |
| --- | --- |
| `:core:designsystem` | `GhColors`（卡片 / 文字色） |
| `:core:model` | 预留（当前无直接使用） |
| `:core:resources` | `prof_*` 字符串 |
| `:core:data` | `TripRepository`（累计统计的**唯一**数据源） |
| `:core:database` | `TripSummaryRow`（VM 内映射 UI 模型） |
| `:core:datastore` | `SettingsRepository`（本机昵称 `profile_nickname`） |
| `:core:common` | `Formatters`（距离 / 爬升 / 时长格式化）+ `DisplayUnitProvider`（单位变更时重算） |

**统计口径**：`TripRepository.observeSummary()` → `TripDao.observeSummary()`（`WHERE status = 'FINISHED'`）—— 与 P-10 记录列表页**同一个查询**，因此两处数字**永远一致**（不另写一套汇总查询）。

**状态契约（v1.15，D-45）**：`ProfileUiState` 是**三个源的 `combine` 产物** —— 昵称（`settings.map { it.profileNickname }`）+ 汇总（`observeSummary()`）+ 单位（`DisplayUnitProvider.unitsFlow`）。**任一源变化都重新产出整个 state**。⚠ **不要**改成「内部 `MutableStateFlow` + 某个别的触发器顺带 `recompute()`」的写法：那样会出现「内部值更新了、界面没刷新」的中间态（2026-11-11 真机：保存昵称毫无反应、重进页面仍是「未设置」，见 §9.3 D-45）。昵称规范化统一走 `:core:datastore` 的纯函数 `normalizeNickname(raw)`（去首尾空白 + `take(MAX_NICKNAME_LENGTH)`），输入框侧同限长。

#### 2.1.3 可穿戴健康设备接入层 `:core:wearable`（可穿戴健康设备 F-WEAR-01，＋设计补充）

可穿戴健康设备（戒指 / 手环 / 手表）接入是**厂商中立**的一层：领域模型、能力模型、驱动 SPI 与三个纯策略放
`:core:wearable`（路径 `core/wearable`，包名 `com.gohiking.core.wearable`），**具体型号由「驱动」适配**。

| 项 | 说明 |
| --- | --- |
| 模块 | `:core:wearable`（路径 `core/wearable`） |
| 依赖方向 | **只依赖 `:core:common`**；**不依赖 `:core:database`**（领域与驱动保持纯逻辑，可 JVM 单测） |
| 职责 | 能力模型（`HealthCapability`）、领域模型（`HealthSample` / `HealthPoint` / `HealthSummary`）、连接状态（`DeviceConnectionState` / `DeviceReason`）、驱动 SPI（`HealthDriver` / `DeviceSession`）、三个纯策略（`ClockSyncPolicy` / `FreshnessPolicy` / `HealthSamplingPolicy`）、各厂商驱动（含 JRing 私有协议驱动） |

**依赖清单**（`core/wearable/build.gradle.kts`）

| 依赖 | 用途 |
| --- | --- |
| `:core:common` | `GhResult` / `GhError`（发现与连接失败的**返回值**而非异常） |
| `libs.kotlinx.coroutines.android` | `Flow` / `callbackFlow` / `awaitClose`（BLE 通知流） |
| `libs.javax.inject` + `libs.hilt.android` + `ksp(libs.hilt.compiler)` | DI 装配（`BluetoothModule`） |
| `libs.timber` | 日志 |
| `testImplementation(libs.junit4)` / `testImplementation(libs.kotlinx.coroutines.test)` | 纯策略与协议编解码的 JVM 单测 |

> ⛔ **不依赖 `:core:database`**：健康样本的落库由 `:core:data` 编排（§2.1 依赖图 + D-59）。若将来发现需要反向依赖，说明**编排放错了地方**，应改在 `:core:data`。

**界面侧（D-86）**：健康设备的跨屏组件住在 `:core:designsystem`（`component/wear/`）—— `WearStatusLine` / `WearStatusPill` / `WearMetricBlock` / `WearCapabilityRow` / `WearLabels`，把「状态 → 图标 + 颜色 + 短句」的映射收敛成**一份**，三屏（记录页 / 设备列表 / 设备详情）只写布局。因此 `:core:designsystem` 新增 **`api(project(":core:wearable"))`**（组件的公开签名暴露 `DeviceConnectionState` / `DeviceReason` / `HealthCapability`；用 `implementation` 会让 feature 编译期看不到这些类型）。

### 2.2 各 core 模块公开接口一览

| 模块 | 公开接口（供 feature 使用） | 内部实现 |
| --- | --- | --- |
| `:core:model` | 纯数据类：`Trip` / `TrackPoint` / `Marker` / `MarkerType` / `PlannedRoute` / `PlannedLeg` / `Waypoint` / `MediaItem` / `TripStats` / `AlertSettings` / `AppSettings` | 无 |
| `:core:common` | `GhResult` / `GhError` / `ErrorTextMapper` / `DispatchersProvider` / 单位换算 `UnitFormatter` / 时间格式化 `TimeFormatter` / `GeometryUtils` | 无 Android 依赖 |
| `:core:resources` | 所有 `strings_*.xml` / `plurals.xml` / `arrays.xml`（中英双语） | 无代码 |
| `:core:designsystem` | `GhTheme` / `GhColors` / `GhTypography` / 通用组件：`GhTopAppBar` `GhButton` `GhCard` `GhListItem` `GhSwitchItem` `GhSliderWithInput` `GhEmptyState` `GhToastHost` · **健康设备跨屏组件**：`WearStatusLine` `WearStatusPill` `WearMetricBlock` `WearCapabilityRow` `WearLabels`（状态→图标/颜色/短句的唯一映射，见 D-86） | 无 |
| `:core:database` | `GhDatabase` / **10 个 DAO**（§3.2：Trip / TrackPoint / Marker / PlannedRoute / Media / RecordingState / ElevationCache / **BlindWalk** / HealthSample / **SleepNight** + **SleepSegment**；MediaDao 同管 media_ref 与 media_index 两表）/ `Converters` | Room 注解代码 |
| `:core:datastore` | `SettingsRepository`（接口）→ `Flow<AppSettings>` + 各 setter | Preferences DataStore |
| `:core:location` | `LocationProvider` / `AltitudeFuser` / `StepCounterProvider` / `CoordinateConverter` / `TrackSampler` | 高德定位 + Fused 备源 + 传感器 |
| `:core:elevation` | `ElevationRepository`：`suspend fun query(points: List<LatLng>): GhResult<List<Double?>>` | 三级降级（见 §4.11） |
| `:core:map` | `GhMapView`（Composable）/ `MapController` / `AmapPrivacyGate` / `LayerRenderer`（轨迹、线路、标记、聚合） | 高德地图 SDK 封装 |
| `:core:wearable` | `HealthDriver` / `DeviceSession`（驱动 SPI）/ `HealthCapability` / `HealthSample` / `HealthPoint` / `HealthSummary` / `DeviceConnectionState` / `DeviceReason` / `ClockSyncPolicy` / `FreshnessPolicy` / `HealthSamplingPolicy` | 厂商中立接入层；各厂商驱动在 `driver/<vendor>/` 子包 |
| `:core:data` | `TripRepository` / `PlannedRouteRepository` / `MediaRepository` / `ExportEngine` / `ImportEngine` / `RecordingSession`（单例 Holder） | 所有 Impl |
| `:core:wearable` | `MetricClass`（**16 项**指标全集；血压项 = **`BLOOD_PRESSURE`**）/ `MetricFamily`（数据族）/ `mergeSleepNights`（睡眠区间仲裁）/ `sleepflow/SleepNightSink`（→ `core:data` 的睡眠落库出口；⚠ **本轮从 `driver/huawei/sleepflow/` 搬到中立包 `com.gohiking.core.wearable.sleepflow`**，见下两行）/ `driver/deadline/ProtocolDeadline` + `ScheduledProtocolDeadline` + `ProtocolWallClockBudget` / `sleep/SleepStageResolver`（含生产入口 `resolveStagedNights`）/ `sleep/SleepStageInputs` / **`arbitration/PhoneHealthSources`**（⚠ 本轮由 `core:data` **下沉**到这儿 ⇒ 消除 `core:designsystem → core:data` 的**分层倒置**）/ **`domain/SleepStage.ASLEEP`**（⚠ 第五档「**睡眠中（深浅未分）**」⇒ 未标定时**只产这一档** ⇒ 见 D-148）（`SleepStateSegment` / `SleepStateParseResult` / `SleepAccRecord` / `SleepPpgRecord` / `SleepDataParseResult` —— **厂商无关**，通用层不再反向 import 厂商私有包）/ `arbitration/FusedSource` + `SourceKind.FUSED` + `FusionMethod` / `domain/SleepStagePriority.kt` 的 `EDITABLE_SLEEP_STAGES` / `sleepStagePriorityOf` / `sleepStagePriorityWireOf`（⚠ 睡眠阶段优先级**可由用户排** ⇒ 见 **D-151**） | 审查修复 STD-3-02 / STD-3-03 / STD-3-08 / SPC-3-01 / STD-1-03 |
| `:core:wearable` | **`driver/luckring/`**（LuckRing 智能戒指 = **第二可穿戴来源**，`vendorId = "luckring"`）—— 协议常量与枚举 `LuckRingProtocol` / `LuckRingCmd` / `LuckRingDataType` / `LuckRingAck`；字节工具 `LuckRingBytes`；组帧拆帧与重组 `LuckRingFrameCodec` / `LuckRingSubFrame` / `LuckRingMessage` / `LuckRingReassembly` / `LuckRingReassembler`；睡眠载荷 `LuckRingSleepCode` / `LuckRingSleepStride` / `LuckRingSleepEvent` / `LuckRingSleepStageSegment` / `LuckRingSleepSession` / `LuckRingSleepPayload` / `LuckRingSleepParser` / `LuckRingSleepMapper` / `LuckRingSleepAccumulator`；测量与时间同步解析 `LuckRingMeasurementFrame` / `LuckRingHeartRate` / `LuckRingSpO2` / `LuckRingTemperature` / `LuckRingBloodPressure` / `LuckRingBattery` / `LuckRingDeviceInfo`（`LuckRingMeasurements.kt`）/ `LuckRingTimeSyncPayload`（`LuckRingTimeSync.kt`）；MIX_INFO `LuckRingMixInfo` / `LuckRingMixProperty` / `LuckRingMixPropertyId`（`LuckRingMixInfo.kt`）；GATT 发现 `LuckRingGattDiscovery`；链路 `LuckRingLink`；会话 `LuckRingHealthSession`（`internal`）；驱动 `LuckRingHealthDriver`；探针 `LuckRingProbe` / `LuckRingProbeRunner` | **厂商私有包**（**协议字节只在此处**）；传输层**复用通用 BLE 层**、**不新增 GATT 客户端**（边界见 WEARABLE-HEALTH-DEVICE §5.2，本条登记见 D-140） |
| `:core:wearable` | `driver/ble/BleGattClient.kt` 里的 `BleWriteType` + `driver/ble/resolveWriteType(specWriteType, characteristicProperties)` | 通用 BLE 层的**写类型解析**（**厂商无关**）：调用方给的是**期望**、最终生效的类型按**特征自身属性**向下兼容降级（只支持无响应写 ⇒ 有响应写自动降级成无响应写）；特征**完全不可写** ⇒ 解析结果是 `null`（写不进去、**不抛异常**） |
| `:core:wearable` | ⚠ **`sleepflow/SleepNightSink`** —— **本轮从 `driver/huawei/sleepflow/` 搬到中立包** `com.gohiking.core.wearable.sleepflow` | **接口体与成员逐字未改**（`onNights(nights, tzOffsetMinutes)` / `NONE` 一字未动），只在 KDoc 里多了一句「**本接口与厂商无关，任何睡眠来源驱动都可实现**」。**为什么必须搬**：它是**跨厂商契约**（`core:wearable` → `core:data` 的**唯一**通道）⇒ LuckRing 去 import 华为包会造出假的「**厂商 → 厂商**」依赖边 ⇒ 破坏「**新增厂商不牵动别的厂商包**」的纪律（本条登记见 D-141） |
| `:core:database` | DAO 共 **10 个**（本轮补 `SleepNightDao` / `SleepSegmentDao`；⚠ `BlindWalkDao` 自 v4 起就在，**别漏计**）—— ⚠ `:core:data` 只经 Repository 接口访问，**feature 层不得直接依赖** | 审查修复 STD-7-05 / SPC-8-03 |
| `:core:data` | `repository/SleepRepository`（⚠ **本轮从 `core.data.sleep` 迁到 `core.data.repository`**，实现仍在 `impl/sleep/`）/ `repository/HealthRepository` / `impl/health/DatastoreDeviceCredentialSource` / `impl/health/DatastoreHuaweiAccountIdSource` | 审查修复 STD-6-08 / SPC-6-08 / SPC-1-04 |
| `:core:designsystem` | `WearMetricCatalog` / `WearMetricEntries` / `WearLabels`（⚠ **单位映射只留一份** —— F-WEAR-36 ⑤） | 审查修复 STD-7-05 / SPC-7-11 |
| `:core:common` | `GhTimberTree`（logcat tag 全局归一到外层类名） | 审查修复 STD-7-05 |
| `:core:wearable` | ⚠ **本条登记的是「接口形态与落点」**（实现分批落地，本表**不写成「已存在」**）—— `driver/StableDeviceKey.kt`（**稳定身份派生纯函数** + 稳定身份来源枚举；⚠ **兜底方案**（真机验证地址会变才启用；**本轮不落地**））/ `driver/StableDeviceKeyProvider.kt`（**接口**：`core:wearable` **声明**、**实现落 `core:data`** —— 绑定槽位 UUID 需持久化，驱动层不碰 DataStore；⚠ **兜底方案**（真机验证地址会变才启用；**本轮不落地**））/ `domain/ScannedEndpoint.kt`（**扫描端点的领域类型**：`vendorId` / `address` / `name`（⚠ **广播名、每次都可能变** ⇒ **不是身份**）/ `rssi`（⚠ **只做相对强弱比较**、**不落库、不导出精确 dBm**）/ `deviceToken`（**可选**设备级令牌，预留「是不是已登记的那台」判定））/ `driver/bt/ScanEndpointCache.kt`（**地址 → 扫描元数据**缓存，带 **TTL** ⇒ **bond 列表 ∪ 扫描缓存** 是元数据的**第二来源**） | **落点见 D-142 / D-143**；⚠ `dt=25`（BTEDR 地址）的解析类**最终签名不在本轮登记** —— 载荷布局**待真机取证**后再补 |
| `:core:wearable` | ⚠ **本条登记的是「接口形态与落点」**（实现分批落地，本表**不写成「已存在」**）—— `HealthDriver` SPI 增 `supportsScanning: Boolean`（默认 **false** ⇒ **不扫描的驱动一行都不用改**）/ `scanNearby(timeoutMs: Long): List<ScannedEndpoint>`（默认返回空列表；**只收广播、零 GATT 连接**）；`HealthDriverRegistry` 增 `discoverScanned(timeoutMs: Long): List<ScannedEndpoint>`（**只跑 `supportsScanning` 为 true 的驱动**） | **落点见 D-142**；广播判据是**厂商私有** ⇒ 判据留 `driver/<vendor>/`，编排层只拿**统一类型**；⚠ `metaOf` **必须合并扫描缓存**（否则扫到的设备不在 bond 列表 ⇒ 必然 `NOT_PAIRED` ⇒ **一台都连不上**） |
| `:core:wearable` | ⚠ **本条登记的是「接口形态与落点」**（实现分批落地，本表**不写成「已存在」**）—— **血压能力位**：`domain/HealthCapability.kt` 增 **`BLOOD_PRESSURE`**（⚠ **枚举名已与代码侧一致**；⚠ **只由设备显式上报血压才声明** —— 设备不提供 ⇒ **不声明** ⇒ 界面**收起**该项）；**血压指标项**：`arbitration/MetricClass.kt` 增 **`BLOOD_PRESSURE`**（`MetricClass` 共 **15 项**、血压为**第 16 项**；⚠ **勿与 `PRESSURE`（= 气压）混淆** ⇒ **两个不同的量**）；⚠ **呈现侧按「本次是否有数据」过滤**（**能力位 ≠ 呈现** ⇒ 无数据 ⇒ **该指标项收进「N 项无数据」折叠行**、**可手动展开**）⇒ ⚠ **能力位与显示元数据仍进体系**（**标准数据必须支持** ⇒ 标签 / 单位 / 图标 / 分组齐备）⇒ ⇒ **等某个来源能产出时自然显示** | **落点见 D-145**；⚠ 血压**只接受设备显式上报的字段**（协议侧解析件已有：`driver/luckring/` 的 `parseBloodPressure` / `LuckRingBloodPressure`）⇒ ⇒ **禁止**任何形式的**推算 / 插值 / 默认值填充**；⚠ 血压**不参与**睡眠评分 / 睡眠效率 / 任何派生指标（仓内当前**没有**睡眠评分实现 ⇒ 本条**明确不接入**）；⚠ **本轮落库不做**（**双值 schema 未定** —— 收缩压 / 舒张压是**两个值**，现有 `health_sample` 的「**能力 + 窗口 + 单标量**」**装不下** ⇒ ⇒ **不进健康样本表、不进导出的健康数据段**、**不改 DB / 不加 Room 迁移**）；⚠ **收起无需新逻辑**（复用既有「**无数据 ⇒ 收进折叠行**」路径）⇒ ⚠ **不做「睡眠那种永远占位」**（血压**取不到 ⇒ 收进折叠行**、**不单独占一行**） |
| `:core:wearable` | ⚠ **本条登记的是「接口形态与落点」**（实现分批落地，本表**不写成「已存在」**）—— **睡眠专属的「来源可产阶段集合」**：`sleep/SleepStageSupport.kt` 新增 `data class SleepStageSupport(producibleStages: Set<SleepStage>)` + `fun sleepStageSupportOfVendor(vendorId: String?): SleepStageSupport?` + `fun sleepStageSupportOf(sourceId: String?): SleepStageSupport?`（⚠ 解析走 `DataSourceId.fromWire` 取第 2 段 vendorId；⚠ **返回 `null` = 未知来源 = 不作任何断言** ⇒ 调用方**必须**当「**四档全可产**」）；`driver/huawei/sleep/HuaweiSleepStageSupport.producibleStages`（⚠ **随标定状态变**：未标定 ⇒ ∅ / 已标定 ⇒ {深睡, 浅睡, 清醒}，⚠ **永不 REM**） | **落点见 D-146**；⚠ **不复用** `HealthCapability` / 驱动 `VERIFIED_CAPABILITIES` / 华为官方位图（⚠ **粒度不对且稀疏** ⇒ 用它们会**误伤**）；⚠ **不落库**（**零 Room 迁移** ⇒ 读时由 `sourceId` 推导）；⚠ **LuckRing 的集合由阶段产出代码推导** ⇒ **单测从生产代码算真值对拍**（人改产出代码没改表 ⇒ **测试红** ⇒ **不会漂**） |
| `:core:data` | ⚠ **本条登记的是「接口形态与落点」**（实现分批落地，本表**不写成「已存在」**）—— `SleepNightRecord` 增**计算属性** `stageSupport: SleepStageSupport?`（⚠ **不落库** ⇒ 由 `night.sourceId` **现场推导** ⇒ ⇒ **构造签名不变** ⇒ 既有构造点**零改动**；⚠ **能力跟着来源走** ⇒ 来源换了 ⇒ 能力自动跟着换、**不会过期**） | **落点见 D-146**；⚠ **能力并集必须在「夜融合前」算**（`SleepNightMerger` 会把夜级 `sourceId` 换成 `FUSED` ⇒ 融合后再查表**必为「未知」** ⇒ ⇒ **会把清醒漏回来**） |
| `:feature:health` | ⚠ **本条登记的是「接口形态与落点」**（实现分批落地，本表**不写成「已存在」**）—— `SleepDayUiModel` 增 `producibleStages: Set<SleepStage>`（⚠ 默认 = **四档全可产** = fail-safe ⇒ **一档都不灰**）；图例档位 = **四档恒列出**（`SLEEP_STAGE_LEGEND_ORDER`）＋ **灰档集合**由**纯函数**算（⚠ **灰 ⇔ ( 来源产不出 ) ∧ ( 这一晚也没有该档 )** ⇒ ⚠ **产得出 ⇒ 不灰**、⚠ **这一晚真出现 ⇒ 也不灰**（数据优先）；⚠ **整晚无阶段 ⇒ 一档都不列**（既有降级形态）） | **落点见 D-146**；⚠ **置灰机制不退役**（「（不可得）」后缀 + 灰化 ⇒ ⚠ **沿用既有文案键 `health_sleep_stage_unavailable_suffix`** ⇒ **零新增文案、零删文案**、**零新增视觉语言**）；⚠ **泳道**：**DEEP / LIGHT / AWAKE 固定预留**（⚠ AWAKE 恒 6dp）；**REM 按这一晚实际有的画**（不预留空层）；⚠ **不可得档的泳道块用中性灰**（与图例置灰色同一个值 ⇒ 图与图例对得上） |

#### 2.2.1 盲步相关的新增公开接口（盲步 F-BLIND-01，＋设计补充）

| 模块 | 新增公开接口 | 说明 |
| --- | --- | --- |
| `:core:common` | `TtsSpeaker` | 2026-11-10 由 `feature/recording` **上移**到 `core/common/tts/TtsSpeaker.kt`（**纯移动，不改逻辑**）。只用 Android framework 类，**无新增 Gradle 依赖**。因 `TextToSpeech` 在 JVM 单测不可用，**不写单测**，改真机验证（见 §9.3 D-31） |
| `:core:common` | `TtsStyle` / `TtsStylePreset` | 2026-11-11 语音播报测试（F-SET-07）新增。**纯 Kotlin、无 Android 依赖** → 可 JVM 单测（`TtsStyleTest`，8 条）。音调 / 语速两个维度（平台保证所有引擎可用），越界值显式夹到 0.5–2.0；`TtsStylePreset` 三档预设（正常 / 沉稳 / 轻快），其中「正常」= **不施加任何调整**（沿用引擎默认，作为对比基准） |
| `:core:common` | `TtsVoiceInfo` / `TtsSpeakOutcome` / `TtsEngineState` / `TtsPlaybackState` | 2026-11-11 新增。`TtsVoiceInfo` 是 `android.speech.tts.Voice` 的**平台无关视图**（音色**运行时枚举、不落盘**，因音色集合因设备而异）；**带 `id` 复合标识**（音色名 + 语言）—— 引擎的音色名会重复，真机上三个音色 name 都是 `zh`（D-52）。`TtsSpeakOutcome` 是 `TtsSpeaker.speak()` 的返回值（提醒链路忽略 → 静默降级不变；试听链路消费 → 可见反馈）。`TtsPlaybackState`（IDLE / PLAYING）表示**播放生命周期** —— `SPOKEN` 只说明「已交给引擎」，不说明「还在播」（D-52） |
| `:core:model` | `WalkType` | `NORMAL` / `BLIND` / `UNKNOWN`；带 `fromWire()`，未知值降级为 `UNKNOWN`（DEV §3.3 的枚举约定） |
| `:core:model` | `BlindMoveMode` | `WALK` / `BIKE` |
| `:core:model` | `BlindTargetKind` | `COORDINATE` / `POI` / `REVERSE_GEOCODE` |
| `:core:model` | `BlindTarget` | 盲步目标数据类，字段见下 |
| `:core:model` | `LatLngValue` / `RouteTurn` | 2026-11-14 新增（D-53）。`LatLngValue` 是**可序列化的坐标对**（`@Serializable`）—— `BlindTarget.pathPoints` 与 `BlindContext.pathPoints` 都要随 JSON 落盘，故不能直接用高德的 `LatLng`（不可序列化）。`RouteTurn` 是**转弯枚举**（`STRAIGHT` / `SLIGHT_LEFT` / `LEFT` / `SHARP_LEFT` / `SLIGHT_RIGHT` / `RIGHT` / `SHARP_RIGHT` / `UTURN`），供 UI 与语音文案映射 |
| `:core:location` | `RouteGeometry` / `RouteFollower` / `RouteReading` | 2026-11-14 新增（D-53）。`RouteGeometry` 是**纯几何函数**（投影到折线 / 取前方引导点 / 判定转弯），无状态、可 JVM 单测；`RouteFollower` 是**有状态跟随器**（吃当前位置，吐 `RouteReading`）。`RouteReading` 含 `alongRouteM` / `remainingM` / `lateralOffsetM` / `offRoute` / `lookaheadBearingDeg` / `turn` / `distanceToTurnM`。放在 `:core:location` 而非 `:core:map` 的原因：**`core:data` 不得依赖 `core:map`**（§2.1 依赖方向），故纯几何必须下沉到两者都能依赖的 `:core:location` |
| `:core:map` | `ProviderLocationSource` | 2026-11-14 新增（D-54）。把全局 `LocationProvider` 的定位流桥接到高德「我的位置」图层（`com.amap.api.maps.LocationSource`），**供数方与首页同款**（蓝点 + 精度圈 + 方向旋转）。⚠ **不管理 provider 生命周期**（`activate` 不 start、`deactivate` 不 stop）—— 启停归**持有者**（首页由页面自己的 `startFixCache/stopFixCache` 管，盲步行走页由 `RecordingSession` 管）；否则地图图层关掉时会把**正在进行的记录采样一起冻住**。原为 `:app` 的 private 类，`feature/*` 用不到，故下沉到 `:core:map` |
| `:core:data` | `RecordingSession.locationProvider` / `locationFixes` | 2026-11-14 新增（D-54）。前者暴露底层定位源（供盲步页接蓝点图层），后者是**实时定位流**（1 Hz，`recording` 期间才有数据）。与 `session.samples` 的区别：`samples` 经 `TrackSampler` 的「位移 < 3 m 不入库」过滤，是**轨迹采样点**；`locationFixes` 是**原始定位**，站着不动也有 —— 「地图实时跟随」必须用后者 |

```kotlin
data class BlindTarget(
    val lat: Double,                 // GCJ-02
    val lng: Double,                 // GCJ-02
    val label: String?,              // POI 名；可能为 null
    val kind: BlindTargetKind,
    val startLat: Double,            // GCJ-02
    val startLng: Double,            // GCJ-02
    val straightDistanceM: Double,   // 生成时的直线距离（米）
    val pathDistanceM: Double?,      // 规划路径长度；不可达时为 null（绝不写 0）
    val pathPoints: List<LatLngValue> = emptyList(), // 规划路径折线（导航用；无规划路径时为空）
    val seed: Long,                  // 随机种子（可复现）
    val mode: BlindMoveMode,
)
```

> `WalkType` / `BlindMoveMode` / `BlindTargetKind` 三个枚举**落库一律为 String**（`walkType` / `targetKind` / `mode` 三列），与 `MarkerType` / `StepSource` 等既有枚举同一套路（DEV §3.3）。
>
> `pathPoints` 是 **v0.6.3 新增**（D-53）：**高德步行路径规划返回的折线**（不含导航 SDK 的分段步骤 —— 现有 API 无 steps），用于**沿路径引导箭头 / 转弯提示 / 已走距离**。有默认值 → 旧 `blindContextJson` 仍可反序列化。

### 2.3 Hilt 依赖注入图

```kotlin
// :core:common
@Module @InstallIn(SingletonComponent::class)
object DispatchersModule {
    @Provides @IoDispatcher fun io(): CoroutineDispatcher = Dispatchers.IO
    @Provides @DefaultDispatcher fun default(): CoroutineDispatcher = Dispatchers.Default
    @Provides @ApplicationScope fun appScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
```

| 绑定 | Scope | 说明 |
| --- | --- | --- |
| `GhDatabase` | `SingletonComponent` | `Room.databaseBuilder(...).addMigrations(*Migrations.ALL)` |
| 各 DAO | `SingletonComponent` | 从 `GhDatabase` 提取 |
| `SettingsRepository` | `SingletonComponent` | DataStore 单例 |
| `LocationProvider` | `SingletonComponent` | 高德为主、Fused 为备（运行时按 §6.2 切换） |
| `RecordingSession` | **`SingletonComponent`（关键）** | 记录过程中的**唯一可变状态源**，Service 与 ViewModel 共享（见 §6.1） |
| `ElevationRepository` | `SingletonComponent` | 内含 LruCache 与 DB 缓存 |
| `ExportEngine` / `ImportEngine` | `SingletonComponent` | 无状态，线程安全 |
| `Clock` / `IdGenerator` | `SingletonComponent` | 便于测试注入假实现 |
| 各 `XxxRepository` | 无 Scope（每次新建） | Impl 无状态，只持 DAO + 数据源 |

> **测试性要求**：所有 `Clock`、`IdGenerator`、`LocationProvider`、`StepCounterProvider`、`ElevationRepository`、`AltitudeFuser`、`AlertEngine` 必须可被替身（fake）替换，否则 §8.2 的单元测试无法写（AltitudeFuser / AlertEngine 有逐场状态，§8.8 必须有 Fake）。

### 2.4 线程与并发模型

| 场景 | 线程/调度器 | 说明 |
| --- | --- | --- |
| UI 渲染 | Main | Compose |
| Room 读写 | `Dispatchers.IO` | 全部挂起函数，无阻塞主线程 |
| 定位回调 | 高德回调线程 → `channelFlow` | 立即转成 Flow，不在回调里做重活 |
| 传感器回调 | `SensorManager` 回调线程 → `Flow` | 气压计、计步、加速度计 |
| 算法计算（融合、抽稀、聚类） | `Dispatchers.Default` | 数据量大，禁止在 Main |
| 导出/导入 | `Dispatchers.IO` + `LimitedParallelism(1)` | **串行**，避免并发写同一文件 |
| 地图覆盖物更新 | Main（高德 SDK 要求） | 数据在 Default 算好后 `withContext(Main)` 提交，**每帧最多一次批量提交** |

**单一可变状态源规则**：记录过程中的实时状态只有一个持有者 —— `RecordingSession`（`@Singleton`，内部 `MutableStateFlow<RecordingState>`）。前台服务、记录页 ViewModel、通知栏都**只读**它，只能通过它暴露的方法改。禁止各处各自维护一份计时器/距离。

---

## 3. 数据层设计

### 3.1 Room 数据库版本与迁移策略

| 项 | 值 |
| --- | --- |
| 数据库名 | `gohiking.db` |
| 版本 | **12**（迁移链 `MIGRATION_1_2` → `MIGRATION_2_3` → `MIGRATION_3_4` → `MIGRATION_4_5` → `MIGRATION_5_6` → `MIGRATION_6_7` → `MIGRATION_7_8` → `MIGRATION_8_9` → `MIGRATION_9_10` → **`MIGRATION_10_11`** → **`MIGRATION_11_12`**，见 §3.1.2）|
| 导出 schema | 开（`room.schemaLocation`），schema JSON 提交到仓库 `:core:database/schemas/` |
| 迁移策略 | **禁止 `fallbackToDestructiveMigration`**（PRD 9.5「数据属于用户」，销毁迁移不可接受） |
| 首次迁移时点 | v1.1 起，每加一次表/字段就 +1 版本并写一个 `Migration` |

```kotlin
val MIGRATIONS: Array<Migration> = arrayOf(
    // v1.1 时在此追加，例如：
    // object : Migration(1, 2) {
    //     override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE trip ADD COLUMN weather TEXT") }
    // }
)

Room.databaseBuilder(context, GhDatabase::class.java, "gohiking.db")
    .addMigrations(*MIGRATIONS)
    .build()
```

**迁移自测要求**：每次加迁移，必须同时加一个 `MigrationTestHelper` 测试（`MigrationTest_1_2`），用旧版本 schema JSON 建库 → 迁移 → 断言数据未丢失。

#### 3.1.1 对 PRD 7.1 的补充：新增三张表（＋设计补充）

PRD 7.1 定义了 8 张表，但有三处**没有表承载**，本节补齐（已登记 §9.3）：

**① `recording_state`（单行状态快照）** —— 承载 `F-REC-09`（崩溃恢复）与 PRD 9.6「每 10 秒持久化一次状态」

```
recording_state（恒为 1 行，id 固定 = 1）
├── id                INTEGER PK (恒为 1)
├── tripId            TEXT       未完成的记录 id
├── status            TEXT       RECORDING / PAUSED
├── startedAt         INTEGER
├── lastPausedAt      INTEGER    可空
├── accumulatedPausedMs INTEGER
├── currentSegment    INTEGER
├── distanceM         REAL       已累计距离（用于恢复后继续累加）
├── ascentAccumM      REAL       爬升累加器当前值
├── descentAccumM     REAL       下降累加器当前值
├── lastDistanceMarkM REAL       距离提醒上次触发的累计值
├── lastAscentMarkM   REAL       海拔（爬升）提醒上次触发的累计值
├── lastDescentMarkM  REAL       海拔（下降）提醒上次触发的累计值
├── stepAtStart       INTEGER    计步传感器基准值（-1 = 不可用）
├── stepSourceUsed    TEXT
├── hasBarometer      INTEGER
├── altitudeRefM      REAL       海拔融合基准 altRef
├── pressureRefHpa    REAL       气压计基准
├── statAnchorM       REAL       统计累加器锚点海拔（3m/10m 阈值法；恢复时回灌，否则恢复后统计有偏差）
├── markAnchorM       REAL       打点累加器锚点海拔（100m 阈值法；恢复时回灌）
├── movingSecBySegmentJson TEXT   逐段运动秒数 JSON（key=segmentIndex；暂停时长无法从轨迹点反推，必须逐段落库，见 §4.12）
└── updatedAt         INTEGER
```

> 恢复流程：App 启动时查 `recording_state`，存在则提示「检测到未结束的记录，是否恢复？」→ 恢复 = `RecordingSession.rebind(tripId)` 并新建 segment（单例不重建，见 §6.6）（**绝不把恢复点与中断点连线**，否则出现假直线，违反 PRD 9.6「不产生跳变直线」）。

**② `media_index`（媒体库扫描缓存）** —— 承载 `F-MEDIA-09`（扫描结果缓存，避免每次全量扫描）

PRD 7.1 的 `media_ref` 是「**已关联到某条记录**的媒体引用」，而 `F-MEDIA-01/09` 需要的是「**全库扫描索引**」，两者不是一回事。

```
media_index（全库媒体索引，独立于 trip）
├── mediaStoreId   INTEGER     MediaStore 的 _ID
├── mediaType      TEXT        IMAGE / VIDEO
├── dateModifiedMs INTEGER     MediaStore 的 DATE_MODIFIED（增量扫描指纹，见下方「扫描增量策略」）
├── uri            TEXT
├── dateTakenMs    INTEGER
├── latWgs84       REAL        可空（原始 WGS-84）
├── lngWgs84       REAL        可空
├── latGcj02       REAL        可空（转换后，供地图直接用）
├── lngGcj02       REAL        可空
├── isApproximate  INTEGER     是否模糊位置（未授 ACCESS_MEDIA_LOCATION）
├── scanTrusted    INTEGER     本行位置结论是否可信（本次扫描是否持有 ACCESS_MEDIA_LOCATION；v6 新增）
├── durationMs     INTEGER     视频时长
├── sizeBytes      INTEGER
├── indexedAt      INTEGER
```
**主键：复合主键 `(mediaStoreId, mediaType)`** —— MediaStore 的 `_ID` 在 `images` 与 `video` 两张表里各自唯一、可能重号，必须带上 `mediaType` 才唯一。
**索引**：`media_index(dateTakenMs)`（时间筛选/缩略图条用）。`latGcj02, lngGcj02` 索引**暂不建**——§3.2 现有查询没有按坐标过滤的消费方，白付写入与存储成本；照片地图若做「视野范围查询」（v1.1+）再加回。

> **为什么必须是主键，不能只是唯一索引**：Room 的 `@Upsert` 依据**主键**判定「插入还是更新」。若把 `(mediaStoreId, mediaType)` 只声明为唯一索引，`@Upsert` 无法识别冲突，写入会抛约束异常。这是本项目自查发现的内部矛盾（见 §9.5-A2）。

**扫描增量策略**：以 `MediaStore` 的 `DATE_MODIFIED` 与已索引的 `(mediaStoreId, mediaType)` 比对，只处理新增/变更项；提供「重新扫描」入口（照片地图页右上角 ↻，`MediaRepository.rescan(context, force = true)`）。

> ⚠ **增量比对的第二个条件：`scanTrusted`（v6 新增）** —— 跳过一行**必须**同时满足「文件没变」与「上次扫描的位置结论可信」。
> Android 10+ 未授 `ACCESS_MEDIA_LOCATION` 时，系统会**隐藏**照片里的位置（MediaStore 的经纬度列取不到、EXIF 的 GPS 标签被抹掉）——
> 这种「没读到」**不等于**「这张照片没有位置」。若只看 `dateModifiedMs`，那批空位置会被**永久缓存**：用户后来授权了权限，
> 扫描仍把这些行跳过，照片地图就一直显示「未找到带位置信息的照片或视频」（2026-11-10 真机反馈）。
> 因此落库时记下「本次扫描是否持有精确位置权限」，不可信的行下次一律重读。判定抽成纯函数
> `MediaScanner.canSkipExifRead()`，有 JVM 单测覆盖（`MediaScannerSkipTest`）。

**⚠ 扫描的内存与落库纪律（v1.20，`F-MEDIA-08`）** —— 2026-11-10 真机：7000 多张照片进照片地图页即崩溃，**再次进入仍然崩溃**。两条纪律：

| 项 | 做法 | 为什么 |
| --- | --- | --- |
| **读 EXIF 只读文件头** | `openFileDescriptor(uri, "r")` + `ExifInterface(FileDescriptor)`（首选）；不可寻址 FD 时降级 `openInputStream` + `ExifInterface(InputStream)` | `ExifInterface(InputStream)` 拿到的是流，只能从头顺序读；照片动辄几 MB 到十几 MB，七千张顺序读一遍就是几十 GB 的堆分配与 GC 压力。`FileDescriptor` 走**可寻址**路径，只读头部 EXIF 段（GPS 标签本来就在头部） |
| **分批落库** | 每 `WRITE_BATCH_SIZE` = 200 条 `upsertIndex` 一次，不再攒完七千条一次写 | 内存峰值有界；且**扫描中途挂掉时已扫过的部分已经落库**，下次进入靠增量比对只补没扫完的那几张 —— **不会重演整轮扫描、也就不会重演那次崩溃** |
| **删除同步批量** | `MediaDao.deleteIndexBatch(ids, mediaType)`（按类型一次 `IN` 查询），不再一条一条删 | 用户删掉几千张照片就是几千次独立事务，在真机上卡几十秒 |

> ⚠ **Room 版本不变**（仍是 v6）：本节只改扫描流程，**不改 `media_index` 表结构**，不需要迁移。

**WGS-84 与 GCJ-02 都存**：转换有成本，且地图展示要求 GCJ-02、导出要求按用户选择（PRD 4.3、`F-IO-08`）。两列都存，避免每次渲染都算。

**③ `elevation_cache`（高程查询缓存）** —— §4.10 的高程三级降级要求「结果落本地缓存」，且该节代码引用了 `ElevationCacheDao`，但 PRD 7.1 与本文档 §3 此前都没有对应表（自查发现的缺失，见 §9.5-A3）

```
elevation_cache
├── latKey     REAL       纬度取 5 位小数（约 1m 精度，作为缓存键）
├── lngKey     REAL       经度取 5 位小数
├── altitudeM  REAL       高程（米）
├── source     TEXT       REMOTE（第三方服务）/ DEM_TILE（本地 DEM 瓦片）
└── fetchedAt  INTEGER
```
**主键**：复合 `(latKey, lngKey)`。

> DEM 数据不会变，因此缓存**长期有效**，不设过期；仅在用户主动「清除高程缓存」或更换 DEM 数据源时清空。缓存键用 5 位小数（约 1m）而非原始精度，是为了让相近查询命中同一缓存项——登山线路上的相邻采样点常常落在同一格子。

**④ `blind_walk`（盲步专属信息，与 `trip` 1:1）** —— 承载盲步的目标与揭晓信息（盲步 F-BLIND-16）

| 列 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `tripId` | TEXT | PRIMARY KEY, NOT NULL | FK → `trip.id`，`onDelete = CASCADE`；索引 |
| `targetLat` / `targetLng` | REAL | NOT NULL | 目标坐标（GCJ-02） |
| `targetLabel` | TEXT | 可空 | 目标名（生成时 POI 名 / 揭晓后逆地理名） |
| `targetKind` | TEXT | NOT NULL | `COORDINATE` / `POI` / `REVERSE_GEOCODE` |
| `startLat` / `startLng` | REAL | NOT NULL | 起点坐标（GCJ-02） |
| `plannedDistM` | REAL | NOT NULL | 生成时的直线距离（米） |
| `plannedPathM` | REAL | 可空 | 规划路径长度（米）；路径规划失败时为 **null（绝不写 0）** |
| `seed` | LONG | NOT NULL | 随机种子（可复现） |
| `mode` | TEXT | NOT NULL | `WALK` / `BIKE` |
| `createdAt` | LONG | NOT NULL | 创建时间戳 |
| `revealedAt` | LONG | 可空 | 揭晓时间戳；null = 未揭晓 |

同时，**`trip` 表新增 `walkType` 列**（`TEXT NOT NULL DEFAULT 'NORMAL'`），并新增索引 `(walkType, startTime)` —— 供历史页「按类型筛选 + 按时间排序」**同走一个索引**。

> **设计理由（为什么不往 `trip` 表加 6 列）**：`trip` 是**所有记录**的公共表，盲步字段只对一部分记录有意义；独立表让盲步记录查询只需**一次主键命中**，也不污染 `trip` 的导出结构（导出 JSON 里盲步信息是独立的 `blindWalk` 段，见 `BlindWalkJson`）。

#### 3.1.2 Room 迁移链（盲步 F-BLIND-16/17，＋设计补充）

当前数据库版本 **12**，迁移链：`MIGRATION_1_2` → `MIGRATION_2_3` → `MIGRATION_3_4` → `MIGRATION_4_5` → `MIGRATION_5_6` → `MIGRATION_6_7` → `MIGRATION_7_8` → `MIGRATION_8_9` → `MIGRATION_9_10` → **`MIGRATION_10_11`** → **`MIGRATION_11_12`**。

| 迁移 | 改动 | 硬约束 |
| --- | --- | --- |
| `MIGRATION_1_2` | `planned_route` / `planned_leg` 的爬升、难度列改可空 | 高程不可用写 null，不写 0 |
| `MIGRATION_2_3` | `trip` 加 3 个索引 | 纯 `CREATE INDEX`，不改列 |
| **`MIGRATION_3_4`**（盲步数据模型，盲步 F-BLIND-16） | ① `trip` 增 `walkType TEXT NOT NULL DEFAULT 'NORMAL'`；② 新建 `blind_walk` 表（字段见 §3.1.1 ④）；③ `trip` 增索引 `(walkType, startTime)` | **只做加列 / 建表 / 加索引**，**不动任何既有列的类型与可空性**；加列带 `DEFAULT 'NORMAL'`，既有记录迁移后**一律为普通记录** |
| **`MIGRATION_4_5`**（盲步崩溃恢复快照，盲步 F-BLIND-17） | `recording_state` 增两个**可空** TEXT 列：`blindContextJson`（目标上下文：目标坐标 / 起点 / 种子 / 模式 → 崩溃恢复后**目标点不变**）、`blindSpokenMarksJson`（播报基准：200m / 50m / 已到达 / 上次方向播报 → 恢复后**不重复播报**） | **只加可空列**，不动既有列的类型与可空性；**普通记录写 null** |
| **`MIGRATION_5_6`**（媒体位置结论可信度，F-MEDIA-05/09） | `media_index` 增 `scanTrusted INTEGER NOT NULL DEFAULT 0`：**本次扫描是否持有 ACCESS_MEDIA_LOCATION 权限**。旧行一律迁移为 0（不可信） | **只加一列**，不动既有列；`media_index` 是**可重建的缓存**（数据源是 MediaStore），即便出错也能靠「重新扫描」自愈。**旧行置 0 是修复的关键**：升级后第一次扫描会把「当初没权限时缓存下来的空位置」全量重读一次 |
| **`MIGRATION_6_7`**（健康样本表，PRD `F-WEAR-14`） | 新建 `health_sample` 表（可挂行程、也可不挂）+ 索引 `tripId` / `(tripId, timestamp)` | **只建表 + 建索引**，不动既有表；表随 `F-WEAR-14` 需求创建 |
| **`MIGRATION_7_8`**（健康样本来源两列 + 常态样本不挂行程） | **重建** `health_sample` ⇒ 增 `sourceId TEXT NOT NULL DEFAULT 'unknown'`（稳定来源标识）、`sourceName TEXT`（可空，显示名快照）；`tripId` 由 NOT NULL 改**可空**（null = 常态采集样本） | ⚠ **可空列不参与外键检查** ⇒ 删行程**不动**常态样本；旧行来源写哨兵 `'unknown'`、**不倒推设备名**（拿不到就是拿不到） |
| **`MIGRATION_8_9`**（健康样本窗口五列，PRD `F-WEAR-42` ①） | `health_sample` 增**窗口五列**（全部**可空**）：`windowStartMs` / `windowEndMs` / `minValue` / `maxValue` / `sampleCount` | **只 ADD COLUMN**，不重建表；⚠ **五列全为 NULL = 原始样本行**，非 NULL = **聚合窗口行** ⇒ 「原始行」与「窗口行」靠这五列区分（原始样本**只作仲裁输入、不落库**，见 D-135） |
| **`MIGRATION_9_10`**（睡眠两表，PRD `F-WEAR-44` ㉔） | 新建 `sleep_night`（一夜：归属日 / 入睡 / 醒来 / 总时长 / 时区偏移 / 来源 / 更新时间）+ `sleep_segment`（一夜的分段：起止 / 时长 / **可空** `stage`）+ 4 条索引 | `sleep_night` 的 `(sourceId, fallAsleepAtMs)` 是**唯一索引** = 睡眠去重键；⚠ `stage` **可空无默认值** ⇒ 表侧拿不到阶段就落 NULL，**绝不写 0 冒充「浅睡」**（数据不编造） |
| **`MIGRATION_10_11`**（窗口行去重键的数据库级兜底，PRD `F-WEAR-42` ⑤） | `health_sample` 增**唯一索引** `(capability, sourceId, windowStartMs)`；**迁移前先清同窗口重复行**（每组保留 `id` 最小者 = 最早落库的那条；`windowStartMs IS NULL` 的原始行一条不动） | ⚠ **先清重复再建索引** ⇒ 否则老库里的重复行会让建索引失败 ⇒ **升级即崩**；⚠ SQLite 唯一索引视 NULL 互不相等 ⇒ 原始行互不冲突、不挡路 |
| **`MIGRATION_11_12`**（窗口行去重键换成「含归属域」的版本，PRD `F-WEAR-42` ⑤；审查整改 **D-147**） | `health_sample` **删掉**旧的全局唯一索引 `(capability, sourceId, windowStartMs)` ⇒ **建**新的 `(tripId, capability, sourceId, windowStartMs)`；⚠ **不需清重复**（旧索引是全局唯一的 ⇒ 库里不可能有同 (能力, 来源, 窗口起点) 的两行 ⇒ 新索引必然建得上）；⚠ **必须新开版本而不能改写 v11**（v11 的形状可能已装到真机 ⇒ 改写 ⇒ Room 开库的索引集合校验失败 ⇒ **App 启动即崩溃**；且 11.json 是历史 schema 产物 ⇒ 改写后无法再正确生成）|


```kotlin
val MIGRATIONS: Array<Migration> = arrayOf(
    MIGRATION_1_2,
    MIGRATION_2_3,
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_5_6,
    MIGRATION_6_7,
    MIGRATION_7_8,
    MIGRATION_8_9,
    MIGRATION_9_10,
    MIGRATION_10_11,
    MIGRATION_11_12,
)
```

**迁移自测**（沿用本节「每次加迁移必须同时加一个 `MigrationTestHelper` 测试」的硬要求）：`MigrationTest` 覆盖 `Migration_3_4`（旧库 → 迁移 → 既有 `trip.walkType` 全为 `NORMAL`、`blind_walk` 表存在、既有数据不丢）、`Migration_4_5`（旧库 → 迁移 → 两列可空且为 null、既有数据不丢）与 `Migration_5_6`（旧库 → 迁移 → 既有 `media_index` 行坐标不丢、`scanTrusted` 一律为 0）、`Migration_7_8`（既有行来源写 `'unknown'`、`tripId` 可空）、`Migration_8_9`（窗口五列可空）、`Migration_9_10`（睡眠两表存在、`stage` 可空）、`Migration_10_11`（**同窗口重复行被清掉**、唯一索引建成并拦得住重复写）。⚠ **迁移校验另有秒级闸门**：`python tools/db-verify/verify_room_migrations.py`（按 `N-1.json` 建库 → 执行 `Migrations.kt` 的 SQL → 与 `N.json` 逐项比对表名 / 列 / 类型 / NOT NULL / 主键 / 索引名与列顺序 / **唯一性** / **外键** / **列默认值**）⇒ 本轮 **10 段全绿**。

### 3.2 DAO 接口定义

PRD 7.1 只给到「表 + 字段 + 索引」，本节给出方法签名（可直接照写）。

```kotlin
@Dao
interface TripDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(trip: TripEntity)

    @Update suspend fun update(trip: TripEntity)

    @Query("SELECT * FROM trip WHERE status = 'FINISHED' ORDER BY startTime DESC")
    fun observeFinished(): Flow<List<TripEntity>>

    @Query("SELECT * FROM trip ORDER BY startTime DESC LIMIT :limit OFFSET :offset")
    suspend fun page(limit: Int, offset: Int): List<TripEntity>

    @Query("SELECT * FROM trip WHERE id = :id")
    suspend fun byId(id: String): TripEntity?

    @Query("SELECT * FROM trip WHERE id = :id")
    fun observeById(id: String): Flow<TripEntity?>

    @Query("SELECT COUNT(*) AS c, COALESCE(SUM(distanceM),0) AS d, COALESCE(SUM(durationSec),0) AS t, COALESCE(SUM(totalAscentM),0) AS a FROM trip WHERE status = 'FINISHED'")
    fun observeSummary(): Flow<TripSummaryRow>

    @Query("DELETE FROM trip WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM trip WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("SELECT id FROM trip WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Query("SELECT id FROM trip WHERE name = :name AND startTime = :startTime")
    suspend fun findSuspectedDuplicate(name: String, startTime: Long): List<String>
}
```

```kotlin
@Dao
interface TrackPointDao {
    /** 批量插入：必须在事务中调用（见 §3.4） */
    @Insert
    suspend fun insertAll(points: List<TrackPointEntity>)

    @Query("SELECT * FROM track_point WHERE tripId = :tripId ORDER BY segmentIndex, seq")
    suspend fun allOf(tripId: String): List<TrackPointEntity>

    @Query("SELECT * FROM track_point WHERE tripId = :tripId ORDER BY segmentIndex, seq")
    fun observeOf(tripId: String): Flow<List<TrackPointEntity>>

    /** 曲线图用：抽稀后交给图表，避免把 1 万个点塞进 Compose */
    @Query("SELECT timestamp, altitude, distanceM FROM track_point WHERE tripId = :tripId AND quality = 0 ORDER BY segmentIndex, seq")
    suspend fun chartPoints(tripId: String): List<ChartPointRow>

    @Query("SELECT COUNT(*) FROM track_point WHERE tripId = :tripId")
    suspend fun countOf(tripId: String): Int

    @Query("DELETE FROM track_point WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String)
}
```

> **注意**：`distanceM`（该点处的累计距离）是 PRD 7.1 的 `track_point` **没有的字段**，但 `F-HIS-23/25`（海拔曲线横轴用距离、分段表按公里）需要它。若每点重复计算累计距离会 O(n) 重算。**＋设计补充**：`track_point` 增列 `distanceM REAL`（该点为止的累计距离，写入时即算好）。
>
> **track_point 索引清单**（§8.3 `IndexQuery_UsesIndex` EXPLAIN 断言的依据；PRD 7.1 只列了 `(tripId, segmentIndex, seq)` 与 `(tripId, timestamp)`，此处补齐并新增一条）：`track_point(tripId, segmentIndex, seq)`（主查询）、`track_point(tripId, quality)`（`chartPoints` 的过滤列 `quality` 必须在索引内，否则该查询全表扫）。

```kotlin
@Dao
interface MarkerDao {
    @Insert suspend fun insert(marker: MarkerEntity)
    @Insert suspend fun insertAll(markers: List<MarkerEntity>)
    @Query("SELECT * FROM marker WHERE tripId = :tripId ORDER BY timestamp")
    suspend fun allOf(tripId: String): List<MarkerEntity>
    @Query("SELECT * FROM marker WHERE tripId = :tripId AND type = :type ORDER BY sequence DESC LIMIT 1")
    suspend fun lastOfType(tripId: String, type: String): MarkerEntity?
    @Update suspend fun update(marker: MarkerEntity)
    @Query("DELETE FROM marker WHERE id = :id") suspend fun deleteById(id: String)
    @Query("DELETE FROM marker WHERE tripId = :tripId") suspend fun deleteOf(tripId: String)
}
```

```kotlin
@Dao
interface PlannedRouteDao {
    @Insert suspend fun insert(route: PlannedRouteEntity)
    @Transaction
    @Query("SELECT * FROM planned_route ORDER BY createdAt DESC")
    fun observeAllWithLegs(): Flow<List<PlannedRouteWithLegs>>

    @Transaction
    @Query("SELECT * FROM planned_route WHERE id = :id")
    suspend fun withLegs(id: String): PlannedRouteWithLegs?

    @Update suspend fun update(route: PlannedRouteEntity)
    @Query("DELETE FROM planned_route WHERE id = :id") suspend fun deleteById(id: String)

    /** 「原路返回」用：把去程折线反向 */
    @Query("SELECT polylineJson FROM planned_leg WHERE id = :legId")
    suspend fun polylineOf(legId: String): String?
}
```

```kotlin
@Dao
interface MediaDao {
    // media_ref
    @Insert suspend fun insertRef(ref: MediaRefEntity)
    @Query("SELECT * FROM media_ref WHERE tripId = :tripId ORDER BY timestamp")
    suspend fun refsOf(tripId: String): List<MediaRefEntity>
    @Query("DELETE FROM media_ref WHERE tripId = :tripId") suspend fun deleteRefsOf(tripId: String)

    // media_index
    /** 增量写入：由复合主键 (mediaStoreId, mediaType) 判定插入还是更新（见 §3.1.1） */
    @Upsert suspend fun upsertIndex(items: List<MediaIndexEntity>)
    @Query("SELECT * FROM media_index WHERE latGcj02 IS NOT NULL")
    suspend fun allLocated(): List<MediaIndexEntity>
    @Query("SELECT * FROM media_index WHERE COALESCE(dateTakenMs, dateModifiedMs) BETWEEN :from AND :to")
    suspend fun inTimeRange(from: Long, to: Long): List<MediaIndexEntity>
    /** 全键 + 位置结论可信度：增量比对与删除同步按复合主键走（§3.1.1） */
    @Query("SELECT mediaStoreId, mediaType, dateModifiedMs, scanTrusted FROM media_index")
    suspend fun indexKeys(): List<MediaIndexKeyRow>
    /** 批量删除同类型的一批索引（v1.20：不再一条一条删，几千次事务卡几十秒） */
    @Query("DELETE FROM media_index WHERE mediaType = :mediaType AND mediaStoreId IN (:mediaStoreIds)")
    suspend fun deleteIndexBatch(mediaStoreIds: List<Long>, mediaType: String)
    @Query("DELETE FROM media_index") suspend fun clearIndex()
    @Query("SELECT COUNT(*) FROM media_index WHERE dateTakenMs BETWEEN :from AND :to")
    fun observeCountInRange(from: Long, to: Long): Flow<Int>
}
```

```kotlin
@Dao
interface RecordingStateDao {
    @Query("SELECT * FROM recording_state WHERE id = 1")
    suspend fun get(): RecordingStateEntity?

    @Upsert suspend fun save(state: RecordingStateEntity)

    @Query("DELETE FROM recording_state") suspend fun clear()
}
```

```kotlin
@Dao
interface ElevationCacheDao {
    @Query("SELECT latKey, lngKey, altitudeM FROM elevation_cache WHERE latKey IN (:latKeys) AND lngKey IN (:lngKeys)")
    suspend fun query(latKeys: List<Double>, lngKeys: List<Double>): List<ElevationCacheEntity>

    @Upsert suspend fun upsert(items: List<ElevationCacheEntity>)

    @Query("DELETE FROM elevation_cache") suspend fun clear()

    @Query("SELECT COUNT(*) FROM elevation_cache") suspend fun count(): Int
}
```

> **Batch 查询的注意点**：上面这种 `IN (..) AND IN (..)` 的写法在批量点较多时会退化成笛卡尔积、且受 SQLite 变量数上限（默认 999）限制。若实测性能不佳，改为按经度分桶后逐桶查询，或直接用 `(latKey, lngKey)` 组合键的 `IN` 元组写法。此处**不下结论，以实现时的基准测试为准**（见 §8.3）。**正确性硬规则**：`IN(latKeys) AND IN(lngKeys)` 会返回**跨点错配**的行（纬度属于 A 点、经度属于 B 点）——Repository 层必须把结果按 `(latKey, lngKey)` **精确回配**到请求点（用请求键集合过滤），并配单测「三点同批查询不串值」。

**盲步 DAO（盲步 F-BLIND-16/19，＋设计补充）**

```kotlin
@Dao
interface BlindWalkDao {
    /** 与 trip **同事务**写入（见 §3.4） */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: BlindWalkEntity)

    @Query("SELECT * FROM blind_walk WHERE tripId = :tripId")
    suspend fun byTripId(tripId: String): BlindWalkEntity?

    @Query("SELECT * FROM blind_walk WHERE tripId = :tripId")
    fun observeByTripId(tripId: String): Flow<BlindWalkEntity?>

    /** 导出全量备份用（F-IO-03） */
    @Query("SELECT * FROM blind_walk ORDER BY createdAt DESC")
    suspend fun all(): List<BlindWalkEntity>

    @Delete
    suspend fun delete(item: BlindWalkEntity)

    /** 丢弃本次盲步时清理 */
    @Query("DELETE FROM blind_walk WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String)

    @Query("DELETE FROM blind_walk")
    suspend fun clear()
}
```

**`TripDao` 新增按类型筛选（盲步 F-BLIND-18，＋设计补充）**

```kotlin
/**
 * 按记录类型筛选（盲步 F-BLIND-18）。
 * @param walkType null = 不过滤（全部）；否则 "NORMAL" / "BLIND"
 */
@Query(
    "SELECT * FROM trip WHERE status = 'FINISHED' " +
        "AND (:walkType IS NULL OR walkType = :walkType) " +
        "ORDER BY startTime DESC",
)
fun observeFinishedByType(walkType: String?): Flow<List<TripEntity>>
```

| 规则 | 说明 |
| --- | --- |
| 走 DAO 而非内存过滤 | 历史页「盲步 / 全部」筛选**必须在数据库侧过滤**：在内存里筛会让列表与汇总统计对不上 |
| **列表与汇总统计同源同口径** | `observeFinishedByType` 与 `observeSummaryByType` **共用同一个 WHERE 条件**（`status = 'FINISHED' AND (:walkType IS NULL OR walkType = :walkType)`），避免「列表筛了但汇总没筛」 |
| 枚举落库为 String | `walkType` 列存 `"NORMAL"` / `"BLIND"`，**不是数字**（DEV §3.3 的既有约定） |

### 3.3 实体 ↔ 领域模型映射

| 层 | 类型 | 位置 | 说明 |
| --- | --- | --- | --- |
| 持久层 | `XxxEntity` | `:core:database/entity/` | 与表 1:1，字段名 = 列名 |
| 领域层 | `Trip` / `TrackPoint` / ... | `:core:model/` | 无 Room 注解，枚举用 Kotlin `enum class` |
| 导出层 | `XxxJson`（`@Serializable`） | `:core:data/io/json/` | 与 PRD 7.3 的 JSON 结构 1:1 |

**枚举必须双向映射且对未知值降级**（PRD `F-IO-55`、7.5）：

```kotlin
enum class MarkerType(val wire: String) {
    SUMMIT("SUMMIT"),
    ALERT_DISTANCE("ALERT_DISTANCE"),
    ALERT_ASCENT("ALERT_ASCENT"),
    ALERT_DESCENT("ALERT_DESCENT"),
    MANUAL("MANUAL"),
    UNKNOWN("UNKNOWN");   // 兜底：解析到不认识的值时用它，并保留原始字符串

    companion object {
        fun fromWire(raw: String?): MarkerType =
            entries.firstOrNull { it.wire == raw } ?: UNKNOWN
    }
}
```

> `UNKNOWN` 的**原始字符串必须保留**在 `MarkerEntity.extraJson` 里（PRD 7.5「降级为未知标记展示，**保留原始值不丢弃**」），否则再导出时会丢信息。

**难度枚举**：`Difficulty { EASY, MODERATE, HARD, CHALLENGING }`，wire 值同名，**渲染时才本地化**（PRD 6.2.3 / 9.7.4）。

### 3.4 批量写入与事务边界

| 操作 | 事务边界 | 说明 |
| --- | --- | --- |
| 记录中写轨迹点 | 每批 10 点 / 每 5 秒（先到者触发）一次事务（PRD 6.3.7）。**点随到随入库**；此时 `trip` 行尚未创建 → `track_point` 对 `trip` **不建外键**（见下） | `@Transaction suspend fun insertBatch(points)` |
| 停止记录保存 | **一个大事务**：insert trip → insert markers → delete recording_state。**track_points 不在此重插**——点在记录期已分批落库（上一行）；若保存时全量重插，同一批点会写两遍（主键冲突，或无主键时距离/统计翻倍） | 任一步失败全部回滚，不留半条记录 |
| 单条记录导入 | **一条记录一个事务**（PRD `F-IO-28`「单条失败不影响其他条」+ `F-IO-65`） | 逐条提交，前一条成功不因后一条失败而回滚 |
| 批量导入 | 逐条循环调用「单条导入」，外层不套事务（否则一条失败全废，违背 `F-IO-28`） | 进度按条上报 |
| 删除记录 | 一个事务：marker → media_ref → track_point → trip | 外键级联也可，但显式删除更可控 |

**外键策略（记录期落库的前提，2026-09-19 审阅修正）**：`track_point` / `marker` 对 `trip` **不建外键约束**——记录期分批落库时 `trip` 行还不存在（停止时才创建），建 FK 会让每批写入即违例。表生命周期由显式事务管理：保存 = 大事务补齐 `trip` 行与 `marker`；删除 = 按 marker → media_ref → track_point → trip 顺序显式删除（见上表）。

```kotlin
@Transaction
suspend fun saveFinishedTrip(trip: TripEntity, markers: List<MarkerEntity>) {
    tripDao.insert(trip)
    markerDao.insertAll(markers)
    recordingStateDao.clear()
    // 注意：这里【不再重插 track_points】——点在记录期已按 10 点/5 秒分批落库，
    // 保存时全量重插会把同一批点写两遍（审阅 H-1，2026-09-19 修正）。
}
```

**分批写入性能要求**：点在记录期持续落库（10 点/5 秒，均摊写延迟可忽略）；基准测试口径为「记录期 10800 点（3 小时）分批写入累计耗时 < 1.5 秒」。§8.3 有对应基准测试。

**写入节流**：`recording_state` 每 **10 秒** UPSERT 一次（PRD 9.6），轨迹点每批 10 点/5 秒，两者独立。

### 3.5 DataStore 设置项键表

PRD 6.7 给了设置项与默认值，本节给键名与类型（供实现直接照写）。

| 键 | 类型 | 默认 | 对应 PRD 项 |
| --- | --- | --- | --- |
| `app_language` | String（`system` / `zh-CN` / `en`） | `system` | `F-I18N-11` |
| `body_weight_kg` | Int | `65` | `F-SET-06`（卡路里估算用，范围 30–200，见 §4.12） |
| `alert_master_enabled` | Boolean | `true` | `F-ALERT-01` |
| `alert_voice_enabled` | Boolean | `true` | `F-ALERT-02` |
| `alert_distance_enabled` | Boolean | `true` | `F-ALERT-10` |
| `alert_distance_interval_m` | Int | `100` | `F-ALERT-11` |
| `alert_altitude_enabled` | Boolean | `true` | `F-ALERT-20` |
| `alert_altitude_interval_m` | Int | `100` | `F-ALERT-21` |
| `alert_vibrate_enabled` | Boolean | `true` | 6.7 打点震动反馈 |
| `record_location_mode` | String（`high` / `power_saving`） | `high` | 6.3.7 采样频率 |
| `record_auto_pause` | Boolean | `false` | `F-REC-10` |
| `record_keep_screen_on` | Boolean | `true` | `F-REC-18` |
| `record_background_enabled` | Boolean | `true` | 6.7 后台记录 |
| `unit_distance` | String（`km` / `mi`） | `km` | 6.7 单位 |
| `unit_altitude` | String（`m` / `ft`） | `m` | 6.7 单位 |
| `unit_pace_display` | String（`pace` / `speed`） | `pace` | 6.7 单位 |
| `map_type` | String（`normal` / `satellite`） | `normal` | `F-MAP-04` |
| `map_track_width` | String（`thin` / `medium` / `thick`） | `medium` | 6.7 地图 |
| `map_show_media_cluster` | Boolean | `true` | 6.7 地图 |
| `io_export_crs` | String（`GCJ-02` / `WGS-84`） | `GCJ-02` | 6.7 数据 |
| `io_extra_formats` | Set\<String\>（`GPX`） | 空 | `F-IO-04` |
| `io_backup_include_media` | Boolean | `false` | `F-IO-10` |
| `io_backup_include_checksum` | Boolean | `true` | 6.7 数据 |
| `io_import_conflict_policy` | String（`skip`/`overwrite`/`duplicate`/`ask`） | `skip` | `F-IO-42` |
| `wear_collect_enabled` | Boolean | `true` | `F-WEAR-35`（常态采集主开关：连不连设备、采不采） |
| `wear_save_enabled` | Boolean | `true` | `F-WEAR-35`（**从属开关**：采到的数据写不写进行程；主开关关时置灰不可用） |
| `wear_collect_granularity` | String（`ONE_MINUTE` / `THIRTY_MINUTES`） | 按仲裁缺省表 | `F-WEAR-35`（**采集频率档位**；与 `F-WEAR-43` 的输出颗粒度口径一致） |
| `wear_device_id` | String | `""` | `F-WEAR-18`（设备标识**本地留存**；**不导出**） |
| `wear_device_vendor` | String | `""` | `F-WEAR-18`（同上） |
| `wear_device_name` | String | `""` | `F-WEAR-18`（同上） |
| `wear_device_identity` | String | `""` | `F-WEAR-18`（同上） |
| `wear_sleep_stage_priority` | String（`A>B>C`；⚠ **四个可排档**：深睡 / 浅睡 / 快速眼动 / 清醒） | `"DEEP>LIGHT>REM>AWAKE"` | `F-WEAR-39` ⑤（⚠ 睡眠阶段优先级**可编辑**；⚠ **不分场景** ⇒ 不进 `arbitration_` 前缀；⚠ **认不出的顺序一律退回缺省** ⇒ 不编造；见 **D-151**） |
| `wear_device_auth_code` | String（**十六进制**） | `""` | `F-WEAR-18`（HiChain3 长期密钥；⚠ **只存本机、不导出、不上传、不进日志**；**不在备份导出白名单**） |
| `wear_huawei_account_id` | String | `""` | `F-WEAR-38`（HMS 账号 `uid`；⚠ **敏感凭据** ⇒ 同 authCode 的处置：**只存本机、不导出、不上传、不进日志**；录入时用 `HuaweiAccountId` 校验（trim + 长度 4~32 + 拒绝 `0` / `0000000000` / `com.huawei.health`）） |
| `privacy_agreed` | Boolean | `false` | PRD 9.5 |
| `barometer_hint_shown` | Boolean | `false` | `F-REC-62`（只弹一次） |
| `step_algorithm_warn_accepted` | Boolean | `false` | `F-REC-71` |
| `manual_altitude_calibration_m` | Double? | `null` | `F-REC-64` |

**阈值合法范围校验**（PRD `F-ALERT-12/22`、`F-SET-05`）集中在 `AppSettings.validate()`，UI 与 DataStore 写入前都过一遍：

| 项 | 范围 | 步进 | 无气压计时 |
| --- | --- | --- | --- |
| 距离阈值 | 50–5000 m | 50 | 不变 |
| 海拔阈值 | 10–1000 m | 10 | **下限提到 30 m**（`F-REC-63`） |


**⚠ 仲裁设置键（形状规则，不逐个列 240 个）**：键名形状 = `arbitration_<指标>_<场景>_<字段>`

| 维度 | 取值域 | 说明 |
| --- | --- | --- |
| 指标 | `MetricClass` 的 **16 项**枚举名小写（⚠ **血压项 = `blood_pressure`**（枚举名 `BLOOD_PRESSURE` 小写）⇒ 下列为**已定的 15 个**；⚠ **血压为第 16 项**，**勿与 `PRESSURE`（= 气压）混淆**）：`heart_rate` / `spo2` / `temperature` / `stress` / `sleep` / `battery` / `device_info` / `pressure` / `altitude` / `ascent` / `steps` / `distance` / `calories` / `pace` / `speed` | ⚠ **睡眠**在缺省表里是**占位**（睡眠**不进入数值仲裁引擎**，见 PRD §6.11.3） |
| 场景 | `sport`（记录进行中）/ `ambient`（常态采集） | 两套各自可自由设置（PRD `F-WEAR-41` ③） |
| 字段 | `strategy`（String，策略枚举名）/ `preference`（String，类别偏好枚举名）/ `priority`（String，源 wire 串逗号分隔）/ `debounce`（Long，毫秒）/ `minhold`（Long，毫秒）/ `freeze`（Boolean）/ `fusion`（Boolean）/ `granularity`（String，`ONE_MINUTE` / `THIRTY_MINUTES`） | 共 **8 个字段** |

⚠ 键总数 = 15 × 2 × 8 = **240**（实际**只写用户改过的那几格**）；「恢复缺省」= **删键**（不是写一份等于缺省的值）；⚠ `arbitration_*` **不进备份导出**（可从备份反推用户策略）。

#### 3.5.1 盲步设置项（盲步 F-BLIND-21，＋设计补充）

| 键 | 类型 | 默认 | 合法范围 | 说明 |
| --- | --- | --- | --- | --- |
| `blind_default_distance_m` | Int | 1500 | 300–5000，步进 100 | 默认目标直线距离 |
| `blind_default_mode` | String | `WALK` | `WALK` / `BIKE` | 默认运动方式 |
| `blind_voice_enabled` | Boolean | true | — | 盲步语音播报开关，与 `alert_voice_enabled` **相互独立**（盲步播报是**导航提示**，不是提醒） |
| `blind_show_map` | Boolean | **false** | — | 行走页是否显示底图。**默认关闭**：底图会暴露当前位置与已走轨迹，显示出来就不算「盲步」；用户可在设置里显式打开 |

**校验**（集中在 `AppSettings.validate()`，与本节既有的阈值校验同一入口；UI 与 DataStore 写入前都过一遍）：

| 项 | 规则 |
| --- | --- |
| `blind_default_distance_m` | 对齐步进 **100** 后 clamp 到 **300–5000**（越界值落到边界，不报错） |
| `blind_default_mode` | 非法值**降级为 `WALK`**（不报错、不抛异常） |
| `blind_voice_enabled` / `blind_show_map` | 布尔量，无范围校验 |

---

## 4. 关键算法规格

> 本章是本文档**价值最高的部分**。PRD 给的是算法思路，本章给的是**可直接实现、参数明确、可测**的规格。
> 所有参数集中定义在 `core/common/constant/AlgorithmDefaults.kt`，测试直接引用，避免文档与代码漂移。

### 4.1 坐标系转换（`core/location/crs/CoordinateConverter.kt`）

PRD 4.3 的依据；本节给完整规格。

```kotlin
object CoordinateConverter {
    private const val A = 6378245.0                  // 克拉索夫斯基椭球长半轴（米）
    private const val EE = 0.00669342162296594323    // 第一偏心率平方
    private const val PI = kotlin.math.PI
    private const val MAX_ITER = 10
    private const val EPS_DEG = 1e-9                 // 约 0.1 毫米

    /** 中国大陆粗略范围外不做偏移（PRD 4.3 第 5 条） */
    fun outOfChina(lat: Double, lng: Double): Boolean =
        lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271

    fun wgs84ToGcj02(lat: Double, lng: Double): Pair<Double, Double> {
        if (outOfChina(lat, lng)) return lat to lng
        val dLatRaw = transformLat(lng - 105.0, lat - 35.0)
        val dLngRaw = transformLng(lng - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        val dLat = (dLatRaw * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
        val dLng = (dLngRaw * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
        return (lat + dLat) to (lng + dLng)
    }

    /** GCJ-02 → WGS-84：解析不可逆，用迭代逼近。
     *  收敛因子约 1e-3，**预期** 3~4 次迭代即达 EPS。⚠ 这是预期而非实测结果，
     *  由单测 gcjToWgs_迭代收敛 断言「迭代次数 < 5」来落地（见 §4.11）。 */
    fun gcj02ToWgs84(lat: Double, lng: Double): Pair<Double, Double> {
        if (outOfChina(lat, lng)) return lat to lng
        var wLat = lat; var wLng = lng
        repeat(MAX_ITER) {
            val (gLat, gLng) = wgs84ToGcj02(wLat, wLng)
            val dLat = gLat - lat; val dLng = gLng - lng
            if (abs(dLat) < EPS_DEG && abs(dLng) < EPS_DEG) return wLat to wLng
            wLat -= dLat; wLng -= dLng
        }
        return wLat to wLng
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 20.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}
```

**调用点清单（谁在哪个方向转，写错就是几百米偏移）**

| 数据流 | 方向 | 位置 |
| --- | --- | --- |
| 高德定位 → 内部存储 | **不转**（已是 GCJ-02） | `AmapLocationSource` |
| `FusedLocationProviderClient` → 内部存储 | **WGS-84 → GCJ-02** ⚠ **最容易漏的一处** | `FusedLocationSource` |
| 照片 EXIF / MediaStore → 地图显示 | **WGS-84 → GCJ-02**（PRD `F-MEDIA-03`） | `MediaRepository`（写入 `media_index` 时一次转好） |
| GPX 导入 → 内部存储 | **WGS-84 → GCJ-02**（PRD `F-IO-32`） | `ImportEngine` |
| 导出（`io_export_crs = GCJ-02`） | 不转 | `ExportEngine` |
| 导出（`io_export_crs = WGS-84`） | **GCJ-02 → WGS-84** | `ExportEngine` |
| **GPX 导出** | **恒 GCJ-02 → WGS-84**，**不受 `io_export_crs` 影响**（GPX 标准要求 WGS-84；沿用 GCJ-02 会让文件在 Garmin/Strava 上静默偏移几百米） | `ExportEngine` |
| 照片与轨迹的距离比较（`F-MEDIA-41`） | 两边**必须都是 GCJ-02**：用 `media_index.latGcj02 / lngGcj02`，**绝不能用 `latWgs84`** | `MediaRepository` |
| DEM 高程查询 | GCJ-02 → WGS-84（DEM 是 WGS-84） | `ElevationRepository` |

### 4.2 距离与速度计算

```kotlin
object GeoMath {
    private const val EARTH_R = 6371008.8   // WGS-84 平均半径（米）

    /** Haversine。输入必须同坐标系 */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = lat1.toRadians(); val p2 = lat2.toRadians()
        val dp = (lat2 - lat1).toRadians(); val dl = (lng2 - lng1).toRadians()
        val h = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * EARTH_R * asin(min(1.0, sqrt(h)))
    }
}
```

| 说明 | 内容 |
| --- | --- |
| 为什么用 Haversine 而不是 `Location.distanceTo` | 无需构造 `Location` 对象，纯函数易测；精度足够（球面近似在 10km 内误差 < 0.1%） |
| GCJ-02 下算距离为什么不影响 | GCJ-02 是对 WGS-84 的**低频平滑非线性偏移**，相邻两点偏移量近似相等，**差分距离**受影响很小，可接受。**已实测（§9.2.1 B4）**：1–5 km 段相对误差中位 **0.062%**、P95 0.31%、**最大 0.53%**；相邻点 100–500 m 段最大 0.50%；跨城 ~300 km 段最大 0.20%；绝对误差 ≤ **9.8 m / 5 km**。⚠ 原写「< 0.5%」**不成立**，相关断言与单测容差一律按 **≤ 1%** 设计 |
| **绝对禁止** | 拿 GCJ-02 的点与 WGS-84 的点做距离/方位计算 —— 会得到几百米的假距离 |
| 速度 | `speedMps = distanceMeters(prev, cur) / ((cur.ts - prev.ts) / 1000.0)`；优先用定位 SDK 返回的 `speed`，为 0 或缺失时用差分值 |

### 4.3 海拔融合（`core/location/altitude/AltitudeFuser.kt`）

依据 PRD 4.4.1 / 4.4.2。参数：

| 参数 | 有气压计 | 无气压计 | 说明 |
| --- | --- | --- | --- |
| `altRef` 标定窗口 | 开始后前 **10 秒** | 同 | 取该窗口 GPS 海拔**中位数** |
| 气压计采样 | `SENSOR_DELAY_NORMAL`，聚合到 1Hz 取均值 | — | |
| 中值滤波窗口 | **9** 点 | **9** 点 | 抑制单点跳变 |
| 垂直精度门控 | — | `getVerticalAccuracyMeters() > 20m` 的点**不参与海拔累计** | PRD 4.4.2 防线② |
| 持续确认时长 | — | 海拔变化需**连续稳定 10 秒**才确认 | PRD 4.4.2 防线③ |
| 漂移修正周期 | **60 秒** | **60 秒** | 用 GPS 海拔中位数修正 `altRef` |
| 漂移修正系数 | `k = 0.1`（一阶低通） | `k = 0.15` | `altRef += k * (gpsMedian - currentEstimate)` |
| MSL 海拔 | API 34+ 优先 `getMslAltitudeMeters()` | 同 | PRD 4.4.2 防线⑤ |
| 输出标记 | `BAROMETER_FUSED` | `GPS_ONLY` | 若用户手动校准过 → `MANUAL_CALIBRATED` |

```kotlin
class AltitudeFuser(private val hasBarometer: Boolean, private val clock: Clock) {
    private val medianBuffer = ArrayDeque<Double>(MEDIAN_WINDOW)
    private var altRef: Double? = null
    private var pressureRefHpa: Double? = null
    private var baroAltRef: Double? = null
    private var lastDriftFixAt = 0L
    private var manualOffset = 0.0

    fun onGpsFix(gpsAltM: Double?, verticalAccuracyM: Double?, mslAltM: Double? = null) { /* 标定 / 漂移修正 / GPS_ONLY 主数据源 */ }
    fun onPressure(hPa: Double) { /* 气压高度 = getAltitude(SEA_LEVEL_STANDARD_ATMOSPHERE, hPa) */ }

    /** 返回滤波后的海拔（米）；不可用时返回 null，UI 显示「—」（PRD 6.1 降级规则） */
    fun current(): Double?
}
```

**手动校准（`F-REC-64`）**：用户输入已知海拔 → `manualOffset = input - current()` → 后续输出加 `manualOffset` → `altitudeSource` 变 `MANUAL_CALIBRATED`。**校准必须在记录中或记录后都可用**，且写入记录后导出要体现 `MANUAL_CALIBRATED`。

#### 4.3.1 爬升/下降统计与海拔打点是**两个独立累加器**

> 这是最容易被实现错的一点。PRD 4.4.4 说统计阈值是 **3m（有气压计）/ 10m（无气压计）**；PRD `F-ALERT-21` 说打点阈值默认 **100m**。**不是同一个阈值，必须两点同时维护。**

```kotlin
/** 阈值法累加器：只有相对上一次确认点的变化超过阈值才计入，并重置锚点 */
class ThresholdAccumulator(private val thresholdM: Double) {
    private var anchor: Double? = null
    var ascent = 0.0; private set
    var descent = 0.0; private set

    /** @return 是否发生了计入（用于触发打点判断） */
    fun accept(altitudeM: Double): Boolean {
        val a = anchor ?: run { anchor = altitudeM; return false }
        val delta = altitudeM - a
        return when {
            delta >= thresholdM -> { ascent += delta; anchor = altitudeM; true }
            delta <= -thresholdM -> { descent += -delta; anchor = altitudeM; true }
            else -> false
        }
    }
}
```

| 累加器 | 阈值 | 用途 | 写入哪里 |
| --- | --- | --- | --- |
| **统计累加器** | 3m / 10m | `trip.totalAscentM` / `totalDescentM`（PRD `F-HIS-22`） | trip 表统计字段 |
| **打点累加器** | 用户配置（默认 100m，无气压计下限 30m） | 触发 `ALERT_ASCENT` / `ALERT_DESCENT` 标记 | marker 表 + `recording_state` 基准 |

两个累加器的 `anchor` **都必须在暂停/继续时保留**（PRD `F-ALERT-16` 同款要求），但恢复后不把中断段的位移计入。

### 4.4 计步四级降级（`core/location/step/`）

依据 PRD 4.5.3。**选择逻辑抽成纯函数**（`StepSourcePlan.decide`），便于 JVM 单测：

```kotlin
interface StepSource { val steps: Flow<Int>; val wire: String }

enum class StepLevel { COUNTER, DETECTOR, ACCEL, UNAVAILABLE }

object StepSourcePlan {
    fun decide(hasPermission: Boolean, hasCounter: Boolean, hasDetector: Boolean, hasAccel: Boolean) = when {
        hasPermission && hasCounter -> StepLevel.COUNTER      // ①
        hasPermission && hasDetector -> StepLevel.DETECTOR   // ②
        hasAccel -> StepLevel.ACCEL                            // ③
        else -> StepLevel.UNAVAILABLE                           // ④
    }
}
```

| 级 | 实现要点 | wire 值 |
| --- | --- | --- |
| ① `TYPE_STEP_COUNTER` | 记录开始时读基准 `stepAtStart`；实时步数 = 当前 − 基准；**暂停期间不计步**（暂停时更新基准） | `SENSOR_COUNTER` |
| ② `TYPE_STEP_DETECTOR` | 每事件 +1，累加 | `SENSOR_DETECTOR` |
| ③ 加速度计自研 | 50Hz 采样 → 合加速度 → 低通去重力 → **带通 0.5–3 Hz** → 峰值检测 + 自适应阈值 + **最小步间隔 250ms**；**预热 25 步**内不计步（区间 20–30 中取定单一值，与 §4.11 参数表、测试断言对齐） | `ACCEL_ALGORITHM` |
| ④ 不可用 | `steps = -1`，UI 显示「—」，允许手动补录 | `UNAVAILABLE` / `MANUAL` |

**权限前提（PRD v1.19 §4.5.3 / F-REC-70）**：①② 需要 `ACTIVITY_RECOGNITION`（API 29+ 运行时权限）；
**无权限时直接落到 ③**（加速度计自研算法不需要任何运行时权限），不是「完全不可用」。
`RecordingSession` 必须传**真实授权状态**（`context.checkSelfPermission`），不得写死 `true`；
①② 注册监听时若被系统拒绝（`SecurityException`），捕获后降级到 ③。


**三级实现的滤波系数**（PRD 未给，本节定）：

| 项 | 值 | 说明 |
| --- | --- | --- |
| 低通（去重力） | 一阶 IIR，`α = 0.9` | `gravity = α * gravity + (1-α) * sample` |
| ⚠ 该组系数的性质 | **自创参数，无真机数据支撑** | PRD 4.5.4 只给了「低通去重力 → 带通 0.5–3Hz → 峰值检测 + 最小步间隔 250ms」的思路，**滤波器阶数与自适应阈值系数是本文档补的**。必须用真机步行数据（含平地/上坡/下坡/手持晃动）核定后才能固定；核定前这些值只当**起点**，不是结论（见 §9.5-B6） |
| 带通 | 0.5–3 Hz 二阶 Butterworth（双二次实现） | 对应 30–180 步/分钟 |
| 自适应阈值 | 预热期峰值的 **0.6 倍**，之后连续 50 步滑动更新 | |
| 最小步间隔 | 250 ms | 防抖 |

**计数器回退检测（`F-REC-72`）**：`current < lastRaw` → 判定设备重启 → 标记该段 `stepSource` 为 `UNAVAILABLE`，UI 提示，不再累加。

**精度提示（PRD 4.5.5）**：记录时长 > 6 小时时，详情页标注「设备长时间未重启，步数精度可能下降」。

### 4.5 轨迹抽稀（Douglas-Peucker）

PRD 6.3.7 要求「绘制时按缩放级别抽稀」。规格：

```kotlin
object PolylineSimplifier {
    /** @param epsilonM 容差（米），用局部等距投影近似 */
    fun simplify(points: List<LatLng>, epsilonM: Double): List<LatLng>
}
```

**容差按缩放级别的取值表**（本节定，`epsilonM`）：

| 层级 | 地图 zoom | epsilonM | 说明 |
| --- | --- | --- | --- |
| 全国/省 | < 10 | 40 | 只看轨迹轮廓 |
| 市/区 | 10 – 12 | 25 | |
| 街道 | 13 – 14 | 12 | |
| 详细 | 15 – 16 | 5 | |
| 最详 | ≥ 17 | **0（不抽稀）** | 用户要看清每个拐弯 |

| 规则 | 说明 |
| --- | --- |
| **抽稀只发生在渲染层** | 数据库**永远保留原始点**（PRD 6.3.7）。详情页「原始轨迹点数据表」（`F-HIS-32`）必须读原始点 |
| 分段抽稀 | 按 `segmentIndex` 分别抽稀，**跨 segment 不合并**（否则会把断开的两段连起来） |
| 缓存 | 以 `(tripId, epsilonM)` 为 key 做 `LruCache`，缩放变化时先查缓存 |
| 性能要求 | 10000 点抽稀耗时 < 30ms（Default 线程），保证 zoom 手势不掉帧（PRD 9.1：50 FPS） |

### 4.6 照片聚合（网格聚类）

PRD `F-MEDIA-12` 规定用网格聚类。

```kotlin
object MediaClusterer {
    /** 单元格边长（度）= 单元格像素 / 该层级全球像素 * 360。
     *  ⚠ cellPx 是【像素】：调用方必须先用 60.dp.toPx() 做密度换算再传入；
     *    直接写死 60f 在高密度屏会把格子画小、聚类过散（审阅 D8，2026-09-19 修正）。 */
    fun cellSizeDeg(zoom: Float, cellPx: Float): Double =
        cellPx / (256.0 * 2.0.pow(zoom.toDouble())) * 360.0

    fun cluster(items: List<MediaItem>, zoom: Float): List<Cluster>
}
```

| 参数 | 值 | 说明 |
| --- | --- | --- |
| 单元格边长 | **60dp → 密度换算成 px** 再换算成经纬度（随 zoom 动态，`F-MEDIA-12`） | 视觉大小恒定；**入参必须是换算后的像素**，不能写死 60f（高密度屏格子过小） |
| 桶 key | `floor(lat / cell) to floor(lng / cell)` | 速度 O(n) |
| 气泡直径分级 | 1–9 → 32dp；10–49 → 40dp；50–99 → 48dp；100+ → 56dp | `F-MEDIA-13` |
| 单点（簇内 1 个） | **同样显示带数量（1）的气泡**，不画照片缩略图 | `F-MEDIA-14`（v1.20 改口径） |
| 视频点 | **缩略图条**里带播放角标（地图气泡不区分图片 / 视频） | `F-MEDIA-15`（v1.20 改口径） |
| 重建时机 | zoom 变化结束时（**防抖 150ms**） | 避免手势中频繁重算 |
| **重建后保持选中** | **按「同一张照片（uri）现在落在哪个簇里」重新映射选中**，照片不在了才取消 | `F-MEDIA-26`（v1.21）；见 §9.3 D-42 |
| **簇数上限** | **300**（= 地图上 Marker 数上限） | `F-MEDIA-16`；见下 |
| **Marker 图标** | **只有带数量的圆形气泡**；**渲染阶段不解码任何照片位图** | `F-MEDIA-17`；见下 |
| 气泡位图缓存 | 按「数量」缓存，LRU 64 条 | 缩放重建时同一数量复用同一张位图 |

⚠ **簇数上限与「自动放大聚合粒度」**（`F-MEDIA-16`，v1.20）

固定 60dp 网格在照片多（几千张）时会散成几千个单点簇 → 地图上就是几千个 Marker，每个还带一张位图 —— 手机直接 OOM（2026-11-10 真机：7000 多张照片进照片地图页即崩溃，且再次进入仍崩溃）。

`MediaClusterer.clusterCapped(items, zoom, cellPx, maxClusters)` 的做法：**簇数超上限就自动放大聚合粒度**（单元格边长 × `COARSEN_FACTOR` = 1.6 重算，最多 `MAX_COARSEN_STEPS` = 10 步），直到簇数落回上限内。

- **不丢照片**：所有照片都还在，只是邻近的合并成一个带数量的气泡（气泡上照常显示数量）；
- **不改语义**：仍满足 `F-MEDIA-12`「按当前 zoom 的视觉大小聚合」，只是照片极多时自动放宽粒度；
- 代价：放大到极限后簇数仍超上限时，返回最后一次（最粗粒度）的结果 —— 此时 Marker 数仍可能偏大，但不会无界增长。

⚠ **地图渲染阶段不加载照片**（`F-MEDIA-17`，v1.20）

`renderMarkers()` 此前的实现是：每个单点簇都 `scope.launch(IO)` 解码一张 96×96 缩略图当 marker 图标。七千张单点簇 = 七千张位图（约 258MB）+ 七千个 Marker，**必崩**。

现在：**每个簇一个带数量的圆形气泡，渲染阶段一张照片都不解码**。要看照片由用户点开气泡后的**聚合缩略图条**按需加载（一次只加载一簇，`F-MEDIA-20~23`）。气泡位图按数量做 LRU 缓存（64 条），退出照片地图页时清空。

⚠ TODO(M0)：确认所用高德 3D 地图 SDK 版本是否自带 `ClusterOverlay`。**若有，优先用它**（官方实现含动画与点击回调）；若无，用上面的自研网格聚类 + `Marker` 批量提交。

### 4.7 线路评估与难度评级

依据 PRD 6.2.3。

```kotlin
object RouteEvaluator {
    private const val AVG_HIKING_SPEED_KMH = 3.5        // 预计耗时基准
    private const val ELEVATION_SAMPLE_INTERVAL_M = 50.0 // 沿线采样间距
    private const val DEM_ASCENT_THRESHOLD_M = 10.0      // DEM 噪声比传感器大，阈值 10m 起

    suspend fun evaluate(polyline: List<LatLng>): RouteMetrics
}

fun difficultyOf(distanceM: Double, ascentM: Double): Difficulty = when {
    distanceM < 5_000 && ascentM < 300 -> Difficulty.EASY
    distanceM < 10_000 && ascentM < 800 -> Difficulty.MODERATE
    distanceM < 15_000 && ascentM < 1500 -> Difficulty.HARD
    else -> Difficulty.CHALLENGING
}
```

| 项 | 规则 |
| --- | --- |
| 采样间距 | 沿折线每 **50m** 取一点（对折线做等距重采样） |
| 高程查询 | 批量提交给 `ElevationRepository`，**同一批最多 100 点**，结果落缓存 |
| 爬升计算 | 用 `ThresholdAccumulator(10.0)`（DEM 噪声大） |
| 缓存 key | 坐标取 **5 位小数**（约 1m 精度）后哈希，避免同一区域重复请求 |
| **禁止** | 高程不可用时编造数值或沿用上一点（PRD 6.1 降级规则）；UI 显示「估算」标注（`F-PLAN-12`） |

### 4.8 三条候选线路的生成策略

PRD 6.2.2 给了思路，本节给可执行规格。

| 候选 | 生成方式 |
| --- | --- |
| A（默认） | 高德步行规划，起点 → 终点直接请求 |
| B（最短） | 沿起终点连线取中点，向**垂直方向偏移** `d = clamp(连线长度 × 0.15, 200m, 1500m)`，作为途经点请求 |
| C（缓坡） | 同样取中点，向**另一侧**垂直偏移 `d` 请求；拿到结果后按「爬升最低」优先级排序 |

> ⚠ **定位说明（2026-09-19 起）**：上表 A/B/C 是「用途经点构造出三条候选」的旧策略。**高德原生多备选能力已在字节码层确认存在**（§4.8.1），故 A/B/C 的偏移构造法**只在原生多备选实跑后确认「差异不足 / 山区不可用」时才启用**，不再是默认实现。默认实现见 §4.8.1。

| 规则 | 说明 |
| --- | --- |
| 请求方式 | **串行**（非并发）。高德个人 Key 有 QPS 限制，并发易被限流 |
| 超时 | 单次 8 秒；超时按失败处理。**首条候选必须 ≤ 3 秒内上屏（PRD 6.2.7 / MA-1）**——拿到首条立即展示，其余候选后台补齐，8 秒上限只约束补齐阶段，不阻塞首条 |
| 去重 | 两条候选**距离差 < 5% 且爬升差 < 10%** → 视为重复，丢弃后一条 |
| 补足 | 去重后不足 3 条时，用不同偏移量再发一次请求；最多总共发 5 次 |
| 失败降级 | 全部失败 → 引导进入手动打点（`F-PLAN-20`），**不出现空白页**（PRD 6.2.7 验收） |
| `rCode` | **必须判 `rCode == 1000`**（PRD 6.2.1 第 3 条），其余按失败处理并给可读原因 |

#### 4.8.1 ✅ 已裁定（2026-09-19）：改用高德原生多备选，偏移构造法降为兜底

**原判断（PRD 6.2.2「高德步行规划单次只返回一条最优结果」）已被证伪。** 经反编译 SDK 字节码 + 核对官方文档，步行多备选是**官方原生能力**，且有三条路径（详见 PRD 6.2.2 的表）。按下列规则选型：

| 优先级 | 采用 | 理由 |
| --- | --- | --- |
| **1（默认）** | `RouteSearchV2.WalkRouteQuery.setAlternativeRoute(RouteSearchV2.AlternativeRoute.ALTERNATIVE_ROUTE_THREE)` | 与项目已有算路调用同一套依赖（`com.amap.api:search`），**不引入额外网络入口、不额外消耗 Key 配额**；语义与 Web API 的 `alternative_route=3` 完全对应 |
| 2（兜底 1） | `RouteSearch.WalkRouteQuery(fromAndTo, RouteSearch.WALK_MULTI_PATH)` | 同依赖，V1 API；若 V2 在多路径上表现异常则退到这条 |
| 3（兜底 2） | Web API `GET /v5/direction/walking?alternative_route=3` | **注意 v3 无此参数**；引入它意味着自建一个网络入口，需评估与 SDK 并存时的 Key 复用、错误处理与限流 |
| 4（最后） | §4.8 的「垂直偏移途经点」构造法 | **仅当 1~3 实测都拿不到 3 条差异明显的方案时启用**。它本质是补一个不存在的缺陷，还会多消耗配额、产出用户无法理解的线路 |

**必须先确认的一件事（§9.2.2）**：山区/无路网坐标下，多备选**是否真返回 3 条差异明显**的线路（官方对导航 SDK 明确注明「并非所有路线均支持多路径规划」）。判据：三条方案的**距离差异 ≥ 10%**，否则视为「同一条线路返回三遍」，按优先级下探。

**废弃与保留**：`§4.8` 的 A/B/C 三候选**保留但降级**（仅在优先级 4 生效时使用）；`d = clamp(连线长度 × 0.15, 200m, 1500m)` 等偏移参数暂不删除，作为兜底参数保留。

### 4.9 提醒触发引擎

`core/data/alert/AlertEngine.kt`，纯函数式，便于单测。

```kotlin
class AlertEngine(private val settings: AlertSettings) {
    // ⚠ 距离打点的唯一持久基准是 lastDistanceMarkM（写入 recording_state，§6.6）。
    //   不要再用 ThresholdAccumulator 另立一套距离判定——双轨在暂停/恢复后
    //   「累加器锚点」与「n×interval 基准」会分叉，导致重复触发或漏触发（审阅 D2）。
    private var lastDistanceMarkM = 0.0
    private var lastAscentMarkM = 0.0
    private var lastDescentMarkM = 0.0

    /** 每收到一个有效采样点调用一次；返回需要落库的标记（可能为空） */
    fun onSample(sample: AlertSample): List<MarkerDraft>
}
```

| 规则 | 依据 |
| --- | --- |
| `settings.masterEnabled == false` → **不产生任何标记** | `F-ALERT-05` |
| `voiceEnabled` **只影响是否播报，不影响打点** | `F-ALERT-06` |
| 距离提醒：累计距离 ≥ `n × interval` 才触发，`n` 单调递增，**同一阈值不重复** | `F-ALERT-14/17` |
| 海拔提醒：爬升、下降**各自独立累计**，任一方向达 `n × interval` 触发 | `F-ALERT-24` |
| 暂停期间距离不计入，恢复后**从暂停前位置继续累加** | `F-ALERT-16` |
| 标记内容：序号 + 时间 + 经纬度 + 当时海拔 + 相对上一个**同向**标记的累计量 | `F-ALERT-27` |
| 触发后立即：① 写 marker ② 若 `voiceEnabled` 则 TTS 播报（`strings_tts.xml` 模板） | `F-ALERT-25/28` |
| 三个基准值（`lastDistanceMarkM` / `lastAscentMarkM` / `lastDescentMarkM`）**必须写进 `recording_state`** | 崩溃恢复后不重复触发 |

TTS 文案模板（`core/resources/.../strings_tts.xml`）：

| key | 中文 | 英文 |
| --- | --- | --- |
| `tts_alert_distance` | 已行进 %1$d 米 | %1$d meters covered |
| `tts_alert_ascent` | 已爬升 %1$d 米，当前海拔 %2$d 米 | Ascended %1$d meters. Current altitude %2$d meters |
| `tts_alert_descent` | 已下降 %1$d 米，当前海拔 %2$d 米 | Descended %1$d meters. Current altitude %2$d meters |

> 与屏幕显示文案**必须分开**（PRD 9.7.2）。屏幕上「↑300m」，播报念「已爬升 300 米，当前海拔 856 米」。

### 4.10 高程数据三级降级（`core/elevation/`）

PRD 6.1 定了三级路径，本节定实现与超时。

```kotlin
class ElevationRepository @Inject constructor(
    private val remote: ElevationRemoteSource,   // 路径 A：第三方公开服务
    private val localTiles: DemTileSource,       // 路径 C：本地预下载 DEM 瓦片
    private val cacheDao: ElevationCacheDao,     // 内存 + DB 缓存
) {
    suspend fun query(points: List<LatLng>): GhResult<List<Double?>>
}
```

| 顺序 | 数据源 | 超时 | 失败后 |
| --- | --- | --- | --- |
| 1 | DB / 内存缓存（5 位小数 key） | — | 未命中则下一级 |
| 2 | 本地 DEM 瓦片 + 双线性插值（路径 C） | — | 未覆盖则下一级 |
| 3 | 第三方公开高程服务（路径 A），批量 ≤100 点 | 6 秒 | 全部不可用 → 返回 `GhError.ElevationUnavailable` |
| 结果 | 成功的高程值写入 DB 缓存（长期有效，DEM 不会变） | | |

**降级行为（PRD 6.1 硬规则）**：不可用时**只显示经纬度、海拔显示「—」**，给可读原因；**绝不编造数值、绝不沿用上一点**。

**2026-09-19 实测（§9.2.1 T-07，脚本 `tools/m0-verify/12_elevation_services.py`）**

| 服务 | 本机网络连通性 | 批量能力 | 备注 |
| --- | --- | --- | --- |
| Open-Elevation | ✅ 单点 1.3–4.2 s | ✅ **一次 200 点 ≈ 1 s** | 社区公共实例，**配额与被限流的风险最高**，必须自带指数退避与缓存 |
| Open-Meteo elevation | ✅ 1.2–1.6 s | ✅ 逗号分隔批量 | 数据源 Copernicus DEM GLO-90；**当前首选**（稳定、有明确的非商用条款） |
| OpenTopoData | ✅ `srtm90m`/`srtm30m` 通；`aster30m` 超时 | ✅ | 同一域名下不同数据集可用性不一致，**要按数据集逐个探测**，不能整体判活 |

> ⚠ **连通性结论的适用范围**：以上测的是**本机宽带网络**，不等于手机蜂窝网络（尤其山区）。所以「服务不可达」的降级路径（`GhError.ElevationUnavailable` → 显示「—」）**照旧必须实现**。

> ⚠ **精度陷阱（实测发现，直接推翻「DEM 算爬升很准」的直觉）**：全球 90 m DEM 在**陡峭山峰会系统性低估**——泰山玉皇顶实测海拔 1532.7 m，SRTM 90 m 报 **1479 m**（低 54 m）；黄山光明顶实测 1860 m，报 **1725 m**（低 135 m）。
> 后果：**用 DEM 评估「单峰海拔」与「累计爬升」都会偏低**。因此：① 界面上的线路爬升评估必须标注为**估算值**（不写死数值、不宣称精确）——**已落地为 PRD `F-PLAN-46`（v1.13 新增）**；② 规划线路的爬升只用于**候选之间排序**，不作为绝对指标展示给用户对比实测数据；③ 若后续要提精度，优先换数据源（本地 30 m/12.5 m DEM 瓦片）而不是调算法。

### 4.11 算法参数总表 + 单元测试用例

**参数总表**（实现时以此为准，代码集中定义在 `AlgorithmDefaults.kt`）

| 参数 | 值 | 出处 |
| --- | --- | --- |
| 记录采样间隔（高精度） | 1 s | PRD 6.3.7 |
| 记录采样间隔（省电） | 3 s | PRD 6.3.7 |
| 最小位移过滤 | 3 m | PRD 6.3.7 |
| 精度门控 | accuracy > 50 m → 低质量 | PRD 6.3.7 |
| 速度门控 | > 30 km/h → 异常 | PRD 6.3.7 |
| 轨迹批量写入 | 10 点 或 5 s | PRD 6.3.7 |
| 状态持久化间隔 | 10 s | PRD 9.6 |
| 海拔中值滤波窗口 | 9 | PRD 4.4.2 |
| 垂直精度门控 | > 20 m 剔除 | PRD 4.4.2 |
| 无气压计持续确认 | 10 s | PRD 4.4.2 |
| 无气压计阈值下限 | 30 m | `F-REC-63` |
| 漂移修正周期 | 60 s | PRD 4.4.1 |
| 爬升统计阈值 | 3 m / 10 m | PRD 4.4.4 |
| 海拔打点阈值 | 100 m（默认） | `F-ALERT-21` |
| 距离打点阈值 | 100 m（默认） | `F-ALERT-11` |
| 计步预热 | **25 步**（在 PRD 4.5.4 的 20–30 步区间内取定单一值，测试断言才有唯一结果；真机核定后随 B6 调整） | PRD 4.5.4 |
| 计步最小间隔 | 250 ms | PRD 4.5.4 |
| 加速度计采样 | 50 Hz | PRD 4.5.4 |
| DEM 采样间距 | 50 m | §4.7 |
| DEM 爬升阈值 | 10 m | PRD 6.2.3 |
| 抽稀容差 | 见 §4.5 表 | PRD 6.3.7 |
| 聚合单元格 | 60 dp | PRD `F-MEDIA-12` |
| 停止按钮长按 | 1.5 s | `F-REC-06` |
| 照片关联时间窗 | ±30 min | `F-MEDIA-41` |
| 照片关联距离 | 500 m | `F-MEDIA-41` |
| 偏离计划提示 | 200 m | `F-PLAN-45` |
| 盲步候选重试上限 | 10 次 | §4.13 |
| 盲步路径/直线距离比上限 | 1.8 | §4.13 |
| 盲步距离档位 | 500–1200 / 1200–3000 / 3000–6000 m | §4.13 |
| 盲步路径规划超时 | 8 s | §4.13 |
| 盲步目标生成目标耗时 | ≤ 3 s | §4.13 |
| 盲步到达半径 | 20 m（定位精度优于 10 m 时收紧到实际精度） | §4.14 |
| 盲步播报节点 | 200 m / 50 m | §4.14 |
| 盲步方向播报节流 | 30 s | §4.14 |
| 盲步方向播报阈值 | 45° | §4.14 |

**单元测试用例清单**

| 用例 | 断言 |
| --- | --- |
| `outOfChina_东京_不偏移` | 输入输出**完全相同**（35.6762, 139.6503） |
| `outOfChina_边界值不抛异常` | (55.8271, 137.8347)、(0.8293, 72.004) 附近正常返回 |
| `wgsToGcj_境内偏移量合理` | 偏移距离落在 **30–800 m** 区间。**已实测（§9.2.1 B3，8928 点网格采样）**：40.9 ~ 686.3 m，中位 430.5 m，P5–P95 = 161 ~ 620 m。原写「300–800 m」与后来的「100–1000 m」**都不对**（有 1.0% 的采样点偏移 < 100 m）。区间取实测值外扩约 10 m 作余量；**若将来换用别的偏移算法，必须重跑 `tools/m0-verify/11_gcj02_numbers.py` 重新取范围** |
| `gcjToWgs_迭代收敛` | 断言「`eps=1e-9` 时迭代次数 ≤ 4、`eps=1e-12` 时 ≤ 6」，且**禁止用单次近似反解**（实测单步误差 0.59–3.40 m，不可接受）。实测数据见 §9.2.1 B2 |
| `gcjDistance_相对误差` | 1–5 km 段相对误差 ≤ **1%**（实测最大 0.53%）。⚠ 不要写成 ≤0.5%，会假失败 |
| `gcjToWgs_往返误差` | `gcjToWgs(wgsToGcj(p))` 与原点的距离 **< 1.5 m** |
| `仅GCJ转WGS后再转回_不变` | 幂等性（二次转换结果一致） |
| ⚠ TODO(M0) `基准点比对` | 在北京天安门、上海人民广场等固定点采集**真机高德地图实测坐标**作为基准，断言误差 < 2 m |
| `ThresholdAccumulator_噪声不累积` | 给 ±2m 抖动序列（有气压计阈值 3m），累计爬升为 **0** |
| `ThresholdAccumulator_阈值法重置` | 0→3→6 应得 ascent=6 且锚点=6 |
| `AscentAccumulator_双累加器独立` | 打点累加器（100m）触发 3 次时，统计累加器（3m）值 ≈ 实际爬升 |
| `Haversine_已知距离` | (0,0)→(0,1) ≈ **111.195 km**（±0.05 km；按 `EARTH_R = 6371008.8` 精确算得 111194.9 m。原写 111.32 km 是另一半径常量的结果，照抄会造成假红或掩盖回归） |
| `Haversine_同点` | 返回 0.0 |
| `StepCounter_回退检测` | 注入回退序列后 `wire == UNAVAILABLE` 且不再累加 |
| `AccelStep_合成信号` | 注入 2 Hz 正弦（模拟步频）100 个周期，计步误差 < 10% |
| `AccelStep_预热期不计步` | 前 25 步输出 0（预热期 = 25 步，取值唯一，与参数表一致） |
| `DouglasPeucker_共线点全删` | 直线上 100 点 → 只剩首尾 |
| `DouglasPeucker_拐点保留` | 保留显著拐点，误差 ≤ epsilon |
| `DouglasPeucker_分段不合并` | 两个 segment 分别抽稀，结果不跨段 |
| `MediaCluster_同格合并` | 同一小格内 5 张 → 1 个簇，`count=5` |
| `MediaCluster_缩放展开` | zoom 增大后，原 1 个簇拆成 5 个单点 |
| `Difficulty_边界值` | 4999m/299m → EASY；5000m/300m → MODERATE（左开右闭按 §4.7 的 `<`） |
| `AlertEngine_总开关关闭` | 不产生任何 `MarkerDraft` |
| `AlertEngine_关语音仍打点` | `voiceEnabled=false` 时标记照常产生 |
| `AlertEngine_不重复触发` | 距离停在 500m 反复采样，只触发 1 次 |
| `AlertEngine_双向独立` | 爬升 300m 后又下降 300m → 3 个 ascent + 3 个 descent |
| `CrsJson_未知枚举降级` | 解析 `type: "FOO"` → `MarkerType.UNKNOWN`，原始串保留 |
| `CrsJson_未知字段忽略` | 多出 `"newField": 1` 不报错 |
| `SchemaVersion_主版本过高` | `"2.0"` → 返回需升级错误，不抛异常 |

---

### 4.12 统计指标与分段计算（`core/data/stats/`）

口径的**唯一权威定义在 PRD 6.5.2 之后的「统计口径定义」小节**。本节只给实现落点，**不重复口径文字**——若本节与 PRD 口径不一致，以 PRD 为准。

```kotlin
object TripStatsCalculator {
    /**
     * @param points            已按 (segmentIndex, seq) 排序的原始轨迹点（含 quality 标记）
     * @param markers           全部标记，用于取登顶点做上下山切分
     * @param movingSecBySegment 每段的「运动秒数」——暂停时长无法从轨迹点推出，必须由外部传入
     */
    fun compute(
        points: List<TrackPoint>,
        markers: List<Marker>,
        movingSecBySegment: Map<Int, Long>,
    ): TripStats
}

object CalorieCalculator {          // PRD 6.5.2 公式 v1
    private const val MET_UPHILL = 7.0
    private const val MET_DOWNHILL = 4.0
    private const val MET_FLAT = 4.5
    private const val SLOPE_THRESHOLD = 0.03     // 净海拔斜率 ±3%
    private const val MIN_MOVING_SEC = 60L       // 样本下限，不足不出值

    /** 返回 kcal；运动时长 < 60s 返回 null（界面显示「—」，导出写 null） */
    fun estimate(points: List<TrackPoint>, bodyWeightKg: Int): Double?
}

object SplitsCalculator {
    fun byKilometer(points: List<TrackPoint>): List<KmSplit>
    fun byAltitudeGain(points: List<TrackPoint>, ascentThresholdM: Double): List<GainSplit>
}

object LegSplitter {
    /** 以**时间上最后一个** SUMMIT 标记为分界（PRD F-REC-37）；无登顶点返回 null */
    fun split(points: List<TrackPoint>, markers: List<Marker>): Legs?
}
```

| 实现要点 | 规则 |
| --- | --- |
| 有效点 | `quality == 0` 才参与距离、速度、海拔极值、卡路里计算；`quality != 0` 的点**仍参与绘制**（PRD 6.3.7） |
| 段内用时 | 段内用时 = 相邻有效点时间差之和，**且只在同一个 `segmentIndex` 内累加**；跨 segment 的时间差是暂停，不计入 |
| 为什么需要 `movingSecBySegment` 入参 | **暂停时长无法从轨迹点反推**（暂停期间根本没有点）。必须由 `RecordingSession` 在暂停时逐段记下时长并随记录落库（**承载结构：`recording_state.movingSecBySegmentJson`，§3.1.1**；崩溃恢复路径必须把该 JSON 读回，否则中断前各段运动时长永久丢失）；导入的历史数据若缺该信息，退化为「首尾点时间差」，并在详情页把该记录用时标注为估算 |
| 两个爬升累加器 | `totalAscentM` / `totalDescentM` 用 `ThresholdAccumulator`（3m / 10m，取值取决于 `trip.altitudeSource`），**与海拔打点累加器完全独立**（§4.3.1） |
| 尾段不足一格 | 照常输出，`distanceM` / `gainM` 写实际值（PRD 6.5.2） |
| 无登顶点 | `LegSplitter.split` 返回 `null`，详情页不显示上下山统计并给出说明（`F-REC-37`） |
| **`splits` / `legs` 不落库** | 二者都需要完整点序列，而详情页本来就要加载全部点。**按需计算**（O(n)，10800 点 < 20ms）并做内存 `LruCache`（key = `tripId`）。这样避免为它们各加一张表，也没有「表里的值与点不一致」的风险。若实测发现慢，再考虑落库（届时要加一致性校验） |
| 汇总统计要落库 | `trip` 表的统计字段在**保存记录时算一次**并写入；详情页只读不算，保证列表页无需加载轨迹点即可显示距离/爬升 |
| **`avgPaceSecPerKm` 是派生字段** | 不是传感器读数、也没有独立采集通道：它是 `movingDurationSec / (distanceM / 1000)` 的**派生值**（PRD 6.5.2 口径表），随上面「汇总统计要落库」一起在保存时算一次写入 `trip` 表。详情页与导出均**只读不算**，不重复计算。<br>**唯一实现**：`TripStatsCalculator.avgPaceSecPerKm(distanceM, movingSec)`（`core/data/stats/StatsCalculators.kt`）—— 落库、本地重算、分段统计与盲步揭晓面板四处都调它，同一个指标只允许有一份公式（D-37）。<br>空值约定：`distanceM < 50m` 时无意义，界面显示「—」，导出写 **`null`**；**不得**用步数那条历史哨兵 `-1`（PRD 7.3 空值约定：哨兵只用于步数，派生数值一律 `null`，两类写法不得混用） |

### 4.13 盲步目标生成（`core/map/blind/BlindDestinationGenerator.kt`）

盲步 F-BLIND-02/03/04。目标生成 = **圆环采样 → 高德步行路径规划可达性校验 → POI 兜底 → 可读报错**。

#### 4.13.1 生成流程

```
起点（GCJ-02）
   │
   ├─▶ 圆环采样候选点：θ ∈ [0°, 360°)，d ∈ 所选档位区间
   │      └─ GeoMath.destinationPoint(origin, θ, d)
   │
   ├─▶ 可达性校验：RouteSearchClient.walkRoute（单条，只请求 1 条路径）
   │      ├─ 通过（点数 ≥ 2 且 pathDistanceM ≤ d × 1.8）→ 采纳（kind = COORDINATE）
   │      └─ 失败 → 重试，≤ 10 次
   │
   ├─▶ 全部失败 → POI 候选兜底（类目词周边检索，kind = POI）
   │
   └─▶ 仍不可用 → 给出可读错误原因（不空转）
```

| 步骤 | 规则 |
| --- | --- |
| 圆环采样 | `GeoMath.destinationPoint(originLat, originLng, theta, d)`：θ 随机 **0–360°**，d 在**所选档位区间**内随机。采样在**圆环**（min ≤ d ≤ max）而不是圆盘上——盘内采样会让目标过于集中 |
| 可达性校验 | 每个候选用高德**步行路径规划**校验：`RouteSearchClient.walkRoute`（**单条封装：只请求 1 条路径，不用 3 备选**，省配额）；请求**串行**（遵守 §4.8 的 QPS 约定：高德个人 Key 有 QPS 限制） |
| 采纳条件 | 路径点数 ≥ 2 且 `pathDistanceM ≤ d × 1.8`（**路径/直线距离比上限**）。比值过大说明绕路过远，实际体验与预期距离不符 |
| 重试 | 校验失败重试，**最多 10 次**（`MAX_ATTEMPTS`） |
| POI 兜底 | 全部失败 → 用**周边 POI 候选**兜底（按类目词轮询周边检索，取落在距离区间内的候选；高德 `poiSearch` **必须给 keyword**，空 keyword 大概率返回空结果，故用一组覆盖率高的通用类目词逐个试）。兜底目标的 `pathDistanceM = null`（**绝不写 0**） |
| 兜底再失败 | 给出**可读错误原因**（「附近没有找到可达的目的地」），**不空转** |

> **为什么用「路径规划」而不是静态禁入区清单**：随机撒点可能落在水库中央、绝壁另一侧、封闭大院里；而高德步行规划**只返回可行走的路**，算不出路径的点基本就是不可去的点——用它当可达性判据，比维护静态禁入区清单更准也省事。

#### 4.13.2 距离档位（**区间**而非固定值）

| 档位 | 区间 | 适用 |
| --- | --- | --- |
| 短途 | 500–1200 m | 试玩、腿脚不便、雨天 |
| 中途 | 1200–3000 m | 日常散步（默认） |
| 长途 | 3000–6000 m | 半日探索 |

> 固定距离会让用户在多次盲步中感到重复，因此取**区间**。默认档位由 `blind_default_distance_m`（§3.5.1）推出：落在某个区间内就用该档；落在所有区间之外（合法范围 300–5000 比档位区间更宽）时取**距离最近**的档位。

#### 4.13.3 随机种子（可复现）

```
dailySeed(日期 + 0.01° 位置分块 + 序号)
```

| 组成 | 规则 |
| --- | --- |
| 日期 | `LocalDate.now().toEpochDay()` |
| 位置分块 | `floor(lat / 0.01)` 与 `floor(lng / 0.01)` —— 分块边长 0.01° ≈ **1.1 km 见方** |
| 序号 | `blindRunIndex`（由界面维护，0 起）；「再走一个」时 **+1** → 目标不同 |

同一天、同一街区、同一序号 → 同一种子 → **目标完全相同**（可复现）。

#### 4.13.4 工程约束

| 约束 | 说明 |
| --- | --- |
| 坐标系 | 全程 **GCJ-02**，**不做任何转换**（高德原生坐标） |
| `core:map` **不使用 Hilt** | 该模块无 Hilt 依赖；高德客户端（`RouteSearchClient` / `AmapSearchClient`）**由调用方构造并传入**（与 `PlanScreen` 同款范式） |
| 超时 | 路径规划**单次 8 秒**；生成中界面显示「正在寻找目的地…」，目标生成**目标耗时 ≤ 3 秒** |
| 失败 | 全部候选失败 → POI 兜底 → 仍不可用 → **可读错误原因**，不空转 |

### 4.14 盲步方位与到达判定（`core/map/blind/BlindTargetResolver.kt` + `core/location/compass/`）

盲步 F-BLIND-05/06/08/10。

#### 4.14.1 方位角与相对角

| 项 | 规则 |
| --- | --- |
| 绝对方位角 | `GeoMath.bearingDeg(from, to)` —— 球面公式，与 §4.2 `distanceMeters` 的 Haversine **同口径**（同一近似等级）；**输入必须同坐标系**（本项目内部统一 GCJ-02） |
| 相对角 | 相对角 = 目标绝对方位角 − 设备朝向，归一化到 **−180° ~ +180°**（0 = 正前方，+ = 顺时针向右）；罗盘不可用时相对角为 **null**（调用方降级） |

> ⚠ `LocationFix.bearing` 是 **GPS 航迹方向**（设备运动方向），**不是设备朝向**：站着不动时它没有意义，原地转身它也不变。用它画「目标在哪个方向」的箭头会给出错误指引。设备朝向必须来自 `TYPE_ROTATION_VECTOR`（陀螺仪 + 加速度计 + 磁力计融合）。

#### 4.14.2 设备朝向（罗盘）

`TYPE_ROTATION_VECTOR` → `SensorManager.getRotationMatrixFromVector` → `SensorManager.getOrientation`，须处理三件事：

| 要处理的事 | 做法 |
| --- | --- |
| 设备无该传感器 | `getDefaultSensor(TYPE_ROTATION_VECTOR)` 判空 → `available = false` → 走降级链②③（**不静默失败**，界面给出「无方向传感器」说明） |
| 屏幕旋转补偿 | 按当前 `Surface.ROTATION_*` 用 `SensorManager.remapCoordinateSystem` 重映射（屏幕上方 = 设备前方）；不补偿则横屏下箭头**偏 90°** |
| 方位角跳变 | 上一帧 359°、当前帧 1° 的差值是 −358°（= +2°）；> 180° 时按**角度环绕插值**取最短路径，避免箭头瞬间转一整圈 |

**降级链三级**（不得跳级、不得静默失败）：

| 级 | 条件 | 表现 |
| --- | --- | --- |
| ① | 罗盘可用 | **相对方向箭头**（旋转到相对角） |
| ② | 罗盘不可用 | **绝对方位角 + 文字方向**（八向本地化词走 `core/resources` 的字符串数组） |
| ③ | 罗盘与绝对方位角都不可用 | **只显示距离** + 说明文案 |

#### 4.14.3 到达判定

| 项 | 规则 |
| --- | --- |
| 基础半径 | 直线距离 ≤ **20 m** |
| 精度收紧 | GPS 精度**优于 10 m** 时，把阈值**收紧到实际精度**（如精度 5 m → 阈值 5 m） |
| 精度差不放大 | 精度差（> 20 m）时**不放大**阈值——放大只会导致「还没到就揭晓」，且揭晓地点与实际位置严重不符。**收紧是唯一安全的选择** |

#### 4.14.4 语音播报

| 项 | 规则 |
| --- | --- |
| 播报节点 | 剩余 **200 m** / **50 m** / **到达**，三个节点各播一次（幂等，不重复） |
| 方向提示节流 | **30 s** 节流 + **45°** 角度阈值（两个条件都满足才播；从未播过方向时直接播第一次）；剩余距离 ≤ 100 m 时不再播方向 |
| 角度比较 | 两个角度取**最小夹角**（0–180°，跨 ±180° 边界也正确） |
| 决策位置 | 播报决策**全在 `RecordingSession` 内完成**（`BlindVoiceEngine`），UI 层**只消费事件流播报**——**不出现两份播报基准**（见 §9.3 D-35） |
| 基准持久化 | 已播报基准（200m / 50m / 已到达 / 上次方向播报）落 `recording_state.blindSpokenMarksJson`，崩溃恢复后**不重复播报** |

---

## 5. 页面 × ViewModel 契约

### 5.1 通用约定

```kotlin
abstract class GhViewModel<S : Any, E : Any, F : Any>(initial: S) : ViewModel() {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<S> = _state.asStateFlow()

    private val _effect = Channel<F>(Channel.BUFFERED)
    val effect: Flow<F> = _effect.receiveAsFlow()

    protected val current: S get() = _state.value
    protected fun setState(reduce: S.() -> S) { _state.update(reduce) }
    protected suspend fun send(effect: F) { _effect.send(effect) }

    abstract fun onEvent(event: E)
}
```

| 约定 | 说明 |
| --- | --- |
| 单向数据流 | UI 只发 `Event`，只读 `State`；一次性动作（导航、Toast、TTS）走 `Effect` |
| **UiState 必须不可变且可比较** | `data class`，避免 Compose 无效重组 |
| **UiState 不持有 Android 类型** | 不出现 `Uri` / `Context` / `Drawable`；用 `String` / 自定义值类 |
| **列表数据不在 State 里存 Entity** | 存 UI 模型（已格式化好的展示字符串 + 枚举），格式化在 ViewModel 做 |
| 耗时操作 | 一律 `viewModelScope.launch { withContext(io) { ... } }` |
| Compose 收集 | `collectAsStateWithLifecycle()`（不是 `collectAsState`），避免后台重组 |

### 5.2 页面契约表（P-01 ~ P-25）

| 页面 | ViewModel | 核心 UiState | 主要 Event | Effect |
| --- | --- | --- | --- | --- |
| **P-01 权限引导** | `PermissionViewModel` | `perms: Map<GhPermission, PermState>`、`allGranted: Boolean`、`privacyAgreed: Boolean` | `Request(p)`、`RequestAll`、`AgreePrivacy` | `OpenAppSettings(p)`、`ToHome`（**只列定位 / 通知 / 计步三项**；媒体读取权限属 PRD §10「按需」档，进照片地图页再申请） |
| **P-02 首页地图** | `HomeViewModel` | `camera: CameraState`、`plannedRoutes: List<RouteChip>`、`hasActiveRecording: Boolean`、`layer: MapLayer`、`mapReady: Boolean` | `MoveCamera`、`Locate`、`ToggleLayer`、`PlanClicked`、`StartRecordClicked` | `OpenPlan`、`OpenRecordingSetup`、`Navigate(DeepLink)` |
| **P-03 选点** | `PlanPickViewModel` | `pickTarget: START/END`、`start: PointUi?`、`end: PointUi?`、`query: String`、`suggestions: List<TipUi>`、`searching: Boolean`、`searchError: GhError?` | `MapTapped(p)`、`SearchChanged(q)`、`TipSelected(t)`、`PoiClicked(poi)`、`UseCurrentLocation`、`DragPoint(target, p)` | `Toast(msg)` |
| **P-04 推荐列表** | `PlanSuggestViewModel` | `legs: List<RouteCandidateUi>`（距离/耗时/爬升/难度/是否估算）、`selectedIndex: Int`、`loading: Boolean`、`elevationUnavailable: Boolean` | `Select(i)`、`Confirm`、`Replan`、`ManualMode` | `OpenManual`、`OpenSave`、`Toast` |
| **P-05 手动打点** | `PlanManualViewModel` | `waypoints: List<WaypointUi>`（序号）、`lineMode: STRAIGHT/SNAP`、`totalDistanceM: Double`、`canUndo: Boolean` | `MapTapped`、`Undo`、`DragWp(i, p)`、`DeleteWp(i)`、`ToggleLineMode`、`Confirm` | `OpenSave`、`Toast(超 50 点提示)` |
| **P-06 保存线路** | `PlanSaveViewModel` | `name: String`（默认取终点 POI 名）、`note: String`、`nameError: Int?` | `NameChanged`、`NoteChanged`、`Save` | `Back`、`Toast(已保存)` |
| **P-07 计划列表** | `PlanListViewModel` | `routes: List<RouteRowUi>`（名称/总距离/总爬升/创建时间） | `Open(id)`、`Rename(id)`、`Delete(id)`、`Export(id)`（`F-PLAN-43`）、`New` | `OpenPick`、`OpenExport(id)` |
| **P-08 记录页** | `RecordingViewModel` | 见 §5.3 | `Pause/Resume/Summit/DropMarker/Stop` | `Toast`、`Speak`、`Vibrate`、`ExitToSave` |
| **P-09 记录保存** | `RecordSaveViewModel` | `summary: TripSummaryUi`、`name: String`、`note: String`、`planLinked: Boolean` | `Save`、`Discard`、`NameChanged` | `Back`、`Toast` |
| **P-10 记录列表** | `HistoryListViewModel` | `trips: List<TripRowUi>`（含轨迹缩略图几何）、`summary: ListSummaryUi`、`groupByMonth: Boolean`、`empty: Boolean`、`swipedId: String?` | `Open(id)`、`Delete(id)`、`BatchDelete(ids)`、`BatchExport(ids)`、`Search(q)`、`Filter(f)` | `Toast`、`UndoDelete(id)` |
| **P-11 记录详情** | `HistoryDetailViewModel` | `trip: TripDetailUi`、`tab: OV/CHART/SPLIT/MARKER/PHOTO`、`altitudeCurve: List<ChartPoint>`、`paceCurve`、`splits: List<SplitUi>`、`legs: LegsUi`（登顶点切分）、`markers: List<MarkerRowUi>`、`media: List<MediaThumbUi>`、`cursorIndex: Int?`、`altitudeLowPrecision: Boolean` | `SelectTab`、`CursorMoved(i)`、`Rename`、`Delete`、`Export`、`Share`、`LocateMarker(i)`、`EditMarkerNote(i)`、`SaveTrackScreenshot` | `OpenMediaViewer(i)`、`OpenExport`、`Toast` |
| **P-12 照片地图** | `MediaMapViewModel` | `clusters: List<ClusterUi>`、`zoom: Float`、`selectedCluster: ClusterUi?`、`strip: List<MediaThumbUi>`、`stripIndex: Int`、`scanning: Boolean`、`scanProgress: Float`、`permissionMissing: Boolean`、`approximateLocation: Boolean` | `ZoomChanged`、`ClusterClicked`、`StripScrolled(i)`、`Rescan`、`SheetHeightChanged` | `OpenViewer(i)` |
| **P-13 媒体查看器** | `MediaViewerViewModel` | `index: Int`、`total: Int`、`current: MediaFullUi`、`isVideo: Boolean` | `Swipe(delta)`、`ShowOnMap`、`Share`、`Delete` | `Back`、`Toast` |
| **P-14 设置** | `SettingsViewModel` | `groups: List<SettingGroupUi>`（按 PRD 6.7 分组）、`barometerHint: Boolean`、`importRunning: Boolean` | `Toggle(key)`、`Select(key, value)`、`NumberChanged(key, v)`、`ResetToDefault`、`ExportOne`、`ExportAll`、`Import` | `PickExportDir(SAF)`、`PickImportFiles`、`OpenExportProgress`、`OpenImportPreview`、`Recreate`(语言切换)、`Toast`、**`OpenVoiceTest`**（F-SET-07 语音播报试听面板；面板为 Screen 局部状态，自持 TTS 引擎） |
| **P-15 关于** | `AboutViewModel` | `versionName`、`versionCode`、`repoUrl`、`license`、`privacyUrl` | `OpenLink(k)` | `OpenBrowser(url)` |
| **P-16 导出进度** | `ExportProgressViewModel` | `phase: Phase`、`percent: Float`、`currentItem: String?`、`done: Boolean`、`resultPath: String?`、`error: GhError?` | `Cancel`、`OpenFolder`、`Share` | `OpenShareSheet(uri)`、`Toast` |
| **P-17 导入预览** | `ImportPreviewViewModel` | `sourceCount: Int`、`trips: Int`、`routes: Int`、`conflicts: List<ConflictRowUi>`、`suspected: List<ConflictRowUi>`、`crsConvert: CrsConvertUi?`、`policy: ConflictPolicy`、`applyToAll: Boolean`、`previewOnly: Boolean`、`restoreSettings: Boolean`（默认 `false`，`F-IO-36`）、`settingsDiff: List<SettingDiffUi>`（勾选后才计算，`F-IO-37`）、`oversizeWarning: Boolean`（ZIP > 500MB 置位，`F-IO-64`） | `PolicyChanged`、`ApplyToAllToggled`、`RestoreSettingsToggled`、`Confirm`、`Cancel` | `OpenImportProgress`、`Toast` |
| **P-18 导入结果** | `ImportResultViewModel` | `success: Int`、`skipped: Int`、`failed: Int`、`failures: List<FailureRowUi>`（文件 + 条目 + 原因） | `RetryFailed`、`Close` | `Back` |
| **P-19 盲步行走页** | `BlindWalkViewModel` | 见 §5.2.1（`BlindWalkUiState`：active / paused / remainingDistanceText / relativeBearingDeg / absoluteBearingDeg / walkedDistanceText / elapsedText / ascentText / avgPaceText / voiceEnabled / showMap / compassAvailable / revealed / targetLat / targetLng / targetLabel） | `onTogglePause()`、`onToggleVoice()`、`stop()`、`discard(draft)`、`save(draft)` | **无**（本项目范式为 ViewModel 暴露普通方法，一次性 UI 效果放 Screen 局部状态） |
| **P-20 盲步揭晓面板** | —（`BlindRevealSheet` 是 Composable，回调由 P-19 的 ViewModel 驱动） | 见 §5.2.1 | `onAgain()`、`onFinish()`、`saveAsPlannedRoute()` | **无** |
| **P-21 个人信息** | `ProfileViewModel` | `nickname: String`（本机昵称，空串 = 未设置）、`tripCount: Int`、`totalDistanceText: String`、`totalAscentText: String`、`totalDurationText: String` | `setNickname(value: String)` | **无**（进设置页 P-14 / 关于页 P-15 由 `:app` 壳层用 `onOpenSettings` / `onOpenAbout` 回调接上 —— `:feature:*` 之间不得互相依赖） |
| **P-22 健康设备列表** | `WearDevicesViewModel` | 已绑定设备清单（名称 / 电量 / 连接状态）+「添加设备」入口；未绑定任何设备时的**空态**（PRD `F-WEAR-03`） | 打开设备详情 / 添加设备 / 解绑 | 跳转设备详情页（P-23） |
| **P-23 设备详情** | `WearDevicesViewModel` | 单台设备的实时心率 / 血氧 / 电量 / **能力明细**（设备自述支持哪些健康能力）、设备信息（型号 / 固件 / 标识）（PRD `F-WEAR-04`） | 解绑 / 重试连接 | ⚠ **厂商中立** —— 型号与固件只认「驱动实际报告出来的」，换厂商驱动时该页不因写死某厂商而为空；解绑冷却期内「重试」会**作废负缓存**（真的重连） |
| **P-24 设备配对** | `WearPairingViewModel` | 扫描结果 / 配对四态（扫描中 / 配对中 / 配对失败 / 已配对）+ **可读的失败原因**（`DeviceReason` 8 档）（PRD `F-WEAR-05`） | 选中设备 / 重新扫描 / 重试 | ⚠ 失败原因必须**可读**，不得出现含义为空的「响应缺少 payload」 |
| **P-25 健康数据** | `HealthViewModel` | **全部健康指标**（指标全集 **16 项**：心率 / 血氧 / 体温 / 压力 / **血压** / 睡眠 / 电量 / 设备信息 / 气压 / 海拔 / 爬升 / 步数 / **距离** / **卡路里** / 配速 / 速度）；**有数据的项直接显示**（带「测于 HH:mm」），**无数据的项默认收起、可手动展开**（展开显示「无数据」—— **不是不列**）；页级**图例**按设备级来源归并（PRD `F-WEAR-36`） | 展开 / 收起指标行 / 切换日期 | ⚠ **只统计窗口行**（原始分钟样本不参与）；下方给出常态采集开关与频率档位 |

**P-21 个人信息页（`feature:profile`）**：契约细则见 §2.1.2。

**P-19 / P-20（盲步行走页 / 揭晓面板）**：契约细则见 §5.2.1。

### 5.2.1 P-19 / P-20 盲步契约细则（盲步 F-BLIND-01，＋设计补充）

> ⚠ **本项目的实际范式是「单个 `data class XxxUiState` + `StateFlow` + ViewModel 暴露普通方法」**，**没有 `UiEvent` / `UiEffect` 基类**——§5.1 描述的是设计稿形态。本节按**实际代码**写：上表「主要 Event」列填的是 ViewModel 暴露的**普通方法**，「Effect」列为空（一次性 UI 效果放 Screen 局部状态）。

**P-19 盲步行走页 —— `BlindWalkUiState`**

```kotlin
data class BlindWalkUiState(
    val active: Boolean = false,
    val paused: Boolean = false,
    val remainingDistanceText: String = "",        // 剩余直线距离（已按当前单位格式化）
    val relativeBearingDeg: Double? = null,        // 相对设备朝向；null = 罗盘不可用
    val absoluteBearingDeg: Double = 0.0,          // 相对正北（0–360°），降级展示
    val walkedDistanceText: String = "",            // 已走距离（已按当前单位格式化）
    val elapsedText: String = "0:00:00",           // 运动时长 h:mm:ss
    val ascentText: String = "",                    // 累计爬升（已按当前单位格式化）
    val avgPaceText: String? = null,                // 平均配速；null = 不可用（距离 < 50m）
    val voiceEnabled: Boolean = true,              // 跟随设置项实时生效
    val showMap: Boolean = false,                  // blind_show_map，默认关闭
    val compassAvailable: Boolean = false,         // 决定走降级链①还是②③
    val revealed: Boolean = false,                 // 是否已到达揭晓
    val targetLat: Double? = null,                 // 仅揭晓面板使用，行走页不得展示
    val targetLng: Double? = null,
    val targetLabel: String? = null,               // 生成时拿到的 POI 名；可能为 null
)
```

**`BlindWalkViewModel` 暴露的方法**（无 Event / Effect 类型）

| 方法 | 签名 | 说明 |
| --- | --- | --- |
| 暂停 / 继续 | `fun onTogglePause()` | 转发给 `RecordingSession.pause()` / `resume()` |
| 语音开关 | `fun onToggleVoice()` | 写 `blind_voice_enabled`，`RecordingSession` 侧即时生效 |
| 结束本次 | `suspend fun stop(): TripDraft?` | 产出 draft，由调用方决定保存 / 丢弃 |
| 放弃本次 | `suspend fun discard(draft: TripDraft)` | 丢弃已落库的轨迹点与标记 |
| 保存本次 | `suspend fun save(draft: TripDraft): Boolean` | 走既有保存大事务（§3.4），盲步信息**同事务**落库 |

**数据来源纪律**（只读 `RecordingSession`，UI 层不另算第二份）

| 数据 | 来源 | ViewModel **不做**的事 |
| --- | --- | --- |
| 剩余距离 / 方位角 | `RecordingSession.state` | 不自己订阅 `LocationProvider` 算第二份 |
| 已走距离 / 时长 | `RecordingSession.state` | 不自己计时 |
| 语音开关 / 是否显示底图 | `SettingsRepository.settings` | 不存本地副本 |
| 目标坐标 | `RecordingSession.state` 的 `blindContext` | 不自己持有 |

**P-19 UI 组成**

| 元素 | 规格 |
| --- | --- |
| 方向箭头 | **96 dp** 旋转箭头，旋转角 = `relativeBearingDeg`；罗盘不可用时**不渲染箭头**，改渲染绝对方位角 + 文字方向 |
| 剩余距离 | **48 sp** 粗体；下方 13 sp 的「剩余」标签 |
| 已走距离 / 时长 | 13 sp 副行：「已走 x · h:mm:ss」 |
| 暂停 | 顶栏图标按钮 + 顶部「已暂停」浮层 |
| 语音开关 | 顶栏图标按钮（音量开 / 关） |
| 结束 | 底部按钮：**点击** → 弹「保存 / 丢弃」确认框；**长按 1.5 s** → 跳过确认直接结束（与 P-08 的 `F-REC-06/07` 同款口径）。**按钮内不放长按提示行** —— 两个按钮并排时一个两行一个一行会底边不齐（2026-11-10 用户反馈）；长按是快捷路径，不是唯一路径 |
| 再走一个 | 底部按钮：先保存当前这一场，再生成新目标（种子序号 +1） |
| 无底图说明行 | 11 sp 提示「盲行模式 · 只显示方向与距离」，让「看不到地图」读起来是**刻意设计**而不是功能缺失 |

**P-20 盲步揭晓面板 —— `BlindRevealSheet`**

| 元素 | 规格 |
| --- | --- |
| 地点名 | **三级兜底**：① 目标自带 POI 名 → ② 逆地理解析（`AmapSearchClient.regeocode`）→ ③ 「未知地点（坐标）」。**不得留空** |
| 坐标 | `%.5f` 展示目标经纬度（GCJ-02） |
| 目标缩略图 | 170 dp 高：目标标记 + 已走轨迹（**此处允许显示目标**——到达之后目标不再是秘密，与行走页的「不剧透」硬规则互补） |
| 实际距离 | 本场记录的实际距离 |
| 用时 | 本场记录的运动时长 |
| 爬升 / 配速 | 统计区为 **2×2**（距离 / 运动时长 / 累计爬升 / 平均配速）。爬升取 `SessionState.Active.ascentM`——它就是 `statAccumulator.ascent`，与落库 `trip.totalAscentM` **同一个累加器**；配速走 `TripStatsCalculator.avgPaceSecPerKm(distanceM, movingSec)`，与记录落库**同一份公式**（D-37）。距离 < 50 m 时配速不可用 → 显示「--」 |
| 再走一个 | 走 P-19 的「再走一个」流程 |
| 结束并保存 | 停止会话 → `save(draft)` → 退出盲步页 |
| 存为计划线路 | 写入既有 `planned_route` + `planned_leg`（`legType = OUTBOUND`，`source = "BLIND"`），名称取「盲步 · <地点名>」；高程不可用时 `ascentM` / `descentM` / `difficulty` 写 **null**（**绝不写 0**，PRD H-06） |

> ✅ **v0.6.2 已补齐**：本节此前挂着一条「⚠ 实现现状提示」（面板只渲染距离与用时两项）。v0.6.2 起
> 统计区为 2×2，四项齐全，`F-BLIND-11` 闭环。

### 5.3 P-08 记录页契约（最复杂，单列）

```kotlin
data class RecordingUiState(
    val active: Boolean = false,
    val paused: Boolean = false,
    val elapsedSec: Long = 0,                 // 已格式化前的秒数
    val distanceM: Double = 0.0,
    val ascentM: Double = 0.0,
    val descentM: Double = 0.0,
    val currentAltitudeM: Double? = null,     // null → 显示「—」
    val altitudeSource: AltitudeSource = AltitudeSource.GPS_ONLY,
    val altitudeLowPrecision: Boolean = false, // 无气压计 → 「GPS 估算」角标（F-REC-61）
    val steps: Int = -1,                      // -1 → 显示「—」
    val stepSource: StepSourceKind = StepSourceKind.UNAVAILABLE,
    val stepAlgorithmWarning: Boolean = false, // ③ 加速度计算法 → 提示耗电（F-REC-71）
    val speedMps: Double = 0.0,
    val paceSecPerKm: Int = 0,
    val track: TrackRenderData = TrackRenderData.Empty,   // 已按 zoom 抽稀的渲染数据
    val markers: List<MarkerUi> = emptyList(),
    val plannedPolyline: List<LatLngUi> = emptyList(),     // 关联计划线路（F-PLAN-44）
    val alertsEnabled: Boolean = true,                     // 顶栏「提醒:开」指示（F-ALERT-04）
    val keepScreenOn: Boolean = true,
    val primaryMetric: PrimaryMetric = PrimaryMetric.DISTANCE, // 点击切换主位（F-REC-15）
    val gpsSearching: Boolean = false,                     // 「正在搜索卫星」（PRD 9.6）
    val majorMetric: String = "0.00",                      // 已格式化（单位随设置）
    val majorUnit: String = "km"
)

sealed interface RecordingEvent {
    data object Pause : RecordingEvent
    data object Resume : RecordingEvent
    data class Summit(val note: String?) : RecordingEvent
    data class DropMarker(val note: String) : RecordingEvent
    data object Stop : RecordingEvent            // UI 侧需长按 1.5s（F-REC-06）
    data object CyclePrimaryMetric : RecordingEvent
    data object CalibrateAltitude : RecordingEvent  // F-REC-64
    data class ManualSteps(val steps: Int) : RecordingEvent  // F-REC-73
}

sealed interface RecordingEffect {
    data class Toast(val textRes: Int, val args: List<Any> = emptyList()) : RecordingEffect
    data class Speak(val utterance: TtsUtterance) : RecordingEffect
    data object Vibrate : RecordingEffect
    data object ExitToSave : RecordingEffect
}
```

| 交互 | 规格 |
| --- | --- |
| 数据刷新 | **每秒一次**（`F-REC-16`）；UI 侧用 `flow { while(true){ emit(Unit); delay(1000) } }` 驱动，**不要**让数据源每秒重建 State |
| 暂停时 | 面板整体变灰 + 「已暂停」浮层（`F-REC-17`） |
| 停止按钮 | 长按 1.5s + 进度环反馈（`F-REC-06`） |
| 屏幕常亮 | `keepScreenOn = settings.recordKeepScreenOn`（`F-REC-18`），Compose 用 `DisposableEffect` 加 `FLAG_KEEP_SCREEN_ON` |
| 地图轨迹更新 | **不每秒重绘整条线**：增量 `addPolyline(points)` 追加末段；暂停后新建一条 Polyline（**不连接**，`F-REC-05`） |
| 提醒指示 | 顶栏显示当前提醒开关状态图标（`F-ALERT-04`） |

### 5.4 导航图

```kotlin
sealed class GhRoute(val route: String) {
    data object Permissions : GhRoute("permissions")
    data object Home : GhRoute("home")                                  // Tab
    data object PlanList : GhRoute("plan")                              // Tab
    data object PlanPick : GhRoute("plan/pick?routeId={routeId}&target={target}")   // target=start|end，缺省 start
    data object PlanSuggest : GhRoute("plan/suggest")
    data object PlanManual : GhRoute("plan/manual")
    data object PlanSave : GhRoute("plan/save?routeId={routeId}")
    data object RecordingSetup : GhRoute("record/setup")
    data object Recording : GhRoute("record/live")                      // 全屏覆盖，不入 Tab
    data object RecordSave : GhRoute("record/save")
    data object HistoryList : GhRoute("history")                        // Tab
    data object HistoryDetail : GhRoute("history/{tripId}")
    data object MediaMap : GhRoute("media?tripId={tripId}")
    data object MediaViewer : GhRoute("media/viewer?index={index}")
    data object Settings : GhRoute("settings")                          // Tab
    data object About : GhRoute("about")
    data object ExportProgress : GhRoute("io/export")
    data object ImportPreview : GhRoute("io/import/preview")
    data object ImportResult : GhRoute("io/import/result")
}
```

| 规则 | 说明 |
| --- | --- |
| 底部导航 | 只在 Home / PlanList / HistoryList / Settings 显示（PRD 8.2） |
| **P-08 记录页为全屏覆盖** | 用 `NavHost` 外层的全屏目的地，**不显示底部导航**（PRD 8.2） |
| 记录中退出 | 记录页返回键拦截：提示「记录仍在后台进行」而非直接停止（`F-REC-51`） |
| 深链 | 支持 `gohiking://` scheme（供分享导入 `F-IO-23`）；⚠ TODO(M0) 增加 debug-only 的 `gohiking://debug/pXX` 直达深链，便于对照原型与真机（原型已有 `#pXX`） |

---

## 6. 平台能力实现

### 6.1 前台服务与记录会话（`core/data/recording/`）

**核心设计：`RecordingSession` 是唯一可变状态源，`Service` 只管生命周期与通知。**

```kotlin
@Singleton
class RecordingSession @Inject constructor(
    private val locationProvider: LocationProvider,
    private val altitudeFuserFactory: AltitudeFuser.Factory,   // ⚠ 工厂注入，见代码块后说明
    private val stepSourceFactory: StepSourceFactory,
    private val alertEngineFactory: AlertEngine.Factory,       // ⚠ 工厂注入，见代码块后说明
    private val sampler: TrackSampler,
    private val stateDao: RecordingStateDao,
    private val clock: Clock,
    @ApplicationScope private val scope: CoroutineScope,
) {
    val state: StateFlow<RecordingSessionState>
    // extraBufferCapacity 必须显式声明（建议 64 + DROP_OLDEST + 丢点计数），见 §6.2
    val samples: SharedFlow<TrackSample>

    fun start(planRouteId: String?, name: String)      // F-REC-01/02
    fun pause()                                        // F-REC-04，结束当前 segment
    fun resume()                                       // F-REC-05，segmentIndex + 1
    fun markSummit(note: String?)                      // F-REC-30
    fun dropMarker(note: String)                       // F-REC-40
    fun stop(): TripDraft                              // F-REC-06/07
    suspend fun save(draft: TripDraft)                 // 大事务，见 §3.4
}
```

> **为什么 AltitudeFuser / AlertEngine 必须工厂注入（2026-09-19 审阅修正）**：两者都持有**逐场可变状态**（`altRef`、气压基准、三个打点基准、`ThresholdAccumulator` 锚点）。`RecordingSession` 是 `@Singleton`（冻结决策），若直接持有这两个协作者，**第二场记录会继承第一场的基准**——首场一切正常，测试极难发现。规则：
> - `start()` 时新建：`altitudeFuser = altitudeFuserFactory.create(hasBarometer)`；`alertEngine = alertEngineFactory.create(alertSettings)`
> - 两者必须提供 `restore(state)`：崩溃恢复时从 `recording_state` 回灌基准，否则恢复后提醒会重复触发（见 §6.6）
> - 对应 §9.3 的实现约束，§8.8 必须提供 `FakeAltitudeFuser` / `FakeAlertEngine`

| 项 | 规格 |
| --- | --- |
| 服务类型 | `android:foregroundServiceType="location"`（`FOREGROUND_SERVICE_LOCATION`，Android 14+ 必需） |
| 启动 | `ServiceCompat.startForeground(this, NOTIF_ID, notif, FOREGROUND_SERVICE_TYPE_LOCATION)`；**必须在 `startForegroundService` 后 5 秒内调用**，否则 ANR/崩溃 |
| `onStartCommand` 返回 | `START_STICKY` |
| `stopWithTask` | `false`（任务划掉后仍记录，`F-REC-51`） |
| 通知内容 | 「正在记录 · 距离 x.xx km」，**每 5 秒更新一次**（不是每秒，省电） |
| 通知动作 | 暂停 / 继续 / 停止（`F-REC-52`），用 `PendingIntent.getService` + Action |
| 停止条件 | 用户停止 + 保存/丢弃完成 → `stopSelf()` |
| 权限降级 | 无**精确位置**权限（只授「大致位置」等同未授）→ 不开始记录，提示并引导到系统设置改为精确位置（`F-REC-53`）；通知权限缺失 → 记录照跑，仅通知栏无卡片 |
| 国产 ROM 引导 | 首次记录时检测厂商（`Build.MANUFACTURER`），给对应「电池优化白名单」引导文案（`F-REC-54`） |

### 6.2 定位（`core/location/`）

```kotlin
interface LocationProvider {
    val fixes: Flow<LocationFix>          // 仅 GCJ-02
    fun start(intervalMs: Long)
    fun stop()
}

data class LocationFix(
    val lat: Double, val lng: Double,     // 统一 GCJ-02
    val altitudeM: Double?,
    val verticalAccuracyM: Float?,
    val mslAltitudeM: Double?,            // API 34+
    val accuracyM: Float,
    val speedMps: Float,
    val bearing: Float,
    val timestampMs: Long,
)
```

| 主/备 | 实现 | 坐标系处理 |
| --- | --- | --- |
| 主 | `AmapLocationSource`（`AMapLocationClient`） | 已返回 GCJ-02，**不转** |
| 备 | `FusedLocationSource`（`FusedLocationProviderClient`） | 返回 WGS-84，**必须转 GCJ-02** ⚠ |

| 规则 | 说明 |
| --- | --- |
| 主备切换 | 高德连续 30 秒无回调或返回错误码 → 切 Fused，并记录日志；恢复后切回 |
| 采样间隔 | 高精度 1000ms / 省电 3000ms（PRD 6.3.7） |
| 高德回调线程 | **不在回调里做算法**：立即 `trySend` 进 **Channel(capacity = 64, onBufferOverflow = DROP_OLDEST)**，算法在 `Default` 处理；**丢点必须计数并打日志**——记录场景丢一个点 = 数据永久缺失，会话结束时 diagnostics 里丢点数 > 0 必须可见 |
| 暂停时 | **停止定位**（省电），恢复时重新 `start` |
| 高德定位模式 | 高精度模式 `Hight_Accuracy`；省电模式 `Battery_Saving` |

### 6.3 传感器（`core/location/sensor/`）

| 传感器 | 采样 | 说明 |
| --- | --- | --- |
| `TYPE_PRESSURE` | `SENSOR_DELAY_NORMAL`，聚合到 1Hz | 启动记录时 `getDefaultSensor()` 判空（`F-REC-60`），结果写 `trip.hasBarometer` |
| `TYPE_STEP_COUNTER` / `DETECTOR` | `SENSOR_DELAY_UI` | 见 §4.4 |
| `TYPE_ACCELEROMETER` | 50 Hz（仅 ③ 启用时） | 记录结束必须 `unregisterListener` |
| `TYPE_ROTATION_VECTOR` | `SENSOR_DELAY_UI` | **罗盘 / 设备朝向**（盲步 F-BLIND-06）。与既有气压计、计步传感器**并列**；仅在盲步行走页存活时注册监听，**离开页面立即注销**（省电——陀螺仪一直转比计步更耗电）。无该传感器时走 §4.14 的降级链②③（绝对方位角 + 文字方向 → 只显示距离） |

| 规则 | 说明 |
| --- | --- |
| 注册时机 | **仅记录中注册**，暂停时注销（除计步，计步在暂停时需要维护基准） |
| 罗盘监听 | **仅盲步行走页存活时注册**，离开页面立即 `unregisterListener`（§4.14.2）；罗盘用**工厂**创建（`CompassProviderFactory`），不跨场复用（见 §9.3 D-33） |
| 一律提供 `FakeSensorSource` | 供单元测试注入固定序列（§8.2 依赖） |
| 首次无气压计弹窗 | 只弹一次，`barometer_hint_shown` 控制（`F-REC-62`） |

### 6.4 地图封装（`core:map`）

```kotlin
@Composable
fun GhMapView(
    camera: CameraState,
    overlays: MapOverlays,
    onMapClick: (LatLngUi) -> Unit,
    onPoiClick: (PoiUi) -> Unit,
    onMapLongClick: (LatLngUi) -> Unit,
    onCameraIdle: (zoom: Float) -> Unit,
    modifier: Modifier = Modifier,
)
```

**高德 `MapView` 生命周期接入（Compose 里最容易出内存泄漏的地方）**

```kotlin
// ⚠ 用 remember 持有 MapView：原写法让 DisposableEffect 引用 factory 的局部变量（编译不过），
//   且 factory 与 onDispose 各调一次 onDestroy（双重销毁）。修正（审阅 D14）：
//   onDestroy 只在 onRelease 调用【一处】；旋转/后台丢状态由 onSaveInstanceState 桥接。
val mapView = remember { MapView(context) }

AndroidView(
    factory = { mapView.apply { onCreate(null) } },
    update = { /* 提交 overlays */ },
    onRelease = { it.onDestroy() },          // 销毁唯一出口
)

DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
        when (event) {
            ON_RESUME -> mapView.onResume()
            ON_PAUSE -> { mapView.onPause(); mapView.onSaveInstanceState() }
            else -> Unit
        }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }   // 不在此调 onDestroy
}
```

| 规则 | 说明 |
| --- | --- |
| 覆盖物批量提交 | 每帧最多一次：先在 `Default` 算好数据，`withContext(Main)` 里统一 diff 后增删 |
| 轨迹绘制 | 每个 `segment` 一条 `Polyline`，**段间不连线**（`F-REC-05`）；线宽用 `AMap` 的 `width`（dp），缩放时视觉一致（PRD 6.1 交互说明） |
| 地图语言 | 语言切换时调 `AMap.setMapLanguage(...)`（`F-I18N-20`）。⚠ TODO(M0) 确认 3D SDK 是否支持及常量取值 |
| 标记图标 | 用 `BitmapDescriptorFactory.fromBitmap()` 缓存 5 类图标（登顶/距离/爬升/下降/手动），**避免每帧新建** |
| 地图类型 | 标准 / 卫星（`F-MAP-04`）；深色主题切高德夜间样式（PRD 8.4） |
| 无 Key / 初始化失败 | 降级为占位提示，**记录功能仍可用**（PRD 9.6） |
| 依赖图 | ⚠ TODO(M0) 若改用 MapLibre（`FEASIBILITY-TERRAIN.md` 的真 3D 路线），本节需重写；v1.0 不走这条路 |

### 6.5 语音播报（`core/location/tts/`）

| 项 | 规格 |
| --- | --- |
| 引擎 | Android `TextToSpeech`，`onInit` 成功后 `setLanguage(Locale)`（`F-I18N-30`） |
| 音频焦点 | `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`（`F-ALERT-42`），播报后 `abandonAudioFocusRequest` |
| 队列 | `QUEUE_FLUSH`（新播报打断旧播报，登山场景不需要排队） |
| 引擎不可用 | `onInit == ERROR` 或语言不可用 → **静默降级，只打点不报错**（`F-ALERT-43`） |
| 语言包缺失 | 提示下载，并降级为静默打点（`F-I18N-32`） |
| 语言切换后 | `shutdown()` → 重新 `TextToSpeech(...)` 初始化（`F-I18N-33`） |
| 文案来源 | **`strings_tts.xml`**，与显示文案分离（`F-I18N-31`） |
| 生命周期 | 与 `Application` 同生命周期，记录结束时不必销毁，但**必须在语言变化时重建** |

#### 6.5.1 语音风格与音色（F-SET-07，＋设计补充）

> **能力边界已用 android-35 SDK 的 `javap` 逐个核实**（`TextToSpeech` / `Voice` / `EngineInfo`）。

| 维度 | 平台 API | 可用性 | 本项目取舍 |
| --- | --- | --- | --- |
| 音调 | `setPitch(float)` | API 21+，**所有引擎都支持**；越界值框架静默截断 | **纳入**：作为「语音风格」预设（沉稳 / 轻快）的唯一手段，区间显式夹到 0.5–2.0 |
| 语速 | `setSpeechRate(float)` | API 21+，同上 | **纳入**：同上 |
| 音色 | `getVoices()` + `setVoice(Voice)` | API 21+，但**音色集合因设备而异**（取决于装了哪些 TTS 引擎、引擎里下了哪些语言包）；`getVoices()` 只返回**当前语言**下的音色，且必须在 `setLanguage()` 之后调用 | **仅运行时枚举，不落盘**：不进设置项语义，只在试听面板里现取现用 |
| 引擎 | `getEngines()` + `TextToSpeech(ctx, listener, engine)` | API 21+；枚举引擎需在 manifest 声明 `TTS_SERVICE` 的 `<queries>`（Android 11+ 包可见性） | **默认引擎优先 + 失败时可改选**：**不代劳**换掉用户的系统默认引擎、**不落盘**引擎选择；仅当默认引擎绑定失败时，允许用户在试听面板里**改选本机其它已装引擎**（D-51，见 §6.5.3） |

**调用顺序（固定，不可调换）**：`setLanguage()` → `setVoice()` → `setPitch()/setSpeechRate()` → `speak()`。
`setLanguage()` 会**重置已选音色**，顺序反了则音色设置失效。

**音调 / 语速是引擎级粘滞参数**（一次设置后持续生效）→ `TtsSpeaker` 记录「是否施加过风格」：
未施加过时**不碰**这两个参数（保留系统/引擎默认语速，不覆盖用户偏好）；施加过后再切回「正常」则复位到 1.0/1.0。

**播报结果需区分**（`TtsSpeaker.speak()` 返回 `TtsSpeakOutcome`）：

| 结果 | 含义 | 提醒链路 | 试听链路 |
| --- | --- | --- | --- |
| `SPOKEN` | 已交给引擎播放 | 忽略 | 显示「正在播放…」 |
| `ENGINE_NOT_READY` | 引擎尚未初始化完成 | 静默降级（F-ALERT-43） | 提示「引擎仍在启动，请稍后再试」 |
| `LANGUAGE_UNAVAILABLE` | 当前语言无语音数据 | 静默降级（F-ALERT-43） | 提示「请在系统设置中下载语言包」 |
| `VOICE_UNAVAILABLE` | 指定音色不可用 | 不适用（提醒链路不选音色） | 提示「当前语言下没有该音色」 |
| `FAILED` | 引擎拒绝播报 | 静默降级 | 提示「播报失败」 |

> **为什么不把 `speak()` 的返回值用在提醒链路上**：提醒链路按 `F-ALERT-43` 静默降级（引擎不可用只打点不报错）——那是**后台场景**的正确取舍；而试听是**用户主动点击**的场景，静默无反应会被直接判定为「功能坏了」。两条链路共用同一个引擎封装，但**消费结果的方式不同**。

**试听面板的引擎生命周期**：引擎实例**只在面板打开期间**存在（打开时创建、关闭时 `shutdown()`）——
设置页常驻一个绑定的 TTS 引擎没有意义，还会在用户离开后继续占用音频焦点。

#### 6.5.2 ⚠ `TextToSpeech` 构造期**同步回调** `onInit` → NPE（2026-11-11 真机崩溃）

**症状**：真机上点「测试语音播报」→ 面板一打开就崩：

```
java.lang.NullPointerException: Attempt to invoke virtual method 'void u4.X.i(java.lang.Object)' on a null object reference
    at q2.c.onInit(Unknown Source:21)
    at android.speech.tts.TextToSpeech.lambda$dispatchOnInit$0(TextToSpeech.java:934)
    at android.speech.tts.TextToSpeech.initTts(TextToSpeech.java:907)
    at android.speech.tts.TextToSpeech.<init>(TextToSpeech.java:800)
    at q2.f.<init>(Unknown Source:21)          ← TtsSpeaker 的构造器
```

**根因**：栈底是 `TextToSpeech.<init>` —— 引擎构造函数**可能同步回调** `onInit`
（本进程内 TTS 服务已绑定时，AOSP 走 legacy init 路径，在 `<init>` 里直接 `dispatchOnInit`）。
此刻 Kotlin 的**字段初始化还没轮到 `tts`**，`onInit` 里触达的状态字段**全是未初始化的 `null`**：

- `_engineState` 声明在 `tts` **之后** → 同步回调时是 `null`
  → `_engineState.value = ...` 落到 `null` 接收者上 → **NPE**
  （混淆后 `u4.X.i(Object)` 即 `StateFlowImpl.setValue`，接收者为 `null`）；
- `ready` 若也声明在 `tts` 之后 → 即使不崩，`onInit` 同步写入的 `true` 也会被
  **随后执行的字段初始化 `= false` 覆盖掉** → 引擎明明就绪却判为未就绪。

**旧实现为什么从没暴露这个问题**：旧 `TtsSpeaker` 只在 `onInit` 里写原始类型 `ready`，
未初始化时它只是 `false`（合法值），不会抛 NPE —— 同一个隐患一直潜伏，
直到 D-47 引入**非空引用的 `MutableStateFlow`**（`_engineState`）才引爆。

**修复**：把 `onInit` 会触达的**全部状态字段**（`_engineState` / `ready` / `languageSet` /
`styleApplied` / `voiceApplied`）**移到 `tts` 属性之前**，`tts` 声明为**最后一个**被初始化的字段。
代码里以注释固化了这个约束（⚠ 字段声明顺序不可调整）。

**通用教训**：**Android 里凡是「构造函数可能同步回调监听器」的类**（`TextToSpeech` 是典型），
监听器里访问的每一个字段都必须在该实例字段**之前**声明；否则 Kotlin 的初始化顺序会直接变成 NPE。
`@Volatile` / `lateinit` / `by lazy` 都**不能**替代这个约束（`lateinit` 反而会把 NPE 推迟到更晚、更难查的地方）。

#### 6.5.3 ⚠ TTS 引擎的**包可见性**与可诊断性（2026-11-11 真机：提示「本机没有可用的语音引擎」）

**症状**：v0.6.2 重建包真机验证时，用户点「测试语音播报」→ 面板显示「**本机没有可用的语音引擎**」，**但设备上的引擎其实是好的**（系统的「文字转语音输出」试听能出声）。

**根因：manifest 少了 `<queries>` 声明**。语音引擎是**别的 App 提供的服务**
（`com.google.android.tts` / `com.iflytek.tts` / ROM 自带引擎…），
引擎在自己的 Service 里声明：

```xml
<service ...>
    <intent-filter>
        <action android:name="android.intent.action.TTS_SERVICE" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</service>
```

**自 Android 11（API 30）起包可见性过滤生效**：本 App 既**查不到**这些引擎，
也**绑不上**它们的服务 —— 绑定被**静默拦截**（**无异常、无日志**），
`TextToSpeech` 的 `onInit` 回调直接返回 `ERROR`，表现就是「本机没有可用的语音引擎」。

> ⚠ **为什么以前没暴露**：盲步的语音播报（F-BLIND-08）走的也是 `TtsSpeaker`，
> 但它**只在播报时刻静默降级**（F-ALERT-43）→ 从来不告诉用户「其实引擎一次都没绑上」。
> 是这次的**试听面板把静默失败变成了可见失败**，才暴露出这个一直存在的实现缺陷。

**修复（两层）**：

| 层 | 做法 | 位置 |
| --- | --- | --- |
| ① 根因 | manifest 补 `<queries><intent><action android:name="android.intent.action.TTS_SERVICE" /></intent></queries>` | `app/src/main/AndroidManifest.xml`（N-59 注释） |
| ② 可诊断 / 可自救 | 引擎不可用时：列出**本机已安装的引擎** + 允许**改选引擎** + **跳转系统语音设置** | `TtsSpeaker.discoverEngines()` + `VoiceTestDialog`（D-51） |

**② 为什么不能只靠 `TextToSpeech.getEngines()`** —— 它是**实例方法**，返回的是
**初始化时缓存**的引擎列表：引擎初始化失败时它就是**空的**，恰好在最需要诊断的时刻给不出任何信息。
因此引擎枚举走 `PackageManager.queryIntentServices(Intent(TTS_SERVICE), GET_META_DATA)`
—— 与框架自己查找引擎的方式一致，且**独立于初始化成败**。

**引擎改选（不代劳、不落盘）**：默认引擎优先；**只有默认引擎绑定失败时**才允许用户改选本机其它引擎
（`TextToSpeech(ctx, listener, engine)` 三参构造器直接绑定指定引擎）。
这**不改变用户的系统设置**，**不持久化**选择 —— 与 D-47「不做换引擎」的边界区别见该条修订。

**跳转系统设置**：`Settings.ACTION_TTS_SETTINGS` **不是公开 API**（`android.jar` 里查不到），
故用字面量 action 并按候选顺序逐个尝试（`com.android.settings.TTS_SETTINGS` →
`android.settings.TTS_SETTINGS` → 退回系统设置总页），**每一步都 catch
`ActivityNotFoundException`** —— 不能让「打开设置」这个按钮点了没反应。

#### 6.5.4 ⚠ 试听面板的三条真机反馈订正（2026-11-11，D-52）

D-51 的包可见性修复生效后，用户确认「**引擎识别了，可以播放语音**」，同时反馈三个问题。
三条都不是「功能没做」，而是**做出来的东西没达到「试听对比」这个目的**。

**① 音色选项会同时选中多个 —— 根因：引擎的音色「名」会重复**

真机截图：四个音色的标签是 `en (en)` / `zh (zh-Hans)` / `zh (zh)` / `zh (zh-Hant)`，
后三个**同时被选中**。反推引擎返回值：**三个音色的 `name` 都是 `zh`**，只有 `locale` 不同。

引擎把「名称」和「语言」当**两个独立维度**，而**名称维度会重复**。
早期实现拿 `name` 当唯一键（`selected = voiceName == voice.name`）→ 三个一起命中，
且 `speak()` 里 `firstOrNull { it.name == voiceName }` 命中的是**第一个**，
用户点了哪一条根本不生效。

**修复**：`TtsVoiceInfo` 增加复合标识 `id` = 音色名 + 语言
（`TtsSpeaker.voiceId(name, locale)`），`speak()` 与界面选中态**一律按 id 匹配**。
显示名同步优化：可读名与语言重复时只显示语言（避免 `zh (zh)` 这种没信息量的标签）。

**② 风格听起来都一样 —— 根因：幅度太小（且引擎可能忽略）**

| 预设 | 原值 | 现值 | 相对基准 1.0 的偏差 |
| --- | --- | --- | --- |
| 沉稳 CALM | 0.88 / 0.92 | **0.78 / 0.80** | ±22% / ±20%（原 ±12% / ±8%） |
| 轻快 BRIGHT | 1.15 / 1.08 | **1.25 / 1.22** | ±25% / ±22%（原 ±15% / ±8%） |

原值相对基准只有 **±8~15%** 的偏差，在「一句短文案」上人耳基本分辨不出 → 试听对比形同虚设。
现值幅度足以明显可辨，并在 `TtsStyleTest` 加了一条断言**把这个下限锁住**
（音调与语速相对基准的偏差、以及两档之间的差距，均须 ≥ 0.15），
防止将来又被调回「听不出来」的值。

**但仍要如实告知用户**：音调 / 语速是**引擎级参数**，平台**不保证所有引擎都实现**
（`setPitch` / `setSpeechRate` 只是把值交给引擎）。本机引擎若是 ROM 自带的简易引擎，
可能直接忽略。故面板同时做三件事：① **始终显示当前引擎名**；
② 每个风格项**显示实际音调 / 语速数值**（可核对）；③ 明确提示「部分引擎会忽略这些参数」。

**③ 「正在播放…」播完不消失 —— 根因：把「已交给引擎」当成了「还在播」**

`TtsSpeakOutcome.SPOKEN` 的语义是「**已交给引擎播放**」，不是「正在播放」——
拿它当「正在播放」的依据，提示就永远挂着（用户真机发现）。

**修复**：新增 `TtsPlaybackState`（IDLE / PLAYING）作为独立的**播放生命周期**状态：
`speak()` 成功入队 → PLAYING；引擎回调 `onDone` / `onError` / `onStop` → IDLE。

> ⚠ **回调必须按 `utteranceId` 判定**：播报用 `QUEUE_FLUSH`，新播报会把上一条顶掉，
> 而引擎把被顶掉那条的 `onStop` 回调发给**当前**的监听器 —— 不判 id 会把新播报误置为 IDLE
> （「正在播放…」刚出现就消失）。另加 30 秒看门狗兜底：引擎若因异常没回调终态，
> 提示也不会永远挂着。

### 6.6 崩溃恢复（`F-REC-09`）

```
每 10 秒（PRD 9.6）
  └─ RecordingSession 把当前状态 UPSERT 到 recording_state（含 3 个提醒基准 + 双累加器锚点 + 逐段运动时长 JSON + 海拔基准 + 计步基准）
       │
App 启动
  └─ 查 recording_state
       ├─ 无 → 正常首页
       └─ 有 → 弹「检测到未结束的记录，是否恢复？」
            ├─ 恢复 → RecordingSession.rebind(tripId)（沿用 tripId、segmentIndex+1；⚠ 单例【不存在「重建」】——
            │         rebind 重置会话内可变状态，并对 AltitudeFuser / AlertEngine 调 restore(state) 回灌基准，
            │         否则恢复后提醒重复触发、海拔出现跳变）
            │         ⚠ 恢复点与中断点**不连线**（PRD 9.6「不产生跳变直线」）
            └─ 丢弃 → 清 recording_state（已落库的轨迹点保留还是删除？→ **删除**，
                      因为该记录未完成、未命名，留在库里用户看不懂；删除前二次确认）
```

---

## 7. 构建与 CI

### 7.1 Gradle 关键配置

```kotlin
// app/build.gradle.kts
android {
    namespace = "com.gohiking.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gohiking.app"
        minSdk = 26
        targetSdk = 35
        // ↓ 版本唯一事实源 = gradle.properties（D-19），此处只读取、不硬编码
        versionCode = (project.findProperty("gohiking.versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("gohiking.versionName") as String?) ?: "0.5.0"
        // 导出 JSON 的 generator.versionName / versionCode 取 BuildConfig（运行时同源于此，见 §4.10）
        // ⚠ 冲突提示：限定 locale 会连带影响伪本地化，而 F-I18N-40 明确要求用 en-XA 检查硬编码文案。
        //    必须实测「限定 locale 后，en-XA 伪语言在 debug 变体下是否仍可切换」，否则本行需改为
        //    「仅 release 限定、debug 放开」。另：AGP 新版本已用 androidResources.localeFilters 取代本 API，
        //    具体用哪个取决于最终 AGP 版本（见 §9.5-D5、D6）。
        // ⚠ AGP 8.8 起 resourceConfigurations 已弃用（改用 androidResources { localeFilters }）。
        //    最终写法由 M0 锁定的 AGP 版本决定：< 8.8 用下面这行；≥ 8.8 见文件末尾的替代写法。
        //    另：限定 locale 与 F-I18N-40 依赖的 en-XA 伪本地化的关系仍需实跑确认（T-18）。
        resourceConfigurations += listOf("en", "zh-rCN")   // 不打包其他语言，减体积
        vectorDrawables.useSupportLibrary = true
        manifestPlaceholders["AMAP_KEY"] = amapKey
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // ⚠ kotlinOptions 自 Kotlin 2.0 起已弃用；叠加 §7.4 的 warningsAsErrors = true 会【直接编译失败】。
    //    改用顶层 kotlin { compilerOptions { ... } }，见本节末尾的「Kotlin 编译选项写法」。

    buildTypes {
        debug {
            // 2026-09-20 起：不加 applicationIdSuffix，debug/release 共用包名 com.gohiking.app，
            // 高德单 Key 同时绑定 Debug/Release 两个 SHA1 即可（PRD 4.2 已同步）。
            isMinifyEnabled = false
            manifestPlaceholders["AMAP_KEY"] = localProps.getProperty("AMAP_KEY_DEBUG").orEmpty()
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            manifestPlaceholders["AMAP_KEY"] = localProps.getProperty("AMAP_KEY_RELEASE").orEmpty()
        }
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

// PRD 7.1：导出 Room schema，供迁移测试使用。
// ⚠ KSP 扩展必须注册在【项目级顶层】（与 android {} 平级）——写在 android {} 内会
//   Unresolved reference: ksp（照抄即编译失败）；schema 不导出还会连带废掉 §3.1 的
//   「schema 提交仓库 + MigrationTestHelper 迁移测试」整条链路（审阅 H-2，2026-09-19 修正）。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
```

> **debug 变体加 `applicationIdSuffix` 的副作用**：包名变成 `com.gohiking.app.debug`，与高德 Key 绑定的包名不一致 → **必须单独申请一个 debug Key**（PRD 4.2 已要求 Debug/Release 各一个）。这一点必须在 README 的高德 Key 申请说明里写清楚，否则开发者第一步就卡住。

**`proguard-rules.pro` 要点**

```proguard
# ✅ 2026-09-19 已实测（§9.2.1 T-17）：高德 jar 内【没有任何】proguard/consumer 规则
#   （整包只有 META-INF/MANIFEST.MF），因此【必须手写】下面的保留规则。
#   只走 debug 不混淆是发现不了这问题的——它只在 release 变体现形。

# ---------- 高德 SDK（实测无内置规则，全部手写）----------
-keep class com.amap.api.** { *; }
-keep class com.autonavi.** { *; }
-keep class com.loc.** { *; }
-dontwarn com.amap.api.**
-dontwarn com.autonavi.**

# 保留反射/序列化用到的注解与内部类（高德大量使用内部类与匿名类做回调）
-keepattributes *Annotation*, InnerClasses, Signature

# 以下为 App 自身需要的补充规则。

# 保留 @Serializable 生成的多态序列化器（导入旧文件时的未知子类降级依赖它）
# （keepattributes 已在上方统一声明一次，不再重复——收紧时才不会漏改一处）
-keepclassmembers class com.gohiking.** {
    *** Companion;
}
-keepclasseswithmembers class com.gohiking.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 保留 Room 生成的实现
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }
```

> ⚠ 上面的高德 keep 规则是**保守写法**（`com.amap.api.** { *; }` 会保留整个包，增大混淆后体积）。
> M0 打 release 包实跑全流程后可再收紧；**收紧前后都必须跑一遍完整记录 + 规划 + 定位流程**，不能只看编译通过。

**Kotlin 编译选项写法（替代已弃用的 `kotlinOptions`）**

```kotlin
// 顶层（与 android {} 平级），Kotlin 2.0+ 的写法
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // 需要时再加：freeCompilerArgs.add("-opt-in=...")
    }
}
```

**若最终锁定 AGP ≥ 8.8，`resourceConfigurations` 换成：**

```kotlin
android {
    androidResources {
        localeFilters += listOf("en", "zh-rCN")
    }
}
```

> 两种写法的取舍完全由 M0 锁定的 AGP 版本决定（§9.2.1 T-19）：**< 8.8 用 `resourceConfigurations`，≥ 8.8 用 `localeFilters`**。
> 叠加 §7.4 的 `warningsAsErrors = true`，用错版本会**直接让 CI 变红**，不会静默通过。


#### 7.1.1 JDK 与构建工具链版本要求（2026-09-19 已核实）

> **一句话**：**装 JDK 17 是硬门槛；但「用哪个 JDK 去跑 Gradle」另有一道天花板，天花板高度由 Gradle 版本决定 —— 这两件事必须一起定，否则会出现「JDK 没错、Gradle 也没错，组合起来直接构建失败」。**

| 层 | 要求 | 依据 |
| --- | --- | --- |
| **AGP 要求** | AGP **8.x 与 9.x 都要求最低 JDK 17**（AGP 7.x 才是 11） | Android 官方 AGP 兼容表（AGP 8.7 → JDK 17；AGP 9.0 → JDK 17） |
| **本项目字节码级别** | `sourceCompatibility` / `targetCompatibility` = 17，`jvmTarget` = `JVM_17`（见本节配置）→ **JDK 17 就是自然基线**；更高的 JDK 也能编出 17 字节码 | 本节配置 |
| **CI** | §7.3 已固定 `actions/setup-java` 用 **temurin 17** | §7.3 |
| **「跑 Gradle 的 JDK」上限** | 见下表 —— **拿一个比 Gradle 版本更新的 JDK 去跑，会直接失败**，而且报错信息常常指向不明 | Gradle 官方 Java 兼容矩阵 |

**「运行 Gradle 的 JDK」↔「最低 Gradle 版本」**（Gradle 官方兼容矩阵，查于 2026-09-19）

| 运行 Gradle 的 JDK | 最低 Gradle 版本 |
| --- | --- |
| 17 | 7.3 |
| 21 | 8.5 |
| 22 | 8.8 |
| 23 | 8.10 |
| 24 | 8.14 |
| **25** | **9.1.0** |
| 26 | 9.4.0 |

> 另注：**Gradle 9.0 起把 daemon 的最低 JVM 抬到了 Java 17**（此前是 Java 8）；Gradle 10 预计要求 Java 21。

**本机实测（2026-09-19）**

| 位置 | 实测结果 |
| --- | --- |
| `C:\Program Files\Android\Android Studio\jbr`（Android Studio 自带 JBR） | **JDK 25.0.2** |
| `C:\Users\hxzha\.jdks\jbr-17.0.14` | **JDK 17.0.14**（`bin/java.exe` 可用，可直接指定） |
| `%JAVA_HOME%` | **未设置**；`java` 不在 PATH |
| `C:\Users\hxzha\.gradle\jdks` | **空**（只有 CACHEDIR.TAG）→ 从未用过 Gradle toolchain 自动下载 |

> ⚠ **本机已存在的真实冲突**：Android Studio 默认会拿它自带的 **JDK 25** 去跑 Gradle。若沿用本节初始基线 **AGP 8.7.3 + Gradle 8.9**，由于 Gradle 8.9 **不支持 JDK 25**（上表：JDK 25 需 Gradle ≥ 9.1.0），**同步 / 构建会直接失败**。必须把 **Gradle JDK 显式换成 17**。

**M0 必须二选一并锁死（与 §9.2.2 T-14 的依赖基线决策合并做，不要分两次定）**

| 方案 | AGP / Gradle | 运行 Gradle 的 JDK | 代价 |
| --- | --- | --- | --- |
| **A（稳，建议起步）** | AGP 8.7.3 + Gradle 8.9 | **JDK 17**（本机已有 `jbr-17.0.14`） | 无需额外安装；依赖整体停在 2024 年末，与 §1.3 现状一致 |
| **B（新）** | AGP 9.x + Gradle 9.1+ | JDK 21 或 25（可直接用 Android Studio 自带 JBR，省一次安装） | AGP 9 只保留新 DSL：`org.jetbrains.kotlin.android` 与内置 Kotlin 不兼容、`applicationVariants` 等旧 API 全部移除、`resourceConfigurations` 必须改 `localeFilters`；Hilt / KSP / ktlint 等第三方插件要逐个确认兼容 |

另两条已核实：

- **`compileSdk = 35` 需要 AGP ≥ 8.6.0**（API 36 需 AGP ≥ 8.9.1，API 37 需 ≥ 9.1.1）—— 上面两个方案都满足。
- **不要在 `gradle.properties` 里写死 `org.gradle.java.home` 的绝对路径**：团队各人安装位置不同，一提交就互相打架。推荐做法：Android Studio 里把 **Gradle JDK 设为 `GRADLE_LOCAL_JAVA_HOME`**（读项目内 `.gradle/config.properties`，各人一份、不入库；`.gitignore` 已排除 `.gradle/`），或设为 `JAVA_HOME`；CI 显式设 `JAVA_HOME`（§7.3 已做）。

> **为什么现在不写 `jvmToolchain(17)`**：`jvmToolchain` 在本机找不到对应 JDK 时会**尝试联网下载**（需 Foojay resolver 插件 + 网络），离线或 CI 首跑会失败；本机 `~/.gradle/jdks` 为空，说明这条路从未走过。当前写法（`compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }` + **Gradle JDK = 17**）效果等价且不引入下载行为。若将来要固定到 21/25，再考虑加 toolchain 并同步配 `foojay-resolver-convention`。

### 7.2 签名配置

```properties
# keystore.properties（已在 .gitignore 中）
storeFile=../keystore/gohiking.jks
storePassword=***
keyAlias=gohiking
keyPassword=***
```

```kotlin
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
android {
    signingConfigs {
        if (ksProps.isNotEmpty()) {
            create("release") {
                storeFile = file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")   // 本地缺失时优雅跳过
        }
    }
}
```

| 规则 | 说明 |
| --- | --- |
| 仓库只放 `keystore.properties.example` | `keystore.properties`、`*.jks`、`*.keystore` 全部进 `.gitignore`（PRD 11 M0 已要求） |
| CI 签名 | release 签名走 GitHub Secrets（Base64 keystore + 三个口令），**不提交文件** |
| 无签名配置时 | `assembleRelease` 应能产出 unsigned APK 给贡献者验证编译，不报错 |

### 7.3 CI 流水线（GitHub Actions）

> ⚠⚠ **第三轮审阅订正（2026-11-24，N-02）**：本节此前的 YAML 示例已落后于真实流水线两代
> （`checkout@v4` vs 实际 v5、`detekt` 无类型解析 vs 实际 `detektMain`/`detektTest`、
> `koverXmlReport` 已移除、「CI 无真实 Key 只跑编译」与现行「发布路径缺 Key 硬失败」直接矛盾）
> ⇒ **实际流水线以 `.github/workflows/build.yml` 为准**，本节示例仅作历史参考。
> 现行口径摘要：
>
> | Job | 阻塞项 |
> |---|---|
> | `build` | `assembleDebug` + `checkStringKeys`；tag 发布且缺 `AMAP_KEY_RELEASE` ⇒ **硬失败**（不发 Release） |
> | `test` | `testDebugUnitTest`（全模块）+ `python tools/check_test_baseline.py`（用例数下限） |
> | `lint` | `:app:lintDebug`（`warningsAsErrors` 仅 app + wearable，棘轮） |
> | `static-analysis` | `detektMain`（带类型解析）+ `detektTest` + `ktlintCheck` |
> | `room-migration-test` | 模拟器上的迁移测试（Robolectric 版本地可跑） |
> | `check-16kb` | 只报告不阻断（allow-list = `libAMapSDK_MAP*`，清单失效即红） |

```yaml
# ⚠ 示例为**历史遗留**（与 build.yml 已脱节两代）—— 见上方订正说明，勿照抄
name: CI
on:
  push: { branches: [main, develop] }
  pull_request: { branches: [main, develop] }

jobs:
  verify:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '17' }
      - uses: gradle/actions/setup-gradle@v4

      - name: 生成占位 local.properties（CI 无真实 Key，只跑编译与测试）
        run: |
          echo "AMAP_KEY_DEBUG=ci-placeholder" >> local.properties
          echo "AMAP_KEY_RELEASE=ci-placeholder" >> local.properties

      # ---- 静态检查 ----
      - run: ./gradlew ktlintCheck detekt

      # ---- 单元测试 + 覆盖率 ----
      - run: ./gradlew testDebugUnitTest koverXmlReport

      # ---- 门禁：Lint（含 HardcodedText / MissingTranslation）----
      - run: ./gradlew lintDebug

      # ---- 门禁：中英资源键对齐（F-I18N-09）----
      - run: ./gradlew checkStringKeys

      # ---- 编译 ----
      - run: ./gradlew assembleDebug

      - uses: actions/upload-artifact@v4
        with: { name: app-debug, path: app/build/outputs/apk/debug/*.apk }
      - uses: actions/upload-artifact@v4
        with: { name: reports, path: '**/build/reports/**' }
```

| 规则 | 说明 |
| --- | --- |
| 四条**门禁**（失败即红） | `ktlintCheck`、`detekt`、`lintDebug`（含两条 i18n 规则）、`checkStringKeys` |
| 单元测试失败 | 直接红，不允许 `continue-on-error` |
| PR 必须过 CI 才可合并 | 分支保护规则 |
| 构建时间目标 | 冷缓存 < 8 分钟 |

### 7.4 Lint 与 detekt 门禁配置

> ⚠⚠ **第三轮审阅订正（2026-11-24，N-03）**：本节此前的代码块写「各模块同理」+
> `warningsAsErrors = true`，但实际**根 `build.gradle.kts` 集中配置**且**不统一开
> `warningsAsErrors`**（棘轮决策：存量清完再逐模块开）。照文档写会造成口径分叉。

实际配置（唯一出处：`build.gradle.kts` 的 `plugins.withId("com.android.library")` 块）：

```kotlin
// build.gradle.kts（根）—— 所有 Android 模块统一生效，无需各模块重复写
plugins.withId("com.android.library") {
    extensions.configure<LibraryExtension>("android") {
        lint {
            abortOnError = true                                    // 错误必须阻断
            error += setOf("HardcodedText", "MissingTranslation", "ExtraTranslation") // F-I18N-41 三条红线
            disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi")
            // ⚠ warningsAsErrors **不统一开**：存量告警未逐模块评估 ⇒ 棘轮
            //   （app 与 core:wearable 已开，其余模块清完存量再逐个开）
        }
    }
}
```

| 规则 | 依据 | 级别 |
| --- | --- | --- |
| `HardcodedText` | `F-I18N-41` | **error** |
| `MissingTranslation` | `F-I18N-41` | **error** |
| `ExtraTranslation` | 补充：多余译文同样说明键不对齐 | **error** |
| `UnusedResources` | 补充 | warning |
| detekt `UnsafeCallOnNullableType` | §1.2 | error |

### 7.5 i18n 资源键对齐校验（`F-I18N-09`）

Lint 只能查「漏译」，查不出「文件级不齐」与「多余键」。补一个 Gradle 任务：

```kotlin
// core/resources/build.gradle.kts
val checkStringKeys by tasks.registering {
    group = "verification"
    description = "校验 values/ 与 values-zh-rCN/ 的字符串键完全对齐（F-I18N-09）"
    val defaultDir = layout.projectDirectory.dir("src/main/res/values").asFile
    val zhDir = layout.projectDirectory.dir("src/main/res/values-zh-rCN").asFile
    doLast {
        fun keysOf(dir: File): Map<String, Set<String>> =
            (dir.listFiles { f -> f.extension == "xml" } ?: emptyArray())
                .associate { f ->
                    f.name to Regex("""name="([^"]+)"""").findAll(f.readText())
                        .map { it.groupValues[1] }.toSet()
                }
        val en = keysOf(defaultDir)
        val zh = keysOf(zhDir)
        val problems = buildList {
            (en.keys + zh.keys).forEach { file ->
                val missing = (en[file] ?: emptySet()) - (zh[file] ?: emptySet())
                val extra = (zh[file] ?: emptySet()) - (en[file] ?: emptySet())
                if (missing.isNotEmpty()) add("$file 缺中文键: ${missing.sorted()}")
                if (extra.isNotEmpty()) add("$file 多余中文键（英文侧没有）: ${extra.sorted()}")
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException("i18n 资源键不对齐：\n" + problems.joinToString("\n"))
        }
        logger.lifecycle("i18n 资源键对齐检查通过（${en.size} 个文件）")
    }
}
tasks.named("check") { dependsOn(checkStringKeys) }
```

**另外两项人工检查（M4 执行，无法自动化）**

| 检查 | 做法 | 依据 |
| --- | --- | --- |
| `en-XA` 伪本地化 | Android Studio 切伪语言运行全流程，找出未走资源的硬编码文案 | `F-I18N-40` |
| 英文布局走查 | 英文模式逐页检查按钮撑破、文字截断、重叠 | PRD 9.7.6 验收要求 |

### 7.6 Git 规范

**`.gitignore` 必须包含**

```
local.properties
keystore.properties
*.jks
*.keystore
.idea/
*.iml
build/
.cxx/
# ⚠ 注意：**不要**在这里无脑排除 app/libs/*.aar。
#    若 T-01 最终选择「下载 aar 放 app/libs」的引入方式，一旦排除，
#    新克隆的仓库与 CI 将**直接编译不过**。二选一（见 §9.5-A4）：
#      (a) 确认可用 Maven 坐标 → 本行可保留
#      (b) 保留 aar 且确认可分发性 → 提交进仓库，**删掉本行**
#    若 aar 不可再分发、又没有 Maven 坐标 → 必须提供下载脚本或明确文档指引，
#    并让 CI 在缺失时给出可读的失败提示，而不是抛一句编译错误。
```

| 项 | 约定 |
| --- | --- |
| 分支 | `main`（可发布）、`develop`（集成）、`feature/<域>-<简述>` |
| 提交信息 | `feat: / fix: / docs: / refactor: / test: / chore:` + 中文简述，必要时在正文引用需求编号（如 `fix: segment 未断开 (F-REC-05)`） |
| 文档改动 | 改 PRD 必升版本号 + 补修订记录；改本文档同理（见 §10） |
| 提交前 | 本地跑一次 `./gradlew ktlintCheck detekt testDebugUnitTest`（可用 pre-commit 钩子） |

### 7.7 APK 体积基线与瘦身选项（2026-11-11 测算，**暂不实施**）

> **裁定**：**打包策略维持现状**（双 ABI 单包 + `.so` 未压缩存储）。本节只记录**测算结论**，不作为待办。
> 目的：避免后来人重复拆包测算，或重新翻「APK 太大」这个话题时又从零开始。
> 数据来源：`v0.6.2` release APK（39,528,927 B = 37.70 MiB），逐条目统计。

**体积构成**

| 组成 | 压缩后字节 | 占比 |
| --- | ---: | ---: |
| **`lib/`（native `.so`）** | **33,470,824** | **84.7%** |
| `assets/` | 2,889,836 | 7.3% |
| `classes.dex` | 2,632,604 | 6.7% |
| `res/` | 164,411 | 0.4% |
| `resources.arsc` | 159,408 | 0.4% |
| `META-INF` + `kotlin/` + manifest | 25,779 | 0.1% |
| ZIP 结构开销 / 对齐 | ~186,065 | 0.5% |

**`lib/` 明细** —— 高德 `.so` 独占其中 99.8%：

| 文件 | 字节 |
| --- | ---: |
| `lib/arm64-v8a/libAMapSDK_MAP_v10_0_700.so` | 19,998,824 |
| `lib/armeabi-v7a/libAMapSDK_MAP_v10_0_700.so` | 13,411,708 |
| `androidx.graphics.path.so` × 4 ABI | 37,392 |
| `datastore_shared_counter.so` × 4 ABI | 22,900 |

**三个要点**

1. **体积与本项目代码无关**：业务代码在 dex 里只有 571 KB，占整个 APK 的 **1.4%**；`.so` 全部来自 `com.amap.api:3dmap-location-search`（高德三合一）。
2. **`.so` 未压缩存储**：manifest `android:extractNativeLibs="false"`（AGP 8.x 默认），`.so` 必须原样存放才能被系统直接 mmap 加载。**副作用是好的** —— 装到手机上占的磁盘 ≈ APK 体积，没有「下载一份 + 解压一份」的双份浪费。
3. **`assets/` 2.89 MB 也全是高德的**：`map_assets` 2.04 MB（3D 地图图标/样式/地形）、`ae/res.zip` 338 KB（离线底图）、`map_custom` 212 KB（粒子效果）、`icons_assets` 207 KB。本项目没有自己的大资源。

**dex 侧已经很健康**（R8 已开，5.76 MB 原始 → 2.63 MB 压缩）。按 R8 映射反查代码区归属：`androidx.compose` 982 KB（运行时，砍不掉）、**`com.gohiking` 571 KB（自有代码）**、`com.amap` + `com.autonavi` 740 KB、vico 图表 97 KB、coroutines/datastore/room/serialization 240 KB。

**候选瘦身方案与代价**（测算值，均**未实施**）

| 方案 | 体积 | 代价 |
| --- | ---: | --- |
| A. 只打 `arm64-v8a` | 26.1 MB（−34%） | 32 位设备装不了（minSdk 26 的安卓 8/9 32 位机国内仍有） |
| B. 按 ABI 出两个包（arm64 / armeabi-v7a） | 用户下载 26.1 MB 或 19.5 MB | 要自己挑包、挑错装不上；GitHub Release 挂两个附件即可 |
| C. `useLegacyPackaging=true`（`.so` 压缩存储） | 20.5 MB（−48%） | 安装时把 33 MB `.so` 解压到 `/data/app`，多占磁盘 + 安装变慢；等于退回旧打包方式 |
| D. A + C | 13.8 MB（−65%） | 同 A + C |
| E. 去掉 `androidx.appcompat` | dex −100 KB | 收益 0.25%，不值得动依赖 |

另有两个**属产品决策而非工程优化**的方向：改用高德 **2D** 地图包（`.so` 小一大截，但 PRD P-02 定的就是 3D 地图）、改发 **AAB**（Google Play 按 ABI 自动拆分，下载约 26 MB；但 v1 不上 Play，走 GitHub Releases 直接分发 APK）。

> ⚠ **未采纳但顺带查到**：`androidx.appcompat` 实际是**无用依赖** —— 主题用框架的 `android:Theme.Material.Light.NoActionBar`，`MainActivity` 继承 `ComponentActivity`，不碰 AppCompat。它还顺带拖进 `androidx.emoji2` 等约 100 KB dex。收益太小，**暂不清理**；若将来为别的目的动依赖，可以顺手摘掉。

#### 7.7.1 ⚠ release 包丢高德 assets → 所有页面地图白屏（2026-11-11 真机事故）

**症状**：装上某版 release APK 后，**所有页面的地图都白屏**（首页 / 记录页 / 详情页 / 照片地图），debug 包正常。

**定位过程**（结论不靠推测，逐项排除）：

| 排查项 | 结果 |
| --- | --- |
| AMap key 是否进了包 | ✅ 在（`com.amap.api.v2.apikey` = `60b7f02…`，debug/release 一致） |
| native `.so` 是否完整 | ✅ 在（arm64 + v7a 两个 ABI 的 `libAMapSDK_MAP_v10_0_700.so` 都在） |
| 打包配置是否被改动 | ❌ 本次改动**没碰**任何 Gradle / manifest 配置 |
| **APK 内 assets** | ❌ **只有 2 条**，且是本 App 自己的 `dexopt/baseline.prof*`；高德的 `amap_sdk_shaders/`、`ae/res.zip`（离线底图）、`arrow/`、`map_assets/`（3D 样式 / 图标）**共 170 条全没了** |

把坏包与好包**逐条目**对比：`res/`（383 条）、`classes.dex`（5.5 MiB）、`lib/`（10 条）、manifest、AMap key **完全一致**，**差异 100% 集中在 assets**。体积 34.89 MiB vs 37.70 MiB，差的 2.81 MiB 恰好就是 assets 的体积。

**规避（两层）**：

| 层 | 做法 | 性质 |
| --- | --- | --- |
| ① 配置层 | release 关闭 `isShrinkResources`（`app/build.gradle.kts`），保留 R8 代码混淆与 `.so` 不压缩存储两项不变 | **保守取舍**，非已证实的根因（见下方订正） |
| ② **流程层（真正的兜底）** | 新增出包门禁 `:app:verifyReleaseAssets`（`app/build.gradle.kts`，D-50）：每次 release 出包后校验 APK 里的高德 assets 齐全，**缺一条即构建失败** | **确定性的拦截**，与根因是否收敛无关 |

> ⚠ **2026-11-11 复核订正 —— 「资源裁剪把 assets 裁掉了」这条结论已被证据排除**：
>
> 1. **资源裁剪在结构上不处理 `assets/`**：AGP 的 `optimize<Variant>Resources`（产物目录
>    `optimized_processed_res`）只裁剪 `res/` 里的资源表；`assets/` 由
>    `mergeReleaseAssets` → `packageRelease` **独立进包**。裁剪**在原理上就删不掉 assets 条目**。
> 2. **`isShrinkResources = true` 自 M0 脚手架（`3cc5852`）起就一直开着**，
>    而 v0.6.0 / v0.6.1 的 release 包地图都正常 —— **不是本轮引入的确定性回归**。
> 3. 因此本次是**间歇性**失败（干净重建与增量重建都能产出完整 172 条，未能完整复现），
>    真正的失效环节在 **assets 合并 / 打包链路** —— 坏包里高德那 170 条是
>    **「根本没进合并产物」**，不是「被裁成一半」。
>
> **仍然关掉裁剪的理由**（保守，不是已证实的根因）：① 排除一个变量；② 省一次裁剪的构建时间；
> ③ 代价仅约 2.9 MB（体积本非瓶颈：84.7% 是高德 `.so`，自有代码仅 1.4%）。
> **复评条件**：一旦根因收敛、确认与裁剪无关，可随时改回 `true`（本节即为其留的口子）。
>
> **最可能的两类触发**（均未证实，仅供下轮参考）：① 同一 build 目录下**并发 / 交叠的 Gradle 进程**
> 污染了 `mergeReleaseAssets` 的增量状态（本次排查期间已两次撞到 `classes.dex 正被另一进程使用`
> 的文件锁）；② AGP assets 合并在特定增量 / 快照状态下的缺陷。
> **下轮若要收敛根因**：在**单进程、clean 后**的环境里，用 AGP 8.7.3 复现「JAR 依赖的 assets
> 没进合并产物」的最小用例，并优先排查并发构建。

**出包门禁 `:app:verifyReleaseAssets`（D-50）** —— 与根因是否收敛**无关**的确定性拦截：

| 项 | 内容 |
| --- | --- |
| 触发 | `assembleRelease` 与 `bundleRelease` 的 `finalizedBy` → **出包后自动跑**；CI 走同一条 `assembleRelease`，无需额外配置 |
| 校验① | release APK / AAB 内 `assets/` 条目总数 **≥ 170**（正常包 172 条 = 高德 170 + 本 App 自产 2） |
| 校验② | 高德**锚点条目**必须在场：`assets/ae/res.zip`（离线底图）、`assets/amap_sdk_shaders/texture.glsl`（3D 着色器）、`assets/arrow/arrow_line_inner.png`（导航箭头）、`assets/map_assets/bktile.data`（瓦片索引）、`assets/map_assets/3d_sky_day.data`（3D 天空盒），且 `assets/map_assets/VM3DRes/`、`assets/map_custom/particle/`、`assets/icons_assets/` 三个目录各至少 1 条 |
| 失败动作 | **构建失败**（`GradleException`），并打印缺哪些条目 + 「装到手机上所有页面的地图会白屏，禁止出包」+ 排查指引 |
| 手动用法 | `./gradlew :app:verifyReleaseAssets`（校验 `outputs/apk/release/` 下所有 APK 与 `outputs/bundle/release/` 下所有 AAB）；`-PverifyApk=<路径>` 校验指定 APK / AAB |
| **双向验证** | ✅ 好包通过（`assets 172 条（≥ 170），高德锚点齐全`）；✅ **事故那个坏包被拦下**（报「缺少必需条目 assets/ae/res.zip, … / assets 仅 2 条（应 ≥ 170 条）」） |

**教训（比结论本身更重要）**：

1. **同一个配置，两次构建产出可以不同** —— 增量构建下 `mergeAssets` 之类的中间产物被复用。**排查打包类问题必须 `clean` 后重建**，否则会拿到上一次的产物而误判「改了没用」（本次即被此坑绊了两次）。
2. **体积差是打包问题的第一信号** —— 坏包 34.89 MiB vs 正常 37.70 MiB，差的 2.81 MiB 恰好就是 assets 体积。D-46 已登记过 `assets/` 2.89 MB 的基线，两次数字一比立刻指向 assets。
3. **「所有页面都坏」通常是全局资源缺失**，不是某个页面的代码 bug —— 首页 / 记录页 / 详情页 / 照片地图是四个互不相干的实现，共用同一套高德资源。
4. **逐条目对比两个 APK 比读代码更快定位** —— 本次靠「res/dex/lib 全一致、只有 assets 差」直接锁定了范围。
5. **查清「机制」比「改个开关」重要** —— 本次最初的结论「资源裁剪把 assets 裁掉了」被**结构性证据推翻**（裁剪只处理 `res/`）。若当时没复核就把它写成「已定位根因」，后来人会被引到错误的方向上。**订正机制比保留错误结论更有价值**。
6. **根因一时定不下来时，正确的做法是加门禁而不是赌配置** —— 间歇性失败无法靠「改个开关就修好了」来保证；把「坏包不许出」变成构建期可执行的门禁，才能真正止血。
7. 并发构建会让 R8 报 `FileSystemException: …classes.dex 正被另一进程使用` —— 那是**文件锁**，不是代码缺陷；排查前先 `--stop` 掉 daemon 再重跑。**并且不要并发跑多个 gradle**（同一 build 目录）。


---

## 8. 测试计划

### 8.1 测试分层与职责

| 层 | 工具 | 占比目标 | 覆盖内容 |
| --- | --- | --- | --- |
| **L1 纯单元测试** | JUnit5 + Kotlin test | ~60% | 坐标转换、距离、海拔融合、阈值累加器、计步算法、抽稀、聚类、难度评级、提醒引擎、JSON/GPX 序列化、schema 迁移、单位换算、时间格式化、冲突判定 |
| **L2 数据层测试** | Room in-memory + Robolectric | ~20% | DAO 查询、事务回滚、批量插入性能、迁移测试、DataStore 读写 |
| **L3 UI 测试** | Compose UI Test | ~10% | 关键页面的状态渲染（空状态、暂停态、无气压计角标、英文长文案布局） |
| **L4 仪器/集成测试** | AndroidX Test（真机） | ~10% | 前台服务生命周期、定位与传感器真实回调、SAF 导出与导入、崩溃恢复 |
| **L5 手工验收** | 人工 | — | PRD 各节验收标准（§8.6） |

> **L4 尽量少**：真机测试慢且不稳定。凡能用替身验证的逻辑一律下沉到 L1（这也是 §2.3「所有平台能力必须可替换」的原因）。

### 8.2 L1 单元测试用例清单

§4.11 列出 **30 个用例 = 29 个必写 + 1 个 ⚠ TODO(M0)「基准点比对」**，此处不重复。补充：

| 模块 | 用例 | 断言 |
| --- | --- | --- |
| 导出 | `ExportJson_字段完整` | 生成的 JSON 含 `crs` / `altitudeSource` / `stepSource` / `schemaVersion`，且 `trackPoints.fields` 与 `values` 每行长度一致（`F-IO-08`） |
| 导出 | `ExportJson_紧凑编码可还原` | 导出 → 解析 → 与原始点列表逐点相等（容差 1e-6） |
| 导出 | `ExportZip_结构正确` | ZIP 内含 `manifest.json` / `README.txt` / `trips/<id>.json`（PRD 7.4） |
| 导出 | `ExportZip_checksums正确` | manifest 里的 SHA-256 与实际文件一致 |
| 导出 | `Export_FilenameDedup` | 同名文件 → 自动追加 `_1`（`F-IO-13`） |
| 导入 | `ImportZip_路径穿越被拒` | 含 `../../evil.txt` 的 ZIP → 拒绝该条目，**临时目录内无任何写出**（`F-IO-60`） |
| 导入 | `ImportZip_ZipBomb被拒` | 声明解压后 > 2GB 或条目 > 10000 → 拒绝（`F-IO-61`） |
| 导入 | `ImportZip_超限确认` | ZIP > 500MB → 预览页先提示体积与预估耗时，确认后才导入（`F-IO-64`） |
| 导入 | `ImportZip_流式不OOM` | 1000 条记录的 ZIP 导入，峰值堆 < 128MB（`F-IO-62`） |
| 导入 | `Import_幂等` | 同一 JSON 导入两次，第二次全部 skip，记录数不变（`F-IO-31`） |
| 导入 | `Import_冲突四策略` | skip / overwrite / duplicate / ask 各自行为符合 PRD 6.8.4 |
| 导入 | `Import_疑似重复不自动合并` | `name`+`startTime` 相同但 id 不同 → 标记 suspected，**未合并**（`F-IO-41`） |
| 导入 | `Import_单条失败不影响其他` | 3 条里 1 条损坏 → 成功 2 / 失败 1，成功的已入库（`F-IO-28`） |
| 导入 | `Import_校验和不匹配跳过` | 跳过该文件计入失败报告，继续处理其余（PRD 7.5） |
| 导入 | `Import_crs缺失按WGS84` | 无 `crs` → 按 WGS-84 转换并提示（PRD 7.5） |
| 迁移 | `Migration_1_2_数据不丢` | 用旧 schema 建库写入 → 迁移 → 记录数与关键字段一致 |
| 单位 | `UnitFormatter_公里英里` | 8.2345km ↔ 5.1165mi（±0.001） |
| 单位 | `UnitFormatter_米英尺` | 943.7m ↔ 3096.1ft（±0.1） |
| i18n | `Difficulty_本地化` | 枚举 `MODERATE` 在 zh/en 下分别渲染「中等」/「Moderate」 |
| i18n | `MarkerLabel_渲染不读库值` | 库中 `label` 为英文时，中文界面仍渲染中文（PRD 9.7.4） |

### 8.3 L2 数据层测试

| 用例 | 断言 |
| --- | --- |
| `TrackPointDao_BatchInsertPerformance` | 10800 点插入 < 1.5 秒（`chunked(500)` + 单事务，§3.4） |
| `TripDao_ObserveSummary` | 汇总的 count/sum 与插入数据一致 |
| `SaveFinishedTrip_原子性` | 注入一个插入失败 → 全部回滚，trip / marker 均无残留、recording_state 未清（点已随记录期落库，不参与本事务） |
| `DeleteTrip_Cascade` | 删除 trip 后，其 track_point / marker / media_ref 全部清空 |
| `IndexQuery_UsesIndex` | `EXPLAIN QUERY PLAN` 命中 `track_point(tripId, segmentIndex, seq)` 索引 |
| `RecordingStateDao_UpsertSingleRow` | 反复 UPSERT 后表内恒为 1 行 |
| `SettingsRepository_Defaults` | 首次读取全部返回 §3.5 表里的默认值 |
| `SettingsRepository_AltitudeThresholdClamp` | 无气压计时写入 10 → 实际生效 30（`F-REC-63`） |

### 8.4 L3 Compose UI 测试

| 页面 | 用例 | 断言 |
| --- | --- | --- |
| P-08 记录页 | 暂停态渲染 | 显示「已暂停」浮层，数据面板变灰（`F-REC-17`） |
| P-08 记录页 | 无气压计角标 | `altitudeLowPrecision=true` → 海拔旁出现「GPS 估算」（`F-REC-61`） |
| P-08 记录页 | 步数不可用 | `steps=-1` → 显示「—」（`F-REC-73`） |
| P-08 记录页 | 停止长按 | 短按不触发 `Stop`；长按 1.5s 后触发（`F-REC-06`） |
| P-14 设置 | 英文长文案 | `en` 下「备份包含媒体文件」行不截断、不重叠（PRD 9.7.6） |
| P-10 列表 | 空状态 | 空库显示引导文案与插图（`F-HIS-10`） |
| P-17 导入预览 | 坐标系提示 | 文件是 WGS-84 时出现转换提示（`F-IO-26`） |
| P-18 导入结果 | 失败清单 | 每条失败含文件 + 条目 + 原因（`F-IO-34`） |
| P-01 权限页 | 按钮层级 | 只有「全部允许」是实心主按钮，其余为描边（原型已修正，须保持一致） |

### 8.5 L4 仪器测试（真机）

| 用例 | 前置 | 断言 |
| --- | --- | --- |
| `ForegroundService_SurvivesBackground` | 授予后台定位 | 切后台 10 分钟后回到 App，轨迹**无断点**（`F-REC-51`，PRD 6.3.9） |
| `PauseResume_NoStraightLine` | — | 暂停 5 分钟再继续 → 轨迹中间**无直线**（`F-REC-05`） |
| `CrashRecovery` | 记录中 `adb shell am force-stop` | 重开后提示恢复，恢复后轨迹与已落库点一致（`F-REC-09`） |
| `AltitudeAlert_Integration` | 阈值 100m | 注入海拔序列爬升 350m → 出 3 个 `ALERT_ASCENT`（PRD 6.6.6） |
| `DistanceAlert_Integration` | 阈值 100m | 注入 1000m 轨迹 → 10 个 `ALERT_DISTANCE` |
| `ExportImport_RoundTrip` | 42 条记录 | 导出 ZIP → 清库 → 导入 → 记录数/点数/标记数/统计值**全部一致**（PRD 6.8.7） |
| `SafExport_NoPermission` | 未授媒体权限 | 导出仍成功（导出不依赖媒体权限） |
| `MediaLocation_Offset` | 已知 GPS 的测试照片 | 照片在高德地图上的落点与实际位置偏差 < 30m（PRD 6.4.6） |
| `Battery_3h` | 真机 3 小时 | 耗电 < 25%（PRD 9.2）；此项为**长跑测试**，每周跑一次 |

### 8.6 手工验收清单（映射 PRD 验收标准）

| 编号 | 来源 | 验收内容 |
| --- | --- | --- |
| MA-1 | PRD 6.2.7 | 真实有路网起终点 3 秒内返回 ≥1 条线路且 3 条可对比；无路网区域**自动引导到手动打点**，不空白不死循环 |
| MA-2 | PRD 6.2.7 | 手动打 5 个点 → 序号正确、连线正确、总距离正确；「原路返回」后两段几何对称 |
| MA-3 | PRD 6.3.9 | 锁屏 10 分钟轨迹完整；暂停恢复无直线；爬升 100m 出海拔提醒点；登顶红旗海拔正确；杀进程可恢复；3 小时耗电 < 25% |
| MA-4 | PRD 6.4.6 | 500 张带位置照片 5 秒内扫描聚合完成；气泡数与实际一致；缩放正确合并/散开；缩略图条滑动地图跟随；照片点无偏移 |
| MA-5 | PRD 6.5.3 | 列表排序正确；详情页轨迹与标记完整；海拔曲线与数据一致、游标联动；登顶点正确切分上下山 |
| MA-6 | PRD 6.6.6 | 距离阈值 100m 走 1000m → 10 次提醒；海拔阈值 100m 爬 350m → 3 次；关语音仍打点；关总开关**不打任何点**；暂停期间不计距离 |
| MA-7 | PRD 6.8.7 | 跨设备导入数据完全一致；`jq` 能解析出全部点与标记；同 ZIP 导两次幂等；恶意 ZIP 被拒且无写出；`schemaVersion 2.0` 提示升级不崩溃；导入 1000 条不 OOM；3 小时记录导出 ZIP < 5MB |
| MA-8 | PRD 9.3 | **全程飞行模式**完成一次记录 → 正常记录、正常保存、正常导出 |
| MA-9 | PRD 11 总标准 | 完整走一次真实爬山：计划 → 记录 → 提醒 → 保存 → 导出 → 回顾，全流程无阻断；无内存泄漏、无 ANR |
| MA-10 | PRD 9.7.6/9.7.8 | `en-XA` 硬编码清零；英文模式无截断/撑破/重叠 |

### 8.7 覆盖率目标与工具

| 范围 | 目标（行覆盖） | 说明 |
| --- | --- | --- |
| `core/location/crs`、`altitude`、`step`、`core/common/geo` | **≥ 90%** | 算法层，错一点就是几百米偏移或错误爬升 |
| `core/data/io`（导入导出） | **≥ 85%** | 安全边界 + 数据完整性，PRD 重点 |
| `core/data`（整体）、`core/database` | **≥ 70%** | |
| 全局 | **≥ 60%** | Compose 界面代码不计入分母（用 L3 覆盖） |

工具：Kover（`koverXmlReport`），CI 输出到 PR 评论。**覆盖率下降超过 3% 视为回归**，需说明理由。

### 8.8 测试替身（Fakes）清单

必须提供的 Fake（放 `*/src/test/` 或 `src/debug/`，禁止用 mock 框架模拟传感器时序）：

| Fake | 能力 |
| --- | --- |
| `FakeClock` | 可控时间推进，`advanceBy(Duration)` |
| `FakeIdGenerator` | 确定性 UUID 序列，导出结果可比对 |
| `FakeLocationProvider` | 回放预设 `List<LocationFix>`（含时间戳序列） |
| `FakePressureSensor` | 回放气压序列（含噪声、跳变） |
| `FakeStepSensor` | 回放步数序列（含计数器回退场景） |
| `FakeElevationRepository` | 按坐标返回预设高程 / 模拟不可用 |
| `FakeAltitudeFuser` | 回放海拔序列（含漂移、跳变、手动校准场景）；AltitudeFuser 有逐场状态，必须可替身 |
| `FakeAlertEngine` | 按预设累计值返回标记草稿，断言触发/不重复触发逻辑 |
| `FakeTtsEngine` | 记录播报文本，供断言（不真的发声） |
| `FakeAmapRouteSearch` | 返回预设候选线路 / 模拟失败与超时 |

---

## 9. 需求映射与待办

### 9.1 需求域 → 模块 → 里程碑

| 需求域 | 主要模块 | 里程碑 | 关键设计章节 |
| --- | --- | --- | --- |
| `F-MAP` 地图基础 | `:core:map`、`:feature:home` | M0 | §6.4 |
| `F-PLAN` 计划线路 | `:core:map`（RouteSearch 封装）、`:feature:plan`、`:core:elevation` | M2 | §4.7、§4.8、§6.4 |
| `F-REC` 登山记录 | `:core:location`、`:core:data`（RecordingSession）、`:feature:recording` | M1 | §4.1–§4.5、§6.1–§6.3、§6.6 |
| `F-MEDIA` 照片视频 | `:core:data`（MediaRepository）、`:core:map`、`:feature:media` | M4 | §4.6、§3.1.1（`media_index`） |
| `F-HIS` 运动记录 | `:core:data`、`:feature:history` | M1 / M4 | §3.2、§4.5 |
| `F-ALERT` 提醒 | `:core:data`（AlertEngine）、`:core:location`（TTS） | M3 | §4.9、§6.5 |
| `F-SET` 设置 | `:core:datastore`、`:feature:settings` | M3 | §3.5 |
| `F-IO` 导入导出 | `:core:data`（Export/ImportEngine） | M3 | §3.3、§3.4、§8.2 |
| `F-I18N` 国际化 | `:core:resources`、全模块 | M0 建结构 / M4 校对 | PRD 9.7、§7.4、§7.5 |
| 权限清单（PRD 10） | `:feature:home`（P-01）、各模块按需 | M0 / 各里程碑 | §1.5、§6.1–§6.3 |

> **P2 暂缓登记（DoD-1 的边界）**：原五条——`F-HIS-29`、`F-ALERT-31`、`F-ALERT-41`、`F-MEDIA-42`、`F-IO-32`——在本文档暂无实现落点，属**有意暂缓**（v1.0 不做），不是遗漏；M4 收尾时统一复核。DoD-1 的「逐条可追」对这些条以本登记为准。
> **M4-B2 追加（2026-09-20，照片地图落地时）**：`F-MEDIA-24`（BottomSheet 半屏/全屏拖动）、`F-MEDIA-35`（查看器「在地图上查看」）、`F-MEDIA-36`（分享/删除）三条 P2 同样暂缓；实现简化两项见 §9.3 D-26。

### 9.2 ⚠ TODO(M0) 实测与查证清单（**动工前必须清空**）

> **2026-09-19 复评：按「能不能先在 PC 上做掉」重新分组。**
>
> 原 21 项（T-01 ~ T-21）＋ 9 项 B 类参数，共 **30 项**。原则：**能在 PC 上查清的一律先查清**。
> **§9.2.1（15 行）** 已实测完毕并回填正文——覆盖 **12 个 T 项**（T-01/05/06/07/10/11/13/14/15/16/17/19）与 **5 个 B 项**（B1/B2/B3/B4/B9）；
> 其中 **T-14 / T-15 / T-17 三项各还剩一半**（分别缺「版本锁定」「实际返回几条」「release 运行期」），这半截连同 T-18 / T-09 落在 **§9.2.2（6 行）**；
> **§9.2.3（9 行）** = 必须真机（T-02/03/04/08/12 + B5~B8），无捷径。
> 验证脚本在 **`tools/m0-verify/`**，可复跑。
>
> 分组的意义：**别再把能在电脑上查清的事留到真机阶段**——真机调试的成本远高于跑一个脚本。

#### 9.2.1 ✅ 已在 PC 端完成（无需真机、无需 Key、无需构建）

| 编号 | 事项 | 实测结论（可直接当事实用） | 回填位置 |
| --- | --- | --- | --- |
| T-01 | 高德 SDK 引入方式与可用版本 | **公网 Maven 只发布 `jar`、没有 `aar`**（`3dmap-10.0.600.aar` → 404，`.jar` → 18.0 MB 正常）。四个坐标都可解析：`3dmap:10.0.600`、`location:6.4.9`（另有 11.2.100 新线）、`search:9.7.1`、`navi-3dmap:10.0.800_3dmap10.0.800`。**地图/搜索/导航三个包的公网版本都停在 2024 年**，比官网下载页落后。→ 两个后果：jar 不带清单（权限与 Key 的 `meta-data` 要自己声明）、官网 aar 没有 Maven 坐标 | §1.3 |
| T-05 | 高德是否自带聚合 `ClusterOverlay` | **没有**。3dmap 10.0.600 的 1174 个类里没有任何 `Cluster*` → §4.6 的自研网格聚类是唯一选择，不是备选 | §4.6 |
| T-06 / T-16 | `updatePrivacy*` 的确切签名 | **与 §1.5 写的完全一致**：`MapsInitializer.updatePrivacyShow(Context, boolean, boolean)`、`updatePrivacyAgree(Context, boolean)`；`AMapLocationClient` 的同名方法签名也一致。**两处调用写法可以照写，不用改** | §1.5 |
| T-13 | 定位模式常量拼写 | **`Hight_Accuracy` 确实是高德原文拼写**，但它是**枚举常量**而非字符串：`AMapLocationClientOption.AMapLocationMode.Hight_Accuracy`（同级还有 `Battery_Saving`、`Device_Sensors`），经 `setLocationMode(...)` 传入 | §6.2 |
| T-17 / B9 | 是否内置 consumer-proguard 规则 | **没有**。jar 内只有 `META-INF/MANIFEST.MF`，无任何 proguard 规则 → **必须手写 keep 规则**（§7.1 已给初稿，且必须 release 实跑验证） | §7.1 |
| T-19 | AGP / Kotlin 弃用 API 现状 | `kotlinOptions` **自 Kotlin 2.0 起弃用** → 改 `kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }` 或 `jvmToolchain(17)`；`resourceConfigurations` **自 AGP 8.8 起弃用** → 改 `androidResources { localeFilters }`。**叠加 §7.4 的 `warningsAsErrors = true`，写错会直接让 CI 变红** | §7.1 |
| T-07 | 高程服务连通性 / 批量 / 精度 | 三个候选**都能连通**：Open-Elevation（单点 1.3–4.2 s，**200 点一次 ≈ 1 s**）、Open-Meteo（1.2–1.6 s，逗号批量）、OpenTopoData（`srtm90m`/`srtm30m` 通、`aster30m` 超时）。**⚠ 但 DEM 90 m 在陡峭山峰系统性低估**：泰山玉皇顶实测 1532.7 m / SRTM 报 1479 m，黄山光明顶实测 1860 m / 报 1725 m → 爬升评估必须标「估算」（落地为 PRD `F-PLAN-46`） | §4.10 |
| T-10 | Vico v2（beta）是否可用 | artifact 存在（`2.0.0-beta.2` 可解析），v3 为稳定线。**⚠ M4-A 实测修订（2026-09-20）**：3.3.1 以 Kotlin 2.4 编译（metadata 2.4.0），与 Kotlin 2.1.0 基线冲突 → **改锁 2.1.4**；API 差异：axis composable 为 `VerticalAxis.rememberStart()` / `HorizontalAxis.rememberBottom()`，producer 用构造函数 `CartesianChartModelProducer()` | §1.3 |
| T-11 | 地图 SDK 与定位 SDK 的版本兼容 | **导航 SDK 的版本号直接编码了配套地图 SDK 版本**（`10.0.800_3dmap10.0.800`）→ 引入导航 SDK 时两者必须成对锁定；定位 SDK 与地图 SDK 相互独立 | §1.3 |
| T-14 / B1 | 版本号是否真实存在 | §1.3 那 20 个「凭经验填的」版本号 **全部真实存在**（含三个插件 marker）。但它们整体是 **2024 年末~2025 年初**的版本，仓库最新已到 AGP 9.4.1 / Kotlin 2.4.20 / Compose BOM 2026.09.00 → **需要一次「旧稳定基线 vs 新版本」的决策**，锁定留到 M0 | §1.3 |
| B2 | GCJ→WGS 迭代收敛次数 | `eps=1e-9` → **≤4 次**；`1e-8` → ≤4；`1e-12` → **≤6**。还原精度：`1e-9` 时中位 0.003 mm。**单次近似反解误差 0.59–3.40 m，不可用** | §4.11 |
| B3 | GCJ-02 偏移量区间 | 中国大陆 8928 点网格采样：**40.9 ~ 686.3 m**，中位 430.5，均值 407.1，P5–P95 = 161 ~ 620 m；**1.0% 的点偏移 < 100 m**。原写「300–800 m」与后来的「100–1000 m」**都不成立** | §4.11、§4.2 |
| B4 | 用 GCJ-02 算距离的误差 | 1–5 km 段：中位 **0.062%**、P95 0.31%、**最大 0.53%**；相邻点 100–500 m 段最大 0.50%；跨城 ~300 km 段最大 0.20%；绝对误差 ≤ 9.8 m / 5 km。**「< 0.5%」不成立，按 ≤1% 设计** | §4.2、§4.11 |
| T-15（API 面） | 步行多备选到底有哪些官方能力 | ① **`RouteSearchV2.WalkRouteQuery.setAlternativeRoute(int)` + `AlternativeRoute.ALTERNATIVE_ROUTE_ONE/TWO/THREE`**（已确认）；② `RouteSearch.WALK_MULTI_PATH` 与两个构造签名 `(FromAndTo)` / `(FromAndTo, int)`（已确认）；③ 步行 Web API **v5** 的 `alternative_route`（官方文档明确列出，**v3 没有**）；④ 导航 SDK `TravelStrategy.SINGLE/MULTIPLE` + `getNaviPaths()` + `setMultipleRouteNaviMode(boolean)`（已确认） | §4.8、§4.8.1、PRD 6.2.2 |
| 附带 | PRD 6.2.1 搜索选点的类到底在哪 | **`PoiSearch` / `PoiSearch.Query` / `PoiSearch.SearchBound` / `Inputtips` / `InputtipsQuery` / `PoiItem` 全在 `search` 包里**（`services.poisearch` / `services.help` / `services.core`），**不在 3dmap 里** → §1.3 原先漏了 `com.amap.api:search` 这个依赖，已补 | §1.3 |

> 复跑方式见 `tools/m0-verify/README.md`；这些脚本只发 HTTP 请求、只解包下载的 jar，不改仓库任何内容。

#### 9.2.2 🔑 PC 端可验证，但还缺一样东西（Key / 构建产物）

| 编号 | 事项 | 缺什么 | 拿到后验证方式 |
| --- | --- | --- | --- |
| T-15③ | 步行 Web API `alternative_route=3` **实际**返回几条、方案差异大不大 | **高德 Web 服务 Key**（本人申请，不入库） | 取 2~3 组**山区**起终点（如香山—八大处、泰山红门—玉皇顶），分别用 `alternative_route` 不传 / =2 / =3 各请求一次，记录 `count` 与各 `paths[].distance` 的离散度 |
| T-15①④ | SDK 多路径**实际**返回几条（V2 `ALTERNATIVE_ROUTE_THREE` / `TravelStrategy.MULTIPLE`） | M0 骨架（要能跑 APK） | 同上坐标组，真机打 Log 输出 `getPaths().size()` 与各方案距离/时长 |
| T-14 | ✅ **已核实（2026-11-21）**：依赖版本最终锁定（AGP **8.7.3** / Gradle **8.9** / JDK **17** / Kotlin **2.1.0**；见 §1.3.1 与 §7.1.1）—— `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` 实跑 ⇒ 解析出 263 个坐标 ⇒ 与 `libs.versions.toml` 的 **20** 个 `version.ref` 逐条对拍 ⇒ **20/20 声明 == 实际解析** ⇒ **无版本漂移** | — | **无**：§1.3 已回填锁定组合，并把 toml 副本整段同步为真文件（⚠ 此前副本漏了 7 个版本键 + 15 个 library alias，`detekt`/`ktlint`/`robolectric` 整段缺失） |ions`；同时按 §7.1.1 锁定「运行 Gradle 的 JDK」 |
| T-18 | 限定 locale 后 `en-XA` 伪本地化是否仍可切换 | debug 变体构建产物 | debug 包切 `en-XA` 看硬编码文案是否变形；不可用则改为「仅 release 限定、debug 放开」 |
| T-17（运行期） | release 混淆后高德全流程是否正常 | release 包 | 跑完整流程：地图加载 → 定位 → 搜索选点 → 线路规划 → 记录保存，**不能只看编译通过** |
| T-09 | 坐标转换的**权威**基准点 | 真机高德或 Web 服务坐标转换 Key | 采 8~10 个固定点（含山区），把 高德返回值与 `tools/m0-verify/11_gcj02_numbers.py` 的算法值逐点比对；偏差稳定则说明算法一致，可作为单测基准写入测试数据 |

#### 9.2.3 📱 必须真机（PC 无法替代，无捷径）

| 编号 | 事项 | 为什么 PC 做不了 |
| --- | --- | --- |
| T-02 | `setMapLanguage` 是否真的把地图地名切成英文 | 需要地图渲染；且受高德数据源限制，可能**功能正常但数据不支持** |
| T-03 | 选点态点底图 POI 时 `OnMapClickListener` 是否同时触发 | 需要真机地图交互 + Log 观察两个回调顺序 |
| T-04 | 山区/低缩放级别下的 POI 覆盖度 | 需要真实山区的地图数据表现（决定 `F-PLAN-08` 是否保持 P1） |
| T-08 | 气压计 / 计步传感器机型覆盖 | `adb shell dumpsys sensorservice` + 记录页实测，需旗舰/中端/入门各 ≥1 台 |
| T-12 | `getMslAltitudeMeters()` 机型覆盖率 | API 34+ 真机抽查 |
| B5 | 「10800 点插入 < 1.5 s」「10000 点抽稀 < 30 ms」 | 是本文档自拍的目标值，必须真机基准测试；**达标与否不作为验收门禁** |
| B6 | 加速度计滤波器阶数（2 阶 Butterworth）与自适应阈值系数（峰值 0.6 倍） | 需要真机步行数据（平地/上坡/下坡/手持晃动）才能核定 |
| B7 | 海拔漂移修正系数 `k = 0.1 / 0.15` | 需要在真机海拔序列上验证收敛性与跟随速度 |
| B8 | 聚合单元格 60 dp、DEM 采样间距 | 60 dp 是设计取值；DEM 采样间距**已发现与数据分辨率不匹配**（GLO-90 是 90 m 栅格，按 50 m 取点等于过采样、拿不到更多信息）——M0 起应改为**按数据源分辨率自适应（≥ 数据栅格边长）**，最终取值随数据源确定 |

### 9.3 ＋设计补充登记（PRD 未提出、本文档补充）

| # | 补充项 | 理由 | 是否影响 PRD |
| --- | --- | --- | --- |
| D-01 | 新增表 `recording_state` | PRD 7.1 无表承接 `F-REC-09` 与 PRD 9.6 的「每 10 秒持久化」 | 不影响需求；PRD 7.1 可考虑在 v1.9 补一行 |
| D-02 | 新增表 `media_index` | PRD 7.1 的 `media_ref` 是「记录关联引用」，无法承接 `F-MEDIA-09` 的全库扫描缓存 | 同上 |
| D-03 | `track_point` 增列 `distanceM` | `F-HIS-23/25` 需要「该点为止的累计距离」，否则每次渲染都要 O(n) 重算 | 同上 |
| D-04 | 明确「统计累加器（3m/10m）」与「打点累加器（100m）」是两个独立实例 | PRD 4.4.4 与 `F-ALERT-21` 的阈值不同，PRD 未显式区分 | 实现澄清，不改需求 |
| D-05 | 全部算法参数集中定义（滤波系数、抽稀容差、DEM 采样 50m 等） | PRD 只给思路，不给可实现参数 | 实现补充 |
| D-06 | 模块依赖方向规则（core 不得依赖 feature 等） | PRD 4.6 只给模块清单，未给依赖约束 | 架构补充 |
| D-07 | `RecordingSession` 单一可变状态源架构 | 避免 Service / ViewModel / 通知各自维护计时器与距离 | 架构补充 |
| D-08 | 高德定位主 / Fused 备的自动切换（30 秒无回调） | PRD 4.1 提到二者，但未定义切换策略 | 实现补充 |
| D-09 | 候选线路的偏移量公式与串行请求策略 | PRD 6.2.2 只给思路 | 实现补充（**已降级为兜底策略**，见 §4.8.1） |
| ~~D-10~~ | ~~debug 变体 `applicationIdSuffix` 与独立 debug Key~~ | **已废弃（2026-09-20）**：改为单 Key 方案——debug 不加 `.debug` 后缀，debug/release 共用 `com.gohiking.app`，一个 Key 绑定双 SHA1（见 §7.1.1 末注） | — |
| D-11 | `gohiking://debug/pXX` 直达深链（debug-only） | 便于对照 `prototype/` 与真机做回归（原型已有 `#pXX`） | 开发效率补充 |
| D-12 | **线路爬升评估标注为「估算」**：DEM 在陡峭山峰**系统性低估**海拔（实测泰山玉皇顶低 54 m、黄山光明顶低 135 m，是偏差不是随机误差），评估值只用于**候选之间排序**，不作为绝对值展示 | 实测发现（`tools/m0-verify/12_elevation_services.py`）；PRD 6.1 只写了「不可用时显示『—』」，**没写「可用但数值偏低」时怎么办** | **✅ 已落地 PRD**：`F-PLAN-46`（PRD v1.13 新增，P1） |

| D-13 | `media_ref` 增列 `fileName` / `note`、`planned_route` 增列 `source`、`trip` 增列 `avgPaceSecPerKm` | 导出 JSON（PRD 7.3）引用了这些字段，但 PRD 7.1 的表无对应列——导出实现时要么临时加列（Room 版本 +1）、要么破坏 schema（审阅 H-5 / P9） | **影响 PRD：✅ 已落地**（PRD v1.14 在 7.1 补列） |
| D-14 | `planned_waypoint` 列 `order`（PRD 7.1）落库为 **`orderIndex`** | `order` 是 SQLite 关键字，Room 手写查询里每次都要转义、易踩坑；实体属性 `orderIndex` + `@ColumnInfo(name = "orderIndex")`。导出 JSON 字段名不受影响（按 7.3 schema 独立命名） | 实现补充（2026-09-20，M1 数据层落地时） |
| D-15 | **不引入独立的 `amap-location` 依赖**：定位能力统一来自 `amap-3dmap`（10.0.600 内嵌完整定位实现，`AmapLocationClient` 可直接使用） | 单独引入 location 6.4.9 会与 3dmap 内嵌实现产生**重复类冲突**（`checkDuplicateClasses` 直接失败，实测 col/3l 602 类重复）；libs.versions.toml 中 `amap-location` 已标记 deprecated | 实现补充（2026-09-20，M1 记录切片落地时） |
| D-17 | **高德 SDK 改用官方三合一 Maven 包 `com.amap.api:3dmap-location-search:10.0.700_loc6.4.5_sea9.7.2`**（3dmap 10.0.700 + location 6.4.5 + search 9.7.2） | 单独引 `3dmap:10.0.600` + `search:9.7.1` 会在 `checkDuplicateClasses` 失败：两个 jar 各自内嵌 `com.amap.apis.utils.core.api.{NetProxy, AMapUtilCoreApi}` 公共库（实测），且 Gradle 无法按类排除、社区验证 `exclude core-api` 无效；官方三合一是唯一无冲突的 Maven 途径。版本取与 M0 基线最接近的组合（地图/搜索各 +1 patch 号，RouteSearchV2/Inputtips API 面不变）。替代方案（自切 jar 去重）被否：维护成本高且破坏 maven 版本基线 | 实现补充（2026-09-20，M2 选点切片落地时） |
| D-16 | **传感器类型常量用 `Sensor.TYPE_*`，不是 `SensorManager.TYPE_*`**：气压计探测写法为 `getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null` | `TYPE_PRESSURE` 等常量定义在 `android.hardware.Sensor` 上（对照官方 platform-35 android.jar 逐字节核验）；`Context.PRESSURE_SERVICE` 是隐藏 SystemApi，公开代码拿 `SensorManager` 应走 `SENSOR_SERVICE` / `getSystemService(Class)` | 实现补充（2026-09-20，M1 记录切片落地时） |
| D-18 | **本地 DEM 瓦片源 M2 为占位实现**：`core/elevation` 的 `DemTileSource` 接口由 `EmptyDemTileSource` 承接（恒返回「未覆盖」），高程实际链路 = ①缓存 → ③Open-Meteo 远程批量（T-07 实测首选源）；真实离线瓦片（GLO-90 等）在后续里程碑接入，接口面不变，`ElevationRepository` 三级降级（§4.10）无需改动 | 离线瓦片数据的获取、裁剪与打包超出 M2 批次范围；先立接口让降级链路可跑通、可测试（RouteEvaluator 7 项单测覆盖重采样/爬升/难度边界） | 实现补充（2026-09-20，M2 自动推荐切片落地时） |
| D-19 | **应用版本管理体系（2026-09-20 建立）**：版本号单一事实源 = `gradle.properties` 的 `gohiking.versionName` / `gohiking.versionCode`，`app/build.gradle.kts` 只读取不硬编码；语义化版本（0.x 开发期，MINOR 位对应里程碑批次，1.0.0 首个正式发布）；变更记录在根 `CHANGELOG.md`（Keep a Changelog + 版本管理规则节）；release 时同步 PRD 7.3 `generator.versionName` | 此前 versionName/versionCode 硬编码在 build 脚本且无变更记录；用户要求建立版本管理体系与 README | 实现补充（2026-09-20，M2 计划切片期间） |
| D-20 | **日期格式化统一用 `java.time.format.DateTimeFormatter`（minSdk 26 直接可用），禁用 `ThreadLocal<SimpleDateFormat>`** | SimpleDateFormat 非线程安全需 ThreadLocal 包装，而新版 Kotlin K2 将 `ThreadLocal.get()` 判为可空接收者（调用成员报「Only safe (?.) or non-null asserted」告警，未来 Kotlin 将升级为错误）；DateTimeFormatter 不可变且线程安全，5 个文件 17 处一次性迁移（RecordingSession / HistoryListViewModel / TripDetailScreen / PlanViewModel / PlanListScreen） | 实现补充（2026-09-20，assembleRelease 验证时发现） |
| D-22 | **记录中关联计划线路（F-PLAN-44）为会话期元数据**：`plannedRouteId`/`planName` 只存内存与状态流，不进 `recording_state` 快照（崩溃恢复后不保留，与 `name` 行为一致）；`TripEntity.plannedRouteId` 仍只在 `stop()` 落库 | F-PLAN-44 只要求「记录过程中可关联 + 蓝红同屏」；崩溃恢复关联属增强，避免为 `recording_state` 加列升 Room v2（Migration + 测试成本）；确需恢复时加列 + Migration 即可，`associatePlan()` 签名不变 | 实现补充（2026-09-20，M2 F-PLAN-44 落地时） |
| D-23 | **方向箭头 = 「透明底 chevron 纹理叠加层」**：底层实色/虚线折线保持 F-PLAN-36 视觉，上层叠同路径箭头纹理线（`PolylineOptions.setCustomTexture(BitmapDescriptor)`，指向右的 chevron、透明背景、zIndex+1）；jlib 实测 10.0.700 jar：`setCustomTexture`/`setCustomTextureList+Index` 存在，**无** `setArrowShapeOnly`/`arrowLine`，纹理与 `setDottedLine` 互斥 → 返程虚线用叠加而非替换（脚本 `tools/m2-verify/verify_amap_arrow.py`） | PRD F-PLAN-37 要求沿线标注方向箭头；SDK 无现成 arrow API，纹理是唯一路径；不能破坏实线视觉 → 叠加。纹理按 ARGB 色值缓存（`core/map/overlay/PolylineArrowTexture`） | 实现补充（2026-09-20，M2 P1 F-PLAN-37 落地时） |
| D-21 | **CI/CD（GitHub Actions）**：push `v*` tag → 自动构建 release APK（`GoHiking-release-vX-Y-Z.apk`，版本号取自 gradle.properties）并创建 GitHub Release，Release 说明用 awk 从 CHANGELOG 提取 `## [vTAG]` 到下一个小节；签名双模式（Secrets 配 `SIGNING_KEYSTORE_BASE64` 等用正式 keystore，未配置则生成一次性 CI keystore 兜底）；另有 test（testDebugUnitTest）与 lint（lintDebug，阻塞）两个 job；CI 中 wrapper `distributionUrl` 被 sed 覆盖为网络地址（本地是 `file:///` 引用） | 用户要求参照 NASMusicTV 项目复制 tag→Release 流水线 | 实现补充（2026-09-20，版本管理体系落地后） |
| D-24 | **`media_index` 增全键行 `MediaIndexKeyRow` 与 `indexKeys()` 查询**：增量比对（F-MEDIA-09）与删除同步必须按复合主键 `(mediaStoreId, mediaType)` 完整键进行——既有 `indexFingerprint()` 只有 id+dateModifiedMs，image/video 同 id 重号时无法区分、会把 VIDEO 误当 IMAGE 删除 | F-MEDIA-09 落地时发现（M4-B1，2026-09-20）；配套 `deleteIndex(id, type)` 按键删除 | 实现补充（2026-09-20，M4-B1 媒体扫描落地时） |
| D-25 | **MediaStore LATITUDE/LONGITUDE 常量在 compileSdk 29+ 已移除**：位置查询改用列名字符串投影 `arrayOf("latitude", "longitude")`（旧设备的媒体库中列仍存在，Q+ 常为 null 再走 EXIF） | 编译实测（M4-B1）；`MediaStore.MediaColumns.LATITUDE` 在 platform-35 android.jar 不存在，API 29 起随模糊化一起移除 | 实现补充（2026-09-20，M4-B1 媒体扫描落地时） |
| D-26 | **照片地图 P-12 v1.0 简化项**：① 全屏查看器做双指缩放 + 双击放大（`transformable` + `detectTapGestures`），**拖动平移暂缓**（与 HorizontalPager 单指手势冲突，v1.1）；② 视频（F-MEDIA-33）走系统播放器 Intent，内置播放器 v1.1；③ marker 簇下标存 `Marker.title`（不展示）用于点击回查；单点簇异步 Coil 解码圆形缩略图，失败回退数量气泡 | F-MEDIA-31 的「拖动平移」与 F-MEDIA-33 的「内置播放器」属实现深度问题，非需求变更；用户可感知行为仅少「平移」一项，已在暂缓登记 | 实现补充（2026-09-20，M4-B2 照片地图落地时） |
| D-27 | **导入体积超限确认走 `ImportPreview` 字段，不新增警告码**：`IoRepository.parseImportSources` 顺带汇总 `sources` 各 `ByteArray.size` 之和（`ImportSources.totalBytes`），`ImportEngine.preview(files, totalBytes)` 据此算出 `oversize`（> `OVERSIZE_CONFIRM_BYTES` = 500 MB）与 `estimatedSec`（20 MB/s 粗估）；预览页（P-17）命中 `oversize` 时展示体积 + 预估耗时，并把确认按钮文案换成「仍要导入」 | 文档审阅 X3：`F-IO-64`（P1）在 DEV 侧既无契约字段也无测试，只在 §8 留了个用例名。预览页本身就是确认环节，加字段即可满足「提示体积与预估耗时，确认后才导入」，不必再造一个二次确认弹窗。**阈值用「实际读入的字节数」而非 ZIP 解压体积**——两者不是一回事，用户看到的是文件大小 | 实现补充（2026-09-21，文档审阅收尾批次） |
| D-28 | **高程缓存回配抽纯函数 `ElevationCacheMatcher`**：`ElevationCacheDao.query` 的 `IN(latKeys) AND IN(lngKeys)` 是笛卡尔积语义，会返回跨点错配行；配对统一走 `ElevationCacheMatcher.pair(rows, wantedKeys)`，`ElevationRepository` 的格网 key 也统一由 `ElevationCacheMatcher.key()` 生成（消除两处口径漂移） | 文档审阅 D3：只有 DAO 上的注释性硬规则，没有可单测的落点——DAO 依赖 Room，纯 JVM 上测不了；抽成纯函数后补 `ElevationCacheMatcherTest`（错配行被丢弃 / 三点同批不串值 / 缺失点不在结果里） | 实现补充（2026-09-21，文档审阅收尾批次） |
| D-29 | **`AltitudeFuser` 抽接口 `AltitudeFusion` + 工厂 `AltitudeFuserFactory`（`RealAltitudeFuserFactory` / `FakeAltitudeFuserFactory`）**：`RecordingSession` 注入工厂（`@Provides` 在 `AppModule`），`start()` 与崩溃恢复各 `create()` 一次；替身 `FakeAltitudeFuser` 支持「回放序列」与「透传回显」两种模式并记录全部输入 | 文档审阅 H-3 + D10：逐场状态（`altRef` / 气压基准 / 中值窗口）不得被 `@Singleton` 持有；§2.3 可替身清单与 §8.8 要求 `FakeAltitudeFuser`，此前只有文档没有代码。替身放在 main 源集（本工程尚无 testFixtures），生产路径一律走 `RealAltitudeFuserFactory` | 实现补充（2026-09-21，文档审阅收尾批次） |
| D-30 | **§4.12 明确 `avgPaceSecPerKm` 是派生字段**：它不来自任何传感器，而是 `movingDurationSec / (distanceM / 1000)` 的派生值，随汇总统计在保存时算一次落库，详情页与导出只读不算；`distanceM < 50m` 时写 `null`（**不得**沿用步数那条 `-1` 哨兵） | 文档审阅 X7：PRD 7.1（v1.14 的 H-5）已给 `trip` 表补了该列并在列注释里写了「派生后落库」，但 DEV §4.12 全文未出现该字段，与本节「汇总统计落库、只读不算」之间缺一句衔接——实现者可能误以为它是独立采集值，或误用 `-1` 哨兵 | 实现补充（2026-09-21，文档审阅 P2 批次） |
| D-31 | **`TtsSpeaker` 从 `feature/recording` 上移到 `core/common/tts/`**（纯移动，不改逻辑） | DEV §2.1 规定「`:feature:*` 之间不得互相依赖」，而 `:feature:blindwalk` 同样要播报，不能依赖 `:feature:recording`；上移后两个 feature 都从 core 依赖，feature 之间保持零依赖。只用 Android framework 类，**无新增 Gradle 依赖**；因 `TextToSpeech` 在 JVM 单测不可用，**不写单测**，改真机验证 | 架构补充（2026-11-10，盲步落地时） |
| D-32 | **`core/map` 依赖 `core:location`**（`implementation(project(":core:location"))`） | 目标生成器要用 `GeoMath.destinationPoint` / `bearingDeg`；DEV §2.1 的目标依赖图本就是 location → elevation → map（**map 依赖 location**），此项让代码向目标图靠拢。`core:map` 仍**不使用 Hilt** —— 高德客户端由调用方构造传入 | 架构补充（2026-11-10，盲步落地时） |
| D-33 | **罗盘用工厂（`CompassProviderFactory`）而非单例** | `RotationVectorCompassProvider` 构造时读取**当前屏幕旋转**做坐标重映射，单例会让横屏下箭头**偏 90°**；且传感器监听只在盲步行走期间存活，单例会跨场空转耗电。与 `AltitudeFuserFactory`（DEV 冻结决策 H-3/D10）同款思路：**有逐场状态的依赖注入工厂** | 架构补充（2026-11-10，盲步落地时） |
| D-34 | **盲步上下文与播报基准持久化进 `recording_state`**（Room v5 增两个可空列 `blindContextJson` / `blindSpokenMarksJson`） | 崩溃恢复后**目标点不变**、播报节点**不重复播报**；只加可空列，**不动既有列**的类型与可空性，普通记录写 null | 实现补充（2026-11-10，盲步落地时） |
| D-35 | **语音播报决策放在 `RecordingSession` 内，UI 层只消费事件流** | 避免出现**两份播报基准**（UI 自己算一次、会话再算一次 → 恢复后重复播报）；`RecordingSession` 是唯一可变状态源（DEV §2.4） | 架构补充（2026-11-10，盲步落地时） |
| D-36 | **底图默认关闭**（`blind_show_map` 默认 `false`） | 底图会同时暴露「当前位置」与「已走轨迹」，显示出来就不算「盲步」；保留设置项供用户显式开启，并在行走页给一行说明让「看不到地图」读起来是刻意设计而非功能缺失 | 实现补充（2026-11-10，盲步落地时） |
| D-37 | **平均配速公式收敛为唯一实现** `TripStatsCalculator.avgPaceSecPerKm(distanceM, movingSec)`：记录落库（`RecordingSession.stop()`）、本地重算（`TripStatsCalculator.compute()`）、分段统计（`SplitsCalculator.pace()`）与盲步揭晓面板四处此前各写一份同式公式，现统一调用这一处 | 归档 `docs/archive/盲步功能设计.md` §15.2 差异 13 要求 P-20 面板补「爬升 / 均配速」；补的时候发现同一公式在仓库里有 **4 份**拷贝。同一指标多份公式 = 迟早有一处被改歪而无人察觉（正是 D-30 记的那类漂移）。抽出唯一实现后，四处行为完全等价（有单测覆盖），新增的盲步面板也不必再抄一遍 | 实现补充（2026-11-10，v0.6.2 盲步揭晓面板补齐时） |
| D-38 | **媒体位置的三处实现层修正**：① `ACCESS_MEDIA_LOCATION` **单独申请**（不搭在媒体读取权限里），页面常驻「需要照片位置权限」说明卡 +「重新扫描」入口；② 读 EXIF 必须走 `MediaStore.setRequireOriginal(uri)`（Android 11+ 否则 provider 可能返回**抹掉 GPS** 的脱敏副本）；③ 增量比对加第二个条件 `scanTrusted`（`media_index` v6 新增列，Room **5 → 6**，迁移 `MIGRATION_5_6`） | 2026-11-10 真机反馈：用户手机里每张照片都有 GPS，照片地图扫完却显示「未找到带位置信息的照片或视频」。三处叠加导致：精确位置权限**从未被申请过**（旧实现只在媒体权限被拒时才连带申请，而 P-01 已给过 `READ_MEDIA_IMAGES`，那张引导卡永远不出现）；即便授权了，EXIF 读的是脱敏副本；即便读到了，没权限时扫出的「空位置」还会被增量比对**永久缓存**，用户后来授权也补不回来。③ 决定了「旧行一律置 0（不可信）」→ 升级后第一次扫描全量重读一次，正好把历史缓存修正掉。判定抽成纯函数 `MediaScanner.canSkipExifRead()` 并配 JVM 单测。PRD 侧同步订正 `F-MEDIA-04/05/09`（v1.18）—— 原 `F-MEDIA-05`「未授权时用模糊位置（~1km）」是**写错了**：Android 11+ 未授权是**根本没有位置**，不存在模糊位置这档降级 ⚠ **真机复测待做**：授权「精确位置」后带 GPS 的照片能否上地图、`setRequireOriginal` 是否正常返回原图、Room v5→v6 迁移在真机升级路径上是否无异常（`MigrationTest` 属仪器化测试，本机无设备） | 实现补充（2026-11-10，照片位置读取修复时） |

| D-39 | **权限按「必须 / 建议 / 按需 / 删除」四档落地**：① 清单移除 `WAKE_LOCK`（屏幕常亮走 `FLAG_KEEP_SCREEN_ON`，本就不需要权限）与 `VIBRATE`（全仓无 `Vibrator` / `HapticFeedback` 调用）；② 首启引导页（P-01）**不再索取媒体读取权限** —— 媒体只服务照片地图一个功能，PRD §8.1 P-01 早就写着「媒体权限不在此页申请」，实现此前跑偏了，进照片地图页时按需申请即可（声明仍须保留，否则页内申请不了）；③ 定位判定改为**只有精确位置才算就绪** —— `ACCESS_COARSE_LOCATION` 单独持有不算数（高德 `Hight_Accuracy` 模式下只有大致位置就取不到可用定位，记录静默失效），权限回调改为查真实授权状态而非看 `grants` 回调，并按「只授了大致」/「完全没授」给两种引导（前者只能去系统设置改精确，后者可再弹一次系统框）；④ 计步权限改为**查真实授权状态**（此前写死 `hasPermission = true`），无 `ACTIVITY_RECOGNITION` 时降级到加速度计自研算法而非「完全不可用」，注册监听被拒（`SecurityException`）也降级；⑤ 权限被拒后补授权成功时**接着做完待办动作**（开始记录 / 进盲步入口），不用让用户再点一次 | 全仓盘点 16 条声明后，发现三处「声明了但没用 / 申请了但不该申请 / 判定了但判错」：① 清单里两条权限在代码中零调用，白占系统设置里的权限条目；② 首启一次性弹 4 组系统对话框，其中媒体那组服务的是一个用户可能永远不会用的功能；③ 定位判定两套口径并存——`locationGranted()` 只看 FINE（正确），而两个授权回调把 COARSE 也算 granted（错误），用户在弹窗里选「大致位置」后 App 会开始一次拿不到任何轨迹的记录，而界面显示「正在记录」；④ 计步权限写死 `true` 意味着无授权时仍去注册系统计步传感器，Android 10+ 该传感器需要 `ACTIVITY_RECOGNITION`，拿不到数据且部分 ROM 直接抛 `SecurityException`。PRD 侧同步升 **v1.19**（§10 权限清单整表重写 + `F-REC-53` / `F-MEDIA-04` / §4.5.3 订正）。判定逻辑抽成纯函数 `StepSourcePlan.decide()` 并配 6 条 JVM 单测 | 实现补充（2026-11-10，权限四档整改时） |

| D-40 | **照片地图的三条「有界」纪律**（PRD v1.20 `F-MEDIA-16/17`）：① **地图上一律是带数量的圆形气泡**，单点簇也画「1」气泡，**渲染阶段一张照片都不解码**（此前每个单点簇解码一张 96×96 缩略图当图标）；② **Marker 数上限 300**，超限时 `MediaClusterer.clusterCapped()` **自动放大聚合粒度**（单元格边长 ×1.6 重算，最多 10 步）直到落回上限内 —— **照片一张不丢**，只是邻近的合并成带数量的气泡；③ **扫描侧内存有界**：`ExifInterface(FileDescriptor)` 只读文件头（`InputStream` 构造会把整张照片读进堆）、`upsertIndex` 每 200 条落一次（中途被杀时已扫过的部分保留，下次只补未完成的）、删除同步改为按类型一次 `IN` 批量删 | 2026-11-10 真机：手机里 7000 多张照片，**进照片地图页即崩溃，再次进入仍然崩溃**。三条路径都会打爆内存：① 7000 个单点簇 = 7000 张 96×96 位图（约 258MB）+ 7000 个 Marker；② `ExifInterface(InputStream)` 只能顺序读整张，7000 张就是几十 GB 的堆分配；③ 扫描是「全部读完才一次性落库」，崩在中间时**一条都没存下来**，下次进来又从第一张重来 —— 这解释了「再次进入仍然崩溃」。用户裁定呈现策略为「**全数字气泡**」，与原型一致（原型 p12 本来就是数字气泡，是 App 此前给单点簇画了缩略图） | 实现补充（2026-11-11，照片地图崩溃修复时） |
| D-41 | **「我的」Tab 的落地页由设置页改为个人信息页 P-21**（PRD v1.20 §6.10 `F-PROF-01~05`）：新增独立模块 `:feature:profile`（只依赖 `core:*`），个人信息页 = 本机用户信息区（默认头像 + 可编辑昵称，存 DataStore `profile_nickname`，限长 24 字符）+ 累计统计（复用 `TripDao.observeSummary()`，**与 P-10 记录列表页同一个查询**，口径永远一致）+ 底部「设置」按钮；设置页 P-14 降为**子页**（`showSettingsPage` 状态，底部 Tab 栏不常驻，返回键回 P-21） | 2026-11-10 真机反馈：「我的」打开的其实是设置页，「我的」应该是**个人信息页**，设置页由它里面的按钮进入。原型 `tabbar()` 此前把「我的」直接指向 `p14` 设置页 —— 是原型与实现一起跑偏，不是实现跑偏。**为什么不把 P-21 放进 `:feature:settings`**：`:feature:*` 之间不得互相依赖是硬规则（CI 用 `import` 静态检查强制），个人信息页与设置页是两个页面族，各自成模块更干净；「进设置页」由 `:app` 壳层用回调接上 | 实现补充（2026-11-11，个人信息页落地时） |

| D-42 | **缩略图条在「重建聚类」后必须保住选中**（PRD v1.21 `F-MEDIA-26`）：`PhotoMapScreen.rebuildCluster()` 重建簇列表时，**不再无条件 `selected = null`**，而是**按「同一张照片（uri）现在落在哪个簇里」把选中重新映射回去**；照片确实不在了才真的取消选中 | 2026-11-11 真机反馈：「从缩略图打开大图 → 关掉大图 → **下方的缩略图条也一起没了**」。排查结论：这**不是** Material3 `Dialog` 的焦点问题，而是 `rebuildCluster()` 里 `selected = null` 造成的**状态自毁链**：点缩略图 → 先调 `onLocate` 把地图移到那张照片 → 触发相机变化 → 150ms 防抖后重建聚类 → `selected` 被清空 → `ModalBottomSheet`（`selected?.let{}`）被移除 → 缩略图条消失。**根因是「重建就丢弃选中」这个动作本身**；改成按 uri 重映射后，缩略图条会跟着新的簇继续存在，用户可继续点开其他图。聚类网格是**地理坐标绝对分桶**（`MediaClusterer.cluster()` 的 key = `floor(lat/cell) to floor(lng/cell)`），只随 zoom 变化、不随地图中心移动而变，因此按 uri 重映射是稳定的 |
| D-43 | **大图查看器里「左右翻页」与「缩放后平移」分层**（PRD v1.21 `F-MEDIA-32`）：`Modifier.transformable(state, canPan = { scale > 1f })` —— **未放大时不消费平移**，横向拖动留给外层 `HorizontalPager` 翻页；**放大到 `scale > 1f` 后才允许拖动图片本身**。`canPan` 属 `ExperimentalFoundationApi`，需在 `MediaViewerDialog` 上 `@OptIn(ExperimentalFoundationApi::class)` | 2026-11-11 真机反馈：「打开大图后**左右手势滑动切换**其他图片没反应」。根因：`transformable` **默认连平移一起消费**，手指横向拖动被它吃掉，`HorizontalPager` 收不到拖动事件 —— 外层 `Box` 的 `detectTapGestures` 是祖先节点（Main pass 叶→根），不构成阻塞。PRD `F-MEDIA-32`「左右滑动切换上一张 / 下一张」**自 v1.0 起就存在**，是实现没做到，不是需求缺口 |
| D-44 | **「关于」入口从设置页 P-14 迁到「我的」页 P-21**（PRD v1.21 `F-PROF-04`）：`SettingsScreen` 去掉 `onOpenAbout` 参数与「关于」行，末组标题由 `set_group_about` 改为 **`set_group_other`（「其他」/「Other」）**，只保留「恢复默认」；`ProfileScreen` 新增 `onOpenAbout` 参数并在「设置」行下方加「关于」行；`:app` 壳层 `MainActivity` 把 `onOpenAbout = { showAbout = true }` 从 `SettingsScreen` 改接到 `ProfileScreen` | 2026-11-11 真机反馈：「设置窗口中的**关于**按钮，应该**迁移到「我的」页面**中，放在**设置按钮下方**」。理由：「我的」是个人信息页的落点，「关于」属于「关于我」，不该藏在设置页里。⚠ 文案键 `set_group_about` → `set_group_other` 是**改名不是新增**，避免留下一个语义已废的键；同批新增 `prof_nickname_counter`（昵称字数计数），键总数 456 → **457**（en == zh-rCN 对齐） |
| D-45 | **个人信息页的状态必须是「三源 combine 的产物」，不能靠「更新内部 flow + 某个别的触发器顺带刷新」**：`ProfileViewModel` 直接 `combine(settingsRepository.settings.map { it.profileNickname }, tripRepository.observeSummary(), DisplayUnitProvider.unitsFlow) { ... }` 产出整个 `ProfileUiState`；昵称规范化抽成纯函数 `normalizeNickname(raw)`（去首尾空白 + `take(MAX_NICKNAME_LENGTH)`），输入框侧同限长并显示字数 | 2026-11-11 真机反馈：「设置昵称后，**可以点击保存，但无法真正保存**，页面关闭后昵称还是未设置」。排查结论：**落库路径是对的**（`setProfileNickname` → DataStore 键 `profile_nickname` 写成功），断掉的是 **ViewModel 的 state 刷新** —— 此前把昵称 / 汇总各收进一个**内部** `MutableStateFlow`，两个收集器**只更新内部 flow、不刷新 `_state`**，而 `recompute()` 却只由 `unitsFlow` 触发。于是：① 保存昵称 → 写成功 → settings 流发射 → 内部 flow 更新 → **`_state` 不变** → 界面毫无反应；② 重进页面 → init 里的 `recompute()` 跑在设置流发射**之前** → 又回到「未设置」；③ 汇总数字同理，初始化时序一 race 就停在 0。**这是一类可复制的坑**（与历史列表页 N-07「单位切换不刷新」同源）：**内部 flow 更新了，但没触发 state 重建**。改成 combine 后，任一源变化都重新产出整个 state，不再依赖发射顺序。`normalizeNickname` 抽成纯函数是为了能被 JVM 单测覆盖（仓储本身需要 `Context`，测不了）——「限长 24 字符 + 去空白」是**静默截断**，写错了用户只会看到昵称莫名少几个字 |

| D-46 | **APK 打包策略维持现状**（双 ABI 单包 + `.so` 未压缩存储），**不做体积瘦身**；§7.7 登记体积基线与四个候选方案的测算结论 | 2026-11-11 用户问「release 的 APK 为什么这么大」。拆包实测：39.53 MB 里 **84.7% 是 native `.so`，其中 99.8% 是高德 3D 地图 SDK 的两个 ABI**（arm64 19.99 MB + v7a 13.41 MB），**业务代码只占 1.4%**（dex 里 571 KB）—— 体积与本项目代码无关，`.so` 又是未压缩存储（`extractNativeLibs="false"`，AGP 8.x 默认，好处是装到手机上不双份占磁盘）。四个候选方案（A 只留 arm64 −34% / B 按 ABI 拆包 −50% / C `.so` 压缩存储 −48% / D 叠加 −65%）各有明确代价（弃 32 位设备 / 用户自己挑包 / 安装时解压占双份磁盘），**用户裁定暂不动**，故只登记测算结论，避免后来人重复拆包或重开此话题 | 实现补充（2026-11-11，APK 体积分析后） |
| D-47 | **语音播报「测试入口」与「提醒播报」共用同一个 `TtsSpeaker` 封装，但结果处理方式刻意不同**：① `TtsSpeaker.speak()` 改为返回 `TtsSpeakOutcome`（`SPOKEN` / `ENGINE_NOT_READY` / `LANGUAGE_UNAVAILABLE` / `VOICE_UNAVAILABLE` / `FAILED`），**提醒链路（记录页 / 盲步行走页）忽略返回值** → 行为与改动前完全一致（引擎不可用静默降级，F-ALERT-43）；**试听链路消费返回值** → 逐条显示「引擎仍在启动 / 语言包缺失 / 音色不可用 / 播报失败」，杜绝「点了没反应」；② 语音风格（音调 / 语速）只做**平台保证可用**的两个维度，音色**只在运行时枚举、不落盘**（音色集合因设备而异：取决于设备装了哪些 TTS 引擎、引擎里下了哪些语言包，落成设置项语义不稳定）；③ 试听引擎实例**只在面板打开期间**存在（关闭即 `shutdown()`），不在设置页常驻绑定 | 2026-11-11 用户要求「设置页加个测试语音输出，播放一段固定文字」，并问「能否实现不同风格的语音输出」。**能力边界已用 android-35 SDK 的 `javap` 逐个核实**：`setPitch` / `setSpeechRate` / `getVoices` / `setVoice` 均 API 21+；`getVoices()` 只返回**当前语言**下的音色且必须在 `setLanguage()` 之后调用；`setLanguage()` 会重置已选音色 → 调用顺序固定为 `setLanguage → setVoice → setPitch/setSpeechRate → speak`；音调 / 语速是**引擎级粘滞参数**，不施加时**不碰**它们（保留系统默认语速，不覆盖用户偏好），施加过后切回「正常」需复位到 1.0/1.0。**「可见反馈」是对 `F-ALERT-43` 的刻意区分**：静默降级适合后台提醒场景，但用户**主动点击**的测试按钮若无反应，会被直接判定为「功能坏了」——这与盲步「结束本次」按钮因无提示被判定为坏掉是同一类教训。**本条只做试听与对比，不把风格落成正式设置项**（是否落盘、生效到提醒与盲步播报，留待使用反馈再定，避免在未验证前改动既有播报行为）。**2026-11-11 修订**：原「引擎维度：不做换引擎」的口径改为「**默认引擎优先 + 失败时可改选**」（见 §6.5.1 表与 D-51）—— 仍**不代劳**换掉用户的系统默认引擎、**不落盘**引擎选择；改动的只是「默认引擎绑定失败时，允许用户在试听面板里临时换一个已装引擎试试」 | 实现补充（2026-11-11，语音播报测试落地时；引擎维度 2026-11-11 按 D-51 修订） |
| D-48 | **release 关闭 `isShrinkResources`**（`app/build.gradle.kts`）：release 产物**必须完整带上高德 SDK 的 `assets/**`**（170 条 2.81 MiB：`amap_sdk_shaders/`、`ae/res.zip` 离线底图、`arrow/`、`map_assets/` 3D 样式与图标）—— 缺了它们 **release 包里所有页面的地图都白屏**，而 debug 包正常。**但这是「保守规避」，不是已证实的根因**（详见 §7.7.1 与本行的机制订正）：真正该守住的是 **D-50 的出包门禁**，本条只是顺带排除一个变量、代价约 2.9 MB（体积本非瓶颈：84.7% 是高德 `.so`，自有代码仅 1.4%），**根因收敛后随时可改回 `true`** | 2026-11-11 真机反馈：装上新版 release APK 后**所有页面的地图都不显示**（首页 / 记录页 / 详情页 / 照片地图四个互不相干的实现同时白屏）。**排查不靠推测，逐项排除**：① AMap key 在包内且与 debug 一致 → 排除鉴权；② arm64 + v7a 两个 ABI 的 `libAMapSDK_MAP_v10_0_700.so` 都在 → 排除 native 缺失；③ 本次改动**没碰**任何 Gradle / manifest 配置 → 排除代码回归；④ 坏包 assets 只有 **2 条**（还是本 App 自己的 `dexopt/baseline.prof*`），高德 170 条全没 → 真凶锁定。**逐条目对比坏包与好包**：`res/`（383 条）、`classes.dex`（5.5 MiB）、`lib/`（10 条）、manifest、AMap key **完全一致**，差异 **100% 集中在 assets**；体积 34.89 MiB vs 37.70 MiB，差的 2.81 MiB 恰是 assets 体积。**⚠ 机制订正（2026-11-11 复核）**：原结论「资源裁剪把 JAR 依赖的 assets 裁掉了」**已被证据排除** —— ① 资源裁剪（`optimize<Variant>Resources`，产物目录 `optimized_processed_res`）在结构上**只处理 `res/`**，`assets/` 由 `mergeReleaseAssets` → `packageRelease` 独立进包，裁剪**删不掉 assets 条目**；② `isShrinkResources=true` **自 M0 脚手架（3cc5852）起就一直开着**，v0.6.0 / v0.6.1 的 release 包地图都正常 → **不是本轮引入的确定性回归**，而是**间歇性**失败（干净重建与增量重建都产出完整 172 条，未能完整复现）；真正的失效环节在 **assets 合并/打包链路**（坏包里高德那 170 条是「根本没进合并产物」，不是「被裁成一半」）。最可能的两类触发（均未证实）：同一 build 目录下**并发/交叠的 Gradle 进程**污染 `mergeReleaseAssets` 增量状态（排查期间已两次撞到 `classes.dex 正被另一进程使用` 的文件锁）、AGP assets 合并在特定增量/快照状态下的缺陷。**教训比结论更重要**：① **同一个配置两次构建产出可以不同**，排查打包问题**必须 `clean` 后单进程重建**（本次被此坑绊了两次）；② **体积差是打包问题的第一信号**（D-46 已登记 `assets/` 2.89 MB 基线，两数一比立刻指向 assets）；③ **「所有页面都坏」通常是全局资源缺失**，不是某页代码 bug；④ **逐条目对比两个 APK 比读代码更快定位**；⑤ **查清「机制」比「改个开关」重要** —— 若不复核就写成「已定位根因」，后来人会被引到错误方向；⑥ **根因定不下来时，正确做法是加门禁而不是赌配置**（见 D-50）；⑦ 并发构建下 R8 报 `FileSystemException` 是**文件锁**而非代码缺陷，先 `--stop` 掉 daemon 再重跑。**下轮若要收敛根因**：单进程 clean 环境 + AGP 8.7.3 复现「JAR 依赖的 assets 没进合并产物」最小用例，优先排查并发构建 | 实现补充（2026-11-11，release 地图白屏事故；2026-11-11 复核订正机制并补 D-50 门禁） |
| D-50 | **新增 release 出包门禁 `:app:verifyReleaseAssets`**（`app/build.gradle.kts`）：`assembleRelease` 的 `finalizedBy` → 出包后**自动**校验 APK 内高德 assets 齐全，**缺一条即构建失败**。校验①`assets/` 条目总数 **≥ 170**；校验②高德**锚点条目**必须在场（`assets/ae/res.zip`、`assets/amap_sdk_shaders/texture.glsl`、`assets/arrow/arrow_line_inner.png`、`assets/map_assets/bktile.data`、`assets/map_assets/3d_sky_day.data`，且 `assets/map_assets/VM3DRes/`、`assets/map_custom/particle/`、`assets/icons_assets/` 各至少 1 条）。失败时打印缺哪些条目 + 「装到手机上所有页面的地图会白屏，禁止出包」+ 排查指引。手动用法 `./gradlew :app:verifyReleaseAssets`（校验 `outputs/apk/release/` 下所有 APK）、`-PverifyApk=<路径>` 校验指定 APK | 2026-11-11 release 地图白屏事故的**直接产出**。定位到「坏包缺全部高德 assets、差异 100% 集中在此」后，根因却**始终未能完整复现**（间歇性失败，干净重建与增量重建都正常）—— 于是决定**不再赌某个配置**，改为把「坏包不许出」变成**构建期可执行的门禁**：这样无论根因是并发构建、增量状态污染还是 AGP 自身缺陷，**「地图白屏包」都流不出去**。**双向验证已做**：✅ 好包通过（`assets 172 条（≥ 170），高德锚点齐全`）；✅ **事故那个坏包被拦下**（报「缺少必需条目 assets/ae/res.zip, … / assets 仅 2 条（应 ≥ 170 条）」）。CI 走同一条 `assembleRelease`，**无需额外配置**即自动生效 | 实现补充（2026-11-11，release 地图白屏事故的止血手段） |
| D-51 | **TTS 引擎的包可见性声明 + 引擎可诊断 / 可改选**：① manifest 补 `<queries>` 的 `android.intent.action.TTS_SERVICE`（**不补则引擎服务绑定被静默拦截**，`onInit` 直接回调 ERROR → 「本机没有可用的语音引擎」，而设备引擎其实完好）；② 新增 `TtsSpeaker.discoverEngines(context)`：用 `PackageManager.queryIntentServices(TTS_SERVICE)` 枚举本机已装引擎（**不依赖引擎实例**，初始化失败时也能列出来 —— 框架的 `getEngines()` 是实例方法、返回初始化时缓存的列表，失败时是空的）；③ `TtsSpeaker(context, engineName)` 增可选引擎参数（null = 系统默认引擎），失败时允许用户**改选**本机其它引擎；④ 试听面板在引擎不可用时：列出已装引擎 + 允许改选 + **跳转系统「文字转语音输出」设置** | 2026-11-11 真机反馈：用户确认 v0.6.2 重建包的各项修复都正确了，但在语音播报测试时面板提示「**本机没有可用的语音引擎**」，**不知如何解决**。**根因**：App **没在 manifest 声明 `<queries>`** —— Android 11+（API 30）起包可见性过滤生效，语音引擎是别的 App 提供的服务，不声明则**既查不到也绑不上**，绑定被**静默拦截**（无异常无日志），`TextToSpeech` 的 `onInit` 直接回调 ERROR。**为什么以前没暴露**：盲步语音播报（F-BLIND-08）走同一条链路但按 F-ALERT-43 **静默降级**，从不告诉用户「引擎一次都没绑上」—— 是试听面板把静默失败变成可见失败，才暴露出这个一直存在的实现缺陷。**为什么不能只靠 `getEngines()`**：它是**实例方法**、返回初始化时缓存的列表，引擎初始化失败时恰好是**空的**，在最需要诊断时给不出任何信息 → 改走 `PackageManager`。**边界**：④ 的引擎改选**不代劳**换掉用户的系统默认引擎、**不落盘**引擎选择（与 D-47 原「不做换引擎」的边界区别：D-47 拒的是「替用户改系统设置」，本条做的是「默认引擎坏了时让用户临时换一个试试」）；`Settings.ACTION_TTS_SETTINGS` **非公开 API**（android.jar 查不到），故用字面量 action 逐个尝试并 catch `ActivityNotFoundException`，不让「打开设置」按钮点了没反应 | 实现补充（2026-11-11，语音试听真机反馈：引擎不可用） |
| D-52 | **试听面板的三条订正**：① **音色标识改用复合 id**（`TtsVoiceInfo.id` = 音色名 + 语言，`TtsSpeaker.voiceId(name, locale)`）—— 引擎的音色**名会重复**（真机：三个音色 name 都是 `zh`，locale 分别为 zh-Hans / zh / zh-Hant），拿名字当唯一键会导致**多个音色同时选中**、且 `speak()` 命中的是第一个；② **风格预设幅度加大到可辨**（沉稳 0.78/0.80、轻快 1.25/1.22，原 0.88/0.92 与 1.15/1.08 相对基准仅 ±8~15%，短句上人耳分辨不出），并在面板上**显示实际参数值** + **始终显示当前引擎名** + 提示「部分引擎会忽略音调/语速」；③ **新增 `TtsPlaybackState`（IDLE/PLAYING）** 表达**播放生命周期** —— `TtsSpeakOutcome.SPOKEN` 只表示「已交给引擎」，拿它当「正在播放」的依据会让提示永远挂着；`speak()` 成功入队置 PLAYING，引擎 `onDone`/`onError`/`onStop` 置回 IDLE（**必须按 utteranceId 判定**，否则 QUEUE_FLUSH 顶掉上一条时的 `onStop` 会把新播报误置为 IDLE），另加 30 秒看门狗兜底 | 2026-11-11 真机反馈：用户确认 D-51 的包可见性修复生效（「引擎识别了，可以播放语音」），同时提出三个问题 —— ① **选哪个风格听起来都一样**；② **音色 4 个选项里后面三个同时选中**（用户明确指出「这是单选框」），并问「4 个对吗」；③ **播完后「正在播放…」不消失**。**① 的根因**：引擎把「名称」与「语言」当两个独立维度而**名称会重复**，用 name 当唯一键 → 多个同时命中。**② 的根因**：原幅度相对基准只有 ±8~15%，在「一句短文案」上人耳基本分辨不出 —— 试听对比等于没做；**且**音调/语速是引擎级参数，平台不保证所有引擎实现（ROM 自带简易引擎可能直接忽略），故面板必须显示实际参数与当前引擎名，让用户能分辨「引擎不支持」与「App 没调」。**③ 的根因**：`TtsSpeakOutcome.SPOKEN` 的语义是「已交给引擎」而非「正在播放」，拿它当依据提示就永远挂着。**顺带回答**：音色只有 4 个是**对的** —— 音色集合完全由本机已装的引擎与语言包决定（该引擎按语言变体划分，给出 en + zh-Hans/zh/zh-Hant 四条），App 无从增加，面板已加说明。**教训**：**「功能实现了」不等于「达到目的了」** —— 试听对比这个需求的目的不是「有三种风格可选」，而是「**听得出差别**」；参数幅度、标识唯一性、提示生命周期这三类问题，只有真机听一遍 / 看一眼才会暴露。**幅度这类可量化的东西要写进单测锁住**，不能靠人记。 | 实现补充（2026-11-11，语音试听真机反馈：音色多选 / 风格无差别 / 播放提示不消失） |
| D-49 | **`TtsSpeaker` 中被 `onInit` 触达的状态字段（`_engineState` / `ready` / `languageSet` / `styleApplied` / `voiceApplied`）一律声明在引擎实例 `tts` 之前**，`tts` 是**最后一个**被初始化的字段（Kotlin 按声明顺序初始化字段） | 2026-11-11 真机反馈：点「测试语音播报」面板一打开就崩，NPE 栈为 `TextToSpeech.<init>` → `dispatchOnInit` → `onInit` → `u4.X.i(Object)` 接收者为 `null`。根因是 **`TextToSpeech` 构造函数可能同步回调 `onInit`**（本进程内 TTS 服务已绑定时 AOSP 走 legacy init 路径直接在 `<init>` 里 `dispatchOnInit`），此刻 `tts` 属性尚未赋值、`onInit` 触达的字段全部未初始化 → `_engineState.value = ...` 落在 `null` 接收者上抛 NPE。**旧实现为何从未暴露**：它只写原始类型 `ready`，未初始化时只是 `false`（合法值）不会抛 NPE —— 隐患一直潜伏，直到 D-47 引入**非空引用的 `MutableStateFlow`** 才引爆。**附带修掉一个隐蔽缺陷**：`ready` 若声明在 `tts` 之后，`onInit` 同步写入的 `true` 会被随后执行的字段初始化 `= false` **覆盖** → 引擎明明就绪却判为未就绪。**通用教训**：凡是「构造函数可能同步回调监听器」的 Android 类，监听器访问的每个字段都必须声明在该实例字段之前；`@Volatile` / `lateinit` / `by lazy` 都**不能**替代这个约束（`lateinit` 反而把 NPE 推迟到更难查的地方） | 实现补充（2026-11-11，TTS 试听面板真机崩溃） |
| D-53 | **盲步导航改为「沿规划路径行进」，并把「已走距离 / 轨迹 / 相机跟随」从定位精度分级门禁上摘下来**：① **根因** —— `TrackSampler` 把 `accuracyM > 50f` 判为 `quality = 1`，而盲步的**距离累加、轨迹绘制、相机跟随、到达播报**统统挂在 `sample.quality == 0` 上 → 一次户外行走可以**整段被判为「精度差」**，于是「已走 0 m」「不画轨迹」「地图不跟随」「到达不播报」四个现象**同根同源**（不是四个独立 bug）；② **已走距离**改为**沿路径累计前进量**（与精度分级**无关**），无规划路径时回退按点累加；落库距离取 `max(distanceM, blindWalkedM)`，**保证行走页与历史列表口径一致**；③ **到达 / 揭晓仍以直线距离判定**（PRD `F-BLIND-10` 不变），**语音「还剩 xx 米」改用沿路径剩余**；④ **箭头沿路径**：指向折线上 **25 m 前方引导点**（不是目标点），**转弯提示由折线几何推导**（窗口 ±20 m，角度阈值 25° / 50° / 125° / 160°，在 40 个顶点内取首个非 STRAIGHT 顶点）；**偏离路径**（横向偏移 > 35 m）给出偏离提示；⑤ **轨迹绘制与相机跟随不再被精度门禁挡**（只丢 `quality = 2`，即完全不可信）；⑥ **模块边界** —— 纯几何（投影 / 前方点 / 转弯判定）下沉到 **`:core:location`**（`core:data` **不得依赖 `core:map`**，§2.1 依赖方向），`core:location` 用 `api(project(":core:model"))` 暴露 `LatLngValue`；`BlindContext.pathPoints` 有默认值 → 旧 `blindContextJson` 仍可解码；⑦ **「不剧透」底线不变**：**不画规划路径、不画目标点**，底图默认仍关闭（`blind_show_map=false`）→ 轨迹**只在用户显式开启底图后可见** | 2026-11-14 真机反馈三个现象：① **箭头直指目标点**（不跟高德规划路径走）；② **已走轨迹不画**；③ **「已走」永远是 0**、保存后历史里的距离也是 0。**为什么是同一个根因**：② 与 ③ 的共同前置是「盲步行走分支只在 `quality == 0` 时累积距离 / 画轨迹 / 跟随相机」，而 `TrackSampler` 的 `quality = 1` 门槛是 `accuracyM > 50f` —— **户外开阔地也可能长期超过 50 m 精度**，于是整段被跳过，看起来「什么都没发生」。**① 为什么原来就该沿路径**：`F-BLIND-06` 只要求「指向目标的相对方向箭头」，实现照做即得「直指目标」—— 但目标点隔着一片街区，**箭头指终点等于把人往墙里引**；高德步行路径规划本来就有折线，**沿折线引导 + 转弯提示才是可执行的指令**。**④ 为什么自己算转弯而不是接导航 SDK**：现用的高德 `PlannedPath` **不含分段步骤**（无 steps），接导航 SDK 意味着引入一个新的 SDK 依赖与授权面（远超本次修复范围），故**由折线几何推导**（阈值 25 / 50 / 125 / 160° 依次对应轻微 / 常规 / 急转 / 掉头）。**取舍与诚实说明**：① 沿线引导的**收益**是「知道该往哪拐」，**代价**是引入了路径跟随状态机与一批阈值参数（**尚未在真机上人工比对过转弯与偏离提示的观感**）；② 「已走距离」改为沿路径累计后，**它不再是「走过的总路程」而是「沿路径前进量」**，偏离路径时两者会分叉 —— 故落库取 `max(distanceM, blindWalkedM)` 并在文档中写明**两个口径的差异**；③ **盲步的 `blindWalkedM` 有意不持久化**（崩溃恢复后从 0 重算），因为它可由 `distanceM` 与路径重新推导，持久化会引入第二个可能不一致的数据源。**教训**：**「按质量分级丢弃数据」是一条会静默吞掉整段记录的决策** —— 分级本身合理（差精度不该参与统计），但**把它同时当作「是否展示 / 是否累计 / 是否跟随」的总开关**，就会让「精度稍差」升级成「功能看起来完全没工作」。**展示类与统计类应分别定级** | 实现补充（2026-11-14，盲步导航三项真机反馈：箭头不沿路径 / 不画轨迹 / 已走恒为 0） |
| D-54 | **盲步底图接入「实时定位」与「完整已走轨迹」**：① **定位源下沉** —— `ProviderLocationSource` 由 `:app` 的 private 类下沉到 `:core:map`（`feature/*` 原本用不到），**且不管理 provider 生命周期**（`activate` 不 start / `deactivate` 不 stop），启停归持有者；② **`RecordingSession` 暴露 `locationProvider` 与 `locationFixes`**（1 Hz 原始定位流，与经 `TrackSampler` 过滤的 `samples` 语义不同）；③ **盲步页接高德「我的位置」图层**（蓝点 + 精度圈 + 方向旋转，样式与首页完全同款），页面销毁时只关图层、**不碰 provider**；④ **相机跟随改吃 `locationFixes`**（第一次 `newLatLngZoom(17)` 定比例尺，之后只 `newLatLng`，不每秒把用户的缩放按回去；用户手动拖过地图后**暂停跟随 8 秒**，之后自动恢复）；⑤ **轨迹改用 ViewModel 的分段累积**（`walkedPathSegments`，按 `segmentIndex` 分段、跨段不连线），**包含开底图之前走过的路段** | 2026-11-14 真机反馈：「**打开地图时，没有进行实时定位，显示当前位置的圆点点，后续如何刻画路径？**」。**三条根因（都不在定位链路本身）**：① 盲步页的 `MapView` **从未接入定位图层**（高德蓝点全仓只有首页用过）→ 地图上唯一会动的只有轨迹折线；② 轨迹是**现收现画**的 —— 数据源 `session.samples` 是 `replay = 0` 的 SharedFlow → **开图之前走过的路全部丢失**，开图那一刻只剩一个点；③ `TrackSampler` 有「**位移 < 3 m 不入库**」过滤 → 站着不动时根本不产生新采样点 → 既不画线也不挪图。**为什么不能拿采样点当「实时定位」**：采样点是**为统计服务的离散点**（过滤掉抖动），定位流才是**连续的实时位置**；用前者驱动「实时」类 UI，会被过滤器静默掐断，且**过滤规则一改，UI 就跟着失灵**。**为什么定位源不能管 provider 的启停**：`LocationProvider` 是全局单例，盲步行走时 `RecordingSession` 正在用它采样记录；若地图图层 `deactivate` 时 `provider.stop()`，会**把正在进行的采样、落库与语音播报一起冻住**（这正是 D-53 那类「静默失效」的翻版）—— **视图的可见性不应决定数据的采样状态**。**已知边界（如实说明）**：① 「进程被杀后重建 Activity」时地图路径会从头开始（轨迹点其实已落库，但本轮未给 ViewModel 注入 `TripRepository` 回读）；② 「已走距离」在偏离路径时与「走过的总路程」会分叉（落库取 `max`，见 D-53）。**教训**：**「采样点」与「实时定位」是两套语义** —— 前者服务统计（要过滤），后者服务显示（要连续）；两者混用时，**过滤规则会静默地变成 UI 的开关** | 实现补充（2026-11-14，盲步底图真机反馈：无实时定位 / 只剩一个点） |
| D-55 | **盲步底图接上高德原生「我的位置」图层（与首页完全同款）+ 新增「手动定位」按钮**：① **原生图层**：`map.setLocationSource(ProviderLocationSource(session.locationProvider, scope))` + `myLocationStyle`（`LOCATION_TYPE_LOCATION_ROTATE_NO_CENTER` + 精度圈 `argb(18,47,128,237)` / 描边 `argb(70,47,128,237)` / `strokeWidth(2f)`），**逐项与首页 `MainActivity` 一致**；② **开启时机（本次的关键）**：`isMyLocationEnabled = true` 放在 **`LaunchedEffect(mapView)`**（视图 attach 之后）执行，**不再写在 `MapView.apply{}` 里**；③ **失败不再静默**：三处（图层开 / 图层关 / 定位源释放）都用 `Timber.w` 留日志，下次复测可直接从日志判定「图层没开」还是「开了没回调」；④ **销毁**：只关图层 + `deactivate()` 定位源，**绝不碰 provider 的 start/stop**（provider 归 `RecordingSession` 持有）；⑤ **新增右下角「手动定位」浮动按钮**（48 dp）：点击回到当前已知位置（17 级，与跟随同比例尺）并**恢复自动跟随**；尚无定位点时 Toast 复用 `home_locate_failed`（不新增文案）；按钮两态 —— 跟随中=白底蓝图标、视角被拖走过=实心蓝底白图标；⑥ **已走轨迹折线 `zIndex` 由 10 降到 1**（防御性：高德定位图层的绘制层级**不由 App 控制**，实现在 native `.so` 里，静态无法验证；本页除轨迹外无其它业务覆盖物，压低无副作用） | 2026-11-14 真机反馈（v0.6.3 重建包）：「在这个地图页面中，**没有看到手动定位按钮，和当前位置的小蓝点**」。**根因（已收敛）**：**图层压根没开起来**，而不是「开了被盖住」—— 首页能出蓝点，差别只在**开启时机**（首页在**组合完成后**才开，盲步页当时写在 `MapView.apply{}` 里、视图尚未 attach 到窗口），且异常被 `runCatching` **静默吞掉**，失败无迹可寻；用户报的现象是「**没有**蓝点」而不是「蓝点被红线挡住」，两者对不上。**走过的弯路（如实记录）**：中间一版曾把位置标记**改为自己绘制**（Marker + Circle，理由是「SDK 蓝点会被轨迹折线盖住」）—— 该理由**查不实**（AMap jar 共 906 个类，**没有定位图层的实现类**，其在 native `.so` 里，静态无法验证层级），且与现象不符；用户质疑后已**改回首页方式**。**教训**：**改写一个「仓库里已经跑通」的参考实现之前，先把差异点找齐** —— 首页与盲步页的差别只有时机与异常处理两处，其余（定位源、样式、provider 供数）本来就相同；**拿一条查不实的推测去推翻现成能用的实现，是典型的「用推测代替证据」**。另一条：**没有设备日志时，「绕开问题」（自绘）看似省事，实则把一个「同类实现不一致」的问题变成了「两套画法」** —— 更好的做法是**先对齐同类实现**，把差异收敛到一处。**为什么加手动定位按钮**：自动跟随会在用户拖动地图后暂停 8 秒，此时视角不在人身上，需要一个**明确的下一步动作**；按钮同时兼作**跟随状态指示器** | 实现补充（2026-11-14，盲步底图真机反馈：没有小蓝点 / 没有定位按钮；2026-11-14 改回首页原生方式并订正上一版的错误理由） |
| D-56 | **F-BLIND-05 导航口径订正（行走页主指标）**：行走页主指标由「直线剩余距离」改为「**沿规划路径的剩余距离（导航口径）**」，与沿路径箭头 / 转弯提示同源；**直线剩余距离降为副行展示**，并继续承担到达判定（`F-BLIND-10` 不变）；删去旧版把沿路径剩余距离限定为「仅用于播报与引导」的表述。无规划路径降级场景才回退以直线剩余为主指标 | v0.6.3 真机反馈：主指标用直线距离，与「沿路径引导」的箭头 / 转弯口径不一致，用户看到的两个数互相打架；而直线距离是到达判定的唯一依据，不能废 | 归口 `F-BLIND-05` / `F-BLIND-08` / §6.9.4 / §8.1 P-19；**已影响 PRD**：v1.28 订正（不新增编号，需求总数不变） |
| D-57 | **盲步语音播报基准与最小间隔**：播报节点 200 m / 50 m 一律按**沿规划路径的剩余距离**触发（无规划路径时用直线剩余）；语音开关以 `RecordingSession` 内的会话基准为准，不在 UI 另立一份；两次方向播报之间加**最小间隔**（15 s）并沿用 30 s 节流 / 45° 阈值；崩溃恢复按 `blindSpokenMarksJson` 去重 | 语音开关基准修正是本轮明确项；没有最小间隔时，阈值附近来回抖动会连续播报，恢复后也会重复 —— 与 D-35「不出现两份播报基准」同一类问题 | 归口 `F-BLIND-08/09/20`、`BlindVoiceEngine`、§4.14 / §6.9.4；不影响 PRD 需求正文（实现参数） |
| D-58 | **崩溃恢复揭晓态与仲裁**：`recording_state` 快照补「揭晓态」标记，恢复时按「已到达未揭晓 / 已揭晓未保存 / 已保存」**三态仲裁**，决定是补弹揭晓面板、直接回历史还是继续行走；目标上下文与已走轨迹从快照 / 落库点回读，不重新生成目标 | 崩溃恢复揭晓态是本轮代码项；单一布尔标志无法区分「到达了但没揭晓」与「揭晓了但没保存」，会把用户卡在半截状态或重复揭晓 | 归口 `F-BLIND-20`、PRD 6.9.4、`core:data`；不影响 PRD 需求正文（沿用既有 JSON 快照字段，不新增 Room 迁移） |
| D-59 | **core 层设备状态源**：定位信号 / 网络 / 电量 / 前台服务状态由 `core:data` 统一暴露为**只读状态流**，记录页只消费展示，不反向触发采集的启停或降级 | `F-REC-76` 要求「状态对用户可见且不影响采集」；若展示层与采集层共用一个开关，会重演 D-53「按分级静默吞掉整段记录」—— 可见性不应决定采样状态（同 D-54 教训） | 归口 `F-REC-76`（PRD v1.28 新增）、`feature:recording` / `core:data`；**影响 PRD**：v1.28 已落地为需求 |
| D-60 | **单条路径规划与超时降级**：盲步目标可达性校验与计划候选生成一律**串行、每次只取 1 条路径**，设请求超时（8 s）与重试上限（10 次）；超时 / 无网络 / 配额耗尽降级到 POI 候选并给出可读原因 | 不依赖「单次返回多条候选」这一未验证假设（PRD v1.10 / 6.2.2 已作废该断言）；无超时兜底时弱网会空转，`F-BLIND-03/04` 的「不空转、不崩溃」无法验收 | 归口 `F-BLIND-03/04`、`F-PLAN-10/20`、`core:map`；不影响 PRD 需求正文（实现参数） |
| D-61 | **本地 DEM 插值**：计划线路的累计爬升 / 最高海拔由本地 DEM 栅格**双线性插值重采样**后按折线累加，界面标注「估算」，不写入 `altitudeSource`；远程高程不可用时也能离线出值 | `F-PLAN-46` 要求估算可追溯、且与记录页实测爬升区分；D-12 已证实 DEM 在陡峭山峰系统性低估（偏差非随机误差），插值口径必须统一，否则候选之间排序会漂 | 归口 `F-PLAN-46`、PRD 6.1 / 6.2.3、`core:elevation`（D-18 的 `DemTileSource` 占位实现在此接上）；不影响 PRD 需求正文 |
| D-62 | **GPX 导出接线**：详情页「分享 / GPX 导出」与「批量导出所选」接同一 `GpxExporter`，恒用 **WGS-84**（GCJ-02 先转换）、每个 segment 一个 `trkseg`、marker 写 `wpt/type` 枚举原文，导出后提示不含哪些数据 | GPX 接线是本轮代码项；沿用 GCJ-02 会静默偏移几百米（PRD C7 已裁定），且详情页 / 批量两处各写一份导出会出现第二份口径 | 归口 `F-IO-14/15/16`、`F-HIS`、`feature:io` / PRD 7.2.1；不影响 PRD 需求正文 |
| D-63 | **媒体进 ZIP**：全量备份 ZIP 以**流式写入**可选媒体目录，`manifest.json` 登记媒体引用与校验信息，导入按 manifest 还原；不在内存里拼整包 | 导出 / 导入必须对称（PRD 6.8 核心原则），媒体不进包则备份不完整；流式写入是 D-40「扫描内存有界」在导出侧的同一条纪律 | 归口 `F-IO`（ZIP 备份）、PRD 7.4 / 7.5、`feature:io`；不影响 PRD 需求正文 |
| D-64 | **从其他 App 分享导入**：注册 `ACTION_SEND` / `ACTION_SEND_MULTIPLE` 入口，接收 `content://` Uri 后按 JSON / ZIP / GPX 分派到既有 `ImportEngine`，复用冲突策略与安全防护 | 分享导入是本轮代码项；复用既有导入链路可避免第二套解析与「导出能还原、分享进来还原不了」的不对称 | 归口 `F-IO`、PRD 6.8、`:app` / `feature:io`；不影响 PRD 需求正文 |
| D-65 | **本地诊断日志**：崩溃与运行日志（`Timber` + 未捕获异常钩子）落**本机文件**，设置页提供导出入口；**不上传任何服务器**、不含轨迹坐标，无日志时给空态提示，导出只对用户主动点击生效 | `F-SET-08` 要求可导出且不上传；D-55 的教训是「无设备日志时两条假设都无法确证」，本地日志是后续真机排障的前提，但必须守住「数据私有」底线 | 归口 `F-SET-08`（PRD v1.28 新增）、`feature:settings`；**影响 PRD**：v1.28 已落地为需求 |
| D-66 | **导航状态机与首页模块拆分**：首页 / 计划 / 记录 / 盲步的跨页跳转收敛为**单一导航状态机**，首页大文件按职责拆成子模块，回调不再散落在各 Screen | 工程侧明确项；回调散落会产生「同一次点击两个入口都触发」与状态漂移（与 D-45 的「内部 flow 更新了但 state 没重建」同类） | 归口 `:app`、§2.1 / §5.2；不影响 PRD 需求正文（架构） |
| D-67 | **覆盖率门禁与插桩 / UI 测试**：接入覆盖率阈值门禁（低于阈值构建失败），新增 instrumentation / Compose UI 测试源集覆盖前台服务、定位图层、传感器降级链 | 工程侧明确项；纯 JVM 单测覆盖不到「需要 Context / 传感器 / 地图 / 前台服务」的链路，D-38、D-54 都留过「真机复测待做」的尾巴 | 归口 §7 / §8、CI；不影响 PRD 需求正文（测试） |
| D-68 | **16KB ELF 页对齐门禁**：release 出包校验 native `.so` 的 ELF `LOAD` 段按 **16 KB** 对齐（Android 15+ / targetSdk 35 要求），未对齐即构建失败 | 16KB ELF 门禁是本轮工程侧明确项；与 D-50 `verifyReleaseAssets` 同款「确定性拦截」思路 —— 不赌配置，把不合格包挡在出包前 | 归口 §7、`app/build.gradle.kts`；不影响 PRD 需求正文（构建门禁） |
| D-69 | **计划侧三色候选 /「按此计划去走」/ 计划复制 / 首页叠加计划线与偏航提示**：候选卡按「推荐 / 最短 / 平缓」三色对比并展示爬升与难度（估算标注）；列表与详情提供「按此计划去走」直达并开始记录（`F-PLAN-47`，复用 `F-PLAN-44` 关联链路）；计划支持复制（副本名带后缀）；首页地图叠加已选计划折线并在偏离时高亮 | 本轮计划侧代码项集中在一处登记；直达入口已由 PRD v1.28 升为 P0 需求，三色候选 / 难度展示承接 `F-PLAN-46` 的估算口径，偏航高亮承接 `F-PLAN-45` | 归口 `F-PLAN-47`（PRD v1.28 新增）/ `F-PLAN-44/45/46`、`feature:plan` / `:app`；**影响 PRD**：v1.28 已落地为需求 |
| D-70 | **设置页分块卡片与首帧钉顶**（`F-SET-09`，2026-11-15 界面整理）：① 所有分组统一走 `SettingsGroupCard`（组标题 + `Surface(shape=12dp, border=BorderStroke(1dp, outlineVariant))`），颜色改用 `MaterialTheme.colorScheme`（此前写死 `GhColors.Surface/TextPrimary`，深色主题下是白卡 + 深色字的错配）；② `SettingGroupUi` 新增**稳定 key**（`general/alert/record/unit/map/data/blind`），既做 `LazyColumn` 的 item key，也让 UI 能识别「数据」组并在块尾追加壳层注入的导出 / 备份 / 导入行 —— 此前靠 `titleRes` 比较，且「数据」标题在同一页出现两次；③ 诊断组与「其他」组改走同一卡片组件（此前诊断 / 换机备份提示是**无标题的孤儿卡片**），换机备份提示并入「数据」块尾部；④ `LazyColumn` 显式 `rememberLazyListState()` + `weight(1f)`，并在**组合首帧**与**分组数据首次就绪**各 `scrollToItem(0)` 一次 —— 修复「打开设置页自动滑到底端」：`LazyListState` 带 Saver，复用组合槽位会带回上一份滚动位置；`groups` 首帧为空随后整批到达时列表锚点也会漂移。只钉这两个时机，不干扰用户后续滚动 | `F-SET-09`；根因无法在无设备日志下静态确证，故按「**两个可能时机各钉一次**」做确定性修复，而非猜单一成因 |
| D-71 | **把「设置项存在但功能不存在」的 8 处缺口一次补完**（PRD v1.30）：① **打点震动**（`F-REC-35`）—— `core:common/haptics/GhHaptics`（登顶两下 + 90ms 提示音 / 其余一下，进程内 `ToneGenerator` 复用），会话层在 `addMarker`/`addAlertMarker` **统一消费** `alert_vibrate`（少一处漏判就少一个「关了还在震」），清单加回 `VIBRATE`；② **无气压计首次说明**（`F-REC-62`）—— 记录页首帧判定 `hasBarometerSensor()` + `barometerHintShownOnce()`，确认后落 DataStore；③ **手动海拔校准**（`F-REC-64`）—— 记录页输入已知海拔 → `AltitudeFuser.calibrateTo()`，**不追溯改已累计爬升**（否则同一条轨迹的爬升会随时间反复变），校准值落库仅供备份保真、**不跨会话自动套用**（气压偏移每天不同）；④ **计步估算提示**（`F-REC-71`）—— `stepWire == ACCEL_ALGORITHM` 时显示提示条，确认后落 `stepAlgorithmWarnAccepted`；⑤ **地图三项接线**（`map_type` / `map_track_width` / `map_show_media_cluster`）—— 新增 `core:common/map/MapDisplayProvider`（`StateFlow<MapStyle>`，同 `DisplayUnitProvider` 模式），`MainActivity` 一条 settings 流同步；线宽 thin/medium/thick → **6/8/10 dp**（默认 8 dp 对齐 `F-REC-03`，零视觉回归）；关闭聚合时每张照片单独成泡（仍受 `MAX_MARKERS` 上限保护）；⑥ **后台记录语义**（`F-REC-77`）—— 关闭时 Activity `ON_STOP` 即 `pause()`，回前台不自动恢复；⑦ **自动暂停**（`F-REC-10`）—— 纯判定 `RecordingRules.shouldAutoPause/shouldAutoResume`（60s 窗口必须攒满、累计位移**逐段累加**、只看自动暂停的恢复），会话内 2 分钟环形窗口；**自动暂停与手动暂停走不同入口**（`enterAutoPause` vs `pause`）：手动暂停 `locationProvider.stop()` 彻底停采，自动暂停只把间隔降到 5 s —— 停了定位就永远不知道用户何时开始走，初版正是这样把「自动恢复」写成了死代码；`onSample` 顶部对 `autoPaused` 单独早退，探测点不参与距离/轨迹/海拔/提醒；⑧ **记录页计划进度**（`F-PLAN-45`/`F-PLAN-48`）—— 复用 `RouteFollower` 投影，显示「沿计划剩余」，横向偏离 > 200 m 用 `error` 色高亮。<br>**同批**：深色主题全链路适配 —— 14 个 feature 文件 265 处 `GhColors` 浅色常量改 `MaterialTheme.colorScheme`（地图折线等非组合上下文保留原生色值）；设置页分块卡片见 D-70 | 8 处均为「`AppSettings` 字段有业务读者扫描」查出的**死开关/无入口**，不是新功能；判定逻辑抽成纯函数并补 JVM 用例（`AutoPauseRulesTest` / `MapStyleTest`） |
| D-72 | **深色主题角色色补齐**（承接 D-71 的批量替换）：① `GhTheme.DarkColors` 此前只显式声明 `primary` / `error` 与中性色，`secondary*` / `tertiary*` / `errorContainer` 全部退回 `darkColorScheme()` 默认值 —— 其中 `tertiary` 默认是**粉紫 `#EFB8C8`**，而代码里 `tertiary` 承载「成功 / OK / 跳过」语义（8 处：导入结果、设置诊断入口等），深色下会变粉色；现补 `secondary`(#9CA3AF) / `secondaryContainer`(#242932) / `tertiary`(#9BC97A) / `tertiaryContainer`(#33491B) / `errorContainer`(#4A2224) 及全部 `on*`，浅色配色**一行未改**；② 品牌角标 `GhColors.Tag*`（浅底 + 深字的成对常量）改走 M3 容器角色：蓝 → `primaryContainer/onPrimaryContainer`、红 → `errorContainer/onErrorContainer`、绿 → `tertiaryContainer/onTertiaryContainer`（**浅色下取值与原常量一致**，深色下自动反转）；橙色无对应 M3 角色，保留品牌原值（浅底深字两种主题都可读）；③ 三处**实际不可读**的写法单独修：历史列表多选勾选图标原用 `TagBlueFg`(#1B4F9C) 画在 `surfaceVariant`(#242932) 上（对比度 ≈1.3:1，等于看不见）→ 改 `primary`；首页推荐项选中底色浅蓝 `TagBlueBg` 而文字走默认 `onSurface`（深色近白，白字压浅蓝）→ 改 `primaryContainer`；计划向导「出向已过期」提示 `TagRedFg`(#B23A39) 深色下对比度 ≈2:1 → 改 `error` | D-71 的批量替换只覆盖 11 个中性色，`Tag*` 与角色容器色是同一问题的另一半；地图折线（`Track` / `PlanOutbound` / `PlanReturn`）属原生 MapView 覆盖物色值，**刻意不随主题变**，否则地图上认不出轨迹 | 归口 §8.4 视觉规范、`core:designsystem` / 5 个 feature 模块；不影响 PRD 需求正文（实现层配色） |
| D-73 | **「主题模式」用户开关（F-SET-10，2026-11-15 用户实测反馈）**：此前 `GhTheme(darkTheme = isSystemInDarkTheme())` 只认系统主题，**设置页没有任何深色 / 浅色入口**。新增 `AppSettings.themeMode`（system / light / dark，默认 system）+ `SettingsKeys.THEME_MODE`，`SettingsRepository` 增 `setThemeMode`；`SettingsViewModel` 的「通用」组增加 `theme_mode` 下拉（`SettingItemUi.Select`，选项 跟随系统 / 浅色 / 深色），`select()` 接 `repository.setThemeMode`；中英字符串各加 4 键（`set_theme` / `set_theme_system` / `set_theme_light` / `set_theme_dark`，checkStringKeys 580 → 584）。`MainActivity.setContent` 用 `settingsRepository.settings.collectAsStateWithLifecycle()` 读 `themeMode`，计算 `darkTheme`：`light→false` / `dark→true` / `system→isSystemInDarkTheme()`（`isSystemInDarkTheme` 在组合内、随系统切换重组），传给 `GhTheme(darkTheme=...)`；并用 `DisposableEffect(darkTheme)` + `WindowInsetsControllerCompat` 同步状态栏 / 导航栏图标对比度（`isAppearanceLight*Bars = darkTheme`，即深色底配浅图标）。<br>**踩坑**：`enableEdgeToEdge(statusBarStyle = SystemBarStyle.auto(Color.Transparent, ...))` 在 activity-ktx 1.9.3 只暴露 `Int` 重载、与 `Color` 重载签名歧义导致编译失败，改用 `WindowInsetsControllerCompat` 直接设 `isAppearanceLight*Bars` 规避，版本无关更稳 | F-SET-10 是 v0.7.0 定稿后用户指出的真缺口（「设置里没有深色/浅色配置」）；主题切换即时生效、无需重建 Activity |
| D-74 | **深色主题链路的最后两环补齐：地图底图切高德夜间样式 + 底色/弹层跟随主题**：① **地图底图**（PRD 2080 早就写明「地图底图在深色主题下切换为高德的夜间样式」，但全仓**没有**「主题 → 地图样式」的桥接）：新增 `core/map` 的 `AmapMapType.of(dark, satellite)` **纯函数**（浅/标准→`NORMAL`、浅/卫星→`SATELLITE`、深/标准→`NIGHT`、深/卫星→`NAVI_NIGHT`），配 5 条 JVM 单测（`AMap.MAP_TYPE_*` 经 `javap -v` 实测是**编译期常量**，Kotlin 会内联 → 单测不需要 Android 环境）；**九处 `MapView` 全部接入**（首页 / 记录页 / 照片地图 / 记录详情 / 计划选点 / 计划详情 / 计划向导 / 盲步行走页 / 盲步揭晓缩略图），主题一变即换样式，**不重建 Activity**；② **首页图层菜单「只写不生效」的既有 bug**：此前 `mapType` state 只被写、从未应用（`amapTypeOf` 还只认 normal/satellite）→ 拆成「设置项事实源 / 本页当前底图 / 本次查看的临时覆盖」三个状态，「夜间 / 导航」作**临时覆盖**（不落盘），「标准 / 卫星」回到**主题派生**；③ **底色补三层**：页面根容器（设置页补 `.background(MaterialTheme.colorScheme.background)`）、应用根（`MainActivity` 在 `GhTheme` 内、`Root` 外包一层主题底色 —— 这是「**手动强制深色**」真正生效的那一层）、Android 窗口底色（新增 `values/colors.xml` + `values-night/colors.xml` + `values-night/themes.xml`，深色平台主题 `android:Theme.Material.NoActionBar`）；④ **`LocalIsDarkTheme`**（`core/designsystem` 新增公开 CompositionLocal，默认 `false`）供非 UI 模块读深浅色；⑤ **`DarkColors` 显式补 `surfaceContainerHigh`(#282D34) / `surfaceContainerLow`(#191D22)**（此前走 M3 深色基线 `#2B2930`，偏紫，与本 App 蓝灰深色调不搭），设置页三个 Dialog 显式写 `containerColor`；⑥ **系统栏图标极性修正**：`isAppearanceLightStatusBars = !darkTheme`（原写法 `= darkTheme` 与该 API 语义**相反** —— 「true = 底色浅 → 用深色图标」，深色底下深色图标等于看不见）；⑦ 首页地图上的两个白色 chip 改跟随主题（深色下不再是两块亮白斑） | 2026-11-15 真机反馈：「主题设置为深色，**地图 并未改为深色**，**设置窗口的背景还是浅色**」。**根因两条，都是「链路断在最后一环」**：① **主题 → 地图样式**这一环**从来就没有实现** —— 九处 `MapView` 里只有首页与记录页设过 `mapType`，首页那个「夜间图层」还是**手动、临时、不落盘**的视图，与主题无关；② **设置页根容器没铺背景**（同模块「关于」页、「我的」页都铺了）→ 透出 **Android 窗口底色**，而窗口主题是 `android:Theme.Material.Light.NoActionBar` 且**全仓没有 `values-night` 变体** → 底色恒为浅色。**顺带修掉一个既有 bug**：首页图层菜单的 `mapType` state **只被写、从未被应用**（选了不生效）；**连带效果（需知悉）**：浅色主题 + 设置里选了「卫星」的用户，进首页现在**直接看到卫星底图**（此前要手动点一次菜单才切）—— 这是修 bug 的必然结果。**诚实说明（必须真机复测）**：**`MAP_TYPE_NIGHT` / `MAP_TYPE_NAVI_NIGHT` 对本项目这套高德 3D 地图是否真出夜间底图，静态无法确证** —— SDK 里有常量 ≠ 真机上是夜间样式（3D 引擎可能只做暗化甚至回落标准图）；其中 **`NAVI_NIGHT` 名字带 NAVI、本项目没有导航 SDK，风险最高**，若真机无效则退回 `MAP_TYPE_SATELLITE`（深色下保持卫星原图）。另：临时覆盖「夜间/导航」用 `remember`（非 `rememberSaveable`）—— 同一次进程内保留、进程重启即失效。**刻意不改**：橙色品牌角标 `GhColors.TagOrange*` 保持品牌值（D-72 已定：浅底深字两态都可读）；地图折线 / 计划线等**原生覆盖物色值不随主题变**（D-72）。**教训**：**「主题」不是一个开关，而是一条链路** —— 设置项 → 主题计算 → `MaterialTheme` → 组件取色 → **原生视图（MapView）**；前几环都通了、最后一环没人接，现象就是「切了但没变」；另一条：**Android 窗口底色是 Compose 之外的一层**，只在 Compose 里铺色盖不住「手动强制深色」的场景（窗口主题只跟随**系统**夜间） | 实现补充（2026-11-15，深色主题真机反馈：地图不变深色 / 设置窗口背景仍浅色） |

| D-75 | **新增「可穿戴健康设备接入层」模块 `:core:wearable`（厂商无关，2026-11-16）**：让用户接入**自己带的**健康硬件（戒指/手环/手表），把生理指标带进登山记录。分两层：**通用层**（`domain/` 能力模型与状态机、`driver/` 厂商驱动 SPI、`session/` 连接与时间同步、`di/` Hilt）+ **厂商驱动**（`driver/standard` 标准 BLE 服务、`driver/jring` 私有协议、`fileimport` 官方导出文件）。依赖方向 `feature → core:data / core:wearable`、`core:wearable → core:common`；**不得依赖 `core:location`**（带 `amap.combined` + `play.services.location`，D-15/D-17 重复类地雷）；编排边 `core:data → core:wearable`（DEV §2.1 / D-59：只有 `core:data` 的 Impl 做跨模块编排）。BLE 相关清单（`BLUETOOTH_SCAN`+`neverForLocation` / `BLUETOOTH_CONNECT` / legacy `BLUETOOTH`+`BLUETOOTH_ADMIN`(`maxSdkVersion=30`) / `<uses-feature android.hardware.bluetooth_le required="false"/>`）**统一放 `app` 清单**，`core:wearable` 不建自己的清单（保持 `core:data` 是唯一有模块清单的模块） | 依据是 2026-11-16 对 JRing `Smart_Ring_01_18` 的**完整协议逆向与实机验证（L3）**：20 字节私有帧 + 60+ 命令码 + 回包字段布局 + 厂商 CRC-32（**⚠️ 后经真实帧复核：设备信息尾部 4 字节并非该 CRC，见 D-84**）+ 96 位能力位图，全部还原并实机验证。**结论是要「支持这类硬件」，而不是「接这一枚戒指」** —— 各家协议差异极大（私有帧 / 标准 BLE 服务 / 文件导出），所以必须把厂商无关的领域层与厂商驱动分开，否则每加一个品牌就复制粘贴一遍 | 实现补充（2026-11-16，新增模块；PRD 未变，功能域待实现时新增 `F-WEAR-*`） |
| D-76 | **能力驱动而非功能驱动：能力集 = 设备自描述 ∩ 驱动声明，再由握手复核**：① `HealthCapability` **只表达健康数据**（v1 只 4 个：`HEART_RATE` / `SPO2` / `BATTERY` / `DEVICE_INFO` + `UNKNOWN`），**不表达手表功能** —— JRing 的 96 位位图里混着大量表盘/通知/门禁卡/隐藏开关类位，这些位**直接不映射**，避免把「不支持」显示成「坏了」；② 枚举即协议（`wire()` / `fromWire()` / `UNKNOWN` 兜底，DEV §3.3）；③ 能力来源可插拔（私有位图 / 标准 GATT 服务清单 / 文件字段）；④ **能力 ≠ 数据形态**：另用 `HealthCapabilitySpec(delivery, requiresMeasurementWindow)` 表达「实时流 / 一次性快照」与「是否需要先开测量」；⑤ `HealthSample.value` **可空** —— 设备「没上报」与「值是 0」必须可区分 | JRing 实测：`0x20` 回包是 96 位功能位图且每次恒定；心率必须先发 `0x14`（window 180 s）才有数据、且**没有就绪信号**，只能等首帧；某些字段设备**根本不上报**（SDK 里写死 0），不可与真实的 0 混淆 | 实现补充（2026-11-16） |
| D-77 | **连接后强制时间同步，且「时钟未同步」是独立状态**：① `DeviceConnectionState` 增设 **`SYNCING_CLOCK`**（已连上但时钟未校验/未同步）—— 与「没连上」是两种故障，前者会**静默产出错误数据**；② 固定流程：连接 → 服务/能力发现 → 读设备时间 → 偏差判定（`ClockSyncPolicy`，阈值 60 s / 可信上限 5 min）→ 必要时写同步 → **复读确认**（写入 ≠ 生效）；③ 设备**无时钟**（标准 BLE HRS 不带时间戳）⇒ 跳过同步，`measuredAtMs` 置空，只用 `receivedAtMs`；④ **重连后必须重新同步**（设备可能重启 ⇒ 时钟回默认值）；⑤ 采样时间一律用 `receivedAtMs` 做新鲜度判定（不受设备时钟偏差影响）；⑥ `HealthSample.measuredAtMs` **可空** | JRing 实测：设备时钟偏差 **≈16.8 天**，不自行同步则历史数据时间戳整体偏而**数值看着合理所以看不出来** —— 这是最隐蔽也最致命的一类错 | 实现补充（2026-11-16） |
| D-78 | **健康数据落到「运动记录」上（2026-11-16 所有者要求，推翻本条原「v1 不落库不导出」的判断）**：① 新增 `health_sample` 表（FK → `trip` CASCADE，`TripEntity` **不加列** ⇒ 详情页的汇总在**查询时聚合** ⇒ 迁移只 = `CREATE TABLE` + 两条索引）；② 落库由**「保存到运动记录」开关**控制（默认开），关闭时只在 App 运行期间展示；③ 采样**降采样到每 10 秒一条**（设备 1 Hz ⇒ 2 小时行程 720 行，而不是 7000 行）；④ 导出：`IoModels` 新增 `HealthJson` **独立段** + `TripJson.health` 可空字段，`BackupBuilder` 的 ZIP 自动带上，`TripJsonRoundTripTest` 同步更新；**GPX 不放**（无标准扩展位）；⑤ **不做「导入厂商导出文件」**（所有者 2026-11-16 裁定）⇒ 接入**只有直连一条路**；即便将来要支持导入，也**必须复用 `F-IO` 的安全模型**（PRD §6.8 把导入定义为「**唯一的不可信输入入口**」：ZIP Slip / Zip Bomb / 流式处理 / 事务 / 校验和 / schema 版本，F-IO-60…65、§7.5），**不得旁路新开不可信输入口**（D-37 的第二份口径）；⑥ ⚠️ **Room v6→v7 的迁移必须可验证** —— `schemas/7.json` 随迁移提交，且**在 CI 启用插桩 `MigrationTest`**（D-67 缺口）。**这才是「不可验证的迁移会发到用户手上」的正解**：不是不落库，而是把迁移**变成可验证的** | PRD §7.1（表）/ §7.3（导出）/ §7.5（兼容）/ §9.5（隐私）需同步；§13 索引重算 | 实现补充（2026-11-16；PRD 改版随实现批次） |
| D-79 | **设备步数不进 v1 能力枚举；终局是「并入既有计步链的最高层」，一次 PRD 批次落地**：① v1 的 `HealthCapability` **不含** `STEPS` / `DISTANCE` / `CALORIES` —— 这三项已有权威来源（`TripStats` / `TripEntity`），引入第二个来源就是 **D-37「一个指标、一个公式、一个口径」**被打破；② 且 PRD `F-REC-70`（P0）把计步链钉成四级、`F-REC-75`（P0）写着「不引入第三方数据源」，接入设备步数需**一次 PRD 改版**；③ 终局：戒指步数成为**现有计步链的最高层**（`stepSource` 增加 wire 值 `RING`，列形状不变），并遵守两条硬规则 —— **来源在会话开始时冻结**（记录中设备断开不得中途换源，否则步数跳变，行为对齐 `F-REC-72`）、导出与 `BackupBuilder` README 一并更新 | 步数是既有计步链的产物，不是「第三方数据源」；在计步链改版之前动它会同时破坏 PRD §4.5.3 与 `F-REC-70` 的 P0 约束 | 实现补充（2026-11-16；PRD 改版待实现时进行） |
| D-80 | **记录详情页新增「健康数据」区块（P-11 概览 Tab）**：① 形态**复用既有 `OverviewGrid`**（`feature/history/.../TripDetailScreen.kt:715-766` 的 `Surface(tonalElevation=2.dp, RoundedCornerShape(12.dp))` + 每行两列 label/value），**不新增视觉语言**；② 内容 = 心率平均/最高/最低 + 血氧平均/最低 + **数据来源设备名**；③ 曲线复用详情页既有的 **Vico** 形态（`feature/history/.../Charts.kt:49` `AltitudeChartCard` 同款：`CartesianChartModelProducer` + `lineSeries` + `CartesianChartHost`，高 180 dp），x=时间 y=bpm，**样本 < 3 点则不画曲线**；④ **无样本 ⇒ 整块不出现**（不留空壳、不显示「—」）；⑤ 纯展示、不可编辑（健康样本是观测数据，不是用户输入）；⑥ 设备后来解绑**不影响**已记录的数据（样本属于行程，不属于设备）；⑦ 朗读顺序：标题 → 来源 → 各指标（如「平均心率 82 bpm」）；⑧ 数据来源在 `TripDetailViewModel.loadDetailBody()`（:167）一次性读取，聚合在 DAO 层 | 所有者 2026-11-16：「在记录中，选择一个运动记录，这里面没有显示任何智能设备的各项信息」⇒ 记录详情必须能回看当次行程的设备数据。**数据缺失比数据不好看更糟** —— 所以「无数据整块不出现」与「有数据必显」同时写死 | 实现补充（2026-11-16；PRD 改版随实现批次） |
| D-81 | **Room 迁移必须可验证：修既有 `MIGRATION_3_4` 漏建的索引 + 在 CI 启用插桩 `MigrationTest`**：① ⚠️ **既有 bug**：`MIGRATION_3_4` 建了 `blind_walk` 表却**漏建 `index_blind_walk_tripId`**，而 `schemas/4.json` 声明了该索引 ⇒ Room 的迁移校验（`TableInfo` 逐项比对 indices）判定不通过 ⇒ **v3 升级即抛 "Migration didn't properly handle"（用户升级即崩溃）**；同时 CI 的 `room-migrations` job（`tools/db-verify/verify_room_migrations.py`，比对 index 集合）**本来就是红的**。修法：在 `MIGRATION_3_4` 末尾补一条**幂等** `CREATE INDEX IF NOT EXISTS`（对已升级的老库无副作用）。② **CI 新增 `room-migration-test` job**（**不动**既有 `instrumentation` job —— 它挂着 `:app:connectedDebugAndroidTest`，app 侧 UI 测试依赖在仓库里是缺的，一开就编译不过）：用 `reactivecircus/android-emulator-runner@v2` 起 API 35 模拟器，只跑 `:core:database:connectedDebugAndroidTest`。**阻断策略：push 到 main/develop 阻断、PR 只报告不阻断**（共享 runner 上模拟器启动有 flaky 风险，不该让无关 PR 变红；稳定观察 1~2 周后再考虑升为 PR 阻断）。③ `core/database/build.gradle.kts` 补 `androidTest` 的 `assets.srcDir(schemas)` —— 仓库未接 Room Gradle 插件，`MigrationTestHelper` 从 assets 读 schema，不挂这行直接抛 "Cannot find the schema file in the assets folder"（**既有的插桩测试从来就跑不起来**，不只是新增的那条） | D-78 的原话是「**把迁移变成可验证的**」——不是不落库，也不是只跑 Python 校验。Python 校验只比对 schema，**验不了「迁移后既有数据不丢」与「外键 CASCADE 真生效」**，那两件事必须真跑 Room 运行时。**而 v3→v4 那个 bug 正是「不可验证 ⇒ 崩溃发到用户手上」的实际案例**，正好证明门禁必须补 | PRD 不受影响（实现层门禁）；PRD §7.1 的 `health_sample` 段已同步 |
| D-82 | **可穿戴设备的登记模型：v1 只绑定一台设备，登记信息落 `core:datastore`，`deviceName` 在读取时解析**：① **v1 单设备绑定** —— 与设备侧现实一致（JRing 实测「单主机绑定」），也让 P-22 健康设备列表页在 v1 只需展示一条记录（再加「添加设备」= 替换，需二次确认）；② 登记内容 = 设备 id / 厂商 / 显示名 / 身份标识（MAC 等，**本地留存、不导出**），放 `core:datastore` 的 `AppSettings`；③ `HealthSummary.deviceName` / `HealthJson.deviceName` **在读取/导出时从登记解析**，**不落进 `health_sample`** ⇒ **不改表结构**（迁移仍是「建表 + 两条索引」，风险最低），且与既有 KDoc 一致（「可空：设备已解绑/改名」）；④ 设备**解绑后该行程的样本仍在**（`F-WEAR-19`），只是**来源名解析不到 ⇒ 显示为无来源**，统计值照常显示 | ① 「只在样本里冗余存设备名」能保住历史来源名，但会让 720 行各存一份字符串、且引入第二张设备表或第二列 —— **为一个 v1 只有一台设备的场景付出结构代价，不划算**；② 「解析时取当前登记」的口径已写在 `HealthSummary.deviceName` 的 KDoc 里，与 PRD F-WEAR-19「解绑不影响已写入的样本」不冲突（**样本在，来源名可能空**）；③ D-78 的原则是「**所有待改 schema 合并进一次迁移**」，v7 尚未发布 ⇒ 现在改表是零成本的，往后改就是 v8 —— 但既然零成本方案成立，就**不改** | PRD F-WEAR-16 / F-WEAR-19 的口径已按此写明（来源名可空）；PRD §7.1 的 `health_sample` 四列不变 |
| D-83 | **健康样本的落库时机：记录期在内存缓冲（已按 10 秒降采样），`RecordingSession.save()` 时与 trip 同事务批量写入** —— ⚠️ 这不是风格选择，是**硬约束**：`RecordingSession.save()`（`core/data/recording/RecordingSession.kt:679-694`）是在**停止时**才 `insert(trip)`，**记录进行中 `trip` 行并不存在**（这正是 `track_point` **故意不建外键**的原因）；而 Room 会自动开 `PRAGMA foreign_keys` ⇒ 记录期直接写 `health_sample` 必然 **FOREIGN KEY constraint failed**。三条方案的取舍：① **内存缓冲 + save 时同事务批量写（采纳）** —— 保留 FK + CASCADE（删除行程自动清理，不需要在 `TripRepository.deleteById` / `RecordingSession.discard` 两处手动补删）、复用 `save()` 的既有事务（不会出现「trip 已存但样本没存」的半截状态）、采样已降采样 ⇒ 2 小时仅 ~720 条（≈29 KB）内存无压力；② 去掉 FK 改成像 `track_point` 那样记录期直接落库 —— 能扛进程被杀，但要在两处删除路径补手动清理，且与 PRD §7.1 / WEARABLE §8.1 已写的「FK → trip CASCADE」不一致；③ 记录开始就插入 `trip` 占位行（`status = RECORDING`）—— 最干净，但要改核心保存路径（INSERT → UPDATE）+ 丢弃路径，风险最高。<br>⚠️ **采纳方案的已知代价**：记录过程中进程被杀 ⇒ 该段健康样本丢失（**轨迹点不丢**，它们本来就分批落库）。健康数据是**辅助指标**而非记录主体，这个取舍可接受，但要**写进设计文档**而不是默默承担 | ① FK + CASCADE 是**已交付**的 `health_sample` 表结构（fix-5 已实现 + 插桩测试断言级联），方案 ②/③ 都要改表或改核心路径 —— v7 迁移刚落地就推翻它不划算；② 内存缓冲的写入量反而**比设计文档假设的更小**（一次批量 insert，而不是每 10 秒一次 insert）；③ D-78 的原则「所有待改 schema 合并进一次迁移」—— 采纳方案①**不改表** | PRD 不受影响；WEARABLE §8.3 同步补「落库时机 + 崩溃丢失已知限制」 |
| D-84 | **JRing 协议的两处实测订正（2026-11-17，实现期用案卷真实帧复核后推翻旧文档）**：① **`0x0C` 回包尾部 4 字节不是 CRC-32** —— 取案卷 59 条真实 `0x0C` 回包，按 SDK 算法（poly `0xEDB88320` / init `0xB5A650AA` / 反射 / xorout `0xFFFFFFFF`）穷举 **8 种子区间 × 6 种变体**（反射/非反射、两种 init、去/留 xorout、LE/BE 存储序），**0 / 59 通过** ⇒ 尾部是**随机量 / nonce**（`CAPABILITIES.md §2.1` 亦称「随机量」；旁证：真实帧尾部第 3 字节恒为 `0x19`，旧文档举例那条是 `0x0D` ⇒ 那条不是实机帧）。⇒ **驱动不把 `crcOk` 当准入条件**（否则会丢掉**全部**设备信息），只记日志；`RingCrc32` 仍按 SDK 算法实现（算法本身有用，单测用自造正确帧验证）。② **`0x20` 功能位图的字节区间是 `frame[1..12]`，没有独立 result 字节** —— 按两种口径展开 96 位比对该机型画像：`frame[1..12]` ⇒ 心率=1/血氧=1/ECG=0/ECG_XT=0/心率自动间隔=1/离线血氧=0 **逐位吻合**；旧口径 `frame[2..13]` ⇒ ECG=1、ECG_XT=1、心率自动间隔=0，**三处矛盾**。旁证：SDK 分发器是把响应的**第 1..12 个 hex 段**各展开 8 位（掩码 `{1,2,4,8,10,20,40,80}`，bit0 在前），且 `onGetBandFunction(result,…)` 的 result 是**常量 1**、不来自帧。③ `0x03` 时间戳十进制写错（`0x6AFB6EE5` = **1794862821**，旧值 1792364261 对应的是 `0x6AD54EE5`）⇒ 实现一律用十六进制 | ① **「文档写错」比「代码写错」更贵** —— 旧文档写着「含厂商 CRC-32 自校验」，任何后来的读者都会照着加一道**永远不通过**的校验，从而**丢掉全部设备信息**（这正是本次差点发生的事）。② 位图区间差一字节 ⇒ 会把「不支持 ECG 的机型」映射成支持 ⇒ 详情页会显示一个设备根本没有的能力。⇒ **协议事实必须用真实帧复核**，不能只在任务书里转述 | PRD 不受影响；`BLE-RING-INTEGRATION.md` 升至 v1.6（新增 §1.3 实测订正） |
| D-85 | **采样落库的配套口径（三条裁决，实现期定）**：① **降采样基准用手机时钟，落库时间戳用设备时间轴** —— `HealthSamplingPolicy.shouldPersist(last, now) = now - last >= 10_000` 是**减法**，若拿**设备时间轴**算间隔，设备时钟**回拨**（如 −5 分钟）会让 `now - last` 变负 ⇒ 该能力被**静默吞掉**直到时钟追上（基准不更新）。降采样管的是**写频率** = 真实流逝时间 ⇒ 用 `receivedAtMs`；设备时钟只用于**展示与排序**，落库时间戳仍 `measuredAtMs ?: receivedAtMs`。⚠ `HealthSamplingPolicy` 本身**不改**（它在 `:core:wearable`），只是**调用方传哪只钟**。② **只落 `HEART_RATE` / `SPO2`**（白名单**一处定义**在采样缓冲里）—— 电量属**设备属性**不是**运动指标**：详情页只展示心率/血氧（F-WEAR-16），落了电量的记录导出会出现「用户看不到、也不解释」的行；且**避免第二份口径**（D-37）。⚠ 能力模型里 **`BATTERY` 仍然存在**（记录页设备卡片要显示实时电量，F-WEAR-09），只是**不落库**。③ **崩溃恢复后继续采集**（不恢复已丢的缓冲）—— 崩溃前的缓冲在内存里本来就丢了；恢复后继续采至少能得到**恢复之后那一段**，完全不采 = 用户又走了一小时却一点数据都没有，**比半截曲线更糟**；代价：曲线只覆盖恢复后那一段（x 轴是时间轴，用户看得出它从恢复时刻开始） | ① 是**真实缺陷**而非风格问题 —— 静默吞样本 = 用户看到「心率曲线断了一段」却查不出原因；② 落库内容的口径必须**一处定义**，散落就会出第二份；③ 「什么都不采」看起来最保守，实际是**信息损失最大**的选择 | PRD F-WEAR-15 已同步（只落心率与血氧）；WEARABLE §8.3.1 已补这三条 |
| D-86 | **健康设备的跨屏 UI 组件归口 `:core:designsystem`，并新增 `api(:core:wearable)` 依赖边**：`WearStatusLine`（整句状态）/ `WearStatusPill`（短词）/ `WearMetricBlock`（指标）/ `WearCapabilityRow`（能力行）/ `WearLabels`（状态 → 图标 + 颜色 + 短句）放 `core/designsystem/src/main/kotlin/.../component/wear/`，三屏（记录页 / 设备列表 / 设备详情）只写布局；组件公开签名暴露 `DeviceConnectionState` / `DeviceReason` / `HealthCapability` ⇒ 依赖用 **`api` 而非 `implementation`**（否则 feature 编译期看不到这些类型，与 `core:data` 的 `api(core:wearable)` 同一理由） | PRD `F-WEAR-05/06` 要求「同一状态**同一句话、同一图标**」，三处各写一份映射必然漂移（v0.7.0 的教训是同一类：8 处「有开关没功能」、两套画法）；`GhSwitchItem` / `GhEmptyState` 等既有跨 feature 组件本来就在这个模块。**已考虑的替代**：让组件只吃 primitive（状态名 / 图标 / 文案）以保持 designsystem 不依赖领域层 —— 否决，因为那会把映射推回每个 feature，正是本条要消除的重复 | 归口 §2.2（designsystem 公开接口表）与 §2.1.3（界面侧）；不影响 PRD 正文（实现层） |
| D-87 | **连接维持：开测量 / 窗口续开 / 电量补发 / 断链重连（四个口径，实现期定）**：① **连接成功后必须主动开测量** —— 能力位图只说明「声称支持」，JRing 的心率 `0x14`（窗口 180 s）与血氧 `0x3E` 不主动开 ⇒ 设备**一条数据都不推**、界面永远「—」而所有门禁都是绿的；READY 后按 `MeasurementArmingPolicy.targets(capabilities)` 逐个 `startMeasurement`，**能力位图为空集时仍尝试开心率**（老固件不回位图 ≠ 不支持；实测 `0x14` 有应答，宁可多发一条 3 s 超时的命令，也不要整段采不到）。② **窗口续开 + 电量刷新由维护协程统一驱动** —— 「窗口是协议事实」由驱动给出（`DeviceSession.measurementRenewalMs`，JRing = 180 s × 5/6 = **150 s**，留 30 s 余量防边界抖动；`null` = 标准 BLE 服务自己持续推，不启协程），编排层只按给定间隔重发，不在 `core:data` 里写死 180；同一拍顺带刷电量（快照能力），**电量新鲜度单独放宽到 5 分钟**（慢变量，30 秒闪「—」纯属噪音；心率 / 血氧仍 30 s，冻结值禁令不变）。③ **握手期电量回包必须显式补发** —— `link.frames` 是 `replay = 0` 的热流，握手时还没有订阅者 ⇒ `GetDeviceBattery` 的回包被 `request()` 消费后直接落地（这正是「电量永远为 null」的根因）；修法：握手把电量帧随 `HandshakeResult` 递进会话，会话用 `replay = 1` 的补发槽与实时流 `merge` ⇒ 首个订阅者一定拿到。④ **断链重连** —— `RingTransport` / `DeviceSession` 的 `linkLost` 只在**非主动断开**时发（`AndroidBleRingTransport` 用 `closed` 标志抑制 `Gatt.close()` 的那次回调，否则用户自己断开会被立刻连回去）；`HealthRepositoryImpl` 收到后**指标立刻置空 → `RECONNECTING` → 按 `ReconnectPolicy` 退避（1/2/4/8/15/30 s 封顶、最多 10 次 ≈ 180 s）重连**，成功则重新走驱动握手（时间同步 + 能力复核，§6.1 / §6.2）→ 重新订阅 + 重新开测量；**耗尽置 `UNAVAILABLE` + `DEVICE_NOT_POWERED`**（能走到重连说明刚才是连上过的 ⇒ 不可能是「绑在别的手机上」）。⑤ **代次（epoch）防陈旧回调** —— 每次「发起连接 / 主动断开」都自增，断链回调与重连协程都带发起时的代次 ⇒ 用户换设备或主动断开后，迟到的回调一律作废。⑥ **设备详情页打开时按需连一次**（仅 IDLE / UNAVAILABLE、已绑定、且「采集健康数据」开着），但**离屏不断连** —— 记录期记录页与详情页共享同一会话（BLE 单连接，§7.3），断掉会中断采集。⇒ 取舍：不无限重试是因为戒指不在身边时无限重连只是整段行程反复唤醒射频；有限次数 + 用户显式重试是可解释的折中 | 这三处缺口是「拿到真机就能用」的硬前提，且都属于**沉默失败**（不报错、不崩溃、门禁全绿，只是没有数据 / 没有电量 / 断了不会回来）：① 与 ③ 让「测了但在界面上看不到」，② 让「界面在 180 s 后自己停」，④ 让「断一次就再也回不来」。② 的「窗口放驱动、间隔由驱动给」是为了守住 §5「厂商协议字节不进通用层」——`core:data` 不该知道 JRing 的 180 s | PRD 新增 `F-WEAR-21`（P0，334 条）；WEARABLE §5 / §6.2 同步 |
| D-88 | **厂商驱动注册表（多品牌接入的实现层补充）**：① 新增 `core/wearable/driver/HealthDriverRegistry`（持有全部 `HealthDriver`，对外三个成员：`vendorIds` / `driverFor(vendorId)` / `discover()` 聚合）；② `di/BluetoothModule` 由 `object` 改 **abstract class**，各厂商驱动用 **`@Binds @IntoSet`** 进集合（作用域只标在 `@Binds` 方法上，`JringHealthDriver` 类本身不标 `@Singleton`），注册表由 `@Provides` 收集集合而成（`Set<@JvmSuppressWildcards HealthDriver>` —— Kotlin 的 `Set<E>` 协变会生成通配符，不抑制则 Dagger 报 MissingBinding）；③ `HealthRepositoryImpl` 的注入参数由 `HealthDriver` 改为 `HealthDriverRegistry`：**发现**走注册表聚合、**连接**按设备 `vendorId` 路由（查不到该厂商 ⇒ `UNSUPPORTED`，走既有「置 `UNAVAILABLE` + 原因」失败路径；重连路径查不到 ⇒ 与「重连耗尽」同等处理，置 `UNAVAILABLE` + `DEVICE_NOT_POWERED`）。**聚合规则（写进注册表 KDoc，属行为契约）**：按注册顺序**依次** `discover()`；**单个驱动异常不中断整体**（降级为 `UNKNOWN` + Timber 记日志带 `vendorId`）；设备按 `deviceId` **去重（先到先得）**；最终失败原因取优先级最高者 —— `PERMISSION_MISSING > ADAPTER_OFF > HOST_OCCUPIED > NOT_DISCOVERABLE > NOT_PAIRED > NOT_BOUND_TO_THIS_PHONE > DEVICE_NOT_POWERED > UNSUPPORTED > UNKNOWN`（**权限缺失 / 蓝牙关闭是全局阻塞，必须优先暴露；其余越具体越优先**），全都没扫到且各驱动都没给失败原因 ⇒ `NOT_DISCOVERABLE` | ① `di/BluetoothModule.kt` 的 KDoc 早就写明「**将来新增品牌时改成『驱动注册表』，不要在这里堆第二个 `HealthDriver` 绑定**」——本次把该约定**落地**，为第二个品牌（华为手表）铺路；② 编排层（`:core:data`）**不再直接持有某一个驱动** ⇒ 新增品牌时**只加一个实现类 + 一条 `@Binds @IntoSet`**，编排层一行都不用改（守住 §5「新增一个品牌 = 新增一个实现类」）；③ 失败原因按「**全局阻塞优先、其余越具体越优先**」排序，避免一个品牌的局部故障盖掉真正的阻塞原因；④ 单驱动时注册表行为与**直接调驱动完全一致**（回归保证），由 `HealthDriverRegistryTest` 15 条 JVM 单测锁住（并集 / 去重先到先得 / 异常隔离 / 失败优先级 / `driverFor` 命中与未命中） | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.7（**v1.39 订正**：聚合由「依次」改为「并发」，见 D-90）|
| D-89 | **抽出「厂商无关 BLE 层」`core/wearable/driver/ble/`（传输层上提，协议字节留在厂商私有包）**：① **新增包**（8 个文件）—— `BleScanHit`（扫描命中纯数据 + `BleScanResult`）/ `BleDeviceMatcher`（厂商指纹接口 + **通用积木**：广播名片段 / 广播服务 / 厂商数据 companyId / anyOf / allOf / `fingerprint(...)` 组合）/ `BleScanner`（`BluetoothLeScanner` 封装，**不抛异常**，失败用 `DeviceReason`）/ `BleGattClient`（**接口**：连接 → 服务发现 → 定位特征 → 读写 → 订阅 → 写 CCC → 断链事件 → 关闭）/ `AndroidBleGattClient`（真机实现）/ `BleCharacteristicSpec`（特征定位：UUID + 可写 / 可通知 / 是否要写 CCCD）/ `BleGattServiceCatalog`（**全部** service / characteristic 的纯数据 + 解析，含标准 SIG UUID 与 UUID 规范化）/ `BleApiLevel`（**纯函数**的 API 版本分支判定）。② **接口与纯数据类零 Android 依赖** ⇒ 可 JVM 单测（`BleGattServiceCatalogTest` / `BleCharacteristicSpecTest` / `BleDeviceMatcherTest` / `BleApiLevelTest` / `BleScanHitTest` 共 **35 条**）。③ **三处易错分支原样搬运**（连同原有注释）：API 33+ `writeCharacteristic(char, byte[], int)` 返回 int vs 旧版 `setValue(bytes)` + 1 参重载；写 CCC 在 API 33+ 用 `writeDescriptor(desc, byte[])`、旧系统**反射**调 `setValue(String)`（`"0100"`）；旧系统取字节**逐字节** `getIntValue(FORMAT_UINT8, i)`（`getValue()` 按默认字符集解码 ⇒ 二进制失真）。④ **断链语义**：主动 `close()` **不触发** `linkLost`（沿用 `AndroidBleRingTransport` 的 `closed` 标志）—— 否则用户自己断开会被上层立刻连回去；另加**连接代次**作废迟到的旧回调。⑤ **本步不改 JRing**：`driver/jring/` 一行未动，JRing 仍用自己那套（迁移是后续独立步骤）⇒ 两层并存，且 **JRing 侧不向新层加任何引用**（不出现半迁移状态） | ① D-88 把「驱动注册表」落地后，**下一个品牌（华为手表）与标准 BLE 服务驱动（标准心率 HRS `0x180D`）都要用通用 GATT 能力** —— 而 BLE 机械活此前全写在 `driver/jring/AndroidBleRingTransport.kt` / `RingBleScanner.kt` 里，**写死了 JRing 的 UUID / 20 字节帧语义** ⇒ 每接一个品牌就复制粘贴一遍传输层。② **纪律的分界**（`core/wearable/.../driver/HealthDriver.kt:12-13`）：**协议字节布局是驱动私有类，不做通用编解码 SPI**；但**传输层**（GATT 连接 / 读写 / 订阅）**不属于协议字节** ⇒ 可以上提。③ **上提后通用层只认「特征 UUID + 读写 / 订阅动作 + 字节数组」**，**不得出现「20 字节帧」「JRing UUID」「华为 5A 帧」这类协议语义**；厂商私有指纹（JRing 的名字片段与 companyId、华为的私有服务）由各厂商驱动在自己的私有包里组装（通用层只给积木）。④ **三条 API 分支在真机上只会命中其中一条** ⇒ 必须抽成**纯函数**并单测锁住分界点（API 33），否则另外两条永远走不到、也验不到 | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.8 |
| D-90 | **第一个标准 BLE 服务驱动：心率服务 HRS（`0x180D` / `0x2A37`，`vendorId = "standard-hrs"`）**：① **新增包 `core/wearable/driver/standard/`** —— `HrsMeasurementParser`（**纯 Kotlin**，解析 `0x2A37` 心率测量帧：flags bit0 心率格式 uint8/uint16、bit1 接触检测到、bit2 支持接触检测、bit3 能量消耗、bit4 RR 间隔；**多字节字段一律小端**）/ `StandardHrsDriver`（实现 `HealthDriver`：`discover()` **两源合并** = 扫描 + 已配对枚举；`connect()` = 连接 → 服务发现 → 找 `0x180D`/`0x2A37` → 订阅（写 CCCD）→ **等首帧**）/ `HrsSession`（实现 `DeviceSession`）/ `StandardHrsDiscovery`（**纯逻辑**：两源合并去重 + 失败原因定因）。② **通用层补一块能力**：`driver/ble/BleBondedDeviceScanner`（**已配对设备枚举**）+ `BleBondedHit`（纯数据）—— SPI 要求「发现要支持扫描 + 已配对枚举两种来源」，这对**每个驱动都有用**（标准 BLE 手表通常不可发现）⇒ 做成通用层能力而不是每个驱动各写一遍；**必须逐个连完就断**（BLE 单连接），**只试 LE / DUAL 设备**（纯 BR/EDR 连了也白连）。③ **⭐ 附带产出（关键取证）**：枚举到的每个设备都打一行**关键字固定为 `wearable.gatt.catalog`** 的日志（`device=… name=… service=… chars=…`）—— **手表暴露的全部 GATT 服务就在这里** ⇒ 据此判定华为专有协议（FE86）走 GATT 还是 RFCOMM（`adb logcat -d` 过滤该关键字）。④ **标准服务的三条口径**：**无设备时钟** ⇒ 样本 `measuredAtMs` 恒为 null（D-77 ③）；**无测量窗口** ⇒ `measurementRenewalMs = null`，不启续开协程（D-87 ②）；**不谎报能力** ⇒ HRS 没有电量 ⇒ **不声明 `BATTERY`**（D-76 ③ / D-85 ②）。⑤ **非法帧直接丢弃**（不产出样本、也不用 null 值样本占位）；**心率 0 bpm 是合法数据**，必须与「帧里没有心率字段」区分开；**接触检测位在 bit2 = 0 时必须忽略**（不少设备乱置位 bit1）。⑥ **DI**：`di/BluetoothModule` 增一条 `@Binds @IntoSet`（`@Provides` 仍在 `companion object`）⇒ 编排层（`:core:data`）一行不用改。⑦ **注册表聚合由「依次」改为「并发」**（`HealthDriverRegistry.discover()` 改 `coroutineScope { async + awaitAll }`）：多驱动下串行 ⇒ 配对页等待 = **各驱动扫描时长之和**（JRing 12 s + HRS 8 s + 已配对枚举 ≈ 20 s+），**用户无法接受**；并发后总耗时 ≈ **max(各驱动)** ≈ 12 s，**与单驱动时持平、不劣化**；`StandardHrsDriver.discover()` 内部的「扫描」与「已配对枚举」同样改并发（本驱动自身 = max(8, 10) 而非 18 s）。**异常隔离与取消语义不变**（单个驱动抛异常仍降级 `UNKNOWN` + Timber 记日志、不影响其它驱动；`CancellationException` 仍直接向上抛）；**结果顺序仍按驱动注册顺序**（`awaitAll` 按索引返回 ⇒ 「去重先到先得」= 「注册顺序靠前」，口径稳定、测试可预期）。**有意接受的取舍**：并发时扫描与 GATT 连接会互相争抢射频（可能让某一路慢一点）—— 总耗时远好于串行，单路慢几百毫秒不影响可用性 | ① **「新增一个品牌 = 一个实现类 + 一条 `@Binds`」这条纪律的第一次实战检验** —— 标准 HRS 不是某个品牌，是**一整类设备**；它证明驱动 SPI 足以承载「非厂商私有协议」的设备。② **标准 BLE 手表不可发现** ⇒ 只做扫描的驱动**必然扫不到** ⇒ 「两种来源都要支持」（`HealthDriver.kt:23-26`）不是理想主义而是**功能前提**；而已配对枚举**对每个驱动都有用** ⇒ 做成通用层能力。③ **连接成功 ≠ 有数据**（与 JRing 握手口径一致，D-87 ①：不开测量则一条数据都不推）⇒ 等不到首帧就当连接失败，否则界面永远「—」而门禁全绿（沉默失败）；⚠ 收集者必须**先于订阅**挂上（通知流 `replay = 0` ⇒ 漏掉的那一帧永远拿不到）。④ **D-84 的同一条纪律**：协议事实必须以**规范 / 真机帧**为准 —— 本条按 Bluetooth Core Spec 判 **HRS 多字节字段一律小端**（Spec 示例帧里 `04 00` 就是 4），任务书向量 #5/#6 把 RR 写成 `04 00` 却是大端读法、与同表向量 #4 的小端自相矛盾 ⇒ 实现取小端，任务书**字面字节**的解码结果另有单测钉住 | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.9 |
| D-91 | **已配对设备元数据层 + 数据模型改造（T1，T2 的前置）**：① **新增包 `core/wearable/driver/bt/`（vendor 无关）** —— `BondedDeviceMeta`（纯数据：地址 / 名字 / 设备类型）/ `BondedDeviceMapper`（**纯映射**：系统类型 → `BondedDeviceKind`，`TYPE_LE→LE_ONLY` / `TYPE_CLASSIC→CLASSIC_ONLY` / `TYPE_DUAL→DUAL` / 其它 → `UNKNOWN`）/ `BondedDeviceLister`（Android：读 bond 列表，**只读元数据、不连接**；失败原因判定顺序**即语义**：权限缺失 → 蓝牙关闭 → 列表为空 ⇒ `NOT_PAIRED`）/ `BondedListing`（纯数据）。② **通用层补两块能力** —— `driver/ble/ConnectTimeouts`（**连接超时的唯一口径**：GATT / RFCOMM 各 **8 s**）/ `driver/ble/BleGattCatalogProbe`（连一次、取目录、**立刻断开**；复用 `AndroidBleGattClient`，**不重复写 GATT 逻辑**；⚠ **只提供能力，本批次不接任何调用方**）。③ **数据模型** —— `HealthDevice.vendorId` 改 **可空**（`String?`，null = **尚未认领**）；`DeviceSession` 增 **`val vendorId: String`**（**非空** = 认领本会话的驱动）；`DeviceReason` 增 **`NO_SUPPORTED_DRIVER`**（**没有任何驱动认领这台设备**；插在 `UNSUPPORTED` 之后、`UNKNOWN` 之前）。④ **文案** —— 新增 `wear_reason_nodriver` / `wear_reason_nodriver_fix`（中英各一对）+ `core/designsystem` 的两处 `when` 与图标分支（`Icons.Filled.Block`）。⑤ **编译面连带**（vendorId 可空 ⇒ **逐处显式收口、行为不变**）—— `HealthRepositoryImpl`：未认领 ⇒ `NO_SUPPORTED_DRIVER`（提前判空），登记与绑定改用**会话认领的** `DeviceSession.vendorId`（恒非空）；`WearPairingScreen`：副标题改**提前判空**（**不用 `?: ""` 掩盖空值**，未认领则不显示副标题）；`JringHealthSession` / `HrsSession` / `FakeHealthSession` 各自返回自己驱动的 `vendorId`（**唯一口径**：驱动与会话共用 `VENDOR_ID` 常量）。⑥ **本批次只加层、不改行为**：现有 JRing / HRS 驱动的发现与连接逻辑**一行不改**；`discover()` **不删**、`HealthDriverRegistry` 行为**不改**（T2 才重写） | ① **去掉 BLE 扫描这条发现来源**（所有者决定）：只管理「已在系统蓝牙配对、已被 GoHiking 绑定」的设备 ⇒ 发现 = **只读系统 bond 列表的元数据**（地址 + 名字 + 设备类型）。② **实测依据**：旧 `BleBondedDeviceScanner` **逐台 GATT 连接**（每台 30 s 超时）⇒ 5 台已配对 LE/DUAL 设备 = **150 s** ⇒ 配对页根本没法用 ⇒ 元数据读取**必须不连接**（毫秒级），连接只发生在**探测认领**阶段。③ **「认领」是结果不是输入**：认领标志只有连接并完成服务发现之后才知道 ⇒ `vendorId` 是认领的**结果**、不是连接的**输入** ⇒ **候选设备可空（null = 尚未认领）/ 会话非空（已认领）**两处语义必须分开。④ **「列表为空 ⇒ `NOT_PAIRED`」是刻意选的**：现有文案「设备还没有配对」/「先在设备的官方 App 里完成配对」**一字不用改**，比「扫不到设备」准确得多；且判定顺序**先判蓝牙关闭**（关着时列表没意义，不该报成「没配对」）。⑤ **不过滤非 LE 设备**：枚举的是**全部**已配对设备（含纯 BR/EDR）—— 将来 RFCOMM 驱动需要它们；且部分 OEM 对 DUAL 设备报 `UNKNOWN` ⇒ `UNKNOWN` 时**两组传输层都保留**（宁可多试一条路，也不要因为类型判错就漏掉一台设备）。⑥ **连接超时要集中**（`ConnectTimeouts`）：散落到各驱动 = N 份各自漂移的 magic number（D-37）；8 s 是「真实连接 1~3 s ⇒ 留足余量」的上限，把每台 30 s 压下来。⑦ **`NO_SUPPORTED_DRIVER` 与 `UNSUPPORTED` 分开**：前者是「没人认识这台设备」（认领失败），后者是「协议 / 固件版本不认识」—— 混用会让用户拿到错误的行动指引 | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.10 |
| D-92 | **探测认领（probe & claim）取代 vendorId 路由 + 删除 BLE 扫描（T2）**：① **SPI 改版** —— `HealthDriver` 去掉 `discover()`（发现不再是驱动的事）、新增 `val transport: DeviceTransport`（GATT / RFCOMM）与 `fun claimHint(meta): Int = 0`（**只读元数据、不连接**；`> 0` = 「更可能是我」；**只用于排序，绝不作为过滤** —— 名字缺失 / 改名仍要能认领；**默认实现 ⇒ 新增驱动不必实现**）；新增 `driver/DeviceTransport.kt`。② **注册表重写** —— `HealthDriverRegistry(drivers, lister)`：`discover()` = **只读系统 bond 列表**（毫秒级、`vendorId` 恒为 null、`deviceId` **只按地址派生** ⇒ 认领前后同一个 id）；`connect()` = **探测认领**：元数据 → **剪枝**（`LE_ONLY` 砍 RFCOMM 组 / `CLASSIC_ONLY` 砍 GATT 组 / `DUAL`·`UNKNOWN` 两组都留）→ **排序**（**显式** `(claimHint desc, vendorId asc)` ⇒ **不依赖 Dagger `@IntoSet` 的注入顺序**）→ **按传输层分组**逐组试。**三条必须守住的规则**：① 同组第一个「传输层失败」即**中止该组**（同组下一个驱动用同一条射频、同一个设备，再试只是再吃一次同样的超时）；② **全局阻塞**（权限 / 蓝牙关 / 未配对）**立刻中止整个探测**；③ 认领成功后**强制**把会话的 `device.vendorId` 写成认领它的驱动。**失败负缓存**：`地址 → (原因, 时间戳)`，**60 s 内重复请求直接返回上次结论**（防手抖连点造成探测风暴），**只缓存失败**（成功必须真连）。③ **传输层超时 + 幂等 close** —— `BleGattClient.connect(timeoutMs = ConnectTimeouts.GATT_CONNECT_MS)`（**超时实现在传输层内部** ⇒ 不会对同一个 `BluetoothGatt` 关两次；超时后 `epoch++` 作废迟到回调）；`RingTransport.connect(timeoutMs)` 改**三态**（`CONNECTED` / `SERVICE_MISSING` / `TRANSPORT_FAILED`）—— 以前把「服务缺失」与「连不上」**压成同一个 false**。④ **原因语义修正** —— JRing「GATT 连不上」由 `NOT_BOUND_TO_THIS_PHONE` 改为 **`DEVICE_NOT_POWERED`**（⚠ 真机实测「已配对但离线」的戒指也走这条路 ⇒ 报「绑在别的手机上」会把用户**误导**去「原来那台手机解绑」，而手机就是这台；`NOT_BOUND_TO_THIS_PHONE` **只保留给「协议明确回报绑在别处」**，枚举留着别删）；HRS「连上了但没收到心率数据」由 `UNSUPPORTED` 改为 **`DEVICE_NOT_POWERED`**（报 UNSUPPORTED 会被当成「不是我的设备」⇒ 注册表继续试别的驱动 ⇒ 用户最后看到「没有驱动认领」）。⑤ **删除 scan 全家桶**：`BleScanner` / `RingBleScanner` / `BleScanHit` / `RingScanHit` / `BleDeviceMatcher` / `BleBondedDeviceScanner` / `BleBondedHit` / `DeviceReason.NOT_DISCOVERABLE` / `wear_reason_notfound`（+ `_fix`）与三处 UI 映射 ⇒ **BLE 扫描这条发现来源彻底消失**。⑥ **权限收敛** —— 清单删 `BLUETOOTH_SCAN`（含 `neverForLocation`）；配对页 **Android 12+ 只要 `BLUETOOTH_CONNECT`、Android ≤ 11 不需要任何运行时权限**（`BLUETOOTH` 是普通权限，读 bond 列表足够）。⑦ **原型同步** —— `prototype/app.js` 的原因映射表同步删（否则原型与实现漂移） | ① **所有者的决定**：去掉 BLE 扫描，只管理「已在系统蓝牙配对、已被 GoHiking 绑定」的设备。② **实测依据**：旧 `BleBondedDeviceScanner` **逐台 GATT 连接**（每台 30 s 超时）⇒ 5 台已配对 LE/DUAL 设备 = **150 s** ⇒ 配对页根本没法用 ⇒ 发现必须**不连接**（毫秒级）。③ **认领标志只有连接并服务发现之后才知道**（服务目录里有没有 `0x180D` / `000056ff` / `0xFE86`），而且各驱动传输层还可能不同（GATT / RFCOMM）⇒ **`vendorId` 是认领的**结果**、不是连接的**输入** ⇒ 「按 vendorId 找驱动」这条路**走不通**。④ **核心机制**：注册表负责**顺序与终止条件**，驱动负责**用自己的服务指纹认领**（`UNSUPPORTED` = 「不是我的设备」⇒ 试下一个；传输层失败 ⇒ 中止本组；全局阻塞 ⇒ 立刻中止）。⑤ **顺序语义承重 ⇒ 必须显式排序**：Dagger 的 `@IntoSet` 集合**顺序不是契约**（只是当前恰好等于模块里的方法声明顺序）⇒ **不依赖注入顺序**。⑥ **「连不上」与「不是我的设备」必须分开** —— 混用会让用户拿到**错误的原因**与**错误的行动指引**（D-87 的「沉默失败」同源：门禁全绿、界面给错方向）。⑦ **键数 695**：删 `wear_reason_notfound` / `_fix` 两键（-2）⇒ 695；**未新增任何文案键**（配对页文案改**既有键的值**） | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.11。⚠ **2026-11-21：D-92 的 ⑤（删除 scan 全家桶）与 ⑥（清单删 `BLUETOOTH_SCAN`）已被 D-142 推翻**（所有者授权：BLE 扫描做进产品路径）；**①②③④⑦ 仍成立** |
| D-93 | **华为专有协议驱动：编解码层 + RFCOMM 传输层（D1，D2 才做握手流程）**：① **新增 `driver/rfcomm/`（经典蓝牙传输层，与 `driver/ble/` 平级）** —— `RfcommTransport`（传输缝**接口**，纯 Kotlin：`connect(timeoutMs)` / `write(bytes)` / `incoming(): Flow<ByteArray>` / `close()`）+ `AndroidRfcommTransport`（`createRfcommSocketToServiceRecord(UUID)` → `BluetoothSocket`；服务 UUID `82ff3820-8411-400c-b85a-55bdb32cf060`，**真机实测 L2**）。**超时实现在传输层内部**（`withTimeoutOrNull(8 s)`）—— ⚠ Android 的 `socket.connect()` 是**阻塞**的、对端离线时可能**远超 8 s**（L2CAP 超时可到分钟级）⇒ 阻塞调用跑在**独立线程**上，超时取消时从**调用方线程** `socket.close()` 打断它；`close()` **幂等**且不抛异常；**应用层只看到干净字节流**（RFCOMM 头/CRC 由协议栈处理）⇒ **拆帧缓冲在编解码层、不放传输层**（5A 帧可能跨多次读）。② **新增 `driver/huawei/`（协议编解码层，全部纯 Kotlin、零 Android 依赖 ⇒ 可 JVM 单测）** —— `HuaweiFrameCodec`（5A 帧组帧/拆帧/**CRC-16/XMODEM**/字节流拆帧/**分片重组**）、`HuaweiTlv`（tag + **VarInt** 长度 + value 的解析与构造）、`HuaweiCrypto`（SHA-256 / HMAC-SHA256 / **HKDF-SHA256** / **AES-GCM（16 字节 IV**、`aad = null`、tag 128 位**）**）。③ **三个易错点写进 KDoc 并由真机向量钉住**：**length = payload 长度 + 1**（不是 payload 长度 ⇒ 按 payload 解析会**整体错位 1 字节**）；**CRC16 覆盖整个帧**（从 `0x5A` 魔数到 payload 结束，**含魔数、不含 CRC 自身**）；**VarInt 是大端 7 位组**（每字节低 7 位有效、高位为续位标志；`492 → 83 6c`；写成小端组会解出 13827）。④ **payload 前 2 字节是命令字**（`serviceId << 8 \| commandId`，如 `0x0101`）⇒ 43 字节 payload = 命令字 2 + TLV 41。⑤ **本批次不做**：HiChain 握手流程、0x012C / 0x0133 / 0x0128 的收发、`HuaweiHealthDriver` / `HuaweiSession`（**D2 才做**） | ① **目标机在 BLE GATT 上不可用**（真机实测：连接 30 s 超时、服务目录全空）⇒ **走经典蓝牙 RFCOMM**（D-92 定的「驱动自带传输层」正好用得上：`DeviceTransport.RFCOMM`）。② **协议字节只放 `driver/huawei/`（厂商私有包）**，通用层只做传输（D-89 的边界）⇒ 华为的 UUID / 帧格式 / 密钥派生**不进通用层**。③ **纪律依据 D-84「协议事实必须用真实帧复核」** ⇒ 单测全部用**真机抓包的原始字节**做已知答案向量（KAT）：4 帧整帧（TX/RX 0x0101、TX/RX 0x0116）的 CRC 校验、**重新编码字节完全一致**、命令字、payload 长度、RX 0x0101 的 43 字节 payload 与 8 个 TLV 逐个对上、VarInt 六个边界值、AES-GCM 的 **NIST SP800-38D case 1** + **16 字节 IV**（向量由**独立的 Python `cryptography`** 生成，不是 JVM 自证）+ **错密钥 / 被篡改必须被 tag 拒绝**、HKDF 的 **RFC 5869 case 1**。④ **AES-GCM 用 16 字节 IV**（华为加密容器 TLV `0x7d` 给的就是 16 字节，不是常见的 12 字节）⇒ `GCMParameterSpec(128, iv)`（JVM 与 Android Conscrypt 都支持）；密文长度 = 明文 + 16。⑤ **RFCOMM 阻塞 connect 的中断是本路径最大的未验证点**：实现上用「独立线程 + 从另一线程 close socket」兜住，但 **`socket.close()` 是否立即打断 L2CAP 层的 connect 需要一台离线对端才能验** ⇒ D2 接入真机时必须复测「对端离线时能否在 8 s 内返回」 | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.12 |
| D-94 | **华为 HiChain3 握手流程（协议层，D2a）**：① **新增 `driver/huawei/` 的协议层**（**全部纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测）—— `HuaweiChannel`（**通道接口**：`readFrame` / `writeFrame` / `close` ⇒ D2a 用**假 channel** 离线跑全流程，D2b 只需把 `driver/rfcomm/AndroidRfcommTransport` 接进来，**握手代码一行不改**）、`HuaweiLinkParams`（**0x0101** 请求构造 + 响应解析）、`HuaweiPinCode`（**0x012C** 请求构造 + 用**内置 DIGEST_SECRET** 解密）、`HuaweiHiChain`（**0x0133** 协商 + **0x0128** JSON 四步 + message 号规则）、`HuaweiSessionKeys`（**KDF 链**：`key → psk → token → sessionKey → dataKey`）、`HuaweiCryptoChannel`（**加密容器** `0x7c`/`0x7d`/`0x7e` 的加解密）、`HuaweiJson`（**最小 JSON**：有序写出 + 解析 —— 本模块**无 JSON 依赖**，而 HiChain 报文**就是 JSON**，且**字段顺序逐步不同** ⇒ 通用 JSON 库会破坏字节一致性）、`HuaweiHandshake`（**流程入口**）。② **核心机制**：**认领标志只有连接并服务发现之后才知道** ⇒ 流程 = 0x0101 协商 → 0x012C 取 pin code → 0x0133 安全协商 → 0x0128 四步 → KDF 派生 → **两处自检**（派生 token 必须与 step1 响应**逐字节相同**；`returnCodeMac` 必须 == `HMAC-SHA256(psk, 00 00 00 00)`）。③ **pin code 由手表回传 ⇒ 用户不需要华为账号 ID**（D 步的架构前提）。④ **message 号规则以真机为准**：op=0x02 的 step4 是 **19（0x13）而不是 20** —— 规格正文的 `step \| 0x10`（4 \| 16 = 20）与它自己的表格（19）**矛盾**，真机是 19 ⇒ **message 号是「流程里的步序号」**（op=0x02 只有三步，step3 跳过 ⇒ 计数器不跳）。⑤ **0x0133 请求 TLV 的顺序是 01 / 02 / **05** / 03 / 04 / 06 / 07**（tag 05 排在 tag 03 之前），且 TLV 0x01 的值是 **0x04（认证模式 HiChain3）**、**不是** operationCode。⑥ **失败一律用 `DeviceConnectionException`**：协议层不认识（`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；其余（解密失败 / token 对不上 / 校验不过）⇒ `DEVICE_NOT_POWERED`（**不用 `NOT_BOUND_TO_THIS_PHONE`** —— 那是「绑在别的手机上」，与这里的情形无关）。⑦ **KDF 的 `message` 拼接顺序规格里有两处不一致** ⇒ 派生时**两种顺序都算一遍，取能对上 token 的那个**（**不硬猜**；真机上 token 校验通过的那一种即为正确顺序） | ① **纪律依据 D-84「协议事实必须用真实帧复核」** ⇒ 单测全部用**真机抓包的原始字节**做 KAT（向量由脚本从 `frames_5a.json` **生成**，不是手抄）；② **KDF 链是本批次的核心价值**：用假 channel 跑完整个流程，把派生链的正确性在 PC 上验掉（若 KDF 有任何一步不对，测试会红 —— **没有为了让测试过而改期望值**）；③ **pin code 的机制在抓包里没有被观测到**（`inventory.json` 明确：pin code 是「L1（源码）+ L2（**本次抓包无 0x012C 帧**）」）⇒ **真机 pin code 不可得** ⇒ 「派生 token == 真机 token」这条断言**在 PC 上无法证明** ⇒ 改为**自洽的假设备**（按规格公式**独立重算** token / returnCodeMac）⇒ 证明的是**接线正确**（哪个字节进哪个公式、message 怎么拼、两种顺序的兜底能生效），**不是**「真机上的绝对值一致」；④ **JSON 的 hex 是大写**（真机如此）⇒ 写出端固定大写；⑤ **0x0101 响应的 TLV1（协议版本）真机是 0x02**（规格表写 0x01）⇒ 以真机为准 | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.13 |
| D-95 | **华为专有协议驱动与会话 + DI 接线（D2b）**：① **新增 `driver/huawei/` 的三层** —— `HuaweiRfcommChannel`（把 `RfcommTransport`（**字节流**）适配成 `HuaweiChannel`（**整帧**）：读用 `HuaweiFrameReader` 拆帧、**写**直接编码；⚠ **必须常驻一个收集协程** —— `RfcommTransport.incoming()` 是 `replay = 0` 的热流，「按需 `first()`」会**丢掉两次订阅之间的字节**）、`HuaweiHealthDriver`（实现 `HealthDriver`：`vendorId = "huawei-watch"`、`transport = RFCOMM`、`claimHint` 名字含 `watch`/`gt`/`band` ⇒ 100；`connect()` = 取地址 → `AndroidRfcommTransport` 连接 → `HuaweiHandshake` 握手 → 返回 `HuaweiSession`）、`HuaweiSession`（实现 `DeviceSession`）。② **认领失败前必须释放传输层**（`channel.close()`）—— SPI 契约：否则注册表接着试别的驱动时这台设备的 RFCOMM 连接还占着（**单连接资源**）。③ **原因映射**：**RFCOMM 连不上 ⇒ `DEVICE_NOT_POWERED`**（⚠ **不用 `NOT_BOUND_TO_THIS_PHONE`** —— 真机实测「已配对但离线」也走这条路，报「绑在别的手机上」会把用户**误导**）；**协议层不认识**（`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；地址缺失 ⇒ `NOT_PAIRED`。④ **本机身份**：`authId` = `SHA-256(ANDROID_ID)` 的前 16 个十六进制字符 ⇒ **跨会话稳定**（重连时手表要认得出同一个 peerAuthId ⇒ 不能每次随机）；⚠ 若与手表已有绑定记录不一致（手表侧存的是华为账号体系的 authId）需换一套 ⇒ **T3 真机复测的检查点**。⑤ ⚠ **业务命令语义仍未知**（真实载荷从未解密过）⇒ **命令表为空** ⇒ **未知命令只记一条日志（命令字 + 长度，不记载荷内容）、不产出样本**；`startMeasurement` 对**尚未确证**的能力返回 `false` ⇒ **绝不编造数据**（PRD 红线）。⑥ **日志**（真机验证靠它，**关键字前缀固定 `wearable.huawei.`**）：`wearable.huawei.step`（`0101 deviceSupportType=… authVersion=… mtu=…` / `012c pinCodeLen=… decrypt=ok` / `0128 token=OK|MISMATCH` / `0128 returnCodeMac=OK|MISMATCH` / `done`）、`wearable.huawei.frame`（未知命令字 + 长度）、`wearable.huawei.fail`（`DeviceReason` + 一句话）—— ⚠ **绝不打印密钥材料**（pinCode / psk / sessionKey / dataKey 的**值**），只打**长度**与**校验结果**。⑦ **DI**：`di/BluetoothModule` 增一条 `@Binds @IntoSet @Singleton bindHuaweiHealthDriver(...)`（`@Provides` 仍在 `companion object`）⇒ 编排层（`:core:data`）**一行不用改** | ① D1 编解码 + D2a 握手已就位 ⇒ 本批次把「**驱动**」补齐，让注册表**能认领**它、真机**能连上表**。② **驱动自带传输层**（D-92 的 `DeviceTransport`）正好用得上：华为走 **RFCOMM** ⇒ 注册表按传输层剪枝与分组。③ **认领失败必须释放传输层**：否则下一次试别的驱动会连不上（**BLE / RFCOMM 都是单连接资源**）⇒ 这是 SPI 的隐含契约，必须写进实现。④ **原因语义必须分清**：「连不上」（设备没在工作 / 离线）与「不是我的设备」（协议不认识）**是两类故障** ⇒ 前者重试有意义、后者要换驱动；混用会让用户拿到**错误的行动指引**（D-87 的「沉默失败」同源）。⑤ **不编造数据**：命令语义未确证前，产出猜出来的样本比没有样本**更糟**（用户会以为设备在测）⇒ 命令表留空 + 只记日志，**确证后再登记**。⑥ **`linkLost` 是简化实现**：通道接口（D2a）没有断链信号 ⇒ 会话用 `emptyFlow()` ⇒ **断链不会触发上层重连**（真机复测时的遗留项） | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.33（`F-WEAR-*` 需求条数不变），WEARABLE 同步升至 v2.14 || D-96 | **华为握手首配改用 `operationCode=0x01` + 补记原始帧日志**：① `HuaweiHandshake` 的默认 `operationCode` 由 `OPERATION_BIND_OR_RECONNECT (0x02)` 改为 `OPERATION_FIRST_PAIR (0x01)`；② `HuaweiRfcommChannel` 收帧处补一条 `wearable.huawei.raw` 日志（命令字 / 控制位 / 载荷长度 / 载荷前 200 字节十六进制） | 真机实测（2026-11-18）：`op=0x02` 时手表**立刻**回 `{"groupErrorMsg":"32896"}`（= `0x8080`）且**不弹确认** —— `0x02` 的语义是「我已绑过你，重新认一下」，而我们**从没绑过** ⇒ 表不认识我们的 `peerAuthId` ⇒ 必拒；`0x01` 才是首配语义。② 此前**只有解析后的日志**，协议层出问题时「表到底回了什么原始字节」无从查证 ⇒ 没有原始字节就只能猜（本次靠 `btsnoop` 原始流才定位到「表回了非 0x0128 的帧」） | **不影响 PRD 需求正文（实现层）**；协议规格 `05-impl/huawei-protocol-spec.md` §7.3 同步 |
| D-97 | **握手必须按命令字取帧 + 给超时上限 + `groupErrorMsg` 单独识别**：① `HuaweiHandshake` 新增 `readExpecting(expectedCommand, timeoutMs)` —— **跳过并留痕**非期望命令的帧（真机实测手表会在握手期间主动推 `0x0138` / `0x070F` / `0x0F03` 等）；② **超时上限**（普通步 30 s / 首配 step1 90 s，构造参数可注入）—— 表不回时界面不再一直转圈；③ `HuaweiHiChain` 单独识别 `groupErrorMsg` ⇒ 报「手表拒绝握手：groupErrorMsg=32896（0x8080）」，而不是含义为空的「step1 响应缺少 payload」；④ 假通道 `HuaweiFakeChannel` 支持**两套 message 编号**（op=0x01 ⇒ 1/2/3/4；op=0x02 ⇒ 17/18/19）并**回显请求的 operationCode**（原先写死 2 ⇒ op=0x01 一跑就 `error("意外的 message：1")`） | ① **原实现盲取「下一帧」** ⇒ 手表推来的 `0x070F` 被当成 step1 响应去解析 ⇒ 报「0x0128 响应缺少 JSON」（**看不懂的错**，还把 3 分 46 秒的等待掩盖成一次「解析失败」）；② 真机实测 op=0x01 时表**沉默 3m46s**才推来两帧 —— 没有上限就是无限等待；③ 「**表明确拒绝**」与「**我们的解析不对**」是两类故障，给用户看的提示必须能区分 | **不影响 PRD 需求正文（实现层）**；协议规格 §7.3 同步 |
| D-98 | **界面措辞「配对」→「连接」+ 离线设备折叠组**：① `core/resources` 的 `wear_pair_*` 键**只改值不改名**（改名会波及全部引用面）：「正在配对…」→「正在连接…」、「配对失败」→「连接失败」、「如果设备有提示，请在它上面确认配对」→「如果设备上有提示，请按提示确认」（**不再说「确认配对」**）等 17 条，另新增 5 条折叠组文案（键总数 695 → **700**，`checkStringKeys` 中英对齐）；② `feature:settings` 的 `Phase.Pairing→Connecting` / `pair()→connect()` / `SettingsPage.PAIRING→CONNECTING`；③ **离线判定**新增 `core/wearable/driver/bt/DeviceLinkState` + `DeviceLinkResolver`（**纯函数**，三条证据合并）+ `BluetoothLinkTracker`（ACL 广播 + GATT 轮询）⇒「添加设备」页分「**已连接**（平铺在上方）」与「**离线设备（N）**」（**可展开折叠、默认收起、一个都不删**）；④ 顺带修一个既有卡死：重进「添加设备」页时流程子态停在 `Done` ⇒ 立刻被弹走、**连设备列表都看不到** ⇒ 新增 `WearPairingViewModel.reset()` | ① **所有者裁定**：系统蓝牙**早已配对并连通**，我们做的是**应用层会话** ⇒ 界面继续说「配对」是把两件事混称，会让用户以为还得去系统里再配一次；② 所有者裁定「**离线的设备收进折叠组（默认收起），不删**」；③ **公开 API 查不到经典蓝牙（SPP / RFCOMM，华为手表走的路）的链路状态** —— 系统**没有公开的 SPP profile 常量**，`BluetoothDevice.isConnected(profile)`（不在公开 SDK 里）对它无效 ⇒ 只能把三条证据合并：① **ACL 连接 / 断开广播**（实时、覆盖 BR/EDR 与 LE）② **GATT 状态**（实时、**只覆盖 LE**）③ **本 App 此前成功连接过**（**复用 `:core:datastore` 已有绑定登记**，不另起炉灶、不新建存储）。**合并口径抽成纯函数并单测钉死**（实时证据优先于历史记录：见过它断开就不许再用历史记录说它连着）。⚠ **已知局限（公开 API 的硬限制，不是 bug）**：冷启动会错过 ①（ACL 连接事件只发生在链路刚建立那一刻）⇒ 该设备落进「离线」折叠组（**展开仍可见**），折叠组内另有一行小字说明判定依据有偏差；且「已连接」说的是**系统链路**、不是 GoHiking 自己的应用层会话 | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.34（`F-WEAR-*` 需求条数不变）；`CHANGELOG.md` `[Unreleased]` 已补 |
| D-99 | **数据仲裁模块 A1：规则模型 + 缺省规则表 + 纯逻辑仲裁引擎**（`:core:wearable` 新增 `arbitration/` 包，**纯 Kotlin、零 Android 依赖、不依赖 `core:location`** ⇒ 可 JVM 单测，**48 条**）：① **数据类** `MetricClass`（13 项）+ `MetricFamily`（共享量 / 设备属性）—— **不复用也不修改** `domain.HealthCapability`（能力 =「设备声称能报什么」，数据类 =「这个量归哪条仲裁规则」，两件事）；② **源身份** `DataSourceRef`（kind / vendorId / deviceId / deviceName / channel / displayName）+ `DataSourceId`（稳定 wire 标识 + `fromWire` 反解）—— ⚠ **手机侧有多条传感器链**（气压计 / 计步器 / GPS / 融合海拔），只按「设备」分会把它们混成一个源 ⇒ 源身份必须带 `channel`；③ **规则模型** `ArbitrationRule`（metric / strategy / priority / sourcePreference / switchDebounceMs / minHoldMs / freezeOnFirstValid / fusionAllowed）+ `ArbitrationStrategy`（`FALLBACK` / `MEDIAN_FUSE` / `EXCLUSIVE` / `PER_DEVICE`）+ `SourcePreference`；④ **输出模型** `ArbitratedValue` —— **必带来源**（样本级 / 数据类级 / 切换事件三个粒度），`value = null` **绝不写 0 冒充**（PRD 红线）；⑤ **缺省规则表** `DefaultArbitrationRules` —— **逐条照抄**设计文档 §5.1（心率 10 s / 60 s、血氧 30 s / 120 s、体温 60 s / 120 s、压力 120 s / 300 s、睡眠 `EXCLUSIVE`、电量 / 设备信息 `PER_DEVICE`、**气压 / 海拔 / 配速 / 速度 = 手机优先**、**爬升 / 步数 = 整个记录期冻结源 + 禁止融合**）；⑥ **仲裁引擎** `ArbitrationEngine.arbitrate(metric, candidates, rule, nowMs, state)` —— **纯同步函数、时间一律由参数传入**（不读系统时钟 ⇒ 可确定复现），实现 `switchDebounceMs`（掉线判定）/ `minHoldMs`（切换后最少保持，防抖）/ `freezeOnFirstValid`（记录期锁源）/ 中位数融合 / `PER_DEVICE` 按设备分组不合并 | ① **「所有对外显示 / 落库的量都是唯一出口」**（所有者 2026-11-18 指示）⇒ 仲裁必须先有**规则模型**再谈接线；② **缺省优先级不能写死 deviceId** —— 真机实测**目标手机没有气压计** ⇒「手机气压计」这个候选源在该设备上**不存在** ⇒ 用**类别偏好** `SourcePreference`（`WEARABLE_ONLY` / `WEARABLE_FIRST` / `PHONE_FIRST` / `NONE`）表达，由引擎在**当次实际存在的候选源集合**上排序；③ **既有链一律不重算**（D-37）—— `StepSourcePlan` / `AltitudeFuser` / GPS 链的输出作为「手机侧候选源」进仲裁，仲裁**只选源、不碰公式**；④ **滞回是「对外无感」的关键** —— 没有 `switchDebounceMs` / `minHoldMs`，两台设备上报周期交错会让数值来回跳变，外部又得处理复合问题；⑤ **G2 红线**：融合**默认关**且**只允许中位数**，绝不做算术平均（误差不独立，平均不降噪只增不可解释性）；⑥ **可累加量（步数 / 爬升）必须锁源** —— 中途换源会让累计值跳变，且**两源相加 = 重复计数** | **PRD 已回改 v1.34**（`F-WEAR-22`~`30`，§13 计数 334 → 343）；本条是 **A1（纯逻辑核心）**，**A2 起的接线（手机链 / 设备源喂入仲裁、`health_sample` 来源列、设置页「数据仲裁」子页）尚未做** ⇒ **用户可见的规则设置入口还不存在** |
| D-102 | **HiChain 身份标签改用本 App 自己的 `appId`（并把「身份」做成可注入）**：① 新增 `HuaweiIdentity(appId, serviceType)`（`DEFAULT` = 我们的、`OFFICIAL` = 官方的），0x0128 的四个请求帧构造器与 `firstPairFields` 接受 `identity` 参数（默认 `DEFAULT`）；② `APP_ID` 由 `com.huawei.health` 改为 **`com.gohiking.app`**，`SERVICE_TYPE`（**== `groupId`**）随之改为 `SHA256("health_group_name|com.gohiking.app")` = `88EB5D50…D2103`；③ 与真机抓包**逐字节**比对的一致性测试显式传 `HuaweiIdentity.OFFICIAL`（**协议字段一个字没改**，变的只是「我们是谁」）；④ 新增单测钉死公式 `groupId == SHA256(groupName + "\|" + appId)` 与「**不得与官方 App 共用同一分组**」 | ① **分组是身份的函数**：HiChain3 用「分组」把设备与多个 peer 关联，`groupId = SHA256("health_group_name|" + appId)` ⇒ 用官方的 appId ＝ **往华为运动健康已经拥有的那个分组里塞自己** ⇒ 表侧把 op=0x01 首配请求**静默丢弃**（实测：表 90 s 内一个字节不回）。② 用我们自己的 appId ⇒ 拿到**自己的分组**，与官方 App **共存**（HiChain3 的设计本意就是「一组设备可被多个 peer 共享」）—— 这正是 EVIDENCE §4.3 早已登记、却一直没处置的那句「**向手表声明自己是官方 App…使用前需自行评估**」。③ **身份 ≠ 协议**：把身份做成可注入 ⇒ 一致性测试仍能与真机抓包**逐字节**比对（守住 D-84「协议事实必须用真实帧复核」），生产又不必冒充官方 App | **不影响 PRD 需求正文（实现层）**；⚠ **L3 真机验证仍待做**（本条尚未真机复测） |
| D-100 | **华为握手流程对齐官方 App（peer 身份加盐 + 补 0x0116 + 顺序修正）**：① **peer 身份加盐** —— `authId` 由 `SHA-256(ANDROID_ID)` 改为 `SHA-256(ANDROID_ID + "gohiking")`；② **补 0x0116 QueryAvailable**（官方握手的第 2 步，做成**软步骤**：等 5 s，不答就继续，**不卡死**流程）；③ **0x012C 挪到 0x0133 之后**（官方 op=1 顺序：`0x0101 → 0x0116 → 0x0133 → 0x012C → 0x0128`）；④ 新增 `HuaweiQueryAvailable`（请求帧 = 命令字 + TLV `0x01` 空值；响应 TLV `0x01` = `check_available_status`，取值 `0`/`1`/`-1`）；⑤ 新增 `HuaweiDeviceAuthFrameTest`（7 条）把 **0x0128 帧的结构不变式**钉死：TLV 顺序 `01/02/03`、**TLV2 = 模块类型**（op=1 ⇒ `1` group-manage、op=2 ⇒ `2` device-auth）、JSON 顶层键序（op=1 带 9 个首配附加字段）、JSON 以 NUL 结尾、`serviceType == groupId == SHA256("health_group_name\|com.huawei.health")` 大写；⑥ 新增 `HuaweiLocalIdentityTest`（4 条）钉死「加盐」并防止它被删 | ① **peer 身份撞车（真机抓包实证）**：抓包里华为运动健康发的 step1 请求 `peerAuthId = 365ef28a15e17329`，而我们**不加盐**的 `SHA-256(ANDROID_ID)` 前 16 位**恰好也是这个值** ⇒ 这台设备上 `ANDROID_ID` **未按应用签名隔离** ⇒ 两个 App 算出**同一个** peer 身份 ⇒ 表那边该 peer 已绑着运动健康，我们再拿它发「首配」⇒ **状态自相矛盾 ⇒ 表静默丢弃**（实测 op=0x01 时表 90 s 内一个字节不回）。② **0x0116 缺失**（2026-11-18 反编译实证）：官方链是 `0x0101 → 0x0116 → 0x0133 → [0x012C] → 0x0128`，我们此前**漏发 0x0116** 且把 0x012C 放在 0x0133 之前。③ 做成**软步骤**是因为我们**不能确定**这台表一定会答 0x0116 ⇒ 不能因为它不答就把整条握手卡死。④ 帧结构不变式用测试钉死：协议字节**必须用真实帧复核**（D-84 的纪律），不能靠「读代码觉得对」 | **不影响 PRD 需求正文（实现层）**；协议规格 `huawei-protocol-spec.md` §1.1/§4/§7.3 同步；⚠ **L3 真机验证仍待做**（本条是「按官方实现对齐」的修复，尚未真机复测） |
| D-101 | **设备列表的连接状态改成「三态诚实口径」，不再把「不知道」说成「离线」**：① `DeviceLinkResolver.isLinked(...)`（二值）→ **`classify(...)`（三态）**：`CONNECTED`（有实时证据）/ `UNCONFIRMED`（无实时证据）/ `OFFLINE`（有断开证据）；② 弱证据（「本 App 此前连过」）**不参与任何分组判定**，只被原样带出做界面提示；③ 界面三组：**已连接**（平铺）→ **连接状态未确认**（平铺，行内带「未确认」徽标 + 组下一行说明）→ **离线设备（N）**（**折叠、默认收起**，展开才有一行判定依据说明）；④ 文案 700 → **704 键**（中英对齐，`checkStringKeys` 通过）；⑤ `DeviceLinkResolverTest` 4 → **8 条**（三态口径） | ① **真机反馈：系统蓝牙显示手表「已连接」，我们的界面却写「离线」** —— 这是**假陈述**。根因：华为手表走**经典蓝牙 RFCOMM**，而系统**没有公开的 SPP profile 常量** ⇒ `getDevicesMatchingConnectionStates(GATT, …)` 只覆盖 LE（实测该表**没有** LE 链路）⇒ **BR/EDR 链路状态公开 API 查不到**；已核实 `BLUETOOTH_CONNECT` 权限**是授予的**、表在系统里是 `[ DUAL ]` ⇒ **不是权限问题、不是设备问题，是 API 的硬限制**。② 既有二值判定在 `UNKNOWN`（无实时证据）时返回 `appConnectedBefore` ⇒ 我们从没成功连过 ⇒ 判成「离线」⇒ **把「不知道」说成了「离线」**。③ 纪律：**无源可用时输出空、绝不输出 0**（PRD 红线）在**状态显示**上同样适用 ⇒ 不知道就写「未确认」，并告诉用户「以手机设置里的蓝牙状态为准」 | **不影响 PRD 需求正文（实现层）**；PRD 仍 v1.34 |
| D-103 | **华为 op=1 首配报文按「真机验证过的实现」逐字节重写**：① `APP_ID` / `SERVICE_TYPE` **回退成官方**（`com.huawei.health` / `7B0BC0CB…E989`）—— 实测证实「用自有 appId」是**错的**（表侧弹的是**未绑定横幅**、不是给我们的确认框 ⇒ 表仍在忽略我们 ⇒ 而「用自己包名 ⇒ groupId 必变 ⇒ watch 的 group 服务对不上」）；② **op=1 的 payload 去掉 `pkgName`/`serviceType`/`keyLength`、外层去掉 `isDeviceLevel`**（我们此前**复用了 op=2 的形态** ⇒ 表侧走错分支 ⇒ **静默丢弃**）；③ `requestId` 改为**毫秒时间戳**（JSON 十进制串 + TLV3 8 字节大端）；④ op=1 的 JSON TLV **不带 NUL 结尾**（op=2 带）；⑤ 新增 `HuaweiHiChainFirstPairGoldenTest`（**10 条**）作**尺子**：op=1 step1 的 JSON 必须 **671 B** / TLV **687 B** / 帧体 **689 B** | ① 「静默」是这个形态差异造成的（此前 11 项排查里的最后一项）；② 三个独立实现互相印证、其中**一个在 GT 3 Pro 上真机跑通**（走 BR/RFCOMM）⇒ 照抄它而不是自创；③ **671/687/689 这三个数字是外部实现独立复算出来的** ⇒ 写成**逐字节黄金测试** ⇒ 以后改报文**不必再装机试错** |
| D-104 | **HiChain token 的 `authId` 拼接次序订正 + pin 的 hex 大写优先**：① `HuaweiMessageOrder` 增 `PEER_SELF_SELF_AUTH_THEN_PEER_AUTH`（**真机验证值**：`randPeer‖randSelf‖authIdSelf‖authIdPeer`）并置于枚举首位；② 派生时**同时试 pin 的十六进制大写与小写** —— 实测 pin 是**每会话随机的 3 个二进制字节**（两轮分别 `11 15 05` / `46 85 10`）⇒ 其 hex **约 83% 概率含 a-f** ⇒ 大小写会得出**不同的 SHA-256** | ① 第三方规格在 authId 次序上**写反了**（规格 `…‖authIdPeer‖authIdSelf`，真机是**本机在前**）⇒ 此前只试了两种顺序、恰好都漏 ⇒ 长期 `token=MISMATCH`；② 修正后**真机 `token=OK`** ⇒ **KDF 链被真机逐字节验证**（= L3 判据本身） |
| D-105 | **step2 改发「客户端视角」的 token + 按错误码逐个重试候选次序**：① 新增 `HuaweiClientTokenOrder`（主选 = 服务端顺序的**镜像** `randSelf‖randPeer‖authIdPeer‖authIdSelf`，另备 3 种）；② `HuaweiSessionKeys` 增 `clientToken` + `clientTokenCandidates`；③ 握手 step2 **逐个候选重试**（表回**错误帧**时换下一个）；④ 新增 `HuaweiHiChain.errorCodeOf(frame)` 取 `payload.errorCode` / `groupErrorMsg` | ① **服务端与客户端算的是两个不同的 token**（native：`IsoServerGenRandomAndToken` vs `IsoClientCheckAndGenToken`；两边各自按「自己=self、对端=peer」拼 message）⇒ 把表给的那个原样回填 = **方向反了** ⇒ 表用客户端视角重算 ⇒ 回 `HC_ERR_PROOF_NOT_MATCH (0x4006)`；② **错误码来自 OpenHarmony 官方错误码表**（`device_auth_defines.h`）⇒ `0x4006` 明确是「**proof 不匹配**」而**不是** `PSK`/`AUTH_TOKEN` ⇒ 反证 PSK 正确、错的是 token；③ 候选重试 ⇒ **一轮真机就能把次序试完**，不必为每次试错装机 |
| D-106 | **首次连接的前置条件与引导文案（对应 PRD v1.35 / `F-WEAR-31` / `F-WEAR-32`）**：设备**已被厂商官方 App 绑定**时，本 App 的首配请求会被**手表静默丢弃**（表一个字节都不回、不弹确认、界面只显示「连接失败」）⇒ 连接失败且原因为「被官方 App 占用 / 分组冲突」时，**必须给出可操作的解绑指引**（去哪个 App、点哪里），**不得反复自动重试**、**不得只显示「连接失败」**；配对页提供「**首次连接须知**」说明（为什么解绑 / 各厂商步骤 / 解绑后数据互不影响），**中英双语、按厂商给文案** | ① 这是一条**产品必须承担的前置条件**，不是「我们做不到」—— 厂商设备的绑定归官方 App 所有（设备侧分组），本 App 只能请用户先解绑，再以**自有 peer 身份**建立**自己的**分组（两边数据互不影响）；② 典型**沉默失败**：不报错、不崩溃、门禁全绿，只是永远连不上 ⇒ 用户侧必须给**可操作**的下一步；③ **不自动重试**：对端已明确拒绝时重复连接无意义，只会白等超时 |
| D-107 | **首配失败给出「厂商解绑指引」+「首次连接须知」；主动重试绕过失败负缓存**（PRD v1.35 `F-WEAR-31` / `F-WEAR-32`）：① 新增 `core/wearable/driver/bt/VendorUnbindGuide.kt`（**系统事实层**：`vendorId` / 设备名 → 厂商键 + 官方 App 包名，**不产文案**）；② 新增 `feature/settings/WearUnbindGuide.kt`（UI 层：厂商键 → 文案资源映射 + 跳转）；③ 配对页**顶部**一条**默认收起**的「首次连接须知」（展开含为什么解绑 / 各厂商步骤 / 两边数据互不影响）；④ 失败态在**原因短句之下**加一张**解绑指引卡**（中性标题 + 按厂商正文 + 步骤 + 「去解绑」跳官方 App + 「重试连接」）；⑤ **官方 App 未装 ⇒ 主按钮置灰 + 说明**（不给点了没反应的按钮），跳转只到官方 App 首页（不做深链）；⑥ `feature/settings` 清单补 `<queries><package com.huawei.health/></queries>`（Android 11+ 包可见性，库清单合并已验证）；⑦ **失败负缓存可作废**：`HealthDriverRegistry.invalidateFailure(address)` + `HealthRepository.invalidateConnectCache(device)`，**用户主动点「重试」时先作废** ⇒ 点一下就**真的重新连** | ① 负缓存是**防手抖连点**的（一次探测要逐个驱动试、每个传输层 8 s 超时），**不是**用来阻止用户**主动**重试 ⇒ 不作废它，PRD §6.11.5 写的「去官方 App 解绑后**回到本 App 一键重试**」会被挡 60 s ⇒ **PRD 与实现必须一致**；② 识别口径**诚实降级**：候选设备**尚未认领**（`vendorId` 恒为 null）⇒ 只能靠**设备名**认厂商，且只认厂商名本身（不认 `watch`/`band` 这类通用词）⇒ 用户把设备改名会落到通用文案（不硬套）；③ 文案**不断言原因** —— 我们**无法区分**「被官方 App 占用」与「设备无响应」（表两种情况都是「一个字节都不回」）⇒ 标题与正文只说「需要先做一步」；④ **识别不到厂商时只给「重试」**，不给死按钮 | **不影响 PRD 需求正文**（PRD 已升 v1.35）；PRD `F-WEAR-31` / `F-WEAR-32` |
| D-108 | **HiChain 首配的 step3 / step4 与「绑完再认证一次」照抄 OpenHarmony 官方实现**：① step3 —— `challenge`(16 B，**本地生成**，不来自响应) + `nonce3`(12 B 随机) ⇒ `encData = AES-256-GCM(key=sessionKey, iv=nonce3, **aad="hichain_iso_exchange"**, plain=challenge)` = ct(16)‖tag(16) = **32 B**（**tag 在尾部、IV 不拼进密文**）；② step3 响应（message=0x8003）⇒ `encAuthToken`(48 B) 用**同一个 challenge 作二进制 aad**解出 **authCode(32 B 长期密钥)**；③ step4 —— `encResult = AES-256-GCM(key=sessionKey, iv=nonce4(12 B 随机), **aad="hichain_iso_result"**, plain=00 00 00 00)` = ct(4)‖tag(16) = **20 B**（⚠ **不是** `HMAC(psk, nonce‖returnCodeMac)` —— 那是错的）；④ **step4 没有服务端响应** ⇒ 发完即视为成功（短等、收到错误帧才算失败）；⑤ **首配（op=1）不产出 dataKey**（官方 `OP_BIND` 时 `keyLen=0`）⇒ 绑完**再跑一次 op=2**（`0x11→0x12→0x13`），其 **PSK = `HMAC-SHA256(authCode, seed)`**（authCode 充当「PSK 别名」），`sessionKey = HKDF(psk_op2, salt=randSelf‖randPeer, "hichain_iso_session_key", 32)`、`dataKey = HKDF(ikm=sessionKey, 同 salt, "hichain_return_key", 32)`（⚠ **IKM 是 sessionKey，不是 psk**）；⑥ `HuaweiCrypto` 增**支持 aad 的 GCM** 封装（不破坏既有调用方）；⑦ 新增 `HuaweiIsoExchangeTest` | ① **HiChain3 的官方参考实现就是 OpenHarmony 的 `device_auth`**（Apache-2.0）⇒ 协议级算法**不必再猜**，直接照抄源码（错误码表、两个 token 视角、step3/step4 的密钥·IV·aad·明文·输出布局全部有源码可依）；② 此前 step3 失败的真因：我们发的 **`encData` 是空的** ⇒ 表解不开 ⇒ 回 `errorCode=1`；③ 此前 step4 的 `encResult` 算法**整个是错的**（长度 20 恰好蒙对，但算法不是 HMAC）⇒ 换成 GCM |
| D-109 | **设备能力集合可扩展 + 界面按「指标全集」呈现 + 健康数据常态采集（2026-11-18 所有者三条指示）**：① `HealthCapability` 由 4 项扩为 **7 项**（加 `SLEEP` / `STRESS` / `TEMPERATURE` / `STEPS`）—— **不同硬件能报的指标不同**，集合**可扩展**，未知值降级不崩；⚠ **步数是设备能力而非冗余**（场景：「**手机没有随身携带，但手表/戒指一直戴着**」⇒ 只有设备有步数）⇒ **手机计步链降级为「手机侧候选源」**，与设备步数**一起进仲裁**（缺省设备 > 手机；可累加量记录期冻结）⇒ **行程步数 = 仲裁选中的那一个值**（**仍是一份口径**，D-37 不破），来源可标注；⚠ 距离/卡路里**暂不**纳入设备能力（仲裁层尚无对应数据类）；② 界面按**指标全集**（仲裁层 `MetricClass` 13 项，**直接复用、不另写清单**）渲染：**有数据的项直接显示**（数值 + 来源）、**无数据的项默认收起**（可手动展开，展开显示「无数据」）、**只有整个健康链路不可用时整块才不出现**；③ **健康数据常态采集**（不限于运动期间）⇒ `health_sample.tripId` 改**可空**（`null` = 常态样本；**可空列不参与外键检查** ⇒ 删行程不动常态样本）⇒ **一张表覆盖两用**；④ **常态样本不设保留期、一直保存**（代价：约 8600 条/指标/天，导出与备份体积随之增长）；⑤ 底部主导航 4 → **5 个 Tab**（新增「健康」）+ 新增 **P-25 健康数据页** | ① 所有者明确「不同的硬件能获取不同的指标，应该也不同才对」⇒ 原「固定 4 项能力」是**写窄了**；② 「界面列全集 + 采集不到显示无数据 + 显示来源」⇒ **仲裁模块本来的设计**（`MetricClass` 13 项 + `ArbitratedValue.source`）正好覆盖，**不必新造机制**；③ 「随时记录」⇒ 原口径「健康数据只挂运动记录」被**推翻** ⇒ `tripId` 必须可空，否则常态数据无处安放（v7 未发布 ⇒ 改表零成本）；④ ⚠ **Android 后台持续蓝牙采集必须走前台服务 + 常驻通知**（否则系统会杀）⇒ 这是「随时记录」的**必要代价**，已写进 PRD | **PRD 已升 v1.36 / v1.37**（`F-WEAR-16` / `25` 口径订正 + `F-WEAR-33`~`37` 新增；§13 重算 **350** 条：P0 184 / P1 145 / P2 21）；数据层来源两列见 `F-WEAR-25` / §7.1 |
| D-110 | **华为首配产出的长期密钥（authCode）持久化 ⇒ 重连只跑 op=0x02**：① `core:datastore` 新增 `wearDeviceAuthCode`（32 B ⇒ 64 hex；**只存本机、不导出、不上传**、**不在备份白名单**、换设备/解绑一并清掉；`AppSettings.toString()` **覆写脱敏**，密钥不进日志）；② 编排层（`core:data`）持有凭据读写：新增 `DeviceCredentialSource` 接口（**放 `core:wearable`，驱动侧**）+ `DatastoreDeviceCredentialSource` 实现（**放 `core:data`，编排侧**）⇒ `core:wearable` **不反向依赖 `core:datastore`**、密钥也**不进 `HealthDevice` 领域模型**；③ `HuaweiHandshake` 新增 `knownAuthCode` ⇒ `shouldRunFirstPair() = (op==FIRST_PAIR && knownAuthCode == null)` ⇒ **有凭据 ⇒ 跳过 op=0x01、只跑 op=0x02**（PSK = `HMAC(authCode, seed)`），**op=0x01 的报文形态一字未改**；④ `DeviceSession.issuedCredential`（默认 null ⇒ 其他厂商驱动零改动）把新签发的凭据交给编排层落盘；⑤ 凭据失效自愈（PRD `F-WEAR-31`）：op=0x02 认证失败 ⇒ **作废本机凭据并回落 op=0x01 重试一次**（仅一次），仍失败再走解绑指引 | ① **每次连接都重跑首配必然失败** —— 表侧 native 明写「**The peer device already exists in the group!**」⇒ 重连必须能只走 op=0x02；② 长期密钥是**唯一**能让重连不必重新首配的东西（首配要表侧弹确认，**用户不可能每次重连都去表上点**）；③ **编排层持有凭据、驱动只拿不透明对象** ⇒ 密钥的读写责任清晰、`core:wearable` 的依赖方向不破（D-89 的纪律）；④ 存盘失败**不阻断**已建立的连接（连接已成功，不能因存盘失败判失败）⇒ 代价是下次重连会再跑首配 ⇒ **正是 ⑤ 的自愈规则要兜的**；⑤ ⚠ **凭据是明文存盘**（仓库无密钥托管设施 ⇒ 基线为「Android 文件级加密 + 应用沙箱」）—— 引入 Keystore 托管属**架构决策**，单独做 | **不影响 PRD 需求正文**（实现层）；PRD `F-WEAR-31` 已补「凭据失效自愈」条款 |

| D-111 | **「账号下发」与「关联收尾」按反编译 + 抓包实证订正**（2026-11-18）：① **命令字订正** —— 账号下发是 **`0x1A/0x01`**（源码 `msc.java` / TAG `HwGetAccountIdUtil`），**不是**我们原先写的 `0x1A/0x05`；`0x1A05` 另有其人（**定制化握手消息**，载荷未确认 ⇒ 只留常量 + 注释，不编载荷）；payload = `TLV{tag=0x01, len(1字节), value=账号字符串的 UTF-8 字节}`（**value 是原始字节，不是 hex 串**）。② **账号语义** = **HMS Account 的 `uid`**（App 内叫 `huid`），**长度不固定**（抓包实测那次仅 **9 个字符**）⇒ **废掉「17 位数字」口径**；新增 `HuaweiAccountId` 校验器（trim + 长度 4~32 + 拒绝 `0` / `0000000000` / `com.huawei.health`），**不是手机号**、**原样透传**。③ **空账号不下发** —— 官方拿不到账号时**根本不发** `0x1A/0x01` ⇒ 废掉我们「发单字节 `0x00`」的做法（可能被表理解为「清空账号/解绑」）；**未录入不阻断其余关联收尾**。④ **新增命令** `0x1A/0x06`（确认，`7F 04 000186A0`）、`0x013D`（查表状态，`01 00`）、`0x0135`（语义未知 ⇒ 只常量）。⑤ **`0x013E` 载荷订正** —— 原实现三个 TLV 全 `0x00`（**relationShip=0 不在官方值域**）⇒ 改为 TLV1=relationShip（**1=主 / 2=辅**）、TLV2=deviceName（长度字段宽度做成**公开常量**，真机拒收时改一处）、TLV3=0。⑥ **官方时序**（抓包 phone→watch）：`0x0107 → 0x0105 → 0x0102 → 0x0103 → 0x0137 → 0x1A05 → 0x0131 → 0x0135 → 0x013E → 0x013D` ⇒ **能力查询 `0x0103` 在握手终结 `0x0137` 之前**。⑦ **结果码口径** = **首个 TLV tag `0x7F`，值 100000 = 成功** | ① 旧结论（「账号 = 17 位数字」「命令 = `0x1A05`」「空账号发 `0x00`」）来自 native 混淆常量的推导，**被反编译源码与抓包双向推翻** ⇒ 宁可改代码也不将错就错；② 账号是**表侧会校验的字段**（官方资源有「配对时账号不一致」文案）⇒ 很可能是**离开配对界面的必要条件之一**，但**表固件不在手上** ⇒ 只能标为**推断**，先按「可绕过」设计（先跑不含账号的关联收尾）；③ 账号是**敏感凭据** ⇒ 与长期密钥同等处置（只存本机、不导出、不上传、不进日志）；④ ⚠ **用户在运动健康 App 内看不到、抄不到账号**（只在 HTTP 头 / DB key / 云端参数里）⇒ 手动录入需要**外部途径** ⇒ 真正的解法是 **HMS 登录**（需 AGC 前置，排在后面） | **PRD `F-WEAR-38` 已按新事实订正**（v1.39，需求总数 351 不变）；协议事实落 `EVIDENCE.md` §3.14 |

| D-112 | **协议事实二次订正（2026-11-18 晚，第二轮反编译 + 抓包对拍）** —— 推翻 D-111 的三处：① **账号命令身份**：`0x1A05` = **`SendAccountToDeviceCommand`**（`mrj.java`，TAG `"1A05"`）⇒ **它才是握手收尾阶段的账号下发**，走 `cmdVar.e(byteBuffer)`（不经 `DeviceCommand` ⇒ grep `setServiceID(26)` 找不到它，这是上一轮漏掉的原因）；`0x1A01` 是**登录后**的账号下发（`msc.java`）。⇒ **两条命令都发账号，阶段不同。** ② **空账号语义反转**：`0x1A01` 空 ⇒ 不发；**`0x1A05` 空 ⇒ 照发**（空账号形态 `1A 05 01 00 03 01 01`）⇒ **账号从「前置」降级为「可选增强」** ⇒ **产品侧不必等 HMS uid 就能跑关联收尾**（这是本轮最重要的产品结论）。③ **`ego.d(int)` 是 VarInt**（`ego.java:161-163`）**不是定长 BE** ⇒ `0x013E` 的 TLV2 长度用**仓库现成的 VarInt TLV 构造器**即可，**不需要**手写定长长度字段 ⇒ 上一轮引入的 `PRIMARY_DEVICE_NAME_LENGTH_BYTES` 常量与 `tlvWithFixedLength()` 私有函数**应删除**。**算术自洽校验**：官方明文 33 B ⇒ 设备名 N=25 字符 + varintLen=1 ✔（定长假设得出 N=12.5 非整数 ⇒ 被证伪）⇒ **这条校验要写进单测注释**（防止后人再按定长改回去）。④ **账号长度重算**：上一轮「9 字符」是按 `0x1A01` 公式算的，不成立；按 `0x1A05` 结构（`7 + N = 20`）⇒ **N = 13** ⇒ **仍然不固定** ⇒ 「禁止写死长度」不变。⑤ **KDF 彻底破译**（我们那台表）：**pin = 6 位数字**（`468510`）；`token` 的四种排列实测：**服务端视角**（`RP‖RS‖AS‖AP`）命中表给的 step1 token，**客户端视角**（`RS‖RP‖AP‖AS`）才是 step2 该发的 ⇒ ⚠ **仓库已实现该区分**（`HuaweiSessionKeys.clientToken` / `clientTokenCandidates` / `HuaweiClientTokenOrder`）⇒ **无需再改**（上一轮日志的 `token=MISMATCH` 是当时的方向错误，已修）。⑥ **二维码之谜有解**：手表二维码里的 `r=633349` **同为 6 位数字** ⇒ 🟡 **它极可能就是 HiChain 配对码本身**（而我们能从 `0x012C` 直接拿到）⇒ **用户永远不需要手输配对码**。⑦ **补三条命令**：`0x0135` = `01 01 01`（设备设置开关，具体开关未找到）、`0x0723` = `01 04 00 00 00 01`（下发新静息心率能力）、`0x0729` = 6 个 3 字节 TLV 共 18 B（顺序 `01│02│06│03│04│05`，中高强度心率区间预置值）⇒ ⚠ 三者**实测字节数均与官方抓包吻合**；`0x0723`/`0x0729` **不是「开测量」**而是「告诉表本机支持什么」。⑧ **结果码口径**：**首个 TLV tag `0x7F`** = 结果码，**100000 = 成功** | ① 上一轮三轮结论都建立在「grep `setServiceID` 找不到 ⇒ 没有构造点」上 ⇒ **这个推理本身是错的**（`0x1A05` 走的不是 `DeviceCommand`）⇒ **教训：反编译里「搜不到」必须先证明「该走的路径没走」**；② 空账号语义**两条命令不一致**是官方自己的历史包袱 ⇒ 我们**按各自命令分别对齐**，不能互相类推；③ VarInt vs 定长这类**字节宽度**必须有**算术自洽校验**兜底（33 B 那帧是唯一判据）⇒ 已写进单测注释；④ KDF 破译的**最大价值不是账号**，而是**证明了 pin 是 6 位数字** ⇒ 用户的「输入 17 位账号 ID」这条路**整个是伪需求** | **PRD `F-WEAR-38` 已按新事实二次订正（v1.40，需求总数 351 不变）**；协议事实落 `EVIDENCE.md` §3.14 ⑦~⑩ |

| D-125 | **睡眠的区间仲裁 + 读侧融合 + 生产侧按「连通分量」分组**（2026-11-20；PRD v1.68 `F-WEAR-44` ㊱，所有者三条裁定）—— **① 睡眠不进数值仲裁** —— 数值仲裁的「独占（EXCLUSIVE）」= **只认一个源** ⇒ 会把**第二个来源的睡眠整段丢掉** ⇒ 睡眠走**自己的区间仲裁** `mergeSleepNights`（`core:wearable`，纯函数）：**不冲突 ⇒ 各按各的**（并集，**一段都不许丢**）/ **冲突 ⇒ 按阶段优先级取更深的**（深睡 > 浅睡 > 快速眼动 > 清醒；⚠ 「无阶段」= 最低档 ⇒ 让位）/ **多源阶段不同 ⇒ 拆分成更细的阶段再融合**（切点 = 各分段端点）⇒ 核心算法 = **时间连通分量 → 分量内切片 → 逐片择优**；⚠ **确定性**：同样输入 ⇒ 同样输出、**与输入顺序无关**。**② ⚠ 不再按归属日归并** —— 旧实现把「同归属日的多个分量」合成一夜，其存在的**唯一理由**是旧的「（归属日，来源）」去重键 ⇒ 键一改，**一个连通分量 = 一夜**（夜间觉 / 白天补觉各算一夜）⇒ **空夜直接丢弃**（无合法段的夜区间读永远读不到 ⇒ 落库/读出都是死行）。**③ ⚠ 生产侧必须也按连通分量分组** —— 原实现按「分段开始时刻的本地日期」分组 ⇒ 一夜中间醒一次（23:10–00:30 + 01:00–07:00）会被切成**两夜** ⇒ 库里一行 ≠ 物理夜 ⇒ 新增 `groupByConnectedComponent`（判据与 merger 的连通分量**完全一致**：重叠**或相接**）⇒ `localDate` 仍取**分量首段起点**的本地日期（既有归属口径不变）。**④ 读侧融合窗口规则（最易实现错的一步）** —— 选中日 `D` ⇒ 读窗口 `[localMidnight(D-1), localMidnight(D+1))` ⇒ 融合 ⇒ **按「醒来时刻落在 D」** 把分量归属到 `D`（夜间觉 23:10(D-1)→07:05(D) 归 D ✓；白天补觉 13:00(D)→14:00(D) 归 D ✓；23:10(D)→07:05(D+1) 归 D+1 ✓）⇒ 指标行 = 归 D 的各分量时长**之和**；图 = 归 D 的各分量**全部段**画在**一条时间轴**上，域 = [最早入睡, 最晚醒来] ⇒ **两端标注与图域逐字一致**（不撒谎）；⚠ 归 D 用**当前偏移**（页面语义 = 用户心里的「今天」），**渲染时钟**用**那一夜自己的偏移**（历史不被改时区篡改）。**⑤ ⚠ 落库值 ≠ 界面值** —— 库里 `totalSleepMs` = **该源自己**各段之和（**未去重**）；界面显示 = **融合后的并集长度**（多源重叠时**两者不等**）⇒ ⇒ **界面只显示融合值**，绝不显示某一源的值。**⑥ 阶段图例不按来源着色** —— 睡眠图的**色是阶段色**（深睡/浅睡/REM/清醒/睡眠中，⚠ **REM 置灰与否由数据决定**：产不出 ⇒ 灰 +「不可得」；产得出 ⇒ 不灰），页级来源图例**不含睡眠** ⇒ ⇒ `SleepSegment` **不加** `sourceId`（否则要再动一次 DDL ⇒ 徒增 v11 风险） | **PRD v1.68**（`F-WEAR-44` ㊱；需求总数 **363** 不变） |
| D-126 | **协议级截止时间机制（PRD `F-WEAR-50` ②③④⑤）**（2026-11-21）：通用层新建**厂商无关**的 `driver/deadline/ProtocolDeadline.kt` —— ① **自有守护定时线程**（`ScheduledExecutorService`，线程名 `wearable-protocol-deadline`；**不挂** `kotlinx.coroutines.DefaultExecutor`，避免第三方 SDK 卡住那根线程时全 App 超时一起失效）；② **墙钟预算自检**（只读时钟 `nowNs`；预算已耗尽 ⇒ 立刻放弃并打 WARN）；③ **自证日志**（「实际等了 X ms（预算 Y ms）」+ 超预算 WARN ⇒ 真机一眼分清「表没回包」与「定时器没被调度」）；④ **可注入**（时钟 / 预算 / 截止时间实例）⇒ 单测能换虚拟时钟。⚠ 厂商侧原 `HuaweiDeadline` 已改为 `typealias HuaweiDeadline = ProtocolDeadline`、`ScheduledHuaweiDeadline = ScheduledProtocolDeadline`（**两份实现去重**，成员名刻意保持一致以便机械迁移）。调用点：`driver/ble/AndroidBleGattClient.kt`、`driver/rfcomm/AndroidRfcommTransport.kt`、`driver/standard/StandardHrsDriver.kt`、`driver/jring/AndroidBleRingTransport.kt`、`driver/jring/JringHealthLink.kt` | 审查修复 STD-3-03 / SPC-3-02 / STD-3-11 |
| D-127 | **睡眠阶段自算算法与全部阈值 / 权重参数**（2026-11-21）：`sleep/SleepStageCalibration.kt` 逐条登记 —— 深度方向（值越大越深睡）、标量区间（0..100，0 = 无标定）、权重公式、醒 / 睡阈值、浅 / 深阈值、HR / RR 合理区间、平滑窗长度、峰阈值、动态范围、覆盖率下限、ACC 位掩码 / 位序 / 位极性、严格模式开关。⚠ **三条红线由代码保证**：① 默认「**未标定**」⇒ **只产出「睡眠中（深浅未分）」这一档**（`SleepStage.ASLEEP`，见 **D-148**；⚠ **不许**给「看起来合理」的默认权重 / 阈值，⚠ **也绝不产深睡 / 浅睡 / REM / 清醒** ⇒ 深浅红线未破）；② **永不产 REM**；③ **只有加速度体动位图 ⇒ 最多只分出「醒 vs 睡」两档**，深睡必须等 PPG 解压层（PRD v1.66 ㉞ ①） | 审查修复 STD-3-04 / SPC-4-04 |
| D-128 | **戒指侧睡眠解析器与其方向 / 阈值常量**（2026-11-21）：`driver/jring/sleep/RingSleepFrame.kt` 逐条登记 —— 回包码 `0x11`（已知布局）/ `0x16`（**只识别、不猜布局**）、帧长 20、15 分钟 / 帧、字段偏移 1 / 5、epoch 合理区间、切段判据、分夜判据、方向档位默认 UNKNOWN、深 / 浅阈值 80 / 1、量纲上界**未知**、⚠ **永不产 REM**（戒指只有三档）。⚠ 量纲不可比 ⇒ **不许直接搬进通用层阈值** | 审查修复 STD-3-05 |
| D-129 | **融合源身份与融合策略**（2026-11-21）：`arbitration/FusedSource.kt` 逐条登记 —— `SourceKind.FUSED`、wire `FUSED|fused||median|max|min`、`FusionMethod` 三方法（median / max / min）、`MAX_FUSE` / `MIN_FUSE` 策略、⚠ **融合缺省关**（用户显式选策略才打开）、⚠ **绝不做算术平均**（G2 红线）、⚠ **融合值身份独立**（仍报 `FUSED|…` ⇒ 不冒充任何单一来源） | 审查修复 STD-3-06 |
| D-130 | **睡眠阶段自算的生产接线**（2026-11-21，**2026-11-21 所有者裁定后定稿**）：通用层生产入口 `SleepStageResolver.resolveStagedNights(...)` —— 分夜 = **时间连通分量**、**空夜丢弃**、阶段按标定口径（⚠ **未标定 ⇒ 阶段恒 `null`**，**永不产 REM**）。⚠⭐ **表侧落库口径 = 「分钟网格级」**（所有者裁定）：`HuaweiSleepCoordinator` 已改走本入口 ⇒ 分段**按分钟切**，**相邻且同阶段的分钟会合并**（`mergeAdjacent`）⇒ 连续睡眠是**一段**；⚠ 没有 `sleep_data.bin` 时用**空解析结果**（不是退回区间级）⇒ **落库口径只有一套**，此时**没有任何特征** ⇒ 阶段恒 `null`。⚠ **「区间级 vs 分钟级」的口径冲突已由所有者裁定为「分钟级」**（原待裁定项） |
| D-131 | **华为文件传输层（service 10 / service 44 两族）**（2026-11-21）：`driver/huawei/HuaweiFileTransfer.kt` 登记 —— ① `HuaweiFileProtocolFamily { SERVICE_10, SERVICE_44 }`；② service 10 命令序列 `0x0A02 → 0x0A03 → 0x0A04 → 0x0A05 → 0x0A06`；③ service 44 首命令 `0x2C01`，**载荷复用既有 legacy 形状**（⚠ **不臆造字节**）；④ 传输参数默认 732；⑤ `0x0A01`（文件名命令）**默认关** ⇒ 生产时序不发 `0x0A01`（⚠ **已裁定（2026-11-21）**：PRD ⑳ 与 ㉓ 的字面冲突**已互相订正** —— ⑳ 是**参考时序**、㉓ 是**判定条件**（**哪条路生效由 `configureSupportCoreSleepNewFile` 决定**：bit1 = 1 ⇒ service 44 / `0x2C01`，bit1 = 0 ⇒ service 10 一族）；**默认不发 `0x0A01`**（官方 App 的睡眠取文件**不走**它）⇒ `0x0A01` 仅作**可注入开关**、默认关）；⑥ ⚠ **service 44 的块阶段命令号从未探过** ⇒ 该族**只换首命令**，块阶段**沿用已确证的 service 10 命令**；⑦ 探针**默认关**（发布版不发未确证命令）且可注入 | 审查修复 STD-1-02 / SPC-1-02 / STD-1-12 / SPC-1-08 |
| D-132 | **睡眠夜的落库出口与睡眠两表去重键**（2026-11-21）：① `SleepNightSink`（`core:wearable` → `core:data` 的**唯一**通道 + Hilt 绑定）—— ⚠ 驱动**不许** import `core:data`（方向是 `core:data → core:wearable`）⇒ 驱动只把夜**交出去**；② 睡眠两表去重键 = `(sourceId, fallAsleepAtMs)` **唯一索引** + 替换语义 + 半开区间重叠清理；③ ⚠ **归属日不是去重键**（同一天的第二段睡眠会被吞 ⇒ 数据丢失级） | 审查修复 STD-1-03 / STD-2-05 |
| D-133 | **华为账号 ID 的来源**（2026-11-21，PRD `F-WEAR-38` ①）：新增 `HuaweiAccountIdSource`（`core:wearable` 的**同步** fun interface）—— ⚠ 驱动**不依赖 datastore**（方向是 `core:data → core:wearable`）⇒ 由编排层（`:core:data` 的 `DatastoreHuaweiAccountIdSource`）实现并 `@Provides` 注入；实现用**缓存**（`@Volatile` 单字符串 + 收集 DataStore flow 刷新）⇒ **不用 `runBlocking`**（阻塞会把协议超时拖长）。⚠ **账号是敏感凭据** ⇒ 只存本机、不导出、不上传、不进日志；⚠ **未录入 ⇒ `0x1A/0x01` 不发、`0x1A/0x05` 照发空账号形态**（不编造账号）；校验口径 = `HuaweiAccountId`（trim + 长度 4~32 + 拒绝 `0` / `0000000000` / `com.huawei.health`） | 审查修复 SPC-1-04 / SPC-7-02 / STD-1-13 |
| D-134 | ⚠ **已由 D-147 取代**（2026-11-21 审查整改）—— 原登记的「窗口行去重键的唯一索引」`(capability, sourceId, windowStartMs)`（**不含归属域**）⇒ **跨域互相挡路** ⇒ 四条**静默丢数据**路径（见 **D-147** ①）⇒ ⇒ **本条作废**；现行口径 = **D-147**（键含 `tripId`，并由 `MIGRATION_11_12` 换索引）| 审查整改 **STD-6-02** / **SPC-6-02**；PRD `F-WEAR-42` ⑤ |
| D-135 | **常态与记录期的落库口径统一为「只落窗口行」**（2026-11-21，PRD `F-WEAR-42` ①③、DEV D-115 ⑦）：① `HealthSampleBuffer` 职责由「10 秒降采样留一条」改为「**按窗口聚合**」⇒ 收进来的样本**立刻**喂给 `:core:wearable` 的 `WindowAggregator`（**唯一**窗口聚合实现 ⇒ 记录期与常态链同一套窗口口径）；② 记录期**只落窗口行**（原始样本只作仲裁输入、**不落库**）；③ 四个聚合查询（`summaryOf` / `sourcesOf` / `summaryBySource` / `ambientSummaryBySource`）一律**只读窗口行**（`windowStartMs IS NOT NULL`）⇒ 原始行不与窗口行混算；④ 导出 / 导入**带窗口五列**（老备份无窗口列 ⇒ 按原始行导入，**不编造窗口值**） | 审查修复 STD-6-01 / SPC-6-01 / SPC-6-02 / SPC-6-03 |
| D-136 | **SPORT 套仲裁设置在记录期的消费点**（2026-11-21，PRD `F-WEAR-41` ①③、`F-WEAR-39` ②）：记录期改为读 `settings.arbitrationConfig(SPORT)` —— 策略 / 优先级 / 滞回 / 冻结 / 融合 / **输出颗粒度**全部真正生效（此前固定用默认规则表 ⇒ SPORT 套持久化了却零效果）。⚠ **生效时机**：设置变更 ⇒ **下一个落库窗口即生效**；**不重算历史**；⚠ 颗粒度变更 ⇒ 丢弃受影响指标的**进行中窗口**（还没落库，丢了不丢历史） | 审查修复 SPC-6-04 |
| D-137 | **协议截止时间与账号来源的「可注入开关」**（2026-11-21）：`HuaweiHealthDriver` 的三个注入点 —— ① `fileTransferProbeEnabled`（**默认关**，发布版不发未确证命令）；② `fileProtocolFamily`（service 10 / 44 可运行时切换）；③ `accountIdSource`（见 D-133）。⚠ companion 里**不再有可变字段**（原 `fileNameCommandEnabled` / `fileTransferProbeRan` 全部下沉为实例级）⇒ 符合 DEV §1.2「禁 object 单例内的可变字段」 | 审查修复 STD-1-01 / STD-1-12 |
| D-138 | **健康页的读窗口与时区口径**（2026-11-21）：读库窗口 **7 天**（`HealthViewModel` 的 `HISTORY_WINDOW_MS`）；时区偏移**可注入**（`currentTzOffsetMinutes`）⇒ 事后改时区 / 跨时区查看时，历史仍按**当时当地**的入睡时刻还原；⚠ **界面与 ViewModel 必须同一套时区口径**（不许界面另用 `ZoneId.systemDefault()`）⇒ 跨时区时「测于 HH:mm」与归属日不错位 | 审查修复 STD-5-08 / SPC-5-09 |
| D-139 | **代码审查报告（2026-11-20）整改的**所有者裁定登记**（2026-11-21）：① **睡眠落库口径 = 分钟网格级**（见 D-130）；② **日期切换是健康页统一的一个控件**（切换时每个指标的数据同时切换；睡眠图表跟随所选日、时间窗跨两天），睡眠**不做独立页、不做大字**；③ 「数据仲裁」子页**列出**睡眠条目且**可编辑**（当前只有一条睡眠规则，以后可能增加睡眠规则 ⇒ 规则表**须可扩展**；睡眠仍**不进数值仲裁引擎**，走区间仲裁）；④ 气压掉线判定 **30 s** / 压力 **120 s**（与 §6.11.3 缺省表一致；⚠ 审查报告 STD-4-12 的「120 s」结论有误）；⑤ `fusionAllowed` = **融合总闸**（PRD v1.54 ①，实现不变）；⑥ 首配 step1 超时**保持 90 s**（D-97 ②；真机「用户走到表前可能超 90 s」的顾虑登记在此，若将来真机误判 ⇒ 再补一条 D-nn 改成 180 s）；⑦ `0x0A01` 文件名命令**保持默认关**（反编译源核验的官方睡眠路径；PRD ⑳ 与 ㉓ 的字面冲突仍待订正）；⑧ service 44 的**块阶段命令号仍未探过** ⇒ 沿用已确证的 service 10 块阶段命令 |
| D-140 | **第三轮全量审阅（2026-12-01）的修复登记** —— ① **N-DATA-01（P1）**：`RecordingSession.save()` 的健康实体转换移出事务 + 失败回灌（`HealthSampleBuffer.restoreWindows` / `toWindow` 逆转换）⇒ 事务回滚后重试不再静默丢整场健康数据（上轮 V-AGG-01 drain 语义的组合副作用）；② **N-WEAR-01（P1）**：jring `RingBytes` 四读函数加 require 边界检查 + `RingResponseParser.parse` 入口收紧为帧长守卫（`RingFrameCodec.FRAME_LENGTH`）⇒ 畸形短帧不再炸样本流；③ **N-DATA-02**：stop() 落 `STOP_REQUESTED` 快照标记，恢复侧只认 RECORDING/PAUSED（不复活用户已停止的会话）；④ **N-DATA-03**：崩溃恢复反算极值按 `quality==0` 过滤，与实时链路同口径；⑤ **N-DATA-04**：导入内嵌线路 id 与 `plannedRouteId` 不一致 ⇒ 置 null + warning（不留悬空引用）；⑥ **N-DATA-05**：`MediaScanner.Result` 增 `deletionSyncSkipped` + 照片地图页一次性说明；⑦ **N-DATA-06**：`start()` 返回 Boolean，三处调用点给提示（不再静默吞点击）；⑧ **N-WEAR-02**：`readVarInt` 限 5 组 + 移位前查溢出，超限返回 null；⑨ **N-WEAR-03**：分钟块 raw hex 截断 64B；⑩ **CI 三项**（N-01 未下载到 APK 主动失败 / N-06 detektTest 注释收窄 / N-07 SDK 安装不吞失败）；⑪ **文档漂移**（N-02 DEV §7.3 指针式订正 / N-03 §7.4 集中配置口径 / N-04 CONTRIBUTING 补基线脚本 / N-05 DEV 头部上游 v1.76）；⑫ **i18n 红线推广**：plan / blindwalk / recording 十余处拼接改带参资源键 | 审阅报告 `docs/archive/GoHiking-代码审阅报告-2026-12-01.md` |
| D-124 | **睡眠两表 + 去重键订正 + 区间重叠读**（2026-11-20，所有者裁定「支持多个睡眠段、多个来源」；PRD v1.68 `F-WEAR-44` ㊱）—— **① 为什么新开两表** —— `health_sample` 的形状是「能力 + 窗口 + **标量值**」⇒ **装不下「一夜多段」；睡眠又是设备属性类 ⇒ 现有落库出口会把它**整批丢掉** ⇒ ⇒ 睡眠走**独立通道**（`sleep_night` 一夜一行 + `sleep_segment` 一段一行，FK `ON DELETE CASCADE`）⇒ Room **升 v10**（`MIGRATION_9_10` + `schemas/10.json`，⚠ v10 **未发布** ⇒ 现在改形状最便宜）。**② ⚠⚠ 去重键订正（数据丢失级）** —— 原键「**（归属日，来源）**」唯一 ⇒ **同一天的第二段睡眠会被吞掉**（白天补觉 + 夜间觉 ⇒ 后写的那行顶掉先写的那行 ⇒ **整段数据丢失**）⇒ ⇒ 改为「**（来源，本夜首段起点）**」唯一；`localDateEpochDay` 降为**普通索引**（历史列表仍用它，语义 = **起始日**）；`fallAsleepAtMs` / `wakeUpAtMs` 由可空改 **NOT NULL**（⇒ **空夜不落库**，绝不造「00:00 哨兵」）。**③ 替换语义 + 重叠清理** —— 落库走 `replaceNight`（一个 `@Transaction`：查去重键 → 更新或插入 → **先删旧段** → 写新段）⇒ 不留两套分段（重叠条 + 时长翻倍 = 伪数据）；另加一道**同源区间精确重叠**的清理（首段起点漂移 ⇒ 僵尸行）⇒ ⚠ 判据是**半开区间**（`old.fall < new.wake && old.wake > new.fall`）且**相接不算重叠** ⇒ 白天补觉不会被误删；⚠ **禁止 epsilon**（放宽会把「相邻但独立」的两段睡眠判成重叠 ⇒ 误删合法补觉）。**④ 读路径改区间重叠** —— 新增 `nightsOverlapping` / `observeNightsOverlapping`（`fallAsleepAtMs < winEnd AND wakeUpAtMs > winStart`，排序键 `(fallAsleepAtMs, sourceId, id)` 钉死）⇒ 因为**按归属日过滤永远读不到**「23:10(D-1) → 07:05(D)」那一夜；`nightAt` 改 `nightsAt`（新键下**同源同一天可以有多夜**）。**⑤ ⚠ 闸门补强** —— `tools/db-verify/verify_room_migrations.py` 此前**不比较索引的唯一性、也不读外键** ⇒ 本次正好踩中（要设 UNIQUE、要保留 FK）⇒ 补 `unique` + `PRAGMA foreign_key_list` 校验 + **反向验证**（把 UNIQUE 改成普通 INDEX / 删掉 FOREIGN KEY ⇒ 脚本报不一致）。**⑥ ⚠ `10.json` 是 KSP 产物** ⇒ 顺序必须是「改实体 → `:core:database:kspDebugKotlin` → 读回 `10.json` → 把 `createSql` **逐字**抄进迁移」⇒ **不许手改**（手改会被下一次构建覆盖 ⇒ 脚本与运行期校验双向失真）。**⑦ 已知取舍** —— 重叠清理是**整行删除** ⇒ 源方二次落库若数据被截短，旧夜的非重叠尾部会被清掉（=「源方最新数据覆盖该时段」的替换语义） | **PRD v1.68**（`F-WEAR-44` ㊱；需求总数 **363** 不变） |
| D-123 | **「数据仲裁」配置界面**（2026-11-19；PRD `F-WEAR-39` / `F-WEAR-41`）—— **① 落点** —— 设置 → 健康设备 → **数据仲裁** 子页（`WearArbitrationScreen` + `WearArbitrationViewModel` + `WearArbitrationFormat`）。**② 内容** —— 顶部一句说明（**两套场景互不影响** + **颗粒度只对之后新采的数据生效**、切换场景**不重算历史**）；**场景切换**（运动 `SPORT` / 日常 `AMBIENT`，各自独立）；**逐项指标**（按指标全集 **15 项**分组）：**策略 / 优先级 / 掉线判定（滞回）/ 输出颗粒度**（⚠ **只有 1 分钟 / 30 分钟**，无「保留原始」）+ **当前生效源**；改过的项标「**已改**」并可**单项恢复缺省**；顶部「**全部恢复缺省**」是破坏性操作 ⇒ **二次确认**；**设备属性类**（电量 / 设备信息 / 睡眠）**只读**（要说清为什么不可改，**不做成灰到看不出是什么**）。**③ 视觉** —— 复用 `core/designsystem` 的 wear 组件（`WearMetricCatalog` / `WearLabels` / `WearStatusVisuals`）⇒ **不新增视觉语言**（PRD `F-WEAR-09`）；命名一律「**连接**」**不用**「配对」（仓库纪律）。**④ 顺带** —— 设备详情页加「**请点亮手表屏幕**」提示条（判定 `wakeUpHintNeeded()`：**已连接 + 三个实时值全空 + 会话内无样本 + 设备声称支持至少一项指标**；文案两键 `wear_wakeup_notice_title` / `wear_wakeup_notice`，en + zh-rCN）。**⑤ 测试与文案** —— 新增 **5 条**单测（提示条触发/不触发的四种组合）；文案键 **755 → 795**，`checkStringKeys` 仍对齐 | **PRD `F-WEAR-39` / `F-WEAR-41`**（需求总数 **361** 不变） |
| D-122 | **健康页：未连接也显示已存数据 + 落库完成后自动重读**（2026-11-19，所有者指示「设备没有连接也应该显示已存储的数据，不用等连接完成。连接上以后获取到最新的数据，再更新显示即可」；PRD v1.48 `F-WEAR-44` ⑥⑦）—— **① 问题（两个）** —— ① 健康页有道闸门「**非 `READY` 时设备侧值一律不出**」（原意「不显示冻结值」）⇒ 设备没连上时**整页「无数据」** ⇒ **库里 554 行、页面全空**（真机实测）；② 「曲线从数据库读历史」只发生在 ViewModel `init` 与连接变 `READY` ⇒ **而落库发生在连接就绪之后**（取数 → 聚合 → 写库）⇒ **页面永远读在写库之前** ⇒ 「连上后自动更新」这条**做不到**。**② 改法（两件）** —— ① **去掉闸门**：今天这一页照常显示库里已落库的值；**来源跟着「该天那一条样本」走**（新增纯函数 `sourceOfLastSample`；断链时快照是空的 ⇒ 否则会出现「有值却没来源」），**测量时刻标注照旧**（`measuredAtText`）⇒ 「不假装是此刻的」由它兜住；**连接状态照常显示**（页头状态卡）⇒ 「设备连没连」与「数据新不新鲜」是**两件事**；「**没数据就不显示来源**」不变。② **落库完成触发重读**：`core/data` 新增 `HealthRepository.ambientPersisted: Flow<AmbientPersistRound>`（**写库真正完成之后**才发、`rows > 0` 才发）+ `AmbientPersistCoalescer`（静默窗口 **500 ms** + 最长等待 **5 s** 兜底 ⇒ 一轮取数落几百行**只触发一次重读**、界面不闪）⇒ `HealthViewModel` 用 `collectLatest` 收它 ⇒ 重读库 ⇒ 页面自动变最新。**③ 顺带补一个既有缺口** —— `distanceDetail` / `caloriesDetail` 从未被赋值 ⇒ **活动距离 / 活动卡路里两行没有「测于 HH:mm」** ⇒ 已补齐。**④ 测试** —— 新增 **9 条**（健康页 4 条：今天给值 / 有值有来源 / 无值无来源 / 无样本无来源；合并器 5 条：一轮一个信号 / 静默窗口后才发 / 最长等待不被饿死 / 两轮两个信号 / 没写行就不算一轮）⇒ `:feature:health` 28 条 + `:core:data` 232 条全绿 | **PRD v1.48**（`F-WEAR-44` ⑥⑦ 订正；需求总数 **361** 不变） |
| D-121 | **分钟块取数改【降序】+ 关联收尾改【逐条等回包】**（2026-11-19 真机实证；PRD v1.47 `F-WEAR-48`）—— **① ⭐ 块号 = 时间升序**（真机 184 块：块 0 = 11-12 13:13、块 183 = 11-19 13:26）⇒ **块号越大越新**。**② 🔴 取数方向写反了** —— 原实现 `for (index in first until count)` 是**升序** ⇒ 先啃最旧的 ⇒ **表一旦中途不应答，手里只剩最旧那批**：14:00 真机（表在块 48 起不应答）⇒ 只拿到 11-12~11-13 的空块 ⇒ **`samples=0`** ⇒ **健康页空白 ⇒「指标后面的来源信息」也跟着不显示**；13:29 那轮表全答了 184 块 ⇒ `samples=860`。⇒ **改降序** `for (index in (count - 1) downTo first)`；「连续 N 块无响应就放弃」在降序下 = 放弃**更旧**的块 ⇒ 语义正好。**③ ⭐ 表是「按请求次数」限量，不是「按块号」断** —— 14:15 真机（表亮屏）：它答了**最旧的**块 0..53（54 块）后开始不应答 ⇒ 限额与块号新旧**无关** ⇒ **降序一定拿到「最新的那约 54 块」**（54 × 48 min ≈ **1.8 天**）⇒ **降序方案成立**（此点原被列为风险，实测排除）。**④ ⚠ 样本产出仍按时间升序** —— 驱动层把步数/卡路里/距离**累加**成累计值、仲裁层 `SUM_DELTA` 按相邻差算增量 ⇒ **顺序反了会算出负增量** ⇒ 取完块按**块起始秒升序**再产出样本。**⑤ 🔴 关联收尾把回包丢了** —— 原实现前 5 条（`0x0107`/`0x0105`/`0x0102`/`0x0103`/`0x0137`）在 4 ms 内**连发**（`awaitResponse=false`），之后才去等 `0x0137` ⇒ 表侧**每条都回了**、但那些回包被当成「非响应帧」**丢弃** ⇒ `tail done steps=13 ok=0` **恒为 0** ⇒ 收尾的成功判定**完全失真** ⇒ **改逐条发、逐条等**（官方时序本就是「请求→响应」链）；单步超时 **1500 ms**、整串上限 **18 s**（驱动层外层兜底 **20 s**）⇒ **息屏时每步等满也不会超上限**；`0x013E` 官方明确不回包 ⇒ 仍不等待。**⑥ 日志自证** —— `fetch done blocks=%d range=%s samples=%d newestMs=%s`（`range=183..xxx` 自证方向、`newestMs` 自证拿到的是最近的）、`tail start steps=%d stepTimeout=%dms totalTimeout=%dms`、新增「整串超时（%dms）⇒ 第 %d 步未完成」。**⑦ 测试** —— 新增 **7 条** JVM 单测（取数方向 3 + 收尾逐条等 4）⇒ 模块全量 **626 条全绿** | **PRD v1.47**（`F-WEAR-48`，需求总数 360 → **361**，P0 191 / P1 149 / P2 21）；协议事实落 `EVIDENCE.md` **§3.19** |
| D-120 | **Timber 的 logcat tag 全局归一到「外层类名」**（2026-11-19，真机排查华为手表时踩的坑；与 `F-WEAR-33` 配套）—— **问题**：Timber 5.0.1 的 tag 取自「**调用栈里第一个非 Timber 帧**」⇒ 任何写在**非 inline lambda** 里的 `Timber.*` 调用，tag 会变成**合成 lambda 类名**（`HuaweiHealthDriver$connect` / `HuaweiSession$samples` / `HuaweiSession$awaitResponseOrNull` …）⇒ **`adb logcat -s <外层类名>:V` 会把它们全部静默丢掉** ⇒ 曾误判成「这行没打」（真机排查 `0x0103` 时因此绕了大弯，还顺手**作废了一条推断**）。**影响面**：全仓扫描命中 **34 处**（真丢 **30** 处），其中**协议诊断主力**最致命 —— `HuaweiSession.samples()` 的 3 处（`frame cmd=%04x len=%d` / `读取帧结束` / `先发缓冲样本 n=%d`）、`HuaweiSession.awaitResponseOrNull()` 的 2 处（`跳过非响应帧 cmd=%04x（等 %04x）` / `解密失败 ⇒ 本步无响应`）、`HuaweiRfcommChannel` 的 2 处（`wearable.huawei.raw cmd=%04x …`）⇒ **排查协议时最该看的那几行恰好一条都看不到**。**① 解法（不是打地鼠）**：Timber 5.0.1 只留了一个扩展点 `protected open fun createStackElementTag(element: StackTraceElement): String?`（`javap` 实证：`ACC_PROTECTED` 且**无** `ACC_FINAL` ⇒ 可覆盖；⚠ 与 4.x 的 `Array<StackTraceElement>` **签名不同**）⇒ 新增 `core/common/.../logging/GhTimberTree.kt`（`Timber.DebugTree` 子类，**只覆盖 tag 计算**）⇒ tag 一律取**外层类名**（`stableTag()` 纯函数：去包名 → 从**第一个 `$`** 起截断 ⇒ `HuaweiSession$samples` → `HuaweiSession`）⇒ **一处改动覆盖全部 30 处**；`GhApplication` 只把 `Timber.plant(Timber.DebugTree())` 换成 `Timber.plant(GhTimberTree())`。**② 纯逻辑可 JVM 单测**（`stableTag` 纯函数、零 `android.*` 依赖）⇒ 5 条单测。**③ ⚠ 副作用（预期）**：同一外层类里不同 lambda 的日志**合并到同一 tag**（靠消息文本区分）；显式 tag（`Timber.tag("X")`）优先级更高、**不受影响**。**④ 纪律**：「**日志抓不到 ≠ 日志没打**」—— 先查 **tag**（用 `adb logcat -d | grep 前缀`，**不要带 `-s`**），再查缓冲区（`logcat -g`）、APK 一致性（pull `base.apk` 比对 dex sha256）、异常分支；抓 logcat 到文件要先 `[Console]::OutputEncoding = [System.Text.Encoding]::UTF8`（否则 PowerShell 按 GBK 落盘 ⇒ 中文全乱码）⇒ 更好的抓法 `adb logcat -d -v time --pid=$(adb shell pidof -s com.gohiking.app)` | **PRD v1.46**（`F-WEAR-33` 订正的配套；需求总数 **360** 不变）；协议事实落 `EVIDENCE.md` **§3.17** |
| D-119 | **官方能力位图（`0x0103`）真机闭环：回包结构 + 位序映射被真机独立验证**（2026-11-19；PRD v1.46 `F-WEAR-33` 订正）—— **背景**：D-116 修的是**请求**侧（命令字在密文外），D-117 / D-118 是**取数语义** ⇒ 本条是**回包侧**的闭环：**表侧真的回了 `0x0103`**，且**官方顺序表被真机位图独立验证**。**① ⚠ 回包结构（权威样本 69 字节，逐字节）** —— `81 43` 容器**内部** `0x02`(serviceId) / `0x04`(位图) **兄弟交替**（⚠ **不是**规格文档写的「每个子 TLV 内含 0x02+0x04」⇒ 解析器必须认这一形态）；位图**每字节 = 1 个 commandId** 的支持位（`0x00`/`0x01`），**不是**「2 个 hex 字符 1 组」的 ASCII 串（两者都要认）。**② ⭐ 位序映射被真机独立验证** —— svc1 位组数 **30** == `OFFICIAL[1].size`、svc7 位组数 **27** == `OFFICIAL[7].size` ⇒ `parseCapabilityReport` 的 **misaligned 为空** ⇒ 「**位图第 i 组 ↔ `ORDER[svcId][i]`**」正确 ⇒ 官方顺序表由「反编译抄来的表」升级为「**真机回包验证过的表**」。**③ 解出的关键位** —— `1.7` 固件=true、`1.8` 电量=true、`7.19` 心率区间=true、`7.23` 心率测量开关=true、`7.28` 持续心率=true、`7.36` 血氧周期=true、`7.37` 血氧提醒=true（⚠ **7 个关键位全是 true**；svc1 共 **17**/30 项支持、svc7 共 **22**/27 项支持，合计 **39**/57）。**④ ⭐ 交叉验证（两路独立证据）** —— 官方位图 ⇒ 电量 / 心率 / 血氧**都支持**；经验判定（「**要到了就算支持**」）⇒ 电量 / 心率 / 血氧**都有** ⇒ **三项两路都认**。⚠ 固件版本不在经验集合里，是因为 `0x0107` 的结果码**不是 `0x7F` 形态 ⇒ 判不了**（不是「不支持」）。⚠ 步数 / 活动距离 / 活动卡路里**不在位图里** ⇒ 它们是 `0x070B` **分钟块的数据字段**、不是「能力开关」⇒ **不矛盾**（位图回答的是「支不支持某个**命令**」）。**⑤ 口径红线（不放宽）** —— 官方位图**只做诊断与交叉验证**，**不发布到界面**；界面「可用指标」继续只认「**我们真的从这台设备取到了东西**」⇒ **绝不谎报能力**。**⑥ 落码** —— `HuaweiCapabilityMap` 补「**容器内部兄弟交替**」形态 + **真机 69 字节样本的单测**（把位序映射钉死，防止后人改坏顺序表或解析器）。**⑦ ⚠⚠ 「汇总日志抓不到」的真因（已定位并修复）** —— 同一次抓包里驱动层的**汇总日志**（`wearable.huawei.cap 官方位图：…`）**没有出现**，而同一时间窗内 `tx cmd=0103` / `enc cmd=0103`（回包明文已解出）/ `tx cmd=070a`（取数开始）**都在** ⇒ 代码路径**确实走完** ⇒ 日志**不是没打，是打到了别处**。**根因** —— 那行 `Timber.i` 写在 `withTimeout { … }` 的 **suspend lambda** 里 ⇒ **Timber 的 tag 取自「调用栈里第一个非 timber 帧」** ⇒ 那一帧是**合成的 lambda 类** ⇒ Timber 5.0.1 再用 `(\$\d+)+$` 剥掉结尾 `$<数字>` ⇒ **实际 tag = `HuaweiHealthDriver$connect`**（**不是** `HuaweiHealthDriver`）⇒ 用 `adb logcat -s HuaweiHealthDriver:V` **必然抓不到** ⇒ 曾误判成「这行没打」（**dex 实锤**：那条 `const-string` 属于 `HuaweiHealthDriver$connect$2` 类）。**排除过的假说**（都验伪）：缓冲区滚动（`logcat -g` ⇒ 2 MiB 缓冲只用了 1 MiB、**没滚**）、装的是旧包（pull `base.apk` 比对 ⇒ 22 个 dex 的 sha256 **完全一致**）、自定义 Timber 树过滤（只有 `DebugTree`）、解析抛异常（没有 `fail`、也没有「无响应」日志 ⇒ **第一轮就成功**）、抓包文件编码（UTF-8 / GBK 两种编码都搜过）。⇒ **修复两层** —— ① **把日志挪出 lambda**（`withTimeout` 里只取值，日志在 `connect()` 方法体里打 ⇒ **tag 稳定**、异常/超时**也照打**）；② **全局归一 tag**（见 **D-120**：全仓 **30 处**同类写法都静默，含**协议诊断主力**）。⚠ **一条被作废的推断**：「没有 `wearable.huawei.frame` ⇒ samples 流没抢帧」—— **错的**（那行写在 `flow { }` 里 ⇒ tag = `HuaweiSession$samples` ⇒ **同样被过滤** ⇒ 缺失什么都不能证明） | **PRD v1.46**（`F-WEAR-33` 订正；需求总数 **360** 不变，P0 191 / P1 148 / P2 21）；协议事实落 `EVIDENCE.md` **§3.17**；**实现侧**：`HuaweiCapabilityMap`（第三形态 + 真机样本单测）、`HuaweiHealthDriver`（日志挪出 lambda）、`GhTimberTree`（tag 归一，见 D-120） |
| D-118 | **「活动距离」与「活动卡路里」纳入设备能力**（2026-11-19，所有者指示「卡路里 / 距离要做」；PRD v1.45 `F-WEAR-46` / `F-WEAR-47`）—— **背景**：`F-WEAR-33` 原写「距离 / 卡路里**暂不**纳入设备能力（仲裁层尚无对应数据类）」⇒ 本条**裁定纳入**。**① ⭐ 口径边界（最要紧的一条）** —— 这两项是「**活动量**」不是「行程量」：行程详情的「距离」= **GPS 轨迹长度**，本条的「活动距离」= **设备累计活动距离** ⇒ **不同的物理量、不同的界面上下文** ⇒ **不合并、不互算**、**不互相换算**（D-37「一个指标一个公式一个口径」的延续）⇒ 界面名必须能区分（中文「**活动距离**」/「**活动卡路里**」）。**② 单位（真机 8760 个分钟样本实证）** —— 距离 = **米**（`distance ÷ steps` 中位数 **0.72** ⇒ 典型步幅 0.6~0.8 ⇒ **不是厘米**）；卡路里 = **千卡**，⚠ 表侧原始值是「**小卡**（cal）」⇒ **必须 ÷1000**（`6000` 小卡 ÷ `115` 步 = **0.052 kcal/步**，典型步行 0.04~0.08 ⇒ 若按焦耳解读只有 0.0125 kcal/步、**低 4 倍不成立**；按千卡解读荒谬 ⇒ 故原始值单位是**小卡**）。**③ 三层改动** —— ① `HealthCapability` 加 `DISTANCE` / `CALORIES`；② `MetricClass` 加同名两项（`isCumulative = true` ⇒ 走 `AggregationMode.SUM_DELTA`，窗口值 = **增量之和**）；③ 仲裁缺省规则**与步数同款**（`WEARABLE_FIRST` + `freezeOnFirstValid` + `HOLD_FOREVER_MS` + 禁止融合 —— 两源相加 = 重复计数）。**④ 驱动层** —— 华为表报的是**每分钟增量**（见 D-117）⇒ `HuaweiSession` 把增量**累加成累计值**再产出样本（`stepCumulative` / `distanceCumulative` / `caloriesCumulative` 三个会话级状态；⚠ 跨会话不延续 ⇒ 与手机侧计数器**原点不同** —— 两者是**不同的源**、各自独立）。**⑤ 界面层** —— 指标全集 **13 → 15 项**；⚠ **活动量在页面上必须「当天求和」**（落库行是**窗口增量** ⇒ 当天总量 = 当天所有窗口增量相加）⇒ **取最后一条是错的**（那是「从会话开始到此刻的累计」，不是今天走了多少）；卡路里**保留一位小数**（整数会把 1.4 千卡抹成 1）。**⑥ 依赖** —— 「只存聚合行 + 窗口增量」是这三项**数值正确的前提** ⇒ 与 Room 升 v9（窗口字段）、`WindowAggregator` 接线**同批落地**（`WindowAggregator.accept()` 此前是**生产代码零调用**） | **PRD v1.45**（`F-WEAR-46` / `F-WEAR-47`，需求总数 358 → **360**，P0 191 / P1 148 / P2 21）；`F-WEAR-33` 同步订正；协议事实落 `EVIDENCE.md` §3.16 |
| D-117 | **华为表的步数是「每分钟增量」⇒ 驱动层累加成累计值再交给仲裁**（2026-11-19 真机 8760 个分钟样本实证）—— **问题**：`0x070B` 分钟块的 `mask1` 位 `0x02`（步数）/ `0x04`（卡路里）/ `0x08`（距离）给的是**这一分钟**的值（**不是累计**）：实测连续分钟 `84 → 109 → 55 → 76 → 107 → 40` ⇒ **上下波动** ⇒ 累计计数器不可能这样 ⇒ **增量**。⚠ **旧结论「累计值」是错的**（当时只看两条样本，`calories=194`/`distance=19` 递增属巧合）⇒ **官方测试向量也支持增量解读**（`80步/60m/4卡`、`100步/75m/5卡` 各自都是「一分钟的合理值」）。**① 单位已确证** —— 距离 = **米/分钟**（`0.72 m 每步`，典型步幅 ⇒ **不是厘米**）；卡路里 = **小卡/分钟**（原始 6000 ⇒ 6.0 kcal ÷ 115 步 = **0.052 kcal/步**，典型步行 0.04~0.08 ⇒ 若按焦耳解读只有 0.0125 kcal/步、**低 4 倍不成立**；按千卡解读荒谬）。**② ⇒ 口径冲突** —— 表侧报**增量**、手机侧报**累计** ⇒ **不能直接比大小，也不能直接喂 `SUM_DELTA`**（否则 115−84 会被当成增量 31 ⇒ **完全错**）⇒ **驱动层（`HuaweiSession`）先把增量累加成累计值**再产出样本 ⇒ 与手机侧**同口径** ⇒ 仲裁的「选源 + 记录期冻结」（`F-WEAR-28`）与 `SUM_DELTA` 的窗口增量才成立。**③ 累加跨会话不延续**（进程重启 ⇒ 从本次第一条重新累加）⇒ 与手机侧计数器**原点不同** —— 两者是**不同的源**、各自独立（`SUM_DELTA` 基线按 (指标 × 源) 分开挂 ⇒ 互不污染）。**④ 距离 / 卡路里仍不产出样本** —— PRD `F-WEAR-33` 明令「暂不纳入设备能力」（仲裁层无对应数据类 ⇒ 引第二个源会破 D-37「一个指标一个口径」）⇒ **只记日志**；⚠ 但**单位已确证** ⇒ 真要接时不用再猜。**⑤ 教训** —— 「两条样本递增」**不足以**判定「累计值」；判定累计/增量必须看**足够长的序列是否单调**（本次 8760 个样本 ⇒ 波动 ⇒ 增量） | **PRD 需求正文不变**（`F-WEAR-33`「设备能力由驱动自描述」+ `F-WEAR-40`「可累加类取增量之和」已覆盖）；协议事实落 `EVIDENCE.md` §3.16；**实现侧**：`HuaweiSession.toHealthSamples` 累加 + `stepCumulative` 状态字段 |
| D-116 | **华为官方 commandId 顺序表已定位并落码**（2026-11-19）—— **表在 `cot.java`**（华为运动健康 App 反编译，**全 App 唯一**）：`cot.b(boolean z)` = `Map<serviceId, List<commandId>>`，用于 `0x0103`；`cot.e()` = serviceId 顺序表，用于 `0x0102`（**两张表别混**）。**① 映射规则** —— `ckd.java:222-243` 确认：**位图第 i 组（2 个 hex 字符）↔ `ORDER[svcId][i]`** ⇒ **按下标映射**，**不是**「bit 序号 = commandId 值」；列表**尾部乱序**（svc7 的 `6` 在下标 25、`31` 在 26）⇒ **必须照抄列表顺序**。**② 自洽验证** —— 用官方语义表 `ckz.java` 的 `DeviceCapability` setter 名逐一对照，**7/7 全中**（`1.7` 固件 / `1.8` 电量 / `7.19` 心率区间 / `7.23` 心率开关 / `7.28` 持续心率 / `7.36` 血氧周期 / `7.37` 血氧提醒）⇒ 表可信度极高；**顺带订正一条旧笔记**：「`7.7` = 固件版本」**不成立**（官方固件是 `1.7`；`7.7` = 活动提醒）。**③ ⚠⚠ 请求载荷字节订正（真机实测踩出来的，且**前后错了两次**）** —— 官方 `ckd.java:138` 那句 `put(1).put(3).put(cph.f(0x81)).put(varint(size))` **分两半**：前 2 字节 `01 03` 是**命令字**（serviceId=1 / commandId=3）—— **明文、在密文外**（`cjx.java:79-82`：加密时把 `cmd.b()` 的前 2 字节摘出来；`cnz.java:96-98` 佐证）；**加密明文只有 `81 <varint size> <条目区>`**（`0x81` = 容器 tag，官方 TLV 解析器 `cqh.java:13` 规定 **tag ≥ 0x80 即容器**）。⇒ ⚠ **我们曾把命令字也塞进密文** ⇒ 表侧解密后**第一个 tag 变成 `0x01` 而不是 `0x81`** ⇒ **TLV 解析失败 ⇒ 静默丢帧 ⇒ 一帧回包都没有**（而 `0x070A`/`0x070B` **同会话正常应答** ⇒ 排除通道与加密嫌疑）⇒ 这就是「官方位图：（空）」的**真正**根因。**④ 教训** —— 同一段源码**前后误读两次**：第一次把 `put(1).put(3)` 当成「TLV 的 tag + 长度」⇒ 造出 `01 02 81 43`（实际等于在发 `0x0102`）；第二次虽猜对了容器 tag，却**没意识到命令字已在密文外** ⇒ 又多塞一遍。⇒ **协议字节必须逐行追源码 + 用官方抓包的长度做算术自洽校验**（`0x0137` 明文 2 B ⇒ ct 18；`0x0105` 10 B ⇒ 26；`0x0102` 48 B ⇒ 64；`0x0103` 294 B ⇒ 310 ⇒ 条目区 291 B）—— **四条全中**才算对齐。**⑤ 只能问「完整列表」** —— 位图按**官方顺序**排列 ⇒ 只发子集 ⇒ **位图错位**（只能看长度）⇒ 查询必须照抄官方完整列表。**⑥ 落码** —— 新增 `HuaweiCommandOrder`（表 + 语义对照 + **锚点单测**，防止后人改坏这张表）；`HuaweiCapabilityMap.parseCapabilityMap` 默认用官方表；新增 `parseCapabilityReport`（**位序对齐自检**：位图组数 ≠ 官方列表长度 ⇒ 标出错位，不静默给错结论）。**⑦ ⚠ 收尾序列不动** —— `0x0103` 在**关联收尾**里仍发空列表（那串已真机验证能让表离开配对界面 ⇒ **零风险优先**）；能力位图改在**连接完成后单独查**（查坏不影响关联）⇒ **查询必须排在取数之前**（取数要独占通道，184 块 × 8 s 超时会把它挤掉）。**⑧ 界面口径不变** —— 官方位图**只进日志做交叉验证**，界面「可用指标」仍只认「**我们真的取到了东西**」（经验判定）⇒ **绝不谎报能力**（PRD 红线） | ① 此前「官方顺序表在 `cot` 里、我们没有」是**上一轮的误判**（当时只搜了部分 class 段）⇒ 教训：**反编译里「没找到」必须先证明「搜全了」**（本次全树 grep 验证唯一性：`Map<Integer, List<Integer>>` 全树只命中 `cot.java:69`）；② 「只发子集就能问出能力」是**错的**（位图按官方顺序回）⇒ 差点把错位结果当成能力声明；③ 载荷头错一个字节 ⇒ 表侧**静默无视**（不报错、不回包）⇒ **协议字节必须逐行追源码 + 算术自洽校验**，不能照抄旧笔记 | **PRD 需求正文不变**（`F-WEAR-33`「设备能力由驱动自描述」已覆盖）；协议事实落 `EVIDENCE.md` §3.15（含载荷字节逐字节推导）；**不影响 `F-WEAR-44/45`**（PRD v1.44 补账） |
| D-115 | **「输出颗粒度」落在仲裁模块里**（2026-11-19，所有者指示；PRD v1.43 `F-WEAR-39 ~ 43`）—— **指示原文**：「存储和展示实时数据也应该是按颗粒度记录，应该有地方设置每项指标数据的颗粒度……这个颗粒度应该也分运动（实时，颗粒度小）或日常（颗粒度大），两类用户均可以自由设置……这个输出颗粒度也应该放在那个**输入源融合数据**的模块中，直接处理输入数据，融合后，按颗粒度给出合适的数据，用于展示和存储」。**① 落在哪一层** —— 落进 `:core:wearable/arbitration`（**仲裁出口 = 唯一出口**）：`选源 → 按窗口聚合 → 输出`，**展示与落库消费同一条链路**，界面层**不做**二次加工（D-37「一份口径」的延续）。**② 档位** —— 只有 **1 分钟 / 30 分钟** 两档（所有者选定；**不做「保留原始」**：原始行已不落库 ⇒ 该档无处可取）。**③ 两套场景** —— `SPORT`（记录进行中，缺省 **1 分钟**）/ `AMBIENT`（常态采集，缺省 **30 分钟**），**各自可改**、**逐项可覆盖**；⚠ **切换不重算历史**。**④ 窗口内聚合语义按数据类分**（`MetricClass` 新增两个属性）：率值类 `MEAN`（保留窗口内最高 / 最低作副信息）、可累加类 `SUM_DELTA`（⚠ **增量之和**，不是累计值本身）、设备属性类 `LATEST`、睡眠 `NONE`（`EXCLUSIVE`，一段而非连续流）。⚠ **绝不跨源聚合** —— 先选源、再在**该源内部**聚合（跨源平均 = `F-WEAR-27` 明令禁止的伪数据）。**⑤ 窗口对齐** —— `windowStart = floor(t / w) × w`（**墙钟对齐**，不是「第一条样本起算」）⇒ 同一窗口的样本必然聚在一起，且窗口边界与用户直觉一致。**⑥ ⚠「进行中窗口」的两态** —— 窗口**未结束**时，界面显示的是**当前窗口的部分聚合**（实时感）；窗口**结束**时，界面与落库都是**最终聚合**（定稿）⇒ 「同一出口」成立，同时不牺牲实时感；⚠ 部分值与定稿值**可能略有差异**（样本在窗口边界附近到达）⇒ 界面**必须标注「进行中」**，不能让用户以为那是最终值。**⑦ 落库只存聚合行**（所有者裁定）⇒ `health_sample` 增**窗口字段** ⇒ **Room 升 v9**（迁移 + `schemas/9.json` + 插桩迁移测试）；现有 `HealthSampleBuffer`（10 秒降采样）**职责改为「按窗口聚合」**（不是「每 10 秒留一条」）。**⑧ 设置** —— `core:datastore` 存「两套场景 × 每项指标」的颗粒度 + 仲裁规则；**界面** = 设置 → 健康设备 → **数据仲裁** 子页（`F-WEAR-39`，**补齐 `F-WEAR-23` 缺的界面部分**：逐项列 策略 / 优先级 / 滞回 / 缺省标记 / **当前生效源** / **输出颗粒度**，可改单条、可恢复缺省，设备属性类不可编辑）。**⑨ 纯逻辑可测** —— 颗粒度与聚合**全部落在 `:core:wearable`（零 Android 依赖）** ⇒ 可 JVM 单测钉死（窗口对齐 / 跨窗口不混 / 增量不重复计数 / 部分聚合与定稿一致） | PRD v1.43（`F-WEAR-39 ~ 43`，需求总数 351 → **356**，P0 187 / P1 148 / P2 21）；**本条只定设计**，实现按 §5 的三层拆成独立批次 |
| D-114 | **仲裁引擎：区分「类别偏好」与「滞回」的适用面**（2026-11-19，修正 D-99 的实现口径）—— **问题**：A1 的引擎把两件不同的事混成了一条闸门（`allowed = 掉线判定 || 保持期已过`）⇒ **「气压 / 海拔 / 配速 / 速度 = 手机优先」这条规则在设备先报的那 1 秒里就失效**（被 120 s 保持期压住），用户会看到一段**系统性偏高**的读数（手表戴手腕上会加热气压计）—— 那比数值抖一下更糟。**澄清两者的语义**：① **[SourcePreference]（类别偏好）= 谁更准**（静态的**质量判定**：「哪个数是对的」），是**常驻规则** ⇒ 更优类别一出现就**立即生效**，**不受保持期限制**；② **[minHoldMs]（最小保持时长）= 同类别两个源交错上报时的防抖**（「数值别来回跳」），**只管同类别竞争**。⇒ 实现：新增 `preferenceRank(source, preference)`（手机/可穿戴按偏好定级）⇒ 换源闸门改为 `更优类别出现 || 掉线判定 || 保持期已过`。⚠ **同类别竞争的行为完全不变**（戒指↔手表的来回切仍被保持期挡住），**「更劣类别出现时不立即降级」也不变**（手机还活着就不因为设备冒头而降级）—— 只放开「跨类别择优」这一条。**新增两条引擎单测**钉死（`更优类别出现时立即切换` / `更劣类别出现时保持原源`）。**教训**：滞回与优先级看着都是「选源」，但一个是**防抖**、一个是**判对错** ⇒ 把它们合成一条闸门会让「优先级」在时序不利时静默失效 | **代码改动仅 `ArbitrationEngine`**（`:core:wearable`）；`DefaultArbitrationRules` 规则表与 PRD 口径**未变**；已由 `:core:data` 的 `HealthArbitrationSessionTest`（气压 / 海拔手机优先）与 `:core:wearable` 的 `ArbitrationEngineTest` 双向钉住 |
| D-113 | **不做「华为账号 + 密码」直连登录**（2026-11-18，回答所有者的路线咨询）—— **问题**：「除了用 HMS uid 这个方式，能否使用账户密码登录？」**结论：技术上可行，但我们不做。** ① 华为账号的密码模式属 **HMS Account Kit**：**密码在华为自有登录页输入**，App 不经手明文，拿到的只是 `authorization code → access token → openId/unionId/uid`；前置条件（AGC 建应用 + `appId`/API key + 开通「华为账号」服务 + `openid` scope + 签名指纹登记）与「一键授权」**完全相同** ⇒ **它不省任何事，只换交互形态**。② **没有「用户名密码直换 uid」的公开接口** —— 该能力需要 `client secret` + 华为侧白名单；App 自建账密表单再把密码发往华为，本质是**逆向登录接口**，与 `F-WEAR-38`「只存本机、不导出、不上传、不进日志」及 PRD §9.5 直接冲突 ⇒ **明确不做（不是暂缓）**。③ **真正的解法是先把账号从关键路径上摘掉**：`0x1A05` 空账号照发 ⇒ 关联收尾**不需要账号**；空账号无效时才走「手动录入 uid」；HMS 登录（含密码模式）排最后。**教训**：遇到「能不能用另一种登录方式」这类问题，先问「**这条路径是否绕开了前置条件**」——若绕不开，它只是同一堵墙的另一个门 | **PRD `F-WEAR-38` 已补注（v1.41，需求总数 351 不变）**；此决策**不产生代码改动** |
| D-140 | **LuckRing 智能戒指接入（第二可穿戴来源）**（2026-11-21）—— ① **厂商 SDK `ce.com.cenewbluesdk`（CenewBlue K6 协议）**：与既有 JRing（`com.sxr.sdk.ble.keepfit`）是**两套完全不同的协议**（帧格式 / 命令集 / 数据布局全不同）⇒ ⇒ **两套驱动长期并存**、**互不复用、互不顶替**；各自独立 `vendorId`（`jring` / `luckring`）与**独立来源串**（`DataSourceId` 的 vendorId 段不同 ⇒ 睡眠与健康数据**按来源分别入库、分别显示**）。② **传输层复用通用 BLE 层**（`driver/ble/` 的 `BleGattClient` / `BleCharacteristicSpec` / `AndroidBleGattClient`）⇒ **不新增 GATT 客户端**；**协议字节全部留在厂商私有包 `driver/luckring/`**（边界见 WEARABLE-HEALTH-DEVICE §5.2）。③ **GATT**：**唯一私有 service `0000f618-0000-1000-8000-00805f9b34fb`**；**特征 UUID 运行时发现**（原厂**不写死**）—— 官方判据 = `properties == 16`（`NOTIFY`）**精确等于** ⇒ 通知特征；**其余** ⇒ 写候选，**按目录顺序逐个试**（谁先写通谁缓存）。④ **帧格式 = Protocol B，20 字节定长子帧**（头帧 + 续帧，**每个续帧 19 字节载荷**）⇒ **载荷容量 = `10 + 19 × 总页数`**；⚠ **明文、无 CRC、无加密、无 bonding 前置**（主数据通道的 CRC16 在原厂里是**返回 0 的桩** ⇒ 设备回的 ACK 恒为「成功」）。⑤ **请求-应答**：**协议没有 txid**（帧 byte3 恒 0）⇒ ⇒ 靠 **`dataType` + 单飞 FIFO** 关联（同一 dataType 同一时刻只允许一条命令在途）；⚠ **ACK 与数据帧共用 dataType** ⇒ **两张挂起表必须分开**（`pendingData` / `pendingAck`），否则设备先回 ACK 后回数据时两个应答会**互相顶掉**（载荷丢失）；⚠ **设备推完一帧后 App 必须回 `cmd=4` ACK**。⑥ **超时**：**数据 10 s**（返 `null`、**不断连**）/ **ACK 20 s**（**强制断连**，对齐原厂 `CEDevQueue`）/ **写失败不重试**（对齐原厂 `maxSendFailTime=0`）；⚠ **一律用 `ProtocolDeadline.within`**（自有守护定时线程）⇒ **禁用协程 `withTimeout`**。⑦ **历史数据**：**协议没有「按天 / 按区间」请求命令** ⇒ ⇒ 只能发**无载荷 REQUEST** 让设备**全量推送**，**本地切片**。⑧ **认领红线**：**「连上了但目录里没有 F618 服务」必须报 `DeviceReason.UNSUPPORTED`** —— 否则注册表会**中止整个 GATT 组**，**另一个戒指驱动永远轮不到**（用户看到的是「没有驱动认领」，真相是「顺序错了」）；`claimHint = 0`（**设备真实蓝牙名未知** —— 原厂走厂商云端白名单、我们整步跳过；且**两个戒指驱动的名字片段对彼此无区分力** ⇒ 给谁加分都会误导另一家）。 | ① **两套协议不可合并** —— JRing 是**定长 20 字节无校验帧 + App 端阈值 80/1/0 分期**，LuckRing 是**子帧 + 头/续帧 + 设备固件阶段码** ⇒ **把 JRing 的结论套过来必错**；② **复用通用 BLE 层**是 D-89 定下的边界（**传输上提、协议字节留厂商包**）—— 本源是这条纪律的**第二次实战检验**；③ **特征 UUID 必须运行时发现**是因为原厂 SDK **不写死** ⇒ 写死 UUID 就会在固件换 UUID 时**静默失效**；④ **无 txid ⇒ 靠 dataType 关联**是协议硬约束 ⇒ 须靠**单飞 FIFO** 保证同一 dataType 不并发；⑤ **ACK 与数据共用 dataType** ⇒ 一张挂起表会**丢载荷**（**数据丢失级**）；⑥ **超时三档各有出处**（数据超时不阻断下个周期 / ACK 超时说明链路已僵须断 / 写失败重试无意义）⇒ **逐条对齐原厂**，不能统一成一个值；⑦ **历史只能全量拉**是协议没有区间命令 ⇒ **本地切片**是唯一办法（**不做增量拉取**）；⑧ **`UNSUPPORTED` 的语义是「不是我的设备」** ⇒ 注册表据此**继续试下一个驱动** ⇒ 报成别的就会中止整组 ⇒ 这是**两个戒指驱动并存**能成立的前提；⑨ **绝不连厂商云端**（官方 App 用厂商云端做「设备名白名单」校验 ⇒ 本 App **整步跳过** ⇒ 代码里不得出现指向厂商域名的 HTTP 请求） | **否** —— PRD v1.72 的 `F-WEAR-51 ~ F-WEAR-65` 已覆盖（接入第二来源 / 两套协议并存 / 不连云端 / 官方 App 只用来解绑 / 只在已配对设备上工作 / 能力分阶段声明 / 探针纪律 / 协议级超时不用 `withTimeout`） |
| D-141 | **睡眠阶段语义与跨源仲裁口径修订**（2026-11-21）—— ① **两类阶段不同构**：LuckRing 的睡眠阶段是「**设备固件分期**」（回包每条 entry **仅 1 B 阶段码 + 4 B epoch 秒** ⇒ 原厂 App 侧**零阈值算法** ⇒ 是**固件算的**）；华为表侧是「**本机自研分期**」（PPG + 体动）⇒ ⇒ 两类阶段**不可直接比大小**。② **阶段码映射（唯一口径）**：`0` 未定义 ⇒ **产段但阶段为 `null`**（保留时间覆盖、**不编阶段**）；`1` 入睡标记 ⇒ **浅睡**；`2` ⇒ **深睡**；`3` ⇒ **浅睡**；`4` 会话终点 ⇒ **不产段**（固件从不表达会话内清醒 ⇒ **不编清醒段**）；`5` ⇒ **REM**（三处证据互证；⚠ 原厂常量名 `SLEEPDATA_SLEEP_MOVEMENT`（「体动」）⇒ **物理定义待真机验证**）。③ **区间归属规则**：设备下发的是「**在时刻 `t_i` 阶段变为 `c_i`**」的**事件序列** ⇒ 区间 **`(t_{i-1}, t_i]` 归 `c_{i-1}`**（**前一个**事件的码）；**码 1 在归属时折算为浅睡**；**码 4 只终止会话、不产段** ⇒ ⇒ 「**码 1 的时间戳 = 入睡时刻、码 4 的时间戳 = 醒来时刻**」**逐字成立**（区间级不丢精度）。④ **落库粒度 = 事件驱动的精确区间**，**不做分钟网格化**。⑤ **未闭合会话**（没等到码 4 ⇒ 数据被截断）⇒ **丢弃其最后一段**（那一段的终点只是「最后一个事件时刻」，**不是**醒来时刻 ⇒ 留着 = **编一个没发生过的醒来**）；**在原始段上丢**（不是在过滤后的段上丢）⇒ 免得「最后一段本来非法」时**误伤**前一段。⑥ **跨源仲裁规则不改**：沿用既有优先级 **`深睡 > 浅睡 > REM > 清醒`**，「**无阶段**」永远**最低档**、**让位但不重叠部分保留**；今天表侧阶段为空（传 `SleepStageCalibration.uncalibrated()`）⇒ 重叠区**由戒指胜出**；⚠ **表侧一旦真机标定落地就会产 DEEP / LIGHT / AWAKE** ⇒ 按**同一优先级**逐片择优（**表侧 DEEP 可压过戒指 LIGHT**）⇒ **届时必须重新裁定**。⑦ **睡眠仍不进数值仲裁**（`MetricClass.SLEEP` 是 `MetricFamily.DEVICE_PROPERTY` 族**唯一可跨源融合的例外**）⇒ 走**区间仲裁**。⑧ **REM 泳道是数据驱动的**（`sleepDrawnLanesOf` **只看数据里有没有 REM**）⇒ 戒指源有 REM ⇒ **自动点亮、零 UI 改动**；REM 图例的「不可得」置灰**按来源能力决定**（⚠ **产得出 ⇒ 不灰** ⇒ 详见 ⑨ 与 `D-146`）。⑨ **「清醒（AWAKE）档不可得」—— 已裁定（2026-11-21）**：**清醒档恒列出（不删档）**，**当前来源产不出的那一档 ⇒ 置灰 +「（不可得）」**；**判据 = 来源可产阶段集合**（⚠ **不是「当晚有没有数据」**）⇒ ⇒ 当前**没有任何在用驱动产得出 AWAKE**（戒指固件无该码、表侧阶段为空且未标定）⇒ ⇒ **清醒档置灰标「（不可得）」**、⚠ **清醒泳道恒在（空着）**（同 DEEP / LIGHT 固定层 ⇒ 详见 `D-146` ⑧）；⚠ **REM 一并统一**（REM 档恒列出，**产得出 ⇒ 不灰**）⇒ ⇒ 详见 `D-146`。⑩ **能力分阶段声明**：**探针期一个能力都不声明**；**真机拿到过值后才逐项打开**（**不谎报能力**）。⑪ **血压与 HRV 的体系归属（v1.73 批内已回填）** —— ⚠ **血压已纳入指标体系**（PRD `F-WEAR-68` / 本节 **D-145**，`MetricClass` 的**第 16 项**；⚠ **勿与 `PRESSURE`（= 气压）混淆** —— 气压是**环境量**、血压是**生理量**）⇒ **取不到数据 ⇒ 该指标项收起**（⚠ **收进「N 项无数据」折叠行**、**可手动展开** ⇒ ⇒ **不显示数值、不占位**）；⚠ **HRV 不进指标体系** —— 载荷里**没有独立的 SDNN / RMSSD**（复用心率 5 字节布局 ⇒ 实际只给得出**心率数值**）⇒ ⇒ **直接上报 = 编数据** ⇒ ⇒ **维持「只解析 + 打日志 + 留原始快照」**（**不落库、不上界面**）。⑫ **时区偏移必填注入**（解析层 / 会话层**不读系统默认时区兜底** ⇒ 归属日会飘）；**不给睡眠评分**（**不复刻原厂公式**）。 | ① **两类阶段不同构** ⇒ 不能把「表侧阶段为空」当成「这一夜没数据」，更不能拿自研阈值去比固件的码；② **码 4 不产段**是固件的既有事实（固件从不表达会话内清醒）⇒ **编清醒段 = 编数据**；③ **区间归属按前一个事件的码**是原厂 fallback 反编译出来的口径 ⇒ 若按「当前事件的码」归属，整段会**整体错位一段**（入睡会变成醒来、醒来会变成入睡）⇒ **这是本轮最容易写错的一处**；④ **不落分钟网格**：设备给的就是**事件切换点**（例 23:10:30 → 23:45:12）⇒ 分钟网格会**丢掉每段头部 < 60 s** 的部分并**制造人为空洞**（相邻两段相接却落成 `[0,100s) + [120s,200s)` ⇒ 总时长偏少、入睡被推后、空档被界面读成「中途醒来」）⇒ 这是**表侧分钟网格级落库的已知失真**，**本源不复制**；且 `mergeSleepNights` 按**端点切片** ⇒ **混合粒度安全**、精度无损；⑤ **未闭合会话丢最后一段**是因为那段终点**只是「最后一个事件时刻」** ⇒ 留着 = 编一个没发生过的醒来；⑥ **仲裁规则一个字不改**（改规则 = 改产品口径 ⇒ PRD 级变更）⇒ 本条只登记「**今天**重叠区由戒指胜出」与「**标定落地后必须重新裁定**」两个时间点的事实；⑦ **睡眠不进数值仲裁**是既有约定（数值仲裁的 EXCLUSIVE 会把**第二个来源的整段睡眠丢掉**）⇒ 本源继续走区间仲裁；⑧ **REM 泳道数据驱动** ⇒ 戒指源产得出 REM ⇒ **零 UI 改动**自动点亮；⑨ **AWAKE 档**按「产不产得出」盘点 ⇒ **当前无源可产** ⇒ 本轮**不改**（最小代价落点 = 只改图例的置灰文案与说明、**不触及数据链路**）；⑩ **不谎报能力**是 PRD 红线 ⇒ 探针期空集合比「看起来合理」的默认能力更诚实；⑪ **BP / HRV 纳入指标体系属 PRD 级变更** ⇒ 本轮只把**解析与原始快照做实**，等真机拿到可对照的数值再提「扩指标体系」的变更；⑫ **时区一律必填注入**（系统默认时区会随机器 / 跑批时刻变 ⇒ 归属日会飘）；⑬ **不给睡眠评分**（原厂公式是黑盒 ⇒ 复刻 = 猜） | **否** —— PRD v1.72 的 `F-WEAR-55 ~ F-WEAR-65` 已覆盖（固件分期 / 阶段码映射 / 产得出 REM / 精确区间落库 / 仲裁不改 / 能力分阶段声明 / BP 与 HRV 只解析 / AWAKE 档按显示原则处理 / 不给评分 / 时区必填注入） |
| D-142 | **BLE 扫描接入产品路径（2026-11-21；⚠ 推翻 D-92 的 ⑤⑥）** —— ① **扫描 SPI 挂在驱动上** —— `HealthDriver` 增 `supportsScanning`（默认 **false**）+ `scanNearby(timeoutMs)`；**因为广播判据是厂商私有的**（本轮 LuckRing = **F618 service UUID + 厂商数据条目数 == 1**）⇒ ⇒ **协议判据留 `driver/luckring/`**，编排层只拿**统一类型**（`ScannedEndpoint`）⇒ ⇒ **bond 列举仍 vendor 无关**（`BondedDeviceLister` / `BondedDeviceMapper` **一行不改**）。② ⚠ **`metaOf` 必须合并扫描缓存** —— 否则扫到的设备**不在 bond 列表** ⇒ `metaOf` 返回 null ⇒ 必然 `NOT_PAIRED` ⇒ ⇒ **一台都连不上** ⇒ **这条漏了必然暴露**（⇒ 扫描缓存按地址挂进 `metaOf` 的查找链）。③ **扫描只收广播、零 GATT 连接** —— 旧扫描器 **150 s** 的坑来自「**逐台 GATT 连接**」（每台 30 s 超时）⇒ ⇒ **本方案不可能复现**；单次 **12 秒**硬上限走 `ProtocolDeadline.within`（**禁用**协程 `withTimeout`，同 `F-WEAR-50` / `F-WEAR-64` 的红线）；**扫描与连接互斥**（同一时刻只允许其中一种射频动作）。④ **权限** —— 清单加 `BLUETOOTH_SCAN` + `neverForLocation`（**API 31+ 免定位**）；**API ≤ 30 仍需定位**（清单已有 `ACCESS_FINE_LOCATION`）；**按需索取**（用户点按钮时才申请，**不进首启引导页**）；**被拒 ⇒ 只列已配对设备**（**降级不阻断**）。⑤ **UI** —— ⚠ **不显示随机广播名、不显示 MAC 尾号** ⇒ 显示**固定型号名** + **信号强度档位** + 「**附近 N 台**」；连上后详情页用 **`dt=2` 的版本串**（`dt=25` / `dt=2` 的**载荷布局待真机取证**）。⑥ **多候选** ⇒ **全部列出、不自动选**（每次扫描结果**整体替换**上一次显示，不累积重复行）。 | ① **真机实测**：这款 LuckRing 戒指**无法被系统蓝牙配对**（用户点它没反应），而**官方 App 在未配对状态下就能连上并读到睡眠** ⇒ ⇒ 官方 App 走的是「**BLE 扫描 → 连接**」⇒ ⇒ **不把扫描做进产品路径就根本连不上**（**所有者已授权**：BLE 扫描做进产品路径 ⇒ 推翻 D-92 的 ⑤⑥）。② **广播判据必须留在厂商私有包** —— F618 service UUID + 厂商数据条目数是 **LuckRing 私有**的 ⇒ 上提到通用层会造出一个谁都不合适的中间层（同 `HealthDriver` KDoc 的纪律）；**bond 列举仍 vendor 无关** ⇒ 通用层零改动。③ ⚠ **`metaOf` 不合并扫描缓存 ⇒ 一台都连不上** —— 探测认领的第一步就是 `metaOf(address)`，扫到的地址不在 bond 列表 ⇒ 返回 null ⇒ 直接 `NOT_PAIRED` ⇒ **这是本条最致命的一处**。④ **只收广播 ⇒ 旧扫描器 150 s 的坑不可能复现**（那 150 s 全花在逐台 GATT 连接上）。⑤ **12 秒上限走 `ProtocolDeadline.within`** —— 仓库自己的红线（`F-WEAR-50` / `F-WEAR-64`）：`withTimeout` 把定时任务挂在**全局唯一**的定时线程上 ⇒ 那根线程一停摆，**全 App 的超时一起失效**。⑥ **权限按需索取** —— 扫描权限**不是首启必需**（不进引导页），被拒就降级成「只列已配对设备」，**不阻断**。⑦ **界面不显示随机广播名 / MAC 尾号** —— 广播名与地址**每次都变**（真机两次扫描分别是 `XMCTD_06FF` 与 `U-AC3E30`）⇒ 显示它们等于**骗用户**（用户会以为换了一台设备）。 | **是** ⇒ PRD v1.73 的 `F-WEAR-66` 已覆盖（扫描触发时机 / 12 s 上限 / 扫描与连接互斥 / 多候选不自动选 / 结果整体替换 / 权限按需索取与降级 / 界面呈现）。 |
| D-143 | **设备身份口径（地址优先 + 令牌校验）+ 落库 `sourceId` 口径（2026-11-21）** —— ① **地址优先** —— 真机实测戒指 MAC **`42:57:4C:01:06:3A`** ⇒ 首字节 **`0x42`** ⇒ **全局分配（公有）地址** ⇒ Android **不会**给它分配随机地址 ⇒ ⇒ **BLE 地址稳定** ⇒ ⇒ `deviceId` **继续地址派生**（`HealthDriverRegistry.stableDeviceId`）⇒ ⇒ **不改 `HealthDevice` 语义、不动 DataStore、不做认领后重派生**。② **令牌校验** —— 广播厂商数据 **`[0..1]` 的 4 位大写 hex**（**与官方 App 的 `devId` 同源**）⇒ ⇒ 作「**是不是已登记的那台**」的**校验令牌**（多候选守卫用）；**扫描那一刻令牌就已经有了** ⇒ 不必先连上。③ **可选加固** —— **`dt=25` 的 EDR MAC**（芯片烧死的硬件地址）：⚠ 官方 App **从不主动请求** `dt=25`（`sendOpenSysBle()` **无调用点** ⇒ 死代码路径），但**接收解析是活的** ⇒ ⇒ **我们可主动发 `cmd=3 dt=25`**；载荷布局 **`[0..5]` = EDR MAC**（**固件小端，显示时逆序**）、**`[6..]` = 固件自报名**（载荷 **≤ 30 字节**）⇒ ⇒ ⚠ **待真机核对**。④ ⚠ **仍不得作身份** —— **广播名**（**每次都变**）/ **`customerId`**（**产品 / 客户配置码**，实测值恒 **`177`**，官方往厂商云写死的就是它 ⇒ **两台戒指共用** ⇒ **睡眠互相覆盖**）⇒ ⇒ 只当**型号 / 固件判别码**用。⑤ **兜底（条件触发）** —— 真机验证**发现地址会变** ⇒ 才启用「**两段式身份**」：`StableDeviceKey`（**稳定身份派生纯函数**）+ `StableDeviceKeyProvider`（**`core:wearable` 声明 / `core:data` 实现**，**绑定槽位 UUID**）⇒ ⇒ **本轮不实现**。⑥ **落库 `sourceId`** —— 用**设备的稳定身份**（当前 = 已实测稳定的设备地址）⇒ ⇒ **重复夜根治**；⚠ **身份不可用 ⇒ 不落库睡眠 + 显式记原因** —— 与「设备时钟未确认同步 ⇒ 不落库」同款的**诚实降级**（**宁可不落，也不混流**）；**不许用会漂的值硬写**。⑦ **多候选守卫** —— 附近**多台同型号** ⇒ **用令牌比对**区分；**令牌不可得** ⇒ 本轮**宁可不连、不落库**（无法判定是哪一台 ⇒ 混流比不落更糟）。 | ① **地址优先有真机取证支撑** —— MAC `42:57:4C:01:06:3A` 首字节 `0x42` ⇒ **最高两位 00** ⇒ **全局分配（公有）地址** ⇒ Android **不会**分配随机地址 ⇒ ⇒ **「地址每次都变」的前提被实测否掉** ⇒ 地址**可以直接当身份** ⇒ ⇒ **不必把 `deviceId` 改成 UUID 化派生**、**不必做认领后重派生**（少一套持久化、少一处语义变更）。② **令牌是扫描时就有的事实** —— 官方 App 的 `devId` / `deviceId` **就是广播厂商数据 `[0..1]` 的 4 位 hex** ⇒ ⇒ **扫描那一刻令牌已经存在**（**不必先连上**）⇒ ⇒ **多候选守卫可以在连接前完成**。③ **`dt=25` 由我们自己主动拿** —— 官方 App `sendOpenSysBle()` **无调用点** ⇒ **从不主动请求** ⇒ ⇒ 我们**可以主动发 `cmd=3 dt=25`** 取 **EDR MAC**（**芯片烧死** ⇒ 不受 BLE 私有地址随机化影响）⇒ ⇒ 列为**可选加固**（优先级低于地址），载荷布局 ⚠ **待真机核对**。④ ⚠ **`customerId` 在两个口径下都不得作身份** —— 值恒 `177` ⇒ **所有戒指共用** ⇒ 用它当 `sourceId` ⇒ 两台戒指的睡眠**互相覆盖**（数据丢失级）⇒ ⇒ 只配得上**型号 / 固件判别码**。⑤ **兜底留门但不启用** —— 「地址会变」这条前提**已被真机实测否掉** ⇒ ⇒ `StableDeviceKey` / `StableDeviceKeyProvider` **降级为条件触发**（**真机验证发现地址会变才启用**）⇒ ⇒ **本轮不实现**。⑥ **诚实降级不变** —— 「**设备时钟未确认同步 ⇒ 不落库**」已有同款先例 ⇒ 身份不可用同理：**不落 + 记原因**，绝不**用会漂的值硬写**。⑦ **多候选守卫** —— 附近多台同型号 ⇒ **令牌可比对**就比对；**令牌不可得** ⇒ 无法区分 ⇒ **宁可不连、不落库**，**也不混流**。 | **是** ⇒ PRD v1.73 的 `F-WEAR-66` ④⑤ 已覆盖（**地址优先 + 令牌校验** / 广播名·`customerId` 不得作身份 / 落库用设备的稳定身份 / 身份不可用不落库并记原因）。 |
| D-144 | **失败原因优先级修正 + `HOST_OCCUPIED` 口径（2026-11-21）** —— ① **缺陷**：`probeAndClaim` 的最终原因现在会被 `NO_SUPPORTED_DRIVER` **覆盖掉**更具体的原因 ⇒ ⇒ **违背了它自己登记的优先级表**（D-88：`PERMISSION_MISSING > ADAPTER_OFF > HOST_OCCUPIED > NOT_DISCOVERABLE > NOT_PAIRED > NOT_BOUND_TO_THIS_PHONE > DEVICE_NOT_POWERED > UNSUPPORTED > UNKNOWN`；D-91 把 `NO_SUPPORTED_DRIVER` 插在 `UNSUPPORTED` 之后 ⇒ 它**比 `HOST_OCCUPIED` / `DEVICE_NOT_POWERED` 更靠后**）⇒ ⇒ 本次**按既有表修正**（**不新增机制、不新增 `DeviceReason`、不动既有文案键**）。② **`HOST_OCCUPIED` = 「设备被其它 App 占用」** —— 典型场景：官方 App 正连着戒指 ⇒ 第三方 App 连不上、拿不到数据。③ ⚠ **界面不断言「一定是官方 App 占用了」** —— 该现象与「**设备无响应**」在真机上**不可区分** ⇒ ⇒ 只给「**先做一步**（一句可执行的下一步）+ **可操作指引** + **重试**」，**不得给出无法证实的归因**。 | ① **实现违背了它自己登记的优先级表** —— 表是 D-88 明写的「**全局阻塞优先、其余越具体越优先**」；`NO_SUPPORTED_DRIVER` 是**兜底**原因（排在 `UNSUPPORTED` 之后）⇒ 让它**盖掉** `HOST_OCCUPIED` / `DEVICE_NOT_POWERED` ⇒ 用户拿到的是**最笼统**的那条 ⇒ **行动指引错**（D-87「沉默失败」同源：门禁全绿、界面给错方向）⇒ **按既有表修正即可** ⇒ **不新增机制、不新增 `DeviceReason`、不动文案键**（本次是**实现缺陷订正**，不是需求变更）。② **`HOST_OCCUPIED` 的口径** —— 现象是「**设备被其它 App 占用**」（官方 App 连着戒指 ⇒ 第三方 App 连不上，见 PRD `F-WEAR-53`）。③ ⚠ **不断言「一定是官方 App」** —— 真机上「**官方 App 占用**」与「**设备无响应**」**不可区分** ⇒ 界面若断言归因 ⇒ 用户会按错误方向排查 ⇒ 只给「先做一步 + 可操作指引 + 重试」。 | **是** ⇒ PRD v1.73 的 `F-WEAR-67` 已覆盖（`HOST_OCCUPIED` 口径 / 更具体的原因优先 / 界面不断言「一定是官方 App 占用了」）。 |
| D-145 | **血压进入指标体系 + 取不到数据即「不显示」（2026-11-21 所有者裁定）** —— ① **能力位与呈现分离** —— 血压进**能力 / 指标全集**（能力位存在 ⇒ **属于体系的一员** ⇒ **不删项**；`MetricClass` 的**第 16 项**；⚠ **勿与 `PRESSURE`（= 气压）混淆** —— 气压是**环境量**、血压是**生理量**）；**渲染时按「本次是否有数据」过滤** ⇒ ⇒ **无数据 ⇒ 该指标项收起**（⚠ **收进「N 项无数据」折叠行**、**可手动展开**）⇒ ⇒ 「**这一项属于指标全集**」与「**这次有没有数据**」是**两件事** ⇒ ⚠ **能力位与显示元数据仍进体系**（**标准数据必须支持** ⇒ 标签 / 单位 / 图标 / 分组齐备）⇒ ⇒ **等某个来源能产出时自然显示**。② **数据来源** —— 血压**只接受设备显式上报的字段**（协议侧解析件已有：`driver/luckring/` 的 `parseBloodPressure` / `LuckRingBloodPressure`）⇒ ⇒ ⚠ **禁止**任何形式的**推算 / 插值 / 默认值填充**（由心率 / 脉搏波反推 = 编数据）；⚠ **当前没有任何在用驱动能产出真血压** —— 华为表**不报**血压；**JRing 协议层已能解析**（`0x23` 开测量 / `0x24` 复合回包带收缩压与舒张压）但**会话层把血压丢掉了**（本轮**不开启**）；LuckRing 有纯函数但**布局未坐实** ⇒ **零生产调用方**。③ **空态语义** —— 「**收起**」与「**显示 0 值**」**不是一回事** ⇒ 走**收起**（⚠ **沿用 PRD `F-WEAR-34` / `F-WEAR-36` 的全局口径** ⇒ **同一套说法、不另立规则**）。④ **边界** —— 血压**不参与**睡眠评分 / 睡眠效率 / 任何派生指标（仓内当前**没有**睡眠评分实现 ⇒ 本条**明确不接入**；PRD `F-WEAR-62`）；血压**不与**心率 / 血氧**互算**（D-37）。⑤ **能力声明口径不变** —— 沿用 `F-WEAR-59`「**真机拿到过值才逐项声明**」⇒ ⇒ 设备**不提供**血压字段 ⇒ **不声明血压能力** ⇒ 界面**收起**该项。⑥ **形态（本轮落地形状）** —— ⚠ **当前没有任何驱动能产出真血压**（LuckRing 侧只有**解析件 + 原始快照**，**未取到与真机可对照的数值**）⇒ ⇒ **Ⓐ 能力位先开**（枚举 / 模型层**先开这一项**；⚠ **但没有任何驱动声明它** ⇒ **不谎报能力**）**＋ Ⓑ 取不到就收起**（⇒ 界面上**恒为折叠**、**可手动展开**）**＋ Ⓒ 落库不做**（⚠ **双值 schema 未定** —— 收缩压 / 舒张压是**两个值**，现有 `health_sample` 的「**能力 + 窗口 + 单标量**」**装不下** ⇒ ⇒ **本轮不进健康样本表、不进导出的健康数据段**）**＋ Ⓓ 收起无需新逻辑**（复用既有的「**无数据 ⇒ 收进折叠行**」路径，**不新造收起机制**、**不改既有渲染链路**）**＋ Ⓔ 不做「睡眠那种永远占位」**（睡眠**始终独占一行可见**；⇒ ⇒ 血压**取不到 ⇒ 收进「N 项无数据」折叠行** ⇒ ⇒ **不单独占一行**）。 | ① **「进体系」与「取不到就收起」必须同时成立** —— 只进体系不收起 ⇒ 界面上出现一个**永远空的血压卡片**（用户读到「App 支持血压却没数」⇒ 误判设备坏了）；只收起不进体系 ⇒ 血压**从指标全集里消失**（体系不完整 ⇒ 将来设备真报了血压，还得再改一次 PRD + 再改一次全集清单 ⇒ 口径反复）。⇒ **能力位解决「体系完整性」**（有哪些量属于这套指标），**呈现过滤解决「不编数据」**（这次没数就不显示）⇒ ⇒ 两者**分层解决、不冲突**。② ⚠ **不编数据是红线** —— 血压一旦允许推算 / 插值 / 默认值填充 ⇒ 「无数据」就变成「看起来合理的假数」⇒ ⇒ 比**不显示**危险得多（用户会据此判断自己的血压）。③ **「收起」≠「显示 0 值」** —— 0 是**一个数**（收缩压 0 / 舒张压 0 在生理上不可能）⇒ 显示它等于**编了一个数**；而「收起」是**如实说「这次没这个数」**（⚠ **收进「N 项无数据」折叠行** ⇒ **可手动展开查看**）。④ **能力位与呈现分离**沿用仓内既有纪律（`HealthCapability` = 设备声称能报什么 / `MetricClass` = 界面可能显示哪些量，**两件事** ⇒ 同 `D-99` ① / `D-109` ②）⇒ ⇒ 本条**不新造机制**，只是把「过滤」这层补上。⑤ **形态是「先开后用」的最小代价** —— 当前无任何驱动能产真血压 ⇒ ⇒ **先把能力位开出来**（体系完整性 ⇒ 将来设备真能报了**不用再改一次 PRD / 全集清单**）**＋ 取不到就收起**（不编数据）⇒ ⇒ **零新渲染逻辑**（收起复用既有折叠路径）**＋ 零新表**（双值 schema 未定 ⇒ **不落库**）⇒ ⇒ 代价最小，且**不引入「睡眠那种永远占位」的假行**。 | **是** ⇒ PRD v1.73 批内新增的 `F-WEAR-68` 已覆盖（血压列入指标全集 **15 → 16 项** / 取不到数据 ⇒ 该指标项**收起**（收进「N 项无数据」折叠行）/ 能力位与显示元数据仍进体系 / 绝不编数据 / 能力位与呈现分离 / 只接受设备显式上报的字段）；⚠ **HRV 不进体系**（无独立 SDNN ⇒ 上报 = 编数据）由 `F-WEAR-60` ④ 与 `D-141` ⑪ 同步回填。 |
| D-146 | **睡眠阶段的「产得出」口径：图例恒列出**全部档位**（⚠ 现为**五档**：深睡 / 浅睡 / 快速眼动 / 清醒 / **睡眠中**）、当前来源产不出的那档置灰标「（不可得）」（2026-11-21 所有者裁定 + 架构裁定）** —— ① **显示原则（三条，全局适用）** —— **标准数据类别一律支持**（睡眠阶段档位 / 标准健康指标 ⇒ **体系里必须保留位置**：枚举 / 能力位 / 显示元数据 / 文案 / 落库，**不因当前取不到就删项**）⇒ **② 按来源显示**：**产得出的 ⇒ 正常显示；产不出的 ⇒ 不显示这段内容**；⚠ **此处『不显示』= 不取值、不占位；⚠ 位置保留、类别永不消失**（⚠ 标量指标 ⇒ 收进「N 项无数据」折叠行、可手动展开看到该项；⚠ 阶段档位 ⇒ 图例恒列出该档 + 置灰 + 标「不可得」）⇒ ⇒ **别的来源产得出时 ⇒ 自动恢复正常显示**（**不需要再改一次体系**）⇒ **判据只有一条：「这一类数据，当前这个来源产不产得出」**。② **判据 = 「来源可产阶段集合」（能力）**，⚠ **不是「当晚有没有数据」**。③ **图例档位 = **全部档位恒列出**（不删档；⚠ 现为五档）** —— ⚠ **不因取不到就删档**（**删档是有损的**）；**当前来源产不出的那一档 ⇒ 置灰 +「（不可得）」**。④ **灰不灰的判据** —— **灰 ⇔ ( 来源产不出 ) ∧ ( 这一晚也没有该档 )** ⇒ ⇒ **来源产得出 ⇒ 不灰**（⚠ **REM 产得出就不灰**）；**这一晚真出现了 ⇒ 也不灰**（⚠ **数据优先**：**声明属推断 ⇒ 不许拿它去标灰真实数据**）；⇒ ⇒ **产不出且这一晚没有 ⇒ 灰 +「（不可得）」**；⚠ **整晚完全没有阶段 ⇒ 一档都不列**（既有降级形态不变）+「未提供阶段」说明（⚠ 这是**降级形态**、**不是**删档）。⑤ **集合的落点 = 睡眠专属** —— `:core:wearable` 新增 `sleep/SleepStageSupport.kt`：`data class SleepStageSupport(producibleStages: Set<SleepStage>)` + `fun sleepStageSupportOfVendor(vendorId: String?): SleepStageSupport?` + `fun sleepStageSupportOf(sourceId: String?): SleepStageSupport?`（⚠ **返回 `null` = 未知来源 = 不作任何断言** ⇒ 调用方**必须**当「****全部档位**全可产**」）；`driver/huawei/sleep/HuaweiSleepStageSupport.producibleStages`（⚠ **随标定状态变**：未标定 ⇒ ∅ / 已标定 ⇒ {深睡, 浅睡, 清醒}，⚠ **永不 REM**）；⚠ **LuckRing = 遍历全部阶段码的像集**（由**阶段产出代码**推导 ⇒ **单测从生产代码算真值对拍**）；⚠ **JRing = ∅**。⑥ **通道** —— ⚠ **不落 DB**（**零 Room 迁移** ⇒ Room **v11 不动**）⇒ 由**已落库的 `sourceId` 的 vendorId 读时推导**（`:core:data` 的 `SleepNightRecord.stageSupport` = **计算属性** ⇒ **构造签名不变** ⇒ 既有构造点**零改动**）。⑦ ⚠ **不复用任何现有能力声明** —— `HealthCapability`（⚠ **粒度不对**：压根没有「睡眠阶段」这一维）/ 驱动的 `VERIFIED_CAPABILITIES`（⚠ LuckRing **现为 0 项** ⇒ 拿来当判据 ⇒ **每一档都被判成产不出** ⇒ ****全部档位**全灰**）/ 华为官方位图（⚠ **仅 4 项**、且**故意不声明** `HealthCapability.SLEEP`）⇒ ⇒ 三者**与睡眠阶段无关且稀疏** ⇒ 用它们会**误伤** ⇒ ⇒ **另开一张睡眠专属表**。⑧ **泳道** —— **DEEP / LIGHT / AWAKE 固定预留**（形状稳定，⚠ AWAKE 恒 6dp）；**REM 按这一晚实际有的画**（**不预留空层**）；⚠ **不可得档的泳道块用中性灰**（与图例置灰色同一个值 ⇒ 图与图例对得上）。⑨ ⚠ **置灰机制不退役**（⚠ **不删档 ⇒ 置灰仍是「这一档不可得」的唯一可见信号**）—— 「（不可得）」后缀 + 灰化**一并保留**（⚠ **零新增文案** ⇒「（不可得）」**沿用既有文案键**、**零删文案**；⚠ **零新增视觉语言**）。⑩ ****档位模型一个不删**（⚠ 第五档 `ASLEEP` 为新增，见 D-148）** —— `SleepStage.AWAKE` / 优先级表 / 落库列**都不动** ⇒ ⇒ **华为标定落地 ⇒ 清醒自动不灰**。⑪ ⚠ **能力并集必须在「夜融合前」算** —— `SleepNightMerger` 会把夜级 `sourceId` 换成 `FUSED` ⇒ 融合后再查表**必为「未知」** ⇒ ⇒ **会把清醒误标灰**。⑫ ⚠ **华为标定落地要同批改三处** —— ① 标定状态（`HuaweiSleepStageSupport.stageCalibration`）② 能力表推导（**自动跟随**）③ 图例 / 泳道呈现（**清醒档自动不灰**）⇒ ⇒ **同批改、零迁移**。 | ① **为什么不能用「当晚有没有数据」** —— 按当晚裁 ⇒ ① **图例每晚抖动**（同一台设备每晚图例都不一样 ⇒ 用户以为设备在变）② ⇒ 把「这晚没有 REM」说成「设备报不出 REM」= **假陈述**（信息被曲解）⇒ ⇒ 违反原则①（**类别不因取不到就删**）⇒ ⇒ 判据必须是**能力**（来源级的、稳定的）。② **为什么「置灰 +（不可得）」而不是「不列」** —— ⚠ **删档是「有损」的**（藏掉一档 ⇒ 用户永远看不到它 ⇒ **不可逆**）；而**置灰 +「（不可得）」** = **位置保留 + 一个明确信号** ⇒ ⇒ 既**不丢信息**（档位仍在图例里、模型里、落库里）⇒ 又**不撒谎**（明确说「这个来源产不出这一档」）⇒ ⇒ **多列一档无害**（用户看得见）、**少列一档有损** ⇒ ⇒ 宁可多列。③ **为什么「灰 ⇔ (产不出) ∧ (这一晚也没有)」** —— 只看能力 ⇒ 若这一晚真出现了该档却被标灰 ⇒ 那是**假陈述**（「不可得」与「有数据」自相矛盾）⇒ ⇒ 加一条**数据优先**兜底 ⇒ **声明属推断 ⇒ 不许拿它去标灰真实数据**。④ **为什么不能落库** —— 「可产阶段集合」是**来源级的能力**、**不是某一夜的属性** ⇒ ⇒ 落库等于**把一个常量抄进每一夜一行** ⇒ ⇒ **零 Room 迁移**更便宜（读时由 `sourceId` 推导 ⇒ 能力跟着来源走 ⇒ **不会过期**）。⑤ **为什么不能复用能力声明** —— 见正文⑦（**粒度不对 + 稀疏 ⇒ 误伤**）⇒ ⇒ 另开睡眠专属表是**唯一不误伤**的做法。⑥ **为什么「未知来源」要 fail-safe** —— 误标灰是**有损**的（用户以为这档不可得）⇒ ⇒ 宁可多列（多一档无害）⇒ ⇒ 未知 ⇒ ****全部档位**全可产**、**一档都不灰**。 | **是** ⇒ PRD v1.73 批内新增的 `F-WEAR-69` 已覆盖（显示原则三条 / 判据 = 来源可产阶段集合 / 图例恒列**五档**（⚠ 新增第五档「睡眠中」，见 D-148） + 产不出置灰「（不可得）」/ 灰不灰的判据与数据优先 / 泳道规则 / **置灰机制保留** / **档位模型不删** / 不落 DB / 不复用能力声明 / 图例档数恒为**五档**（⚠ 新增第五档「睡眠中」，见 D-148））；⚠ 同批**回填** `F-WEAR-61`（**已裁定 ⇒ 清醒档恒列出 + 置灰「（不可得）」**）与 PRD §6.11.8 ⑥ 的 AWAKE 行。 |
| D-147 | **窗口行去重键按「归属域」分治**（2026-11-21；审查整改）—— ① **问题**：去重键原为 `(capability, sourceId, windowStartMs)`（**不含归属域**）⇒ **行程行与常态行互相挡路** ⇒ 四条**静默丢数据**路径：⑴ 记录期 1 分钟窗口与常态 30 分钟窗口在 **:00/:30 起点相同** ⇒ 常态那半小时的聚合行被丢；⑵ 导入「保留两份」只换 `tripId` ⇒ 副本整份健康数据被丢；⑶ 相邻两场记录的首窗口起点相同 ⇒ 后一场那行被丢；⑷ **迁移自身**的清重复**跨 `tripId`** 分组 ⇒ **升级即删掉另一条行程的窗口行**。② **新键**：`(tripId, capability, sourceId, windowStartMs)`（**唯一索引**）⇒ 行程行之间仍去重、常态行之间仍去重、**两个域互不挡路**。③ **常态行的去重靠「事务内先查后插」**：⚠ SQLite 的唯一索引**视 NULL 互不相等** ⇒ `tripId IS NULL` 的行**不受唯一索引约束** ⇒ 常态行走 `@Transaction` 内的「查 ⇒ 不在才插」（事务在 `BEGIN` 处取写锁 ⇒ 与其它写者**串行** ⇒ **无竞态窗口**）。④ **换索引必须新开版本**（`MIGRATION_11_12`）：⚠ **v11 的形状可能已装到真机** ⇒ 改写 v11 ⇒ 那些库**不会重跑迁移** ⇒ Room 开库的**索引集合校验**失败 ⇒ **App 启动即崩溃**；且 **11.json 是历史 schema 产物**（Room 只生成当前版本的）⇒ 改写后**无法再正确生成** ⇒ ⇒ 只能新开 v12。⑤ **已知遗留**：已升到 v11 的设备上，跨行程的同窗口行**在 v11 那一步就被删掉了**（不可回溯）⇒ v12 只能保证**此后不再丢** ⇒ ⚠ 升级前请**备份**（数据属于用户，PRD 9.5）。⑥ **「一分钟 vs 三十分钟」的撞键被顺带解决**：⚠ 旧键**不含窗口长度** ⇒ 两种颗粒度在 :00/:30 会互相撞键 ⇒ 新键带归属域后**行程行挂 `tripId`、常态行挂 NULL** ⇒ 不同域 ⇒ 不再互撞。 | 审查修复 **STD-6-02** / **SPC-6-02**；PRD `F-WEAR-42` ⑤ |
| D-148 | **未标定时睡眠阶段 = 单档「睡眠中（深浅未分）」**（2026-11-21；审查整改）—— ① **为什么新增这一档**：⚠ 未标定时我们**只知道「在睡」**（厂商给的睡眠区间是【实证】的 ⇒ 区间内必然在睡）⇒ ⇒ **深浅分不出来**（分档需要标定后的权重 / 阈值）⇒ ⇒ 若贴成 `LIGHT`（浅睡）⇒ **那是断言深浅** ⇒ ⇒ 违反「数据不编造」⇒ ⇒ 单开 `SleepStage.ASLEEP` 如实表达。② **谁产它**：**未标定的自研分期**（华为表侧）⇒ 区间内的每一分钟 ⇒ `ASLEEP`；已标定的设备**照旧**产 `DEEP` / `LIGHT` / `AWAKE`（⚠ **永不产 REM**）。③ **优先级**：⚠ `ASLEEP` 排**最后**（= 最弱）⇒ 融合时**永远让位**给更具体的阶段（⚠ 不会用「在睡」盖掉「深睡」）。④ **落库零成本**：⚠ 阶段落库是 **TEXT**（枚举名）⇒ ⇒ **不需要 Room 迁移** ⇒ 老数据照旧读得出。⑤ **UI**：⚠ 图例**恒列五档**（深睡 / 浅睡 / 快速眼动 / 清醒 / **睡眠中**）⇒ 产不出的那档**置灰标「（不可得）」**；⚠ `ASLEEP` 与 `LIGHT` **互斥** ⇒ 泳道**谁出现画谁**（不留空层）⇒ **层数不变**；⚠ 颜色取**调色板的第六个槽位**（`ON_TERTIARY_CONTAINER`）⇒ **不新增视觉语言**（PRD `F-WEAR-09`）；⚠ 文案**如实说「深浅未分」**（⚠ 绝不显示成「浅睡」）。⑥ **红线调整**：原「未标定 ⇒ 阶段恒 `null`」改为「未标定 ⇒ **只产 `ASLEEP`**」⇒ ⚠ **仍然不产 `DEEP` / `LIGHT` / `REM` / `AWAKE`** ⇒ 深浅红线未破。 | 审查修复 **SPC-3-01** / **STD-4-10**；PRD `F-WEAR-44` ㉞ ① / v1.66 ㉞ ① |
| D-149 | **service 44（`0x2C01`）生产路径默认关 + 可注入开关**（2026-11-21；审查整改）—— ① **旧做法**：表侧 `0x0131` 的「新睡眠文件协议」位为真 ⇒ **自动切族** ⇒ ⇒ 生产发的是「**service 44 首命令（`0x2C01`）+ service 10 后续命令（`0x0A02`/`0x0A03`/…）**」的**混族序列**。② **为什么危险**：⚠ **service 44 整族只确证了 `0x2C01` 这一条命令**（探针只探过它的 5 个**载荷**变体 ⇒ **块阶段的命令号从未探过**）⇒ ⇒ 表侧大概率不认 ⇒ ⇒ **睡眠文件取不到**；且真机已读到 `flags=0x0e ⇒ newFile=true` ⇒ **这条路径就是生产默认路径** ⇒ 风险**必现**。③ **新做法**：service 44 改为**显式开关、默认关**（与探针默认关、`0x0A01` 默认关同一套「**未确证能力默认关**」口径）⇒ 要切就显式打开（单测 / 真机确认后）；⚠ **闸门仍放宽**（新协议位为真时**照样尝试下载**）⇒ 失败只是取不到（**不丢数据、不阻断**）⇒ 且日志写明原因。④ **声明序列 = 实发顺序**：⚠ `COMMON_FILE_COMMAND_SEQUENCE` 原先少了 `0x0A02`（取传输参数）⇒ **日志那一行会骗人**（⚠ 日志说没发、实发发了）⇒ 已对齐。⑤ **`0x2C01` 回包结构化留痕**：⚠ 原先只打 raw 日志 ⇒ 现补**长度 + 原始字节**并标注「**未解析**」⇒ 下一轮探针拿真机回包即可**反推形态**（**不靠猜**）。 | 审查修复 **SPC-1-02** / **STD-1-12**；PRD `F-WEAR-44` ⑳ / ㉓ |
| D-150 | **分钟网格级落库的「头部截断」与「人为空洞」修正**（2026-11-21；审查整改）—— ① **旧口径**：遍历**绝对分钟网格**，把每分钟的末尾**裁到「包含该分钟的区间」的末尾** ⇒ ⇒ ⑴ 区间的**头部**（`startMs` → 第一个整分钟）**整段丢失**（最多 **59 秒/段** ⇒ 一晚上十几段 ⇒ **累计可丢十几分钟**）；⑵ 两段相接时（`[0,100s)` + `[100s,200s)`）⇒ 第二段的头（`[100s,120s)`）**没人认领** ⇒ 落库出现 **20 秒空洞** ⇒ ⇒ 界面把它读成「**中途醒来**」⇒ **假的**；⑶ ⇒ 落库**总时长偏少**、**入睡时刻被推后**。② **新口径**：**逐区间**走一遍，在**分钟边界**处切开 ⇒ ⇒ 每个区间被**完整覆盖**（头尾都不丢、段间不留空洞）⇒ ⇒ 落库总时长 = 区间总长（⚠ **不增不减**）⇒ ⇒ 与「区间级」口径**一致**。③ **分钟桶 = 向下取整**（⚠ 原为向上取整）⇒ ⇒ 网格里**始终有**「包含区间起点的那一分钟」。④ **首段可能不足一分钟**（区间头不足整分钟时）⇒ ⚠ 那是**真实存在**的睡眠 ⇒ **保留**（⚠ 丢掉才是**少算**）。 | 审查整改（核验报告 §4.4）；PRD `F-WEAR-44` ㉞ / §2-4 所有者裁定 |
| D-151 | **睡眠阶段优先级可由用户排**（2026-11-21；审查整改 **SPC-7-08** + 所有者裁定 2-3「要列**且可编辑**」）** —— ① **可编辑的是什么**：**「阶段优先级的顺序」**（多源对同一段时间报出不同阶段时按这个顺序择优）；⚠ 缺省 = **深睡 > 浅睡 > 快速眼动 > 清醒**（所有者裁定 2026-11-20）。② **为什么不开放数值仲裁那四个旋钮**（策略 / 来源优先级 / 滞回 / 融合）：睡眠走**区间仲裁**（`domain.mergeSleepNights`）⇒ ⇒ 那四个**一个都不适用** ⇒ ⇒ 开放它们 = 给用户四个「**改了也没用**」的假旋钮 ⇒ **比锁着更糟**（界面在骗人）。③ **落点**：`domain/SleepStagePriority.kt` 新增 `EDITABLE_SLEEP_STAGES`（四档，**不含** `ASLEEP`）/ `sleepStagePriorityOf(wire)`（⚠ **认不出就退回缺省** ⇒ 不编造）/ `sleepStagePriorityWireOf(order)`；`core:datastore` 新键 `wear_sleep_stage_priority`（⚠ **不分场景** ⇒ 不进 `arbitration_` 前缀）；`feature:health` 的 `HealthViewModel` 读该设置 ⇒ 传进 `sleepDayUiModelOfWindow` ⇒ ⇒ `mergeSleepNights(stagePriority = …)`（⚠ **该参数本来就支持** ⇒ 本轮只补接线）。④ ⚠ **「睡眠中（深浅未分）」恒排最后**（⚠ 兜底档 ⇒ 恒最弱 ⇒ **不由用户排** ⇒ `sleepStagePriorityWireOf` 恒剔除它）。⑤ ⚠ **缺省值有两处**（`core:datastore` 的字面量 + 领域的列表）⇒ ⇒ **必须逐字一致** ⇒ 由 `feature:settings` 的**跨模块单测**钉死。⑥ ⚠ **改顺序会改变合并结果**（⚠ 不是假旋钮）⇒ 由 `core/wearable` 的合并单测钉死。 | 审查整改 **SPC-7-08**；PRD `F-WEAR-39` ⑤ / §6.11.3 |

**真机验证状态（2026-11-11）**：**D-42 ~ D-45 四项均已真机复测通过** —— 用户在同一台手机上逐条验证并确认「已完成测试，正确」：关闭大图后缩略图条保留、大图左右滑动能切图、「我的」页「关于」在「设置」下方且设置页不再有「关于」、昵称保存后立即显示且重进仍在。同期待复测通过的还有 **D-40** 的照片地图崩溃修复（7000+ 张照片进照片地图页并连续操作，未再崩溃）。

**登记规则**：任何实现层新增项都要在此登记。若某项实质上改变了用户可感知的行为，**必须先回改 PRD**，不能只登记在这里。

### 9.4 里程碑完成定义（DoD）

每个里程碑收尾必须全部满足：

| # | 条件 |
| --- | --- |
| 1 | 该里程碑对应的 PRD 需求已全部实现，且**在本文档 §9.1 的映射表里逐条可追** |
| 2 | §8.2 / §8.3 中与该里程碑相关的测试用例**全部通过** |
| 3 | 覆盖率不低于 §8.7 目标，且无下降回归 |
| 4 | CI 四道门禁全绿（ktlint / detekt / lint / checkStringKeys） |
| 5 | 该里程碑涉及的 PRD 验收标准（MA-* 与各节验收）已手工走通，**结论记入 `docs/` 下的里程碑验收记录** |
| 6 | 新增的 §9.2 待办已闭环：要么验证完成，要么转为明确的技术决策并记录 |
| 7 | 本文档中与该里程碑相关的 `[待定]` 已拍板，`⚠ TODO` 已回填 |

---

### 9.5 未确定但被当作已确定的事项（**动手前必读**）

> 本节是 2026-09-19 对全文做的一次专项自查结果。判断标准只有一条：**这句话是查证过的，还是我猜的？**
> A 类已在本文档内修掉；B 类已把「断言」改写成「待验证」；C / D 类无法在本文档内解决，已分别落到 PRD 修订需求与 §9.2 的 TODO 项。

#### A 类：文档内部矛盾与缺失（可直接修，**已修**）

| # | 位置 | 问题 | 处理 |
| --- | --- | --- | --- |
| A1 | §3.1.1 vs §3.2 | `media_index` 定义了 `indexedAt`，但 §3.2 的 `indexFingerprint()` 查的是 `dateModifiedMs` —— **该列根本不存在**，照写会编译不过 | 已补列 |
| A2 | §3.1.1 vs §3.2 | `(mediaStoreId, mediaType)` 只声明为**唯一索引**，而 §3.2 用 `@Upsert` —— Room 的 `@Upsert` 按**主键**判定冲突，单靠唯一索引会抛约束异常 | 已改为复合主键，并补上理由 |
| A3 | §4.10 vs §3 | §4.10 构造函数引用 `ElevationCacheDao`，§2.3 还说它「内含 LruCache 与 DB 缓存」，但全篇**没有定义高程缓存表与 DAO** | 已补 `elevation_cache` 表与 `ElevationCacheDao` |
| A4 | §7.6 vs §1.3 T-01 | `.gitignore` 排除 `app/libs/*.aar`，而 T-01 又把「下载 aar 放 app/libs」列为候选引入方式 —— **二者互斥**：一旦排除，新克隆与 CI 直接编译不过 | 已改为条件化说明，并把「T-01 必须闭环」写成硬要求 |
| A5 | §5.4 vs §5.2 | `PlanPick` 路由只带 `routeId`，但 P-03 需要知道当前在选起点还是终点（`PlanPickViewModel.pickTarget`） | 已补 `target` 参数 |

#### B 类：把猜测写成了事实（**已改为待验证**）

| # | 位置 | 原文怎么写的 | 风险 | 处理 |
| --- | --- | --- | --- | --- |
| B1 | §1.3 | 列出一整套依赖版本号（AGP 8.7.3 / Kotlin 2.1.0 / Compose BOM 2024.12.01 / Hilt 2.53.1 / Room 2.6.1 / Vico 2.0.0-beta.2 / KSP 2.1.0-1.0.29 …） | **全部是凭经验填的**，没核对是否真实存在、是否互相兼容 | **✅ 已核实（2026-09-19）**：20 个版本号**全部真实存在**，但整体偏旧（最新 AGP 已 9.4.1、Kotlin 2.4.20）；Vico 已改 3.3.1。详见 §9.2.1 |
| B2 | §4.1 | 代码注释「收敛快，**实测** < 4 次即达 EPS」 | **没人测过**，却写成了实测结论 | 改为「预期」，并指向单测断言 |
| B3 | §4.11 | 断言 GCJ-02 偏移「**300–800 m**」 | 该区间未采样验证 | **✅ 已采样实测（2026-09-19）**：真实区间 **40.9–686.3 m**（中位 430.5，1% 的点 < 100 m）。单测边界与说明已按实测值改写为 **30–800 m**；原「100–1000 m」的放宽值也已作废 |
| B4 | §4.2 | 「差分距离受影响 **< 0.5%**」 | 未实测 | **✅ 已实测（2026-09-19）**：最大 **0.53%** → 「< 0.5%」**不成立**；已改为「中位 0.062%、最大 0.53%，按 ≤1% 设计」 |
| B5 | §3.4 / §4.5 | 「10800 点插入 **< 1.5 秒**」「10000 点抽稀 **< 30ms**」 | 这两个性能指标是**本文档自己拍的**，不是 PRD 要求，也没有基准数据 | 视为「待基准测试确定的目标值」——达标与否本身不作为验收门禁，PRD 9.1/9.2 的指标才算 |
| B6 | §4.4 | 加速度计算法「自适应阈值 = 预热期峰值 **0.6 倍**」「带通 **二阶** Butterworth」 | PRD 4.5.4 只给了 0.5–3Hz 与「低通去重力」，**滤波器阶数与阈值系数是本文档补的**，无真机数据支撑 | 已加注：仅当起点，须用真机步行数据核定 |
| B7 | §4.3 | 海拔漂移修正系数 `k = 0.1`（有气压计）/ `0.15`（无气压计） | 自创参数，未在真机海拔序列上验证过收敛性与跟随速度 | 同上，标注为待核定 |
| B8 | §4.6 / §4.7 | 聚合单元格「60dp」、DEM 采样间距「50m」 | 自创参数 | 60 dp 仍为可调设计值；**DEM 采样间距已发现问题**：GLO-90 是 90 m 栅格，按 50 m 取点是过采样，应改为按数据源分辨率自适应（见 §9.2.3 B8） |
| B9 | §7.1 | 注释「高德 SDK 官方已内置 consumer rules，一般无需手写」 | **未查证** | **✅ 已证伪（2026-09-19）**：jar 内无任何 proguard 规则 → **必须手写**；§7.1 已补 keep 规则初稿 |

#### C 类：PRD 层面未定义或自相矛盾（**已于 PRD v1.11 全部裁定并落地**）

| # | 问题 | 具体冲突 / 空白 | 影响 |
| --- | --- | --- | --- |
| C1 | **`trip.status` 取值两处不一致** | PRD 6.3.1 的状态机是 `IDLE / RECORDING / PAUSED / STOPPED`（保存或丢弃后回到 IDLE）；PRD 7.1 表里却是 `RECORDING/PAUSED/FINISHED`。**一条已保存的记录在库里到底是什么值？** | 本文档 §3.2 按 `FINISHED` 写（照抄 7.1），但这等于**替 PRD 做了裁决**。若不澄清，查询「所有已完成记录」的条件就无人能确认 |
| C2 | **`caloriesKcal` 没有计算公式** | PRD 7.1 定义了字段、`F-HIS-22` 要求显示，但 PRD 全文没给算法 | 一个已定型字段配一个不存在的算法，无法实现也无法验收 |
| C3 | **平均速度 / 配速无定义** | `avgSpeedMps` 是 `distance / movingDuration` 还是 `distance / duration`（含暂停）？`avgPaceSecPerKm` 同理。PRD 未说 | 同一条轨迹会算出两个不同的「平均速度」，导出文件里的值也无从对齐 |
| C4 | **分段表（`splits`，`F-HIS-25`）无切分规则** | 按公里分段时，横跨暂停的那一公里如何计时？`byAltitudeGain` 的 100m 边界如何对齐（累计爬升的整数倍？） | 分段表是详情页的核心展示，规则不定则每公里配速不可比 |
| C5 | **多登顶点时的上下山切分规则缺失** | `F-REC-36` 说「登顶点是去程与返程的分界点」，`F-REC-34` 又说支持多个登顶点（连穿山头）。**多个登顶时怎么切？** 取首个 / 取最高 / 逐段切？ | 直接决定 `legs.outbound` / `legs.return` 与 `F-HIS-26` 分段统计的结果 |
| C6 | **`F-MEDIA-41` 的照片关联判距未指明坐标系** | 规则是「位置在轨迹 500m 范围内」，但照片原始是 WGS-84、轨迹是 GCJ-02 | 若不先统一坐标系，500m 判距会变成「几百米系统偏移 + 500m 容差」，**照片会大面积错关联或不关联**。本文档 §4.2 已禁止跨坐标系混算，但 PRD 没写明，实现时极易踩 |
| C7 | **GPX 导出的字段映射与丢弃规则未给** | GPX 1.1 表达不了步数、标记类型、暂停分段、计划线路、照片引用。导出时是**丢弃**还是写**自定义扩展命名空间**？PRD 7.2 只说「GPX 表达能力弱」 | 影响 `F-IO-04` 的实际价值——用户拿 GPX 去 Garmin，到底会丢什么，没人说得清 |
| C8 | **ZIP 内 `settings.json` 的导入行为未定义** | PRD 7.4 说该文件可选、`F-IO-03` 说备份含设置，但**导入时是否覆盖本机设置、是否提示、能否选择性跳过**，PRD 与本文档都没写 | 这是**覆盖用户本机设置**的破坏性动作，规则未定就实现，等于埋一个静默篡改设置的坑 |

> **原处置建议**（已执行完毕）：C1 ~ C5 由产品侧一次拍板后统一修订 PRD（对应 §9.2 的 T-20）；C6 ~ C8 属规格补全，并入 PRD 下一版（对应 T-21）。

**裁定结果（PRD v1.11，新增 12 条需求，总数 257 → 269）**

| # | 裁定 | 新增编号 |
| --- | --- | --- |
| C1 | `trip.status` 只取 `RECORDING` / `PAUSED` / `FINISHED`；`IDLE` / `STOPPED` / `SAVED` / `DISCARDED` 是**会话状态、不落库**；**只有 `FINISHED` 进列表与统计**，另两个仅供崩溃恢复 | 无（6.3.1 补说明） |
| C2 | 卡路里改用 **MET 分段估算法 v1**（上坡 7.0 / 下坡 4.0 / 平地 4.5，按净海拔斜率 ±3% 判定），新增**体重**设置项（默认 65kg），界面标注「估算」，公式版本写入 `README.txt` | `F-HIS-35`、`F-SET-06` |
| C3 | 平均速度 = `距离 ÷ 运动时长`（**不含暂停**）；平均配速同理；距离 < 50m 时显示「—」、导出写 `null` | `F-HIS-33`、`F-HIS-34` |
| C4 | 分段表按**累计运动距离每 1km** / **累计爬升每 100m** 切分；**暂停时间不计入任何段**；尾段照常列出 | `F-HIS-36` |
| C5 | 上下山分界取**时间上最后一个登顶点**（不取最高点——「先登主峰、再连穿山头、最后从另一侧下撤」时按最高点会把下撤前的山脊行走错算进返程） | `F-REC-37` |
| C6 | 照片判距**必须先把照片转 GCJ-02** 再与轨迹比距离，禁止跨坐标系混算 | `F-MEDIA-43` |
| C7 | **GPX 恒用 WGS-84、不受导出坐标系设置影响**（沿用 GCJ-02 会静默偏移几百米）；每个 segment 一个 `<trkseg>`；marker 用 `<wpt><type>` 写枚举原文；**不使用自定义扩展**；导出后必须提示丢弃项 | `F-IO-14/15/16` |
| C8 | `settings.json` **默认不导入**；用户显式勾选后须列出将被改变的项并二次确认；**语言始终不导入**（设备偏好 + 会触发界面重建、掩盖导入结果） | `F-IO-36/37` |

> **实现落点**：C2 / C3 / C4 / C5 的实现规格见本文档 §4.12；C6 的坐标系规则见 §4.1 调用点清单；C7 映射规则见 PRD 7.2.1；C8 行为见 PRD 7.4 与 §5.2 的 P-17 契约。
>
> **这一轮的价值在于**：这 8 项此前都是「字段已定型、算法不存在」或「规则看似清楚、实则没说坐标系」，不澄清就会各自实现出不同结果，且要到联调或验收时才暴露。**在动手前一次性裁定，成本最低。**


#### D 类：第三方 API / 平台行为未经查证（已在 §9.2 落成 TODO）

| # | 未经查证的内容 | 落在哪 |
| --- | --- | --- |
| D1 | `MapsInitializer.updatePrivacyShow/updatePrivacyAgree` 的签名与参数含义（§1.5 写成了既定调用） | T-16（与 T-06 合并核对） |
| D2 | 高德 SDK 是否内置 consumer-proguard 规则（§7.1 写成事实） | **✅ 已查（T-17）**：无内置规则，须手写 |
| D3 | 高德 SDK 的 Maven 坐标 `com.amap.api:3dmap` / `com.amap.api:location` 是否可用（§1.3 的 toml 里已写成事实） | T-01（已存在，但 **toml 里的写法本身也是假设**，需同步修正） |
| D4 | Vico 2 的 artifact 坐标 `com.patrykandpatrick.vico:compose-m3` 是否正确 | 并入 T-10 |
| D5 | 限定 locale 后 `en-XA` 伪本地化是否仍可用（直接关系 `F-I18N-40`） | T-18 |
| D6 | AGP / Kotlin 的弃用 API 现状（`kotlinOptions` → `compilerOptions`、`resourceConfigurations` → `localeFilters`）；叠加 §7.4 的 `warningsAsErrors = true`，弃用警告会让 CI 直接变红 | **✅ 已查（T-19）**：`kotlinOptions` 自 Kotlin 2.0 弃用、`resourceConfigurations` 自 AGP 8.8 弃用；§7.1 已补两种正确写法 |

#### 自查结论

本文档中**每一个具体数值**都要分成两类看：「PRD 给的」还是「本文档补的」。后者（滤波系数、抽稀容差、采样间距、性能目标、偏移量区间）**都是待核定参数，不是结论**。§4.11 的参数总表已标注出处列，但出处为 PRD 的那些是**继承来的**，其正确性取决于 PRD 本身的可靠性——这也是为什么 PRD 里的技术断言（如原 6.2.2）需要同样严格地查证。

**2026-09-19 收尾状态**：A 类 5 项已修；B 类 9 项已改为待验证；C 类 8 项已由 PRD v1.11 裁定并落地；D 类 6 项全部落成 §9.2 的待办（T-16 ~ T-21）。**剩余未闭环的只有 §9.2 的 21 项实测/查证项，以及 B 类中需真机数据核定的参数**——这两类都必须等 M0 骨架起来、能在真机上跑之后才能推进。

---

## 10. 修订记录

| 版本 | 日期 | 修订人 | 说明 |
| --- | --- | --- | --- |
| v1.58 | 2026-12-01 | ▲ | **第三轮全量代码审阅（2026-12-01 报告）的实现层登记** —— 修复清单见 §9.3 **D-140**；文档侧同步：① **§7.3 CI 示例**改为指针式订正（与实际 `build.yml` 脱节两代 ⇒ 现行口径以摘要表为准）；② **§7.4 lint 配置**改为根脚本集中配置口径（`abortOnError` + 三条 i18n 红线为 error；`warningsAsErrors` 棘轮不统一开）；③ 头部上游基线 PRD v1.75 → **v1.76**；④ 门禁清单见 CONTRIBUTING（补 `check_test_baseline.py`）。详见 [docs/archive/GoHiking-代码审阅报告-2026-12-01.md](./archive/GoHiking-代码审阅报告-2026-12-01.md) |
| v1.57 | 2026-11-23 | ▲ | **全量代码审阅整改（2026-11-23 报告）的实现层登记与基线订正**：① **头部基线订正** —— 上游 PRD 由 v1.74/380 条改为 **v1.75/382 条**（此前头部与本站 v1.56 修订记录自相矛盾，属 `CLAUDE.md` §4 自述「索引写 380、汇总实际 382」缺陷的残留）；② **模块计数订正** —— §2.1 依赖图补 `:core:designsystem` 节点（原图声明「11 个」却只画 10 个）、删除描述旧状态的脚注；③ **§2.1 依赖规则标题订正** —— 原文写「CI 用 `import` 静态检查强制」，但仓库里**没有该脚本**、CI 也**没有该 job** ⇒ 改为「人工评审把关（无自动化检查，见 CLAUDE.md §3.1）」，不再宣称不存在的门禁；④ **§3.1 迁移链补 v13**（`MIGRATION_12_13`：`recording_state` 补汇总极值四列）；⑤ **§3.5 / §4.11** 补本轮新增键与阈值说明；⑥ **§7.4** 记录 detekt 阈值改为棘轮（阈值收到「略低于现状」，新增代码立即被拦）。详见 [docs/archive/GoHiking-代码审阅报告-2026-11-23.md](./archive/GoHiking-代码审阅报告-2026-11-23.md) |
| v1.56 | 2026-11-21 | ▲ | **仲裁子页的睡眠条目「可编辑」落地**（审查整改 **SPC-7-08**；裁定 2-3 的后半截 ⇒ §9.3 新增 **D-151**）：① **可编辑 = 调「阶段优先级的顺序」**（⚠ 多源重叠时按这个顺序择优；⚠ 缺省 = 深睡 > 浅睡 > 快速眼动 > 清醒）—— ⚠ `mergeSleepNights` 的 `stagePriority` 参数**本来就支持** ⇒ 本轮只补「设置 → 读路径 → 合并」的接线；② **落库**：新键 `wear_sleep_stage_priority`（⚠ **不分场景** ⇒ 不进 `arbitration_` 前缀）；③ ⚠ **认不出的顺序一律退回缺省**（`domain/sleepStagePriorityOf` ⇒ **不编造**用户没排过的顺序）；④ ⚠ **数值仲裁那四个旋钮对睡眠不适用** ⇒ **不开放**（⚠ 假旋钮比锁着更糟）⇒ 睡眠在页面上走**专属的阶段优先级编辑器**；⑤ ⚠「睡眠中（深浅未分）」**恒排最后**（⚠ 兜底档 ⇒ 恒最弱）。PRD 同步升至 **v1.75**（**需求条数不变**） |
| v1.55 | 2026-11-21 | ▲ | **代码审查整改（2026-11-20 报告 + 2026-11-21 核验）的实现层登记与文档收口** —— **§9.3 新增 D-147 ~ D-150 共 4 条**（D-147 窗口行去重键**按归属域分治** / D-148 未标定时睡眠阶段 = 单档「睡眠中（深浅未分）」 / D-149 service 44 生产路径**默认关** + 声明序列对齐实发 / D-150 分钟网格级落库的**头部截断**与**人为空洞**修正）；**改写 D-134**（旧唯一索引**不含归属域** ⇒ 作废，取代于 D-147）、**改写 D-127 红线一**（未标定 ⇒ 只产 `ASLEEP`，深浅红线未破）；**§1.3** 依赖基线表补 `robolectric`（修表体被空行隔断）；**§2.1** 模块清单补 `:feature:health`（9→10 个，计数与枚举对齐）+ 依赖规则表两行修复（**原缺第二格 / 多两格 ⇒ 整行被 GFM 丢弃**）；**§2.2** 公开接口一览：`health_sample` 的 DAO 数 **7 → 9**（补 `SleepNightDao` / `SleepSegmentDao`）、新增行**并回表体**（原被空行隔断）+ 补本轮新增接口（`arbitration/PhoneHealthSources` 由 `core:data` **下沉到 `core:wearable`** ⇒ 消除 `core:designsystem → core:data` 的**分层倒置**；`domain/SleepStage.ASLEEP`）；**§3.1** 数据库版本 **11 → 12** + 迁移链补 `MIGRATION_11_12`（⚠ **必须新开版本**：v11 的形状可能已装到真机 ⇒ 改写 ⇒ Room 开库索引校验失败 ⇒ **启动即崩溃**）+ **§3.1.2** 补 v11→v12 一行；**§5.2** 页面契约表补 P-22 ~ P-25；**§3.5** DataStore 键表补 `wear_*` 与仲裁键形状规则。PRD 同步升至 **v1.74** |
| v1.0 | 2026-09-19 | — | 初稿。基于 PRD v1.8 编写，覆盖六块：① 全局工程基线（依赖基线、代码规范、隐私合规启动时序、错误约定）；② 模块与分层落地（模块清单与依赖方向、各 core 模块公开接口、Hilt 依赖图、线程与并发模型、单一状态源）；③ 数据层设计（Room 版本与迁移策略、DAO 方法签名、批量写入与事务边界、DataStore 键表，并补充 `recording_state` / `media_index` 两张表与 `track_point.distanceM` 列）；④ 关键算法规格（坐标转换含完整实现与调用点清单、距离与速度、海拔融合与**双累加器分离**、计步四级降级、Douglas-Peucker 抽稀容差表、网格聚类、线路评估与难度、候选线路生成、提醒引擎、高程三级降级，共 29 个单元测试用例 + 参数总表）；⑤ 页面 × ViewModel 契约（MVI 基类、P-01~P-18 全量契约表、P-08 详细契约、导航图）；⑥ 平台能力实现（前台服务与记录会话、定位主备切换、传感器、地图封装与生命周期、TTS、崩溃恢复）；⑦ 构建与 CI（Gradle 配置、签名、GitHub Actions 流水线、Lint 与 detekt 门禁、i18n 资源键对齐脚本、Git 规范）；⑧ 测试计划（五层分层、用例清单、覆盖率目标、测试替身清单、手工验收映射 PRD 各节验收标准）；⑨ 需求映射与待办（需求域→模块→里程碑映射、14 项 `⚠ TODO(M0)` 实测清单、11 项设计补充登记、里程碑 DoD）。**本文档不复制 PRD 需求正文，一律以需求编号引用 PRD。** |
| v1.1 | 2026-09-19 | — | **新增 T-15：高德是否提供「智能算路 / 多备选路线推荐」能力**（用户提出）。初步查证发现两项与 PRD 6.2.2 既有假设冲突的线索：① 地图 SDK `RouteSearch` 除 `WALK_DEFAULT` 外还有 **`WALK_MULTI_PATH`（步行多路径）** 模式；② 步行 Web API `/v5/direction/walking` 有 **`alternative_route` 参数**（1/2/3，不传默认一条）。PRD 6.2.2 写的「高德步行规划单次只返回一条最优结果」因此**可能不成立**。据此：§9.2 的 TODO 清单由 14 项增至 **15 项**；新增 §4.8.1，列出四个待测候选接口（地图 SDK 多路径模式 / 旧构造签名兼容性 / Web API `alternative_route` / 导航 SDK `TravelStrategy.MULTIPLE` + `getNaviPaths()`）与「四种实测结论分别对应哪种选型」的**判定规则**，并声明若原生能力可用则 §4.8 的「构造垂直偏移途经点」策略**应整体废弃**。**本条暂不改 PRD**——待 M0 实测出确定结论后再回改 PRD 6.2.2（按 §0.1 的边界规则，PRD 不承载未经验证的技术假设，但也不因猜测而改动）。 |
| v1.2 | 2026-09-19 | — | **全文专项自查「未确定但被当作已确定」的事项，共 28 项，并同步修订 PRD 至 v1.10**：<br>**A 类（文档内部矛盾，5 项，已修）**——`media_index` 缺 `dateModifiedMs` 列却已被查询；`(mediaStoreId, mediaType)` 只声明唯一索引与 `@Upsert` 冲突（Room 按主键判定）；`ElevationCacheDao` 在 §4.10 被引用但全篇无表定义；`.gitignore` 排除 `app/libs/*.aar` 与 T-01 的 aar 引入方式互斥（会导致新克隆与 CI 编译不过）；`PlanPick` 路由缺 `target` 参数。<br>**B 类（猜测写成事实，9 项，已改为待验证）**——§1.3 整套依赖版本号未经核对；§4.1「实测 < 4 次收敛」是编的；§4.11 的 GCJ-02 偏移「300–800m」断言未采样且会导致测试假失败；§4.2「< 0.5%」未实测；§3.4/§4.5 的两个性能目标是自拍而非 PRD 要求；§4.4 滤波器阶数与自适应阈值系数、§4.3 漂移修正系数均为自创参数、无真机数据；§7.1「高德官方已内置 consumer rules」未查证（若否，Release 会崩溃且只在 release 变体现形）。<br>**C 类（PRD 层面空白/矛盾，8 项，本文档无权裁）**——`trip.status` 在 PRD 6.3.1 与 7.1 两处取值不一致；`caloriesKcal` 有字段无公式；平均速度/配速无定义；`splits` 分段无切分规则；多登顶点时上下山切分规则缺失；`F-MEDIA-41` 照片关联判距未指明坐标系（混算会大面积错关联）；GPX 导出字段映射与丢弃规则未给；ZIP 内 `settings.json` 的导入是否覆盖本机设置未定。<br>**D 类（第三方 API 未查证，6 项）**——已全部落成 §9.2 的 T-16 ~ T-21。<br>**结构变更**：新增 §9.5「未确定但被当作已确定的事项（动手前必读）」；§3.1.1 由「新增两张表」扩为「新增三张表」（补 `elevation_cache`）；§9.2 TODO 清单由 15 项增至 **21 项**；§0.2 导航表同步。**本版未改任何需求，PRD 同步升至 v1.10（撤回 6.2.2 未验证的技术断言）。** |
| v1.3 | 2026-09-19 | — | **§9.5 C 类 8 项待裁定项全部裁定落地，PRD 同步升至 v1.11（新增 12 条需求，257 → 269）**：C1 `trip.status` 语义（会话态不落库、只有 FINISHED 进列表与统计）；C2 卡路里 MET 分段估算公式 v1 + 体重设置项；C3 平均速度/配速口径（分母用运动时长）；C4 分段表切分规则（按运动距离/累计爬升，暂停不计入）；C5 多登顶点取**时间上最后一个**作为上下山分界；C6 照片判距必须先转 GCJ-02；C7 **GPX 恒用 WGS-84、不受导出坐标系设置影响** + 字段映射与丢弃规则；C8 `settings.json` 默认不导入、语言始终不导入。<br>**本文档配套变更**：新增 **§4.12 统计指标与分段计算**（`TripStatsCalculator` / `CalorieCalculator` / `SplitsCalculator` / `LegSplitter`，含「`splits`/`legs` 不落库、汇总统计落库」的存储决策与「暂停时长无法从轨迹点反推，必须逐段记录并随记录落库」这一关键约束）；§4.1 调用点清单补 GPX 恒定 WGS-84 与照片判距两行；§3.5 补 `body_weight_kg`；§5.2 的 P-17 契约补 `restoreSettings` / `settingsDiff`；§9.2 的 T-20 / T-21 标注为已裁定；§9.5 C 类补「裁定结果」表。**条数复核**：需求表逐行重算为 269 条（P0 131 / P1 121 / P2 17），修正初稿误记的 270。<br>**当前剩余未闭环项**：§9.2 的 21 项实测/查证，以及 B 类中需真机数据核定的参数——均需等 M0 骨架能在真机运行后推进。 |
| v1.4 | 2026-09-19 | — | **把 §9.2 里「能在 PC 上验的」全部验掉，清单按可验证性重排为 §9.2.1（15 行，已完成）/ §9.2.2（6 行）/ §9.2.3（9 行）；PRD 同步升至 v1.12（只澄清技术背景，需求 269 条不变）**。验证脚本落在 `tools/m0-verify/`（可复跑，含一个纯 Python 的 Java class 解析器）。<br>**结论落地**：<br>**① 高德（T-01/T-05/T-06/T-13/T-16/T-17）**——公网 Maven **只有 jar 没有 aar**，四件套版本都停在 2024 年；`updatePrivacy*` 签名与 §1.5 **完全一致**（不用改）；**无 `ClusterOverlay`**（自研聚类是唯一选择）；`Hight_Accuracy` 是高德原文拼写但属**枚举常量**；**jar 内无任何 proguard 规则 → keep 规则必须手写**（§7.1 补初稿）。<br>**② 补上一个漏掉的依赖**：`PoiSearch`/`Inputtips`/`RouteSearch` **都不在 `3dmap` 包里**，在 `com.amap.api:search` 里 → §1.3 依赖清单原先缺这一项，已补 `amap-search`，并在「关键约束」里写明高德是四件套。<br>**③ 多路径（T-15 API 面 + PRD 6.2.2）**——确认 `RouteSearchV2.AlternativeRoute.ALTERNATIVE_ROUTE_ONE/TWO/THREE` + `setAlternativeRoute(int)` 存在（首选），`WALK_MULTI_PATH` 与两个构造签名存在，步行 Web API **v5** 的 `alternative_route` 由官方文档确认（v3 没有），导航 SDK 的 `TravelStrategy.SINGLE/MULTIPLE` + `getNaviPaths()` 存在。**PRD 6.2.2「单次只返回一条」正式作废**，「构造垂直偏移途经点」由主策略降为兜底。<br>**④ 三个自拍参数改为实测值（B2/B3/B4）**——GCJ-02 偏移真实区间 **40.9–686.3 m**（原写 300–800 错、放宽后的 100–1000 也错，单测边界改为 30–800）；用 GCJ-02 算距离最大相对误差 **0.53%**（原写「< 0.5%」不成立，改按 ≤1%）；迭代收敛 `eps=1e-9` → ≤4 次、`1e-12` → ≤6 次，并明确禁止单步近似反解（误差 0.59–3.40 m）。<br>**⑤ 高程（T-07）**——三个候选服务本机网络均可连通、支持批量；**但实测发现 DEM 90 m 在陡峭山峰系统性低估海拔**（泰山低 54 m、黄山低 135 m）→ §4.10 补精度陷阱说明与三条应对；DEM 采样间距 50 m 与 90 m 栅格不匹配，改为按数据源分辨率自适应（B8）。<br>**⑥ 构建配置（T-19）**——`kotlinOptions` 自 Kotlin 2.0 弃用、`resourceConfigurations` 自 AGP 8.8 弃用，**叠加 `warningsAsErrors = true` 会直接编译失败**；§7.1 给出 `compilerOptions` 与 `localeFilters` 两种正确写法与版本取舍规则。<br>**⑦ 新增登记项 D-12**（首次登记时误编为与他项重复的 D-10，已在 v1.5 订正）：线路爬升评估须标注为「估算」（DEM 低估是系统性偏差，不是随机误差），**建议新增 PRD `F-PLAN-46`，当时待确认**。<br>**仍未闭环**：§9.2.2 的 6 行（需要高德 Key 或 M0 构建产物）与 §9.2.3 的 9 行（必须真机）。 |

| v1.5 | 2026-09-19 | — | **D-12 落地 PRD：新增 `F-PLAN-46`（爬升 / 最高海拔标注「估算」），PRD 同步升至 v1.13（269 → 270 条需求）**。<br>**落地内容**：PRD 6.2.3 补「需求」表并写明标注义务与实测依据（DEM 在陡峭山峰低估 54~135 m，是**偏差**不是随机误差）；6.1 的说明性文字改为指向 `F-PLAN-46`；附录数量 F-PLAN 41 → 42、合计 269 → 270（P1 121 → 122）；里程碑 M2 验收条目补该编号。<br>**同时订正上一版遗留的三处错误**：① §9.3 曾把新增登记项编成 **D-10，与原有的「debug 变体 / debug Key」项撞号** → 改为 **D-12** 并追加到表末；② 头部「剩余 12 项」与 §9.2 引言「剩下 12 项」与三张子表实际行数（15 / 6 / 9）对不上 → 统一按行数陈述；③ v1.4 记录里「§9.2.3 的 6 项」笔误 → 9 行。<br>**教训**：新增编号型条目（D-xx、T-xx、F-xxx-nn）前必须**先扫全表最大号再自增**，不能凭印象挑一个「看起来是下一个」的号。 |

| v1.7 | 2026-09-19 | — | **按《docs/archive/文档审阅报告-2026-09-19.md》修复 DEV 侧全部发现（H-1~H-4、D1~D22、X1/X2/X3/X6），PRD 同步升至 v1.14、FEASIBILITY 升至 v1.2。**<br>**高危**：① **H-1 双写矛盾**——记录期分批落库为唯一事实，`saveFinishedTrip` 去掉 `track_points` 全量重插（改为只补 `trip` + `marker` + 清状态），并补「track_point/marker 对 trip 不建外键」的外键策略（D4）；② **H-2** `ksp {}` 移出 `android {}` 到项目级顶层；③ **H-3** AltitudeFuser / AlertEngine 改**工厂注入**（逐场状态不得被 @Singleton 持有），补 `restore(state)`、§6.6「重建」改 `rebind(tripId)`（D5/D6）；④ **H-4** `recording_state` 增 `movingSecBySegmentJson`（逐段时长落库的承载结构）。<br>**中危**：D1 Haversine 期望值改 111.195 km；D2 AlertEngine 距离打点只以 lastDistanceMarkM 为唯一基准（删双轨）；D3 高程批量查询补「按 (latKey,lngKey) 精确回配」硬规则；D7 recording_state 增双累加器锚点列；D8 聚类入参必须密度换算；D9 合并重复用例 `gcjToWgs_迭代收敛`；D10 AltitudeFuser/AlertEngine 入可替身清单 + §8.8 补 Fake；D11 DAO 计数改 7 个；D12 手动校准键语义（null=键缺席、仅本场有效）；D13 计步预热定死 25 步；D14 MapView 生命周期重写（remember 持有 + onDestroy 唯一出口 + onSaveInstanceState）；D15 Channel/SharedFlow 显式容量与丢点计数；D16 用例计数 30=29+1；D17 合并重复 keepattributes；D18 删无消费的 media_index 坐标索引；D22 补 track_point 索引清单；X1 首条候选 ≤3s 上屏、8s 仅约束补齐；X2 P-07 补 Export；X3 P-17 补 oversizeWarning + 用例；X6 §9.1 补 P2 暂缓登记。<br>**低危（同批顺手修）**：D19/D20/D21 措辞订正；§8.3 原子性用例口径随 H-1 更新。<br>**配套登记**：§9.3 新增 D-13（PRD 7.1 补列，已落地 PRD v1.14）。**本版不改需求条数（270 条不变）**。 |
| v1.6 | 2026-09-19 | — | **新增 §7.1.1「JDK 与构建工具链版本要求（已核实）」——补上全文一处空白：本文档原来只写了 `sourceCompatibility/targetCompatibility = 17` 与 `jvmTarget = JVM_17`，却从未定义「开发机需要什么 JDK」「用哪个 JDK 去跑 Gradle」，也没有 Gradle wrapper 版本。**<br>**核实结论**：① AGP **8.x / 9.x 都要求最低 JDK 17**（AGP 7.x 才是 11），本项目字节码级别就是 17 → **JDK 17 是硬门槛**；② 但「运行 Gradle 的 JDK」另有一道上限，由 Gradle 版本决定（JDK 21→Gradle ≥ 8.5 / 22→8.8 / 23→8.10 / 24→8.14 / **25→9.1.0** / 26→9.4.0），**错误组合会直接构建失败且报错指向不明**；③ **本机已存在该冲突**：Android Studio 自带 JBR 是 **JDK 25.0.2**，而 `~/.jdks` 下另有 **JDK 17.0.14**；沿用初始基线 AGP 8.7.3 + Gradle 8.9 时，若让 Gradle 用自带的 JDK 25 跑就会挂，必须把 Gradle JDK 显式设为 17；④ 给出 A（AGP 8.7.3 + Gradle 8.9 + Gradle JDK 17，稳）/ B（AGP 9.x + Gradle 9.1+ + JDK 21 或 25，新）两套组合，要求与 T-14 的依赖基线决策**合并锁定**；⑤ 明确不写死 `org.gradle.java.home` 绝对路径，改用 `GRADLE_LOCAL_JAVA_HOME` / `JAVA_HOME`；⑥ 说明为何暂不使用 `jvmToolchain(17)`（会触发联网下载，而本机 `~/.gradle/jdks` 为空）。**本版不改 PRD**——构建工具链属实现细节，不影响用户可感知行为。 |
| v1.8 | 2026-09-21 | — | **《docs/archive/文档审阅报告-2026-09-19.md》代码侧收尾：把三条「文档写了、代码没有」的项补齐，需求总量与优先级不变。**<br>**X3 / `F-IO-64`（导入 >500MB 超限确认）**——`ImportSources.totalBytes` 汇总 SAF 实际读入的字节数，`ImportEngine.preview` 输出 `oversize` / `estimatedSec` / `fileCount`，P-17 预览页命中时展示体积与预估耗时并把确认按钮改为「仍要导入」（§9.3 D-27）。<br>**D3（高程缓存精确回配）**——配对逻辑抽成纯函数 `ElevationCacheMatcher.pair()`（DAO 的 `IN(lat) AND IN(lng)` 是笛卡尔积语义，会返回跨点错配行），格网 key 统一由 `ElevationCacheMatcher.key()` 生成，补 4 条单测（§9.3 D-28）。<br>**H-3 + D10（`AltitudeFuser` 可替身）**——抽 `AltitudeFusion` 接口与 `AltitudeFuserFactory`（Real / Fake），`RecordingSession` 改注入工厂，每场 `start()` 与崩溃恢复各 `create()` 一次；`FakeAltitudeFuser` 支持回放与透传两种模式并自带 5 条单测（§9.3 D-29）。<br>其余 67 条在 v1.7（文档侧）与 M0~M4 编码中已落地，本轮逐条回读源码复核确认。 |
| v1.9 | 2026-09-21 | — | **《docs/archive/文档审阅报告-2026-09-19.md》P2（Low/措辞类）批次收尾，无需求与代码变更。**<br>**X7**——§4.12「实现要点」表补一行，明确 `avgPaceSecPerKm` 是 `movingDurationSec / (distanceM / 1000)` 的派生值（随汇总统计落库、详情页只读不算、`distanceM < 50m` 写 `null` 且不得用步数的 `-1` 哨兵），消除它与「汇总统计落库」表述之间的缺口（§9.3 D-30）。<br>**X8**——原型（`prototype/app.js`）为计划线路爬升补「(估算)」标注（新增 i18n 键 `p04_est_tag`：zh `(估算)` / en `(est.)`），落在 **P-04 推荐列表**候选卡、`p06` 保存页全程汇总、**P-07 计划线路列表**三处——这三处数值都来自 DEM 估算（`F-PLAN-46`）。<br>⚠ **报告原文写的「P-04/P-11」经核对为笔误**：原型 P-11 是**运动记录详情页**，其爬升是记录实测值（且已有「海拔来源」标签），若标注「(估算)」会直接违反 `F-PLAN-46`「不得与记录页的实测爬升并列展示而不作区分」；真正显示计划爬升的第二页是 **P-07**。本版按 P-04 / P-06 / P-07 处理，P-11 保持原样。<br>另复核确认 P2 批次其余项（X4 / X5 / D11 / D16 / D19）此前已落地。 |
| v1.10 | 2026-11-10 | — | **新增「盲步」功能的设计归档（与 PRD v1.17 同步）**：盲步功能已实现、已提交、已发布为 **v0.6.1**，本版把已落地的实现规格补进本文档，使其与代码一致。<br>**新增内容**：① **§2.1.1** 新增模块 `:feature:blindwalk`（只依赖 `core:*`，不依赖任何 `feature:*`；`core:map` 新增 `core:location` 依赖）；② **§2.2.1** 新增公开接口 `TtsSpeaker`（由 `feature/recording` 上移到 `core/common/tts/`）、`WalkType` / `BlindMoveMode` / `BlindTargetKind` / `BlindTarget`；③ **§3.1** 数据库版本 **3 → 5**，迁移链 `MIGRATION_1_2` → `MIGRATION_2_3` → **`MIGRATION_3_4`**（`trip` 增 `walkType` + 新建 `blind_walk` 表 + 增 `(walkType, startTime)` 索引）→ **`MIGRATION_4_5`**（`recording_state` 增 `blindContextJson` / `blindSpokenMarksJson` 两列）；④ **§3.1.1 ④** 新增 `blind_walk` 表结构（12 列，字段/类型/约束/说明全列）；⑤ **§3.2** 新增 `BlindWalkDao` 与 `TripDao.observeFinishedByType`（列表与汇总统计**同源同口径**）；⑥ **§3.5.1** 新增 4 个设置项 `blind_default_distance_m` / `blind_default_mode` / `blind_voice_enabled` / `blind_show_map`（底图**默认关闭**）及 `AppSettings.validate()` 的 clamp 规则；⑦ **§4.11** 参数总表补 9 条盲步参数；⑧ **§4.13** 盲步目标生成（圆环采样 + 步行路径规划可达性校验 + POI 兜底 + 可复现种子）与 **§4.14** 方位与到达判定（罗盘降级链三级、到达半径 20 m、播报节点 200/50 m、方向节流 30 s / 45°）；⑨ **§5.2 / §5.2.1** 新增 **P-19 盲步行走页**、**P-20 盲步揭晓面板**页面契约（按实际代码的「`UiState` + `StateFlow` + ViewModel 普通方法」范式，**无 `UiEvent` / `UiEffect` 基类**）；⑩ **§6.3** 传感器表补 `TYPE_ROTATION_VECTOR`；⑪ **§9.3** 新增 **D-31 ~ D-36** 六条实现层决策登记。<br>**本版不复制 PRD 需求正文**，一律以 `F-BLIND-01` ~ `F-BLIND-26` 编号引用 PRD。 |
| v1.11 | 2026-11-10 | — | **盲步揭晓面板（P-20）补齐「累计爬升」与「平均配速」，`F-BLIND-11` 闭环**（实现随 **v0.6.2** 落地）。<br>**背景**：`docs/archive/盲步功能设计.md` §15.2 差异 13 与 `docs/archive/README.md` 的归档遗留表都挂着这一条 —— 设计稿 §6.3 线框与 PRD `F-BLIND-11` 都要求揭晓面板显示爬升与均配速，而 `BlindRevealSheet` 的统计区此前只接了 `distanceText` / `elapsedText`。<br>**改动**：① **§5.2.1** `BlindWalkUiState` 新增 `ascentText` / `avgPaceText` 两字段；② **§5.2.1 P-20** 统计区由 1×2 扩为 **2×2**（距离 / 运动时长 / 累计爬升 / 平均配速），距离 < 50 m 时配速显示「--」；爬升取 `SessionState.Active.ascentM`（与落库 `trip.totalAscentM` **同一个** `statAccumulator`），配速走 `TripStatsCalculator.avgPaceSecPerKm`（与记录落库**同一份**公式）；③ **§4.12** `avgPaceSecPerKm` 行补「唯一实现」落点；④ **§9.3** 新增 **D-37**（平均配速公式由 4 处拷贝收敛为 1 处）。<br>**本版不改 PRD** —— `F-BLIND-11` 的需求正文本就是对的，本次只是让实现追上需求。 |
| v1.12 | 2026-11-10 | — | **照片位置读取修复（D-38）+ 盲步结束按钮去掉长按提示行**，PRD 同步升至 **v1.18**（订正 `F-MEDIA-04/05/09`）。<br>**背景（2026-11-10 真机反馈）**：① 用户手机里每张照片都有 GPS，点首页右上角照片地图图标、扫描全部完成后却显示「未找到带位置信息的照片或视频」；② 盲步行走页「结束本次」按钮内的小字「长按 1.5 秒直接结束」让两个并排按钮**高度不一致**。<br>**改动**：① **§3.1** 数据库版本 **5 → 6**，迁移链加 **`MIGRATION_5_6`**（`media_index` 增 `scanTrusted INTEGER NOT NULL DEFAULT 0`）；② **§3.1.1 ②** `media_index` 表结构补 `scanTrusted` 行，「扫描增量策略」补「跳过一行必须同时满足『文件没变』与『上次扫描的位置结论可信』」，并说明**旧行一律置 0** 是修复的关键（升级后第一次扫描全量重读一次）；③ **§3.2** `MediaDao` 片段同步 `indexKeys()` 投影（含 `scanTrusted`）；④ **§5.2.1 P-19** 结束按钮去掉「按钮内常驻一行小字」的约定；⑤ **§9.3** 新增 **D-38**（精确位置权限单独申请 + `MediaStore.setRequireOriginal` + 增量比对加 `scanTrusted` 三个修正）。<br>**实现侧**：`MediaScanner` 读 EXIF 改走 `MediaStore.setRequireOriginal(uri)`；跳过判定抽成纯函数 `canSkipExifRead()` 并配 JVM 单测 `MediaScannerSkipTest`；`PhotoMapScreen` 独立申请 `ACCESS_MEDIA_LOCATION` + 常驻说明卡 + 右上角「重新扫描」；`MigrationTest` 补 v5→v6 用例。**PRD v1.18** 订正 `F-MEDIA-04/05/09` 与 §7 权限表的降级描述（Android 11+ 未授权是**根本没有位置**，不存在「模糊位置 ~1km」这档降级）。 |
| v1.13 | 2026-11-10 | — | **权限按「必须 / 建议 / 按需 / 删除」四档整改（D-39）**，PRD 同步升至 **v1.19**。<br>**背景**：全仓盘点 16 条声明后确认三处偏差——① 首启引导页在索取**媒体读取权限**，而 PRD §8.1 的 P-01 行早就写着「媒体权限不在此页申请」（**实现跑偏，不是需求写错**）；② 清单里留着 `ACCESS_BACKGROUND_LOCATION`（早已按 N-52 移除）、`WAKE_LOCK` 与 `VIBRATE`（代码里零调用）；③ 定位判定两套口径并存——`locationGranted()` 只看 FINE（正确），两个授权回调却把 COARSE 也算 granted（错误）。<br>**改动**：① **§4.4** 计步降级改为「**无 `ACTIVITY_RECOGNITION` 权限时直接落到 ③（加速度计自研算法）**」，选择逻辑抽成纯函数 `StepSourcePlan.decide()`（含 `StepLevel` 枚举）并配 6 条 JVM 单测；② **§6.1** 权限降级行由「无 `ACCESS_BACKGROUND_LOCATION` → 仅前台记录」改为「无**精确位置**权限（只授『大致位置』等同未授）→ 不开始记录，提示并引导到系统设置改为精确位置」；③ **§5.2** P-01 契约补「首启只列定位 / 通知 / 计步三项，媒体读取权限进照片地图页再申请」；④ **§9.3** 新增 **D-39**。<br>**实现侧**：`AndroidManifest.xml` 移除 `WAKE_LOCK` / `VIBRATE`；P-01 引导页删掉媒体行（原型 `prototype/app.js` 同步）；两个定位授权回调改为查真实授权状态，提示弹窗按「只授了大致」/「完全没授」给两种入口（前者跳系统设置，后者重弹系统授权框）；`RecordingSession` 的计步权限改为 `context.checkSelfPermission` 真实判定（此前写死 `true`），`StepSourceFactory` 注册监听被拒（`SecurityException`）时降级到 ③。**PRD v1.19** 整表重写 §10 权限清单（增「档」列、补 `ACCESS_WIFI_STATE` 与 `READ_MEDIA_VISUAL_USER_SELECTED`、删 3 行），并订正 `F-REC-53` / `F-MEDIA-04` / §4.5.1 / §4.5.3 / `F-REC-70`。 |
| v1.14 | 2026-11-11 | — | **照片地图崩溃修复（D-40）+ 个人信息页（D-41）+ 首页去掉「计划线路」按钮**，PRD 同步升至 **v1.20**。<br>**背景（2026-11-10 真机反馈）**：① 手机里 7000 多张照片，**进照片地图页即崩溃，再次进入仍然崩溃**；② 首页左下角的「计划线路」按钮与底部 Tab 的「计划」入口重复；③ 「我的」Tab 打开的其实是设置页，「我的」应该是**个人信息页**，设置页由它里面的按钮进入。用户裁定照片地图的呈现策略为「**全数字气泡**」（与原型 p12 一致）。<br>**改动**：① **§2.1** 依赖图 `:feature:*` 8 → **9 个**，新增 **§2.1.2** `:feature:profile` 模块（只依赖 `core:*`；「进设置页」由 `:app` 壳层回调接上，`:feature:*` 之间不得互相依赖）；② **§3.1.1 ②** 「扫描增量策略」补「**扫描的内存与落库纪律**」表（`ExifInterface(FileDescriptor)` 只读文件头 / 每 200 条分批落库 / 删除同步批量）；③ **§3.2** `MediaDao` 片段加 `deleteIndexBatch(ids, mediaType)`（不再一条一条删）；④ **§4.6** 照片聚合参数表改口径（单点簇也画「1」气泡、视频角标在缩略图条里），补「**簇数上限 300 + 自动放大聚合粒度**」与「**地图渲染阶段不加载照片**」两段规格；⑤ **§5.2** 页面契约表加 **P-21 个人信息**（`ProfileViewModel` / `ProfileUiState` / `setNickname`）；⑥ **§9.3** 新增 **D-40**（照片地图三条「有界」纪律）与 **D-41**（「我的」落地页改为个人信息页、P-14 降为子页）。<br>**实现侧**：`MediaClusterer.clusterCapped()`（上限 + 自动放大粒度）；`MediaScanner` 改用 FD 读 EXIF + 分批落库 + 批量删除；`MarkerBitmapFactory` 删掉缩略图路径、只留带数量的气泡（按数量 LRU 缓存 64 条，退出页清空）；`PhotoMapScreen.renderMarkers()` 同步简化；新增 `feature/profile`（`ProfileScreen` / `ProfileViewModel`）+ `AppSettings.profileNickname`（DataStore 键 `profile_nickname`，限长 24）；`MainActivity` 的「me」分支改渲染 P-21，新增 `showSettingsPage` 子页状态与返回键分流；`MediaDao.deleteIndex`（单条）删除，统一走批量版本。<br>**Room 版本不变（仍 v6）** —— 本批只改扫描与渲染流程，`media_index` 表结构未动，**不需要迁移**。 |

| v1.15 | 2026-11-11 | — | **照片地图两条交互修复（D-42 / D-43）+「关于」入口迁移（D-44）+ 个人信息页状态刷新（D-45）**，PRD 同步升至 **v1.21**（新增 `F-MEDIA-26`）。<br>**背景（2026-11-11 真机反馈）**：① 照片地图里从缩略图打开大图、关掉大图后，**下方的缩略图条也跟着没了**，用户没法继续看别的图；② 打开大图后**左右滑动切不动**照片；③ 设置窗口里的「关于」按钮应**迁移到「我的」页**，放在「设置」按钮下方；④ 设置昵称后**点保存没反应**，页面关闭后昵称仍未设置。<br>**改动**：① **§4.6** 照片聚合参数表加「**重建后保持选中**」一行（按 uri 重映射，`F-MEDIA-26`）；② **§2.1.2** `:feature:profile` 的依赖方向 / 职责两行补 **`onOpenAbout`（P-15）**，并加「**状态契约**」段（`ProfileUiState` 必须是三源 `combine` 的产物）；③ **§5.2** 页面契约表 P-21 行的 Effect 说明补 `onOpenAbout`；④ **§9.3** 新增 **D-42**（缩略图条保持：根因是 `rebuildCluster()` 里的 `selected = null` + `onLocate` 触发相机变化 → 防抖重建 → 选中被清空 → `ModalBottomSheet` 被移除）、**D-43**（大图「翻页 vs 缩放平移」分层：`transformable(canPan = { scale > 1f })`，未放大时横向拖动留给 `HorizontalPager`）、**D-44**（「关于」入口迁移 + `set_group_about` → `set_group_other`）、**D-45**（个人信息页状态刷新：根因是内部 flow 更新了但 `_state` 没重建）。<br>**实现侧**：`PhotoMapScreen.rebuildCluster()` 改为按 uri 重映射选中簇；`MediaViewerDialog` 的 `transformable` 加 `canPan` 并补 `@OptIn(ExperimentalFoundationApi::class)`；`SettingsScreen` 去掉 `onOpenAbout` 与「关于」行、末组改「其他」；`ProfileScreen` 新增 `onOpenAbout` 与「关于」行；`MainActivity` 改接回调；`ProfileViewModel` 改三源 `combine`；昵称规范化抽成纯函数 `normalizeNickname()` 并补 5 条 JVM 单测（`NicknameNormalizeTest`）；昵称输入框限长 24 + 字数计数；原型 `prototype/app.js` 同步「我的 → p21」与「关于 → p15」、补昵称编辑弹窗。<br>**需求口径**：`F-MEDIA-26` 为**新增**（PRD 303 → 304）；②「左右滑动切不动」与④「昵称存不上」经核查是**实现缺陷而非需求缺口**（`F-MEDIA-32` 自 v1.0 就有、`F-PROF-02` 与 §6.10.2 验收标准早已写明），本版只把验收口径写得更明确，**不新增需求**。 |

| v1.16 | 2026-11-11 | — | **登记 APK 体积基线与瘦身选项（D-46），打包策略维持现状**。PRD **不变**（仍 v1.21）—— 本次**不改代码、不改需求**，只是把一次拆包测算的结论落到文档里。<br>**背景**：用户问「release 的 APK 为什么这么大」。对 `v0.6.2` release APK（39,528,927 B = 37.70 MiB）逐条目统计后确认：**84.7% 是 native `.so`，其中 99.8% 是高德 3D 地图 SDK 的两个 ABI**（arm64 19,998,824 B + v7a 13,411,708 B）；`assets/` 2.89 MB 也全是高德的（3D 图标/样式/离线底图/粒子）；**业务代码在 dex 里只有 571 KB，占整个包 1.4%** —— 体积与本项目代码无关。<br>**改动**：① **§7.7 新增「APK 体积基线与瘦身选项」**：体积构成表、`lib/` 明细表、三个要点（`.so` 未压缩存储的副作用其实是好的——装到手机不双份占磁盘；dex 侧 R8 后已很健康）、四个候选方案（A 只留 arm64 −34% / B 按 ABI 拆两个包 −50% / C `useLegacyPackaging` 压缩存储 −48% / D 叠加 −65%）及各自代价；另记两个**属产品决策**的方向（改用高德 2D 地图包 / 改发 AAB）；② **§9.3 新增 D-46**（打包策略维持现状，不做瘦身）。<br>**用户裁定**：**暂时不动**，四个方案均不实施。登记本节只为让后来人不用重新拆包测算、也不必重开这个话题。<br>**顺带查到但不动**：`androidx.appcompat` 是无用依赖（主题用框架 `android:Theme.Material.Light.NoActionBar`，`MainActivity` 继承 `ComponentActivity`），连带 `androidx.emoji2` 等约 100 KB dex；收益仅 0.25%，暂不清理。 |
| v1.17 | 2026-11-11 | — | **设置页新增「语音播报测试」入口（`F-SET-07`），PRD 同步升至 v1.22**。<br>**背景**：用户要求「设置页面里加个测试语音输出的功能，播放一段固定的文字」，并要求**评估能否实现不同风格的语音输出**。此前 PRD 只有「语音播报」开关与模板约束（`F-ALERT-41`「模板可在设置中查看，v1 不可自定义」），**没有任何让用户验证语音效果或对比风格的入口**。<br>**改动**：① **§6.5 语音播报**新增 **§6.5.1「语音风格与音色」**：四个维度的平台能力边界（音调 / 语速 / 音色 / 引擎，均用 android-35 SDK 的 `javap` 逐个核实）、固定调用顺序 `setLanguage → setVoice → setPitch/setSpeechRate → speak`（`setLanguage()` 会重置已选音色）、音调语速的**粘滞参数**处理、`TtsSpeakOutcome` 五种结果在提醒链路与试听链路的**差异化处理**表、试听引擎的生命周期（只在面板打开期间存在）；② **§2.2** 补 `TtsStyle` / `TtsStylePreset` / `TtsVoiceInfo` / `TtsSpeakOutcome` / `TtsEngineState` 五个公开接口；③ **§9.3 新增 D-47**（测试入口与提醒播报共用引擎封装但结果处理刻意不同；音色只运行时枚举不落盘；本轮只做试听不落成正式设置项）。<br>**实现侧**：新增 `core/common/tts/TtsStyle.kt`（纯 Kotlin，可 JVM 单测 —— `TtsStyleTest` 8 条）；`TtsSpeaker` 增 `engineState` / `availableVoices()` / `speak(text, style, voiceName)` 并改为返回 `TtsSpeakOutcome`（**提醒链路忽略返回值 → 行为不变**）；`feature/settings` 新增 `VoiceTestDialog.kt` + 设置页 `Action` 行类型（动作行不落盘）；`core/resources` 补 18 个中英字符串（`checkStringKeys` 门禁 475 键对齐）。<br>**未做**：**不把语音风格落成正式设置项**（是否落盘、生效到提醒与盲步播报，留待使用反馈再定）—— 避免在未验证前改动既有播报行为。 |
| v1.18 | 2026-11-11 | — | **两个真机事故的复盘与修复（PRD 不变，仍 v1.22 —— 本版只修实现缺陷，不新增需求）。**<br>**事故一：release 包所有页面地图白屏（D-48）** —— 真机反馈「各个页面的地图都无法显示」，而**地图原来没问题**（用户原话）。排查不靠推测、逐项排除：① AMap key 在包内且与 debug 一致 → 排除鉴权；② arm64 + v7a 两个 ABI 的 `libAMapSDK_MAP_v10_0_700.so` 都在 → 排除 native 缺失；③ 本次改动**没碰**任何 Gradle / manifest 配置 → 排除代码回归；④ **坏包 `assets/` 只有 2 条**（还是本 App 自己的 `dexopt/baseline.prof*`），高德的 170 条全没 → 真凶锁定。把坏包与好包**逐条目**对比：`res/`（383 条）、`classes.dex`（5.5 MiB）、`lib/`（10 条）、manifest、AMap key **完全一致**，**差异 100% 集中在 assets**；体积 34.89 MiB vs 37.70 MiB，差的 2.81 MiB 恰是 assets 体积。**规避**：release 关闭 `isShrinkResources`（保留 R8 混淆与 `.so` 不压缩存储两项不变），代价约 2.9 MB —— 体积本非瓶颈（84.7% 是高德 `.so`，自有代码仅 1.4%）。**诚实说明**：干净重建下 `shrinkResources=true` 也能产出完整 assets，即「开着裁剪就必丢」这条因果链**未被完整复现**；能确证的是「坏包缺全部高德 assets 且差异只在该处」+「JAR 依赖的 assets 在裁剪/合并链路上不可靠」，故关掉裁剪是**消除这一整类失败模式**的保守做法。<br>**事故二：点「测试语音播报」面板一打开就崩（D-49）** —— NPE 栈底是 `TextToSpeech.<init>` → `dispatchOnInit` → `onInit` → `u4.X.i(Object)` 接收者为 `null`。根因是 **`TextToSpeech` 构造函数可能同步回调 `onInit`**（本进程内 TTS 服务已绑定时 AOSP 走 legacy init 路径直接在 `<init>` 里 `dispatchOnInit`），此刻 Kotlin 字段初始化还没轮到 `tts`，`onInit` 触达的字段全是未初始化的 `null` → `_engineState.value = ...` 抛 NPE。**旧实现为何从未暴露**：它只写原始类型 `ready`，未初始化时只是 `false`（合法值）不会抛 NPE —— 隐患潜伏已久，直到 D-47 引入**非空引用的 `MutableStateFlow`** 才引爆。**修复**：把 `onInit` 触达的全部状态字段（`_engineState` / `ready` / `languageSet` / `styleApplied` / `voiceApplied`）**移到 `tts` 之前**，`tts` 声明为最后一个被初始化的字段；**附带修掉一个隐蔽缺陷** —— `ready` 若声明在 `tts` 之后，`onInit` 同步写入的 `true` 会被随后执行的 `= false` 覆盖 → 引擎明明就绪却判为未就绪。<br>**改动**：① **§7.7.1 新增**「release 包丢高德 assets → 所有页面地图白屏」事故复盘（症状 / 逐项排除表 / 逐条目对比 / **机制订正** / 七条教训）；② **§6.5.2 新增**「`TextToSpeech` 构造期同步回调 `onInit` → NPE」事故复盘（含栈、通用教训）；③ **§9.3 新增 D-48 / D-49 / D-50** 三条实现层登记；④ `app/build.gradle.kts` release 块 `isShrinkResources = true → false`（附 N-57 注释说明取舍）+ **新增出包门禁任务 `verifyReleaseAssets`**（N-58 注释，双向验证已做：好包通过 / 事故坏包被拦下）。<br>**⚠ 本版同时订正了上一轮自己写下的一个错误机制结论**：原写「资源裁剪把高德 assets 裁掉了」，复核后**被证据排除** —— 资源裁剪在结构上只处理 `res/`（产物目录 `optimized_processed_res`），`assets/` 由 `mergeReleaseAssets` → `packageRelease` 独立进包，裁剪删不掉 assets 条目；且 `isShrinkResources=true` **自 M0 脚手架起就一直开着**，v0.6.0 / v0.6.1 地图都正常 → 本次是**间歇性**失败，真正失效环节在 **assets 合并/打包链路**，未能完整复现。因此真正的止血手段不是「赌一个开关」，而是 **D-50 的出包门禁**：缺一条 assets 即构建失败，坏包出不去。**教训**：*查清「机制」比「改个开关」重要* —— 若不复核就写成「已定位根因」，后来人会被引到错误方向；*根因定不下来时，正确做法是加门禁而不是赌配置*。<br>**顺带修掉自己引入的 i18n 违规**：试听面板音色标签原本在 Kotlin 里硬编码中文「需联网」→ 改为 `set_voice_test_voice_item` / `set_voice_test_voice_item_network` 两条中英资源（`checkStringKeys` 门禁 475 → **477 键**对齐）。<br>**教训**：① **「所有页面都坏」通常是全局资源缺失**，不是某页代码 bug；② **体积差是打包问题的第一信号**；③ **逐条目对比两个 APK 比读代码更快定位**；④ **同一个配置两次构建产出可以不同**，排查打包问题**必须 `clean` 后重建**；⑤ **凡是「构造函数可能同步回调监听器」的 Android 类**，监听器访问的每个字段都必须声明在该实例字段之前，`@Volatile` / `lateinit` / `by lazy` 都不能替代这个约束。 |
| v1.19 | 2026-11-11 | — | **修复「本机没有可用的语音引擎」—— TTS 引擎的包可见性声明 + 引擎可诊断 / 可改选（D-51）**，PRD 同步升至 **v1.23**（`F-SET-07` 的可见反馈口径补强为「可见**且可操作**」，**需求总数 305 条不变**）。<br>**背景（2026-11-11 真机反馈）**：用户确认 v0.6.2 重建包的各项修复「都正确了」，但在**语音播报测试**时面板提示「**本机没有可用的语音引擎**」，**不知如何解决**。<br>**根因**：App **没在 manifest 声明 `<queries>`** —— 语音引擎是**别的 App 提供的服务**（`com.google.android.tts` / `com.iflytek.tts` / ROM 自带引擎），引擎在 Service 的 intent-filter 里声明 `android.intent.action.TTS_SERVICE`；**自 API 30 起包可见性过滤生效**，不声明则本 App **既查不到也绑不上**引擎 —— 绑定被**静默拦截**（无异常、无日志），`TextToSpeech` 的 `onInit` 直接回调 ERROR。**为什么以前没暴露**：盲步语音播报（F-BLIND-08）走同一条链路但按 F-ALERT-43 **静默降级**，从不告诉用户「引擎一次都没绑上过」—— 是试听面板把静默失败变成可见失败，才暴露出这个一直存在的实现缺陷。<br>**改动**：① **§6.5.3 新增**「TTS 引擎的包可见性与可诊断性」（症状 / 根因 / 两层修复 / 为什么不能只靠 `getEngines()` / 引擎改选的边界 / 跳转系统设置的处理）；② **§9.3 新增 D-51**；③ **D-47 修订**（引擎维度由「不做换引擎」改为「默认引擎优先 + 失败时可改选」，仍不代劳改系统设置、不落盘）；④ **§6.5.1 能力边界表**的「引擎」行同步订正。<br>**实现侧**：`app/src/main/AndroidManifest.xml` 补 `<queries>`（N-59 注释）；`core/common` 新增 `TtsEngineInfo` + `TtsSpeaker.discoverEngines(context)`（走 `PackageManager.queryIntentServices(TTS_SERVICE)`，**独立于初始化成败**）+ `TtsSpeaker(context, engineName)` 可选引擎参数（`createEngineInstance` try/catch 兜住个别 ROM 的抛异常）；`feature/settings` 的 `VoiceTestDialog` 增：引擎不可用时的**细分提示**（一个引擎都没找到 / 初始化失败）、**已装引擎列表**（带系统默认角标）、**改选引擎**、**跳转系统语音设置**（字面量 action 逐个尝试 + catch `ActivityNotFoundException` + 退回系统设置总页 + 兜底 Toast）；`core/resources` 补 8 个中英字符串（`checkStringKeys` 477 → **485 键**对齐）。<br>**能力边界均用 android-35 SDK 的 `javap` 核实**：`TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE = "android.intent.action.TTS_SERVICE"`；`TextToSpeech(Context, OnInitListener, String)` 三参构造器存在；`TextToSpeech.getEngines()` / `getDefaultEngine()` 均为**实例方法**（返回初始化时缓存的列表 → 失败时为空，**不能用来做诊断**）；`Settings.Secure.TTS_DEFAULT_SYNTH`（默认引擎包名）公开可用；`Settings.ACTION_TTS_SETTINGS` **非公开 API**（android.jar 查不到 → 只能用字面量 action）；`PackageManager.queryIntentServices(Intent, int)` 公开可用。<br>**教训**：**「静默降级」是后台场景的正解，却会把实现缺陷藏起来** —— 同一个 `TtsSpeaker`，提醒链路静默降级让人以为「播报只是偶尔不响」，试听面板的可见反馈才把「引擎从来没绑上过」暴露出来。**同一个能力，面向不同场景就该有不同的反馈强度**；而**反馈必须可操作** —— 只说「不可用」等于把难题原样退回给用户。 |
| v1.20 | 2026-11-11 | — | **试听面板的三条真机反馈订正（音色多选 / 风格无差别 / 播放提示不消失），D-52**，PRD 同步升至 **v1.24**（`F-SET-07` 补强三条验收口径，**需求总数 305 条不变**）。<br>**背景（2026-11-11 真机反馈）**：D-51 的包可见性修复生效 —— 用户确认「**引擎识别了，可以播放语音**」；同时提出三个问题：① **选择哪个风格，播放出的风格都一样**；② **音色一共有 4 个选项**（用户问「这个对吗？」），且**后面三个会同时选中**（用户明确指出「这是单选框」）；③ **语音播放完成后，界面下方的「正在播放…」状态没有清除掉**。<br>**改动**：① **§6.5.4 新增**「试听面板的三条真机反馈订正」（逐条根因 + 修复 + 边界说明）；② **§9.3 新增 D-52**；③ **§2.2** 补 `TtsPlaybackState` 并订正 `TtsVoiceInfo`（带 `id` 复合标识）。<br>**实现侧**：① `core/common`：`TtsVoiceInfo` 增 `id`（= 音色名 + 语言），`TtsSpeaker` 增 `voiceId(name, locale)`，`speak()` 的 `voiceName` 参数**改名 `voiceId`** 并改按复合 id 匹配（提醒链路只用 `speak(text)`，无影响）；新增 `TtsPlaybackState`（IDLE/PLAYING）与 `playbackState` 流 —— `speak()` 成功入队置 PLAYING，引擎 `onDone`/`onError`/`onStop` 置回 IDLE（**按 utteranceId 判定**，否则 QUEUE_FLUSH 顶掉上一条时的 `onStop` 会把新播报误置为 IDLE），`shutdown()` 复位 IDLE；② `core/common` 的 `TtsStylePreset`：沉稳 0.88/0.92 → **0.78/0.80**，轻快 1.15/1.08 → **1.25/1.22**（相对基准由 ±8~15% 提到 ±20~25%，短句上才听得出来），并在 `TtsStyleTest` 加一条**幅度下限断言**（音调与语速相对基准、两档之间的差距，均须 ≥ 0.15）把这个下限锁住；③ `feature/settings` 的 `VoiceTestDialog`：音色选中态改按 id（**修掉多个同时选中**）、音色显示名去重（不再出现 `zh (zh)`）、风格项**显示实际音调/语速数值**、**始终显示当前引擎名**、加「部分引擎会忽略音调/语速」与「音色数量取决于本机引擎与语言包」两句说明、「正在播放…」改为**由播放生命周期驱动**（播完即清除）+ 30 秒看门狗兜底；④ `core/resources` 补 5 组中英字符串（`checkStringKeys` 485 → **490 键**对齐）。<br>**顺带回答用户的疑问**：**音色只有 4 个是对的** —— 音色集合完全由**本机已装的语音引擎与语言包**决定（App 无从增加）；该引擎是按「语言变体」划分音色的类型，故给出 en + zh-Hans / zh / zh-Hant 四条。面板已加说明文字。<br>**教训**：**「功能实现了」不等于「达到目的了」** —— 试听对比这个需求的目的不是「有三种风格可选」，而是「**听得出差别**」；标识唯一性、参数幅度、提示生命周期这三类问题，**只有真机听一遍 / 看一眼才会暴露**。而**幅度这类可量化的东西要写进单测锁住**，不能靠人记。 |
| v1.21 | 2026-11-14 | — | **盲步导航改为「沿高德规划路径行进 + 转弯 / 偏离提示」，并修掉「已走恒为 0 / 不画轨迹 / 地图不跟随」的真机缺陷（D-53）**，PRD 同步升至 **v1.25**（盲步导航口径订正，**需求总数 305 条不变**）。<br>**背景（2026-11-14 真机反馈）**：盲步行走页三个现象 —— ① **箭头直指目标点**、不跟规划路径；② **已走轨迹不画**；③ **「已走」永远是 0**、保存后历史里的距离也是 0。用户已确认测试场景为**户外步行**，且**底图开与关两种情况都复现**。<br>**根因（一个，不是三个）**：`TrackSampler` 把 `accuracyM > 50f` 判为 `quality = 1`，而盲步行走分支把**距离累加 / 轨迹绘制 / 相机跟随 / 到达播报**统统挂在 `sample.quality == 0` 上 → **户外开阔地也可能整段超过 50 m 精度** → 三个现象**同根同源**（底图关闭时更明显：没有轨迹、没有跟随，看起来「功能完全没工作」）。**① 则是需求口径问题**：`F-BLIND-06` 原文只要求「指向目标的相对方向箭头」，实现照做即得「直指目标」—— 但**目标点隔着一片街区，箭头指终点等于把人往墙里引**。<br>**改动**：① **PRD v1.25** 订正 `F-BLIND-05` / `F-BLIND-06` / `F-BLIND-08` 与 §6.9.4 验收标准（箭头沿路径 + 转弯 / 偏离提示；已走距离不得因精度分级恒为 0；语音剩余改沿路径；**到达判定仍按直线距离**）；② **§2.2.1** 补 `LatLngValue` / `RouteTurn` / `RouteGeometry` / `RouteFollower` / `RouteReading` 五个公开接口与 `BlindTarget.pathPoints` 字段；③ **§9.3 新增 D-53**。<br>**实现侧**：① `core:location` 新增 `RouteGeometry`（纯几何：投影 / 25 m 前方引导点 / 转弯判定）与 `RouteFollower`（有状态跟随，吐 `RouteReading`），配 `RouteFollowerTest`（12 条）；② `core:model` 加 `@Serializable LatLngValue` 与 `RouteTurn` 枚举，`BlindTarget.pathPoints` 承载高德折线（`BlindDestinationGenerator` 填充），`core:location` 用 `api(project(":core:model"))` 暴露之；③ `core:data`：`RecordingSession` 盲步分支接入路线跟随、`stop()` 落库距离取 `max(distanceM, blindWalkedM)`、`BlindContext.pathPoints` 落盘（有默认值 → 旧 JSON 可解码）、语音与到达播报门禁由 `quality == 0` 放宽为 `quality != 2`；④ `core:map`：`BlindTargetResolver.projectOnPath` 改调 `RouteGeometry`（不再各写一套投影）；⑤ `feature:blindwalk`：行走页增**转弯提示条**与**偏离路径胶囊**，轨迹绘制改为**只丢 `quality == 2`**、相机跟随每个点都跟（zoom 17），「已走距离」改取沿路径进度。<br>**「不剧透」底线不变**：**不画规划路径、不画目标点**，底图默认仍关闭（`blind_show_map=false`）→ 轨迹**只在用户显式开启底图后可见**，这是设计取舍而非缺陷。<br>**诚实说明**：沿线引导引入了一批阈值参数（转弯角度 25 / 50 / 125 / 160°、转弯窗口 ±20 m、偏离阈值 35 m、引导点 25 m），**尚未在真机上人工比对过转弯与偏离提示的观感**；「已走距离」改为沿路径累计后与「走过的总路程」在偏离路径时会分叉（落库取两者较大值）。**教训**：**「按质量分级丢弃数据」若同时充当「是否展示 / 是否累计 / 是否跟随」的总开关，「精度稍差」就会升级成「功能看起来完全没工作」** —— 展示类与统计类必须分别定级。 |
| v1.22 | 2026-11-14 | — | **盲步底图接入「实时定位」与「完整已走轨迹」（D-54）**，PRD 同步升至 **v1.26**（`F-BLIND-07` 口径订正，**需求总数 305 条不变**）。<br>**背景（2026-11-14 真机反馈）**：v0.6.3 装包实测，用户反馈「**打开地图时，没有进行实时定位，显示当前位置的圆点点，后续如何刻画路径？**」。<br>**根因（三条，都不在定位链路本身）**：① 盲步页的 `MapView` **从未接入定位图层**（高德蓝点全仓只有首页用过）→ 地图上唯一会动的只有轨迹折线；② 轨迹**现收现画**，数据源 `session.samples` 是 `replay = 0` 的 SharedFlow → **开图之前走过的路全部丢失**；③ `TrackSampler` 的「**位移 < 3 m 不入库**」过滤 → 站着不动时没有新采样点 → 既不画线也不挪图。<br>**改动**：① **PRD v1.26** 订正 `F-BLIND-07`（底图开启后**只画已走轨迹与当前位置标记**，仍不画目标点与规划路径）+ §6.9.4 新增一条验收；② **§2.2.1** 补 `ProviderLocationSource`（`:core:map`）与 `RecordingSession.locationProvider` / `locationFixes`（`:core:data`）；③ **§9.3 新增 D-54**。<br>**实现侧**：① `ProviderLocationSource` 由 `:app` 的 private 类下沉到 `:core:map`（`feature/*` 原本用不到），**且不管理 provider 生命周期**（`activate` 不 start / `deactivate` 不 stop）—— 盲步行走时 `RecordingSession` 正在用同一个 provider，图层 `deactivate` 时若 `provider.stop()` 会**把记录采样、落库与语音播报一起冻住**；`core:map` 的 `core:location` 依赖改 `api(...)`（公开签名里有 `LocationProvider`）；② `RecordingSession` 暴露 `locationProvider` 与 `locationFixes`（1 Hz 原始定位流）；③ 盲步页接高德「我的位置」图层（蓝点 + 精度圈 + 方向旋转，样式与首页完全同款），页面销毁只关图层、**不碰 provider**；④ 相机跟随改吃 `locationFixes`（首次 `newLatLngZoom(17)` 定比例尺，之后只 `newLatLng`；用户手动拖过地图后**暂停跟随 8 秒**，之后自动恢复）；⑤ 轨迹改用 ViewModel 的**分段累积** `walkedPathSegments`（按 `segmentIndex` 分段、跨段不连线、增量更新不闪烁），**包含开底图之前走过的路段**。<br>**「不剧透」底线不变**：**不画目标点、不画规划路径、不显示目标名**；底图默认仍关闭（`blind_show_map=false`）；蓝点是**自己的位置**，不构成剧透。<br>**已知边界（如实说明）**：**进程被杀后重建 Activity 时地图路径会从头开始** —— 轨迹点其实已落库，但本轮未给 ViewModel 注入 `TripRepository` 回读（揭晓缩略图同样有此限制）。<br>**教训**：**「采样点」与「实时定位」是两套语义** —— 前者服务统计（要过滤抖动），后者服务显示（要连续）；混用时**过滤规则会静默变成 UI 的开关**；配套的一条是**视图的可见性不应决定数据的采样状态**（地图图层不得启停共享的 provider）。 |
| v1.23 | 2026-11-14 | — | **盲步底图接上高德原生「我的位置」图层（与首页同款）+ 新增「手动定位」按钮（D-55）**，PRD 同步升至 **v1.27**（`F-BLIND-07` 与 §6.9.4 口径补强，**需求总数 305 条不变**）。<br>**背景（2026-11-14 真机反馈，v0.6.3 重建包）**：用户反馈「在这个地图页面中，**没有看到手动定位按钮，和当前位置的小蓝点**」。<br>**根因（已收敛）**：**图层压根没开起来** —— 首页能出蓝点，差别只在**开启时机**（首页在**组合完成后**才 `isMyLocationEnabled = true`，视图已 attach；盲步页当时写在 `MapView.apply{}` 里、视图尚未 attach），且异常被 `runCatching` **静默吞掉**，失败无迹可寻；用户报的现象是「**没有**蓝点」而非「蓝点被红线挡住」。**走过的弯路（如实记录）**：中间一版曾改为自己绘制位置标记，理由是「SDK 蓝点会被轨迹折线盖住」—— 该理由**查不实**（AMap jar 共 906 个类，**没有定位图层实现类**，其在 native `.so` 里，静态无法验证层级），且与现象不符；**用户质疑后已改回首页方式**。<br>**改动**：① **PRD v1.27** §6.9.4 补「**当前位置标记始终可见、不被已走轨迹遮挡**」与「底图开启时提供**『定位』按钮**：一键回到自己身上并恢复自动跟随；尚无定位时给出可读提示」；② **§9.3 新增 D-55**（并在同一条内订正上一版的错误理由）。<br>**实现侧**：① 盲步页接**原生「我的位置」图层** —— `ProviderLocationSource(session.locationProvider, scope)` + `myLocationStyle`（`LOCATION_TYPE_LOCATION_ROTATE_NO_CENTER` + 精度圈 `argb(18,47,128,237)` / 描边 `argb(70,47,128,237)` / `strokeWidth(2f)`），**逐项与首页 `MainActivity` 一致**；② **开启时机改为 `LaunchedEffect(mapView)`**（视图 attach 之后），**不再写在 `MapView.apply{}` 里**；③ 三处失败（图层开 / 关 / 定位源释放）一律 `Timber.w` 留日志，**不再静默吞掉** —— 下次复测可直接从日志判定「图层没开」还是「开了没回调」；④ 销毁时只关图层 + `deactivate()` 定位源，**绝不碰 provider 的 start/stop**；⑤ 新增右下角**「手动定位」浮动按钮**（48 dp）：点击回到当前已知位置（17 级，与跟随同比例尺）并**恢复自动跟随**；无定位点时 Toast 复用 `home_locate_failed`（**不新增文案**）；按钮两态 —— 跟随中=白底蓝图标 / 视角被拖走过=实心蓝底白图标；⑥ **已走轨迹折线 `zIndex` 由 10 降到 1**（防御性：高德定位图层层级不由 App 控制；本页除轨迹外无其它业务覆盖物，压低无副作用）。<br>**不剧透底线不变**：当前位置标记是**自己的位置**，不涉及目标点 / 规划路径 / 目标名；底图默认仍关闭。<br>**教训**：**改写一个「仓库里已经跑通」的参考实现之前，先把差异点找齐** —— 首页与盲步页的差别只有时机与异常处理两处，其余（定位源、样式、provider 供数）本来就相同；**拿一条查不实的推测去推翻现成能用的实现，是典型的「用推测代替证据」**；**没有设备日志时，「绕开问题」看似省事，实则把「同类实现不一致」变成「两套画法」** —— 更好的做法是**先对齐同类实现**，把差异收敛到一处。 |
| v1.24 | 2026-11-14 | — | **v0.7.0 全量补齐的实现补充登记，PRD 同步升至 v1.28**。<br>**本轮代码侧落地**：计划三色候选对比与爬升 / 难度展示、「按此计划去走」直达、计划复制、首页叠加计划线与偏航提示；记录页补齐下降 / 速度 / 配速与标记上图、定位 / 网络 / 电量 / 服务状态可见、电池优化白名单引导、崩溃恢复仲裁、保存后跳历史；详情页显示关联计划与盲步目标、真缩略图、分享与 GPX 导出、批量导出所选、从其他 App 分享导入；盲步夜间提示、走不到可换目标、音频焦点、定位丢失提示、罗盘三级降级、语音开关基准修正、崩溃恢复揭晓态、运动方式真实差异、存为计划线路写入规划折线；工程侧 16KB ELF 门禁、本地诊断日志、覆盖率门禁、插桩 / UI 测试、导航状态机与首页模块拆分。<br>**PRD 侧（v1.28）**：`F-BLIND-05` 导航口径订正（主指标改沿规划路径剩余距离、直线剩余降为副行并保留到达判定）；新增 `F-PLAN-47` / `F-REC-76` / `F-BLIND-27` / `F-SET-08` 四条；§13 重算 305 → 309（P0 155 / P1 136 / P2 18）。<br>**§9.3 新增 D-56 ~ D-69 共 14 条实现补充登记**（F-BLIND-05 口径订正 / 盲步语音基准与最小间隔 / 崩溃恢复揭晓态与仲裁 / core 层设备状态源 / 单条路径规划与超时降级 / 本地 DEM 插值 / GPX 接线 / 媒体进 ZIP / 分享导入 / 本地诊断日志 / 导航状态机与首页模块 / 覆盖率门禁 / 16KB ELF 门禁 / 计划侧三色候选与直达）。<br>**上游基线**同步指向 PRD v1.28；修订记录中历史版本行（含「PRD 同步升至 v1.xx」）是历史事实，一律不改。 |
| v1.25 | 2026-11-15 | — | **设置页分块卡片与首帧钉顶（D-70）**，PRD 同步升至 **v1.29**（新增 `F-SET-09`，§6.7 补登盲步 / 诊断分组，§13 重算：309 → **310**，P2 18 → 19）。<br>**背景（2026-11-15 全功能复核）**：① 卡片只有底色、没有描边，浅色底上分组边界几乎不可见；② 「数据」标题同一页出现两次（设置项一组 + 导出/备份/导入一组）；③ 诊断与换机备份提示是无标题孤儿卡片；④ 打开设置页自动滑到底端。<br>**实现**：统一 `SettingsGroupCard`（组标题 + 1 dp `outlineVariant` 描边 + 主题色），`SettingGroupUi` 加稳定 `key` 并把导出/备份/导入并入「数据」块；`SettingItemUi` 行统一 13 dp 行内边距（`SwitchRow` 此前无横向内边距，与 `SelectRow`/`NumberRow` 不对齐）；`LazyColumn` 显式持状态 + `weight(1f)`，组合首帧与数据就绪各钉顶一次。<br>**门禁**：`checkStringKeys` / `assembleDebug` / `testDebugUnitTest`（378 条）/ `lintDebug` 全绿。
| v1.27 | 2026-11-15 | — | **新增「主题模式」用户开关（D-73 / F-SET-10）**，PRD 同步升至 **v1.31**（§6.7 主题说明更新、§13 重算 312 → **313**）。<br>**背景（用户实测 v0.7.0 后反馈）**：设置页没有深色 / 浅色入口，深色主题只能跟随系统。<br>**实现**：`AppSettings.themeMode` + `SettingsKeys.THEME_MODE` + `SettingsRepository.setThemeMode`；`SettingsViewModel`「通用」组加 `theme_mode` 下拉；中英各加 4 个字符串键（580 → 584）；`MainActivity` 用 `collectAsStateWithLifecycle` 读 `themeMode` 计算 `darkTheme` 传给 `GhTheme`，并用 `WindowInsetsControllerCompat` 同步系统栏图标对比度。<br>**门禁**：`checkStringKeys` 584 键对齐 / `testDebugUnitTest` / `lintDebug` / `assembleRelease` / `verifyReleaseAssets` 全绿。 |
| v1.28 | 2026-11-15 | — | **深色主题链路补齐最后两环：地图底图切高德夜间样式 + 设置页/窗口底色跟随主题（D-74）**，PRD **不变**（仍 v1.31 —— 「深色主题下地图底图切换为高德夜间样式」PRD 2080 早已写明，本次是**补实现**，不是改需求）。<br>**背景（2026-11-15 真机反馈）**：用户把主题设为深色后，「**地图 并未改为深色**，**设置窗口的背景还是浅色**」。<br>**根因（两条，都是「链路断在最后一环」）**：① **「主题 → 地图样式」这一环从来就没有实现** —— 全仓**没有**任何桥接代码；九处 `MapView` 里只有首页与记录页设过 `mapType`，首页那个「夜间图层」还是**手动、临时、不落盘**的视图；② **设置页根容器没铺背景**（同模块「关于」页、「我的」页都铺了）→ 透出 **Android 窗口底色**，而窗口主题是 `android:Theme.Material.Light.NoActionBar` 且**全仓没有 `values-night` 变体** → 恒为浅色。<br>**改动**：① **§9.3 新增 D-74**；② **§2.2.1** 补 `LocalIsDarkTheme`（`core/designsystem`）与 `AmapMapType`（`core/map`）。<br>**实现侧**：① `core/map` 新增 `AmapMapType.of(dark, satellite)` 纯函数（浅/标准→`NORMAL`、浅/卫星→`SATELLITE`、深/标准→`NIGHT`、深/卫星→`NAVI_NIGHT`）+ 5 条 JVM 单测（`AMap.MAP_TYPE_*` 经 `javap -v` 实测为**编译期常量**，Kotlin 内联 → 单测无需 Android 环境）；② **九处地图全部接入**（首页 / 记录页 / 照片地图 / 记录详情 / 计划选点 / 计划详情 / 计划向导 / 盲步行走页 / 盲步揭晓缩略图），主题一变即换样式，不重建 Activity；③ **修掉首页图层菜单「只写不生效」的既有 bug**（`mapType` state 只被写、从未应用），状态拆成「设置项事实源 / 本页当前底图 / 临时覆盖」，「夜间/导航」为**本次查看的临时覆盖**（不落盘），「标准/卫星」回到主题派生；④ **底色补三层**：设置页根容器铺 `MaterialTheme.colorScheme.background`、`MainActivity` 在 `GhTheme` 内 `Root` 外包一层主题底色（**「手动强制深色」真正生效的那一层**）、新增 `values/colors.xml` + `values-night/colors.xml` + `values-night/themes.xml`（深色平台主题 `android:Theme.Material.NoActionBar`）；⑤ `core/designsystem` 新增公开 `LocalIsDarkTheme`（默认 `false`）供非 UI 模块读深浅色；⑥ `DarkColors` 显式补 `surfaceContainerHigh`(#282D34) / `surfaceContainerLow`(#191D22)（此前走 M3 深色基线 `#2B2930`，偏紫），设置页三个 Dialog 显式写 `containerColor`；⑦ **系统栏图标极性修正**：`isAppearanceLightStatusBars = !darkTheme`（原写法与该 API 语义相反，深色底下深色图标等于看不见）；⑧ 首页地图上两个白色 chip 改跟随主题。<br>**刻意不改**：橙色品牌角标 `GhColors.TagOrange*` 保持品牌值（D-72 已定）；地图折线 / 计划线等原生覆盖物色值**不随主题变**（D-72）。<br>**诚实说明**：**`MAP_TYPE_NIGHT` / `MAP_TYPE_NAVI_NIGHT` 对本项目这套高德 3D 地图是否真出夜间底图，静态无法确证**（SDK 有常量 ≠ 真机生效；`NAVI_NIGHT` 名字带 NAVI 而本项目无导航 SDK，风险最高，若无效则退回 `MAP_TYPE_SATELLITE`）—— **本版必须真机复测**。另：修 bug 的连带效果是「浅色 + 设置里选了卫星」的用户进首页**直接看到卫星底图**（此前要手动点一次菜单）。<br>**教训**：**「主题」不是一个开关，而是一条链路** —— 设置项 → 主题计算 → `MaterialTheme` → 组件取色 → **原生视图（MapView）**；前几环都通、最后一环没人接，现象就是「切了但没变」。另一条：**Android 窗口底色是 Compose 之外的一层**，只在 Compose 里铺色盖不住「手动强制深色」的场景（窗口主题只跟随**系统**夜间）。 |

| v1.54 | 2026-11-21 | ▲ | **BLE 扫描接入产品路径 + 设备身份口径 + 失败原因优先级修正（D-142 / D-143 / D-144 新增；⚠ D-142 推翻 D-92 的 ⑤⑥）** —— **① D-142（扫描接入产品路径）** —— **背景**：真机实测这款 LuckRing 戒指**无法被系统蓝牙配对**（用户点它没反应），而**官方 App 在未配对状态下就能连上并读到睡眠** ⇒ ⇒ 官方 App 走的是「**BLE 扫描 → 连接**」⇒ ⇒ **所有者已授权：BLE 扫描做进产品路径** ⇒ ⇒ 推翻 D-92 的 **⑤（删除 scan 全家桶）** 与 **⑥（清单删 `BLUETOOTH_SCAN`）**（D-92 的 **①②③④⑦ 仍成立**，已在 §9.3 的 D-92 行末尾追加被推翻标注）。**扫描 SPI 挂在驱动上** —— `HealthDriver` 增 `supportsScanning`（默认 **false**）/ `scanNearby(timeoutMs)` ⇒ ⇒ **广播判据（F618 service UUID + 厂商数据条目数 == 1）是厂商私有** ⇒ ⇒ 判据留 `driver/luckring/`、编排层只拿**统一类型**（`ScannedEndpoint`）、**bond 列举仍 vendor 无关**；⚠ **`metaOf` 必须合并扫描缓存**（否则扫到的设备不在 bond 列表 ⇒ 必然 `NOT_PAIRED` ⇒ **一台都连不上** ⇒ **这条漏了必然暴露**）；**扫描只收广播、零 GATT 连接**（旧扫描器 150 s 的坑来自「逐台 GATT 连接」⇒ **本方案不可能复现**）、**12 s 硬上限走 `ProtocolDeadline.within`**（**禁用**协程 `withTimeout`）、**扫描与连接互斥**；**权限**：清单加 `BLUETOOTH_SCAN` + `neverForLocation`（**API 31+ 免定位**）、**API ≤ 30 仍需定位**（清单已有）、**按需索取**（点按钮时才申请，**不进首启引导页**）、**被拒 ⇒ 只列已配对设备**（降级不阻断）；**UI**：**不显示随机广播名、不显示 MAC 尾号** ⇒ 固定型号名 + **信号强度档位** + 「**附近 N 台**」，连上后详情页用 **`dt=2` 的版本串**。<br>**② D-143（设备身份口径：地址优先 + 令牌校验 + 落库 `sourceId` 口径）** —— **背景**：⭐ 真机实测戒指 MAC **`42:57:4C:01:06:3A`** ⇒ 首字节 **`0x42`** ⇒ **全局分配（公有）地址** ⇒ Android **不会**给它分配随机地址 ⇒ ⇒ **BLE 地址稳定**（⇒ 「地址每次都变」的前提**不成立**）；⭐ 取证确认官方 App 的设备身份**不是 MAC**，而是**广播厂商数据 `[0..1]` 的 4 位大写 hex**（它自己的 `devId` / `deviceId` **就是这个** ⇒ 稳定、不含地址 ⇒ **扫描那一刻令牌就有了**）。**身份口径 = 地址优先 + 令牌校验 + 可选加固** —— **`deviceId` 继续地址派生**（`HealthDriverRegistry.stableDeviceId`）⇒ **不改 `HealthDevice` 语义、不动 DataStore、不做认领后重派生**；**另用广播厂商数据里的 4 位 hex 作校验令牌**（**与官方 App 同源**，判断「是不是已登记的那台」）；**可选加固** = 主动发 `cmd=3 dt=25` 取 **EDR MAC**（⚠ 官方 App `sendOpenSysBle()` **无调用点** ⇒ **从不主动请求** `dt=25`，但**接收解析是活的** ⇒ ⇒ **我们可以主动发**；载荷布局 `[0..5]` = EDR MAC（**固件小端，显示时逆序**）、`[6..]` = 固件自报名（载荷 **≤ 30 字节**）⇒ ⇒ ⚠ **待真机核对**）；⚠ **广播名（每次都变）与 `customerId`（产品 / 客户配置码，实测值恒 **`177`**，官方 App 往厂商云写死的就是它 ⇒ **两台戒指共用一个 `sourceId`** ⇒ 睡眠互相覆盖）一律不得作身份** ⇒ 只当**型号 / 固件判别码**；**落库的 `sourceId` 用设备的稳定身份**（当前 = 已实测稳定的设备地址）⇒ **重复夜根治**；**身份不可用 ⇒ 不落库睡眠 + 显式记原因**（与「设备时钟未确认同步 ⇒ 不落库」同款的**诚实降级**）；**多候选守卫**：附近多台同型号 ⇒ **用令牌比对**区分，**令牌不可得 ⇒ 本轮不连、不落库**（**宁可不落，也不混流**）；⚠ **兜底（条件触发）**：真机验证**发现地址会变** ⇒ 才启用「**两段式身份**」：`StableDeviceKey`（稳定身份派生纯函数）+ `StableDeviceKeyProvider`（`core:wearable` 声明 / `core:data` 实现，**绑定槽位 UUID**）⇒ ⇒ **本轮不实现**。<br>**③ D-144（失败原因优先级 + `HOST_OCCUPIED` 口径）** —— `probeAndClaim` 的最终原因现在会被 `NO_SUPPORTED_DRIVER` **覆盖掉**更具体的原因 ⇒ ⇒ **违背了它自己登记的优先级表**（D-88 / D-91）⇒ ⇒ 本次**按既有表修正**（**不新增机制、不新增 `DeviceReason`**）；`HOST_OCCUPIED` = 「**设备被其它 App 占用**」；⚠ **界面不断言**「一定是官方 App 占用了」（它与「**设备无响应**」在真机上**不可区分**）⇒ 只给「**先做一步** + **可操作指引** + **重试**」。<br>**④ 文档同步** —— §2.2 公开接口一览**回填**本轮新增公开入口的「**接口形态与落点**」（`driver/StableDeviceKey.kt`（稳定身份派生纯函数 + 来源枚举）/ `driver/StableDeviceKeyProvider.kt`（**接口**，`core:wearable` 声明 / `core:data` 实现）/ `domain/ScannedEndpoint.kt` / `driver/bt/ScanEndpointCache.kt`（地址→元数据缓存，带 TTL）+ `HealthDriver` 的 `supportsScanning` / `scanNearby(timeoutMs)` + `HealthDriverRegistry` 的 `discoverScanned()`）—— 实现**分批落地**，表内**只登记形态与落点、不写成「已存在」**；⚠ **`dt=25` 解析类的最终签名不在本轮登记**（载荷布局**待真机取证**）。<br>**⑤ PRD 同步** —— PRD 升至 **v1.73**：新增 `F-WEAR-66` / `F-WEAR-67`（需求总数 378 → **380**，P0 204 → **206**），并**就地改写** `F-WEAR-54` 与 §6.11.8 的「不做蓝牙扫描」两处旧表述（改用户可感知行为 ⇒ 必须先回改 PRD）。<br>**⑥ v1.54 批内的定向新增**（同一批改动只升一次版本 ⇒ **版本号仍为 v1.54**）：**D-145（血压进入指标体系 + 取不到数据即「收起」）** —— **① 能力位与呈现分离**：血压进**能力 / 指标全集**（**不删项**）⇒ **渲染时按「本次是否有数据」过滤** ⇒ ⇒ **无数据 ⇒ 该指标项收起**（⚠ **收进「N 项无数据」折叠行**、**可手动展开**）⇒ ⚠ **能力位与显示元数据仍进体系**（**标准数据必须支持**）⇒ **等某个来源能产出时自然显示**；**② 数据来源**：血压**只接受设备显式上报的字段**（协议侧解析件已有：`driver/luckring/` 的 `parseBloodPressure`）⇒ ⚠ **禁止**推算 / 插值 / 默认值填充；**③ 空态语义**：「**收起**」与「**显示 0 值**」**不是一回事** ⇒ 走**收起**（⚠ **沿用 PRD 全局口径** ⇒ **同一套说法、不另立规则**）；**④ 边界**：血压**不参与**睡眠评分 / 睡眠效率 / 任何派生指标（**明确不接入**）；**⑤ 能力声明**：沿用 `F-WEAR-59`（**真机拿到过值才逐项声明**）⇒ 设备**不提供** ⇒ **不声明** ⇒ 界面**收起**。⚠ **文档同步**：§2.2 公开接口一览**回填**血压的「**接口形态与落点**」（`HealthCapability.BLOOD_PRESSURE` / `MetricClass.BLOOD_PRESSURE`，⚠ **枚举名已与代码侧一致**）与 `MetricClass` 指标全集 **15 → 16 项**（⚠ **勿与 `PRESSURE`（= 气压）混淆**）。⚠ **回填 `D-141` ⑪** —— **血压已进体系 / HRV 不进**（载荷里**没有独立的 SDNN / RMSSD** ⇒ 上报 = 编数据）。⚠ **PRD 侧同步**：PRD **v1.73 批内**新增 `F-WEAR-68`（P0，需求总数 380 → **381**、P0 206 → **207**），并**就地补写** `F-WEAR-66` ②（**「扫描附近设备」按钮的位置 = 设备页「已配对设备列表」的下方**；⚠ **扫到的结果与已配对列表分区呈现**、不混入已配对列表）—— **需求条数不变**。<br>**⑦ v1.54 批内的定向新增（第二条）** —— **D-146（睡眠阶段的「产得出」口径：图例恒列出四档、当前来源产不出的那档置灰标「（不可得）」）**：**① 显示原则三条**（**标准数据类别一律支持**（枚举 / 能力位 / 显示元数据 / 文案 / 落库**都保留位置**，**不因当前取不到就删项**）⇒ **② 按来源显示**：**产得出的 ⇒ 正常显示；产不出的 ⇒ 不显示这段内容**；⚠ **此处『不显示』= 不取值、不占位；⚠ 位置保留、类别永不消失**（⚠ 标量指标 ⇒ 收进「N 项无数据」折叠行、可手动展开看到该项；⚠ 阶段档位 ⇒ 图例恒列出该档 + 置灰 + 标「不可得」）⇒ ⇒ **别的来源产得出时 ⇒ 自动恢复正常显示**（**不需要再改一次体系**）⇒ **判据只有一条「这一类数据，当前这个来源产不产得出」**）；**② 判据 = 来源可产阶段集合（能力）**，⚠ **不是「当晚有没有数据」**（按当晚裁 ⇒ **图例每晚抖动** ＋ 把「这晚没有 REM」说成「设备报不出 REM」= **假陈述**）；**③ 图例恒列出四档（不删档）** ＋ **当前来源产不出的那档 ⇒ 置灰 +「（不可得）」**；**④ 灰不灰的判据** = **灰 ⇔ ( 来源产不出 ) ∧ ( 这一晚也没有该档 )**（⚠ **REM 产得出就不灰**；⚠ **数据优先**：**这一晚真出现的 ⇒ 也不灰**）⇒ **整晚无阶段 ⇒ 一档都不列**（既有降级形态不变）；**⑤ 集合落点 = 睡眠专属**（`:core:wearable` 的 `sleep/SleepStageSupport.kt`：`SleepStageSupport` / `sleepStageSupportOfVendor` / `sleepStageSupportOf`；⚠ **返回 `null` = 未知 ⇒ 一档都不灰** = fail-safe）＋ `:core:data` 的 `SleepNightRecord.stageSupport`（**计算属性** ⇒ **不落库** ⇒ **构造签名不变**）＋ `:feature:health` 的 `SleepDayUiModel.producibleStages` 与灰档纯函数；**⑥ 通道**：⚠ **不落 DB**（**零 Room 迁移** ⇒ Room **v11 不动** ⇒ 读时由已落库 `sourceId` 的 vendorId 推导）＋ ⚠ **不复用任何现有能力声明**（`HealthCapability` 粒度不对 / `VERIFIED_CAPABILITIES` LuckRing **现为 0 项** / 华为官方位图**仅 4 项** ⇒ **无关且稀疏 ⇒ 会误伤**）⇒ ⇒ **另开睡眠专属表**，各源集合**由阶段产出代码推导** ＋ **单测从生产代码算真值对拍**；**⑦ 泳道** **DEEP / LIGHT / AWAKE 固定预留**（⚠ AWAKE 恒 6dp）、**REM 按这一晚实际有的画**（不预留空层）；⚠ **不可得档的泳道块用中性灰**（与图例置灰色同一个值 ⇒ 图与图例对得上）；**⑧ ⚠ 置灰机制不退役**（⚠ **不删档 ⇒ 置灰仍是「不可得」的唯一可见信号**；⚠ **零新增文案** ⇒「（不可得）」**沿用既有文案键**、**零删文案**；**零新增视觉语言**）；**⑨ 四档模型一个不删** ⇒ **华为标定落地 ⇒ 清醒自动不灰**（⚠ 标定落地**同批改三处**、**零迁移**）；**⑩ ⚠ 能力并集必须在「夜融合前」算**（融合把夜级 `sourceId` 换成 `FUSED` ⇒ 融合后再查表必为「未知」⇒ **会把清醒误标灰**）。⚠ **文档同步**：§2.2 公开接口一览**回填**本轮新增公开入口的「**接口形态与落点**」（`SleepStageSupport` / `sleepStageSupportOfVendor` / `sleepStageSupportOf` / `SleepNightRecord.stageSupport` / `SleepDayUiModel.producibleStages`）。⚠ **PRD 侧同步**：PRD **v1.73 批内**新增 `F-WEAR-69`（P2，需求总数 **381 → 382**、P2 **22 → 23**），并**回填** `F-WEAR-61` 与 PRD §6.11.8 ⑥ 的 AWAKE 行 ⇒ **已裁定 ⇒ 清醒档恒列出 + 置灰「（不可得）」**、**订正** §6.11.7 ④ 的两处「REM 档的置灰态由数据决定」⇒「REM 档**恒列出**；**产得出 ⇒ 不灰**、**产不出 ⇒ 灰 +「（不可得）」**」。 |
| v1.53 | 2026-11-21 | ▲ | **「第二可穿戴来源：LuckRing 智能戒指」的实现层决策登记（D-140 / D-141）** —— **① D-140（接入）** —— 厂商 SDK `ce.com.cenewbluesdk`（CenewBlue K6）与既有 JRing（`com.sxr.sdk.ble.keepfit`）是**两套完全不同的协议** ⇒ **两套驱动长期并存**、各自独立 `vendorId`（`jring` / `luckring`）与独立来源串；**传输层复用通用 BLE 层**、**不新增 GATT 客户端**，协议字节留在厂商私有包 `driver/luckring/`；**唯一私有 service `0000f618-0000-1000-8000-00805f9b34fb`**、**特征 UUID 运行时发现**（官方判据 `properties == 16` 精确等于 ⇒ 通知特征，其余 ⇒ 写候选、按目录顺序逐个试）；**Protocol B 20 字节定长子帧**（载荷容量 `10 + 19 × 总页数`）、**明文无 CRC 无加密无 bonding 前置**；**协议无 txid**（帧 byte3 恒 0）⇒ 靠 **dataType + 单飞 FIFO** 关联，**ACK 与数据帧共用 dataType ⇒ 两张挂起表分开**，设备推完一帧后 App 必须回 `cmd=4` ACK；超时 **数据 10 s（返 null，不断连）/ ACK 20 s（强制断连）/ 写失败不重试**（对齐原厂 `CEDevQueue`），**一律走 `ProtocolDeadline.within`**、**禁用协程 `withTimeout`**；历史数据**协议没有区间请求命令** ⇒ 只能**全量推送 + 本地切片**；**「连上了但目录里没有 F618 服务」必须报 `DeviceReason.UNSUPPORTED`**（否则注册表中止整个 GATT 组 ⇒ 另一个戒指驱动永远轮不到），`claimHint = 0`。**② D-141（睡眠阶段语义与跨源仲裁）** —— LuckRing 的阶段是「**设备固件分期**」（每条 entry 仅 1 B 阶段码 + 4 B epoch 秒 ⇒ App 侧零阈值算法）而表侧是「**本机自研分期**」⇒ **两类阶段不同构**；阶段码映射 `0` ⇒ 产段但阶段为 `null`、`1` ⇒ 浅睡、`2` ⇒ 深睡、`3` ⇒ 浅睡、`4` ⇒ **不产段**（固件从不表达会话内清醒 ⇒ **不编清醒段**）、`5` ⇒ REM（⚠ 原厂常量名「体动」⇒ **物理定义待真机验证**）；区间 **`(t_{i-1}, t_i]` 归前一个事件的码**、码 1 折算为浅睡 ⇒ 「码 1 = 入睡时刻、码 4 = 醒来时刻」**逐字成立**；**落库粒度 = 事件驱动的精确区间、不做分钟网格化**（不复制表侧分钟网格级落库的已知失真；`mergeSleepNights` 按端点切片 ⇒ **混合粒度安全**）；**未闭合会话丢弃最后一段**（那一段的终点只是「最后一个事件时刻」⇒ 留着 = 编一个没发生过的醒来）；**跨源仲裁规则一个字不改**（`深睡 > 浅睡 > REM > 清醒`，「无阶段」最低档、**让位但不重叠部分保留**）⇒ 今天表侧阶段为空 ⇒ 重叠区由戒指胜出，**表侧标定落地后必须重新裁定**；睡眠**仍不进数值仲裁**、走区间仲裁；**REM 泳道数据驱动** ⇒ 戒指源有 REM ⇒ **自动点亮、零 UI 改动**；**AWAKE 档「产不产得出」盘点 ⇒ 当前无源可产 ⇒ 本轮不改**（待所有者裁定，最小代价落点 = 只改图例文案）；**能力分阶段声明**（探针期一个都不声明、真机拿到值才逐项打开）；**BP 与 HRV 本轮只解析 + 打日志 + 留原始快照，不落库不上界面**（⚠ HRV 载荷无独立数值 ⇒ 直接上报 = 量纲错误 = 编数据）⇒ 待所有者裁定；**时区偏移必填注入**、**不给睡眠评分**。<br>**③ 文档同步**：§2.2 公开接口一览**回填**本轮新增的公开类型（`driver/luckring/` 的协议 / 编解码 / 睡眠载荷 / 解析 / GATT 发现 / 链路 / 会话 / 驱动 / 探针、`driver/ble/` 的 `BleWriteType` + `resolveWriteType`），并登记 **`SleepNightSink` 从 `driver/huawei/sleepflow/` 搬到中立包 `com.gohiking.core.wearable.sleepflow`**（接口体与成员**逐字未改**，只多一句「与厂商无关」—— 它是**跨厂商契约**，LuckRing 去 import 华为包会造出假的「厂商→厂商」依赖边）。<br>**④ 头部基线订正**：上游需求基线 **PRD v1.68 → v1.72**（新增 `F-WEAR-51~65`「第二可穿戴来源」，§13 重算 363 → **378** 条）。**PRD 需求正文不变**（两条均为**不影响 PRD**的实现层登记） | **PRD v1.72**（`F-WEAR-51 ~ F-WEAR-65` 已覆盖；需求总数 **378** 不变） |
| v1.52 | 2026-11-21 | ▲ | **代码审查报告整改的**所有者裁定**落地（D-130 更新 + 新增 D-139 登记）** —— 表侧睡眠落库改「分钟网格级」（协调器改走 `SleepStageResolver.resolveStagedNights`，相邻同阶段分钟合并；⚠ 阶段仍需真机标定 ⇒ 恒 `null`）；睡眠展示口径与「数据仲裁」子页的睡眠条目按裁定订正；气压 30 s / 压力 120 s、`fusionAllowed` = 融合总闸、首配 90 s、`0x0A01` 默认关 —— 全部与实现对齐并登记 |
| v1.51 | 2026-11-21 | ▲ | **审查报告（2026-11-20）文档侧回填：§1.3 依赖基线补 robolectric / §2.1 模块清单补 `:feature:health`（9→10 个）与「feature 不得直连驱动实现类」/ §2.2 公开接口一览补本轮新增接口 / §3.1 数据库版本 6→11 + 迁移链补全到 10 段 + §3.1.2 补 v7→v11 五段迁移 / §3.5 DataStore 键表补 9 个 `wear_*` 键 + 仲裁设置键形状规则 / §5.2 页面契约表补 P-22 ~ P-25 / §9.3 新增 D-126 ~ D-138 共 13 条** — 纯实现层登记（**PRD 需求条数不变**），PRD 同步升至 **v1.69** |
| v1.50 | 2026-11-20 | — | **睡眠链路的存储与仲裁定稿（D-124 / D-125 新增）** —— **① D-124（睡眠两表 + 去重键订正 + 区间重叠读）** —— `sleep_night` / `sleep_segment` 两表（独立通道，因 `health_sample` 装不下「一夜多段」、且睡眠是设备属性类会被现有落库出口整批丢掉）⇒ Room **v10**；⚠⚠ **去重键订正（数据丢失级）**：由「（归属日，来源）」改为「**（来源，本夜首段起点）**」（旧键会把同一天的第二段睡眠吞掉）⇒ `localDateEpochDay` 降为普通索引（语义 = **起始日**）、`fallAsleepAtMs`/`wakeUpAtMs` 改 NOT NULL（⇒ **空夜不落库**、绝不造「00:00 哨兵」）；写路径 = `replaceNight`（单 `@Transaction`）+ **同源区间精确重叠**清理（⚠ 半开区间、**相接不算重叠**、**禁止 epsilon** ⇒ 白天补觉不会被误删）；读路径 = **区间重叠**（`nightsOverlapping` / `observeNightsOverlapping`，排序键钉死）⇒ 因「按归属日过滤永远读不到 23:10(D-1)→07:05(D) 那一夜」；⚠ **闸门补强**：`tools/db-verify/verify_room_migrations.py` 此前**不比较索引唯一性、也不读外键** ⇒ 补 `unique` + `PRAGMA foreign_key_list` 校验 + 反向验证；⚠ `10.json` 是 **KSP 产物** ⇒ 「改实体 → `kspDebugKotlin` → 读回 → 逐字抄进迁移」，**不许手改**。**② D-125（区间仲裁 + 读侧融合 + 生产侧按连通分量分组）** —— 睡眠**不进数值仲裁**（EXCLUSIVE 会丢掉第二个源）⇒ 走 `mergeSleepNights`（不冲突各按各的 / 冲突按 深睡>浅睡>REM>清醒 取更深的 / 多源阶段不同则拆细再融合；⚠ 与输入顺序无关）；⚠ **不再按归属日归并**（那个步骤存在的唯一理由是旧去重键）⇒ **一个连通分量 = 一夜**、**空夜丢弃**；⚠ **生产侧也必须按连通分量分组**（原按本地日期分组 ⇒ 一夜中间醒一次会被切成两夜）⇒ 新增 `groupByConnectedComponent`；**读侧窗口规则** = 读 `[D-1 00:00, D+1 00:00)` → 融合 → **按「醒来时刻落在 D」**归属 ⇒ 夜间觉与白天补觉都归 D、跨到 D+1 的归 D+1；图域 = [最早入睡, 最晚醒来] ⇒ **两端标注与图域逐字一致**；⚠ **落库值 ≠ 界面值**（库里 = 该源各段之和未去重；界面 = 融合后的并集）⇒ **界面只显示融合值**；**阶段四色是阶段色、不是来源色** ⇒ `SleepSegment` **不加** `sourceId`（省掉一次 DDL 变更） | **PRD v1.68**（`F-WEAR-44` ㊱；需求总数 **363** 不变） |
| v1.49 | 2026-11-19 | — | **健康页「未连接也显示已存数据 + 落库后自动重读」（D-122）+「数据仲裁」配置界面（D-123）** —— **① D-122（PRD v1.48 `F-WEAR-44` ⑥⑦）** —— 健康页去掉「非 `READY` 就不给值」的闸门 ⇒ 今天这页照常显示库里已落库的值（**来源跟着「该天那一条样本」走**、**测量时刻标注照旧**、**连接状态照常显示**）；新增 `HealthRepository.ambientPersisted` 信号（**写库完成后**才发）+ `AmbientPersistCoalescer`（静默 500 ms + 最长 5 s 兜底 ⇒ 一轮只触发一次重读）⇒ **连上后自动更新最新数据**；顺带补齐活动距离/卡路里漏掉的「测于 HH:mm」。**② D-123（PRD `F-WEAR-39`/`F-WEAR-41`）** —— 设置 → 健康设备 → **数据仲裁** 子页：两套场景切换 + 逐项指标的**策略/优先级/滞回/输出颗粒度（仅 1 分钟 / 30 分钟）/当前生效源** + 「已改」标记与逐项/全部**恢复缺省**（全部恢复有二次确认）+ 设备属性类**只读**；复用既有 wear 组件、**不新增视觉语言**；设备详情页加「**请点亮手表屏幕**」提示条。**③ 文案** —— 键数 **755 → 795**，`checkStringKeys` 仍对齐。**④ 测试** —— 新增 **14 条**（健康页 4 + 合并器 5 + 提示条 5）；`:feature:health` 28 / `:core:data` 232 / `:feature:settings` 20 条全绿 | **PRD v1.48**（`F-WEAR-44` 订正；`F-WEAR-39`/`F-WEAR-41` 的界面侧；需求总数 **361** 不变） |
| v1.48 | 2026-11-19 | — | **分钟块取数改【降序】+ 关联收尾改【逐条等回包】（D-121 新增）** —— **纯实现侧修复**（PRD v1.47 `F-WEAR-48` 同步登记；需求总数 360 → **361**）。**① ⭐ 块号 = 时间升序**（真机 184 块实证：块 0 = 11-12 13:13、块 183 = 11-19 13:26）⇒ **块号越大越新**。**② 🔴 取数方向写反了** —— 原实现**升序**取 ⇒ 先啃最旧的 ⇒ **表一旦中途不应答，手里只剩最旧那批**：14:00 真机只拿到 11-12~11-13 的空块 ⇒ **`samples=0`** ⇒ **健康页空白 ⇒「指标后面的来源信息」也跟着不显示**；13:29 那轮表全答 184 块 ⇒ `samples=860`。⇒ **改降序**（先取最新的）；「连续 N 块无响应就放弃」在降序下 = 放弃**更旧**的块。**③ ⭐ 表按【请求次数】限量、不是按块号断** —— 14:15 真机（表亮屏）答了**最旧的**块 0..53（54 块）后不应答 ⇒ 与块号新旧无关 ⇒ **降序一定拿到「最新的那约 54 块」**（≈ 1.8 天）⇒ **降序方案成立**（原列为风险，实测排除）。**④ ⚠ 样本仍按时间升序产出** —— 步数/卡路里/距离在驱动层是**累加**的累计值、仲裁层 `SUM_DELTA` 按相邻差算增量 ⇒ 顺序反了会出**负增量**。**⑤ 🔴 关联收尾把回包丢了** —— 原实现前 5 条在 4 ms 内**连发**、之后才等 `0x0137` ⇒ 表侧每条都回了但**被当成「非响应帧」丢弃** ⇒ `tail done ok=0` **恒为 0**（收尾判定完全失真）⇒ **改逐条发、逐条等**；单步超时 **1500 ms** / 整串上限 **18 s**（外层兜底 20 s）⇒ **息屏时也不会超上限**；`0x013E` 官方不回包 ⇒ 仍不等。**⑥ 日志自证** —— `fetch done … range=183..xxx … newestMs=…`、`tail start … stepTimeout=…ms totalTimeout=…ms`、新增「整串超时 ⇒ 第 N 步未完成」。**⑦ 测试** —— 新增 **7 条** JVM 单测（取数方向 3 + 收尾 4）⇒ 模块 **626 条全绿** | **PRD v1.47**（`F-WEAR-48`）；协议事实落 `EVIDENCE.md` **§3.19** |
| v1.47 | 2026-11-19 | — | **全局修 Timber 的 logcat tag（`GhTimberTree`，D-120 新增）** —— **纯实现侧修复 ⇒ PRD 需求总数不变**（仍 **360**）。**① 问题** —— Timber 5.0.1 的 tag 取自「调用栈里第一个非 Timber 帧」⇒ 写在**非 inline lambda** 里的 `Timber.*`，tag 变成**合成 lambda 类名**（`HuaweiHealthDriver$connect` / `HuaweiSession$samples` / `HuaweiSession$awaitResponseOrNull` …）⇒ **`adb logcat -s <外层类名>:V` 把它们全部静默丢掉**。**② 影响面** —— 全仓 **34 处**命中（**真丢 30 处**），最致命的是**协议诊断主力**：`HuaweiSession.samples()` 3 处（`frame cmd=%04x len=%d` / `读取帧结束` / `先发缓冲样本`）、`HuaweiSession.awaitResponseOrNull()` 2 处（`跳过非响应帧 cmd=%04x（等 %04x）` / `解密失败 ⇒ 本步无响应`）、`HuaweiRfcommChannel` 2 处（`wearable.huawei.raw cmd=%04x …`）⇒ **排查协议时最该看的那几行一条都看不到**（本轮因此误判过一次「samples 流没抢帧」）。**③ 解法（不是打地鼠）** —— Timber 5.0.1 只留了一个扩展点 `protected open fun createStackElementTag(element: StackTraceElement): String?`（`javap` 实证：`ACC_PROTECTED` 且**无** `ACC_FINAL`；⚠ 与 4.x 的 `Array<StackTraceElement>` **签名不同**）⇒ 新增 `core/common/.../logging/GhTimberTree.kt`（`Timber.DebugTree` 子类，**只覆盖 tag 计算**）⇒ tag 一律取**外层类名**（`stableTag()` 纯函数：去包名 → 从**第一个 `$`** 起截断）⇒ **一处改动覆盖全部 30 处**；`GhApplication` 只改种树那一行。**④ 测试** —— `stableTag` 是**纯函数、零 `android.*` 依赖** ⇒ **5 条 JVM 单测**。**⑤ ⚠ 副作用（预期）** —— 同一外层类里不同 lambda 的日志**合并到同一 tag**（靠消息文本区分）；显式 `Timber.tag("X")` 优先级更高、**不受影响**。**⑥ 纪律** —— 「**日志抓不到 ≠ 日志没打**」：先查 **tag**（`adb logcat -d | grep 前缀`，**不要带 `-s`**），再查缓冲区（`logcat -g`）、APK 一致性（pull `base.apk` 比对 dex sha256）、异常分支；抓 logcat 到文件要先 `[Console]::OutputEncoding = [System.Text.Encoding]::UTF8`（否则中文按 GBK 落盘全乱码）⇒ 更好的抓法 `adb logcat -d -v time --pid=$(adb shell pidof -s com.gohiking.app)` | **PRD 不动**（仍 v1.46；`F-WEAR-33` 订正的配套）；协议事实落 `EVIDENCE.md` **§3.17** |
| v1.46 | 2026-11-19 | — | **官方能力位图（`0x0103`）真机闭环：回包结构 + 位序映射被真机独立验证（D-119 新增）** —— **背景**：D-116 修的是**请求**侧（命令字在密文外），D-117 / D-118 是**取数语义** ⇒ 本条是**回包侧**的闭环：**表侧真的回了 `0x0103`**（明文 69 字节），**官方 commandId 顺序表被真机位图独立验证**。<br>**① ⚠ 回包结构（权威样本，逐字节）** —— `81 43` 容器**内部** `0x02`(serviceId) / `0x04`(位图) **兄弟交替**（⚠ **不是**规格文档写的「每个子 TLV 内含 0x02+0x04」）⇒ 解析器必须认这一形态；位图**每字节 = 1 个 commandId** 的支持位（`0x00`/`0x01`）。**② ⭐ 位序映射被真机独立验证** —— svc1 位组数 **30** == `OFFICIAL[1].size`、svc7 位组数 **27** == `OFFICIAL[7].size` ⇒ `parseCapabilityReport` 的 **misaligned 为空** ⇒ 「**位图第 i 组 ↔ `ORDER[svcId][i]`**」正确 ⇒ 顺序表由「反编译抄来的表」升级为「**真机回包验证过的表**」。**③ 关键位** —— `1.7`/`1.8`/`7.19`/`7.23`/`7.28`/`7.36`/`7.37` **全是 true**（svc1 **17**/30 项支持、svc7 **22**/27 项支持，合计 **39**/57）。**④ ⭐ 交叉验证** —— 官方位图 vs 经验判定（「**要到了就算支持**」）：电量 / 心率 / 血氧**两路都认**；固件版本因 `0x0107` 结果码**非 `0x7F` 形态 ⇒ 判不了**（不是「不支持」）；步数 / 活动距离 / 活动卡路里**不在位图里**（是 `0x070B` **分钟块的数据字段**、不是「能力开关」）⇒ **不矛盾**。**⑤ 红线不放宽** —— 官方位图**只做诊断与交叉验证**、**不发布到界面**；界面「可用指标」仍只认「**真的取到了东西**」。**⑥ 落码** —— `HuaweiCapabilityMap` 补「**容器内部兄弟交替**」形态 + **真机 69 字节样本单测**（把位序映射钉死）。**⑦ 遗留** —— 驱动层的**汇总日志**（`wearable.huawei.cap 官方位图：…`）在同一次抓包里缺失（`tx`/`enc`/`取数`都在）⇒ **待定位**（字节级结论从 logcat 原始字节**离线解出**，不受影响）。 | **PRD v1.46**（`F-WEAR-33` 订正；需求总数 **360** 不变）；协议事实落 `EVIDENCE.md` **§3.17** |
| v1.45 | 2026-11-19 | — | **华为协议三连：官方 commandId 顺序表 + 分钟块增量语义 + 活动量纳入设备能力（D-116 / D-117 / D-118）** —— **补记**：这三条 D 此前已登记，但**漏了版本行** ⇒ 本版补上（内容不变）。**① D-116** —— 官方 `cot.b(boolean z)` = `Map<serviceId, List<commandId>>` 落码为 `HuaweiCommandOrder`；映射规则 = **位图第 i 组 ↔ `ORDER[svcId][i]`**（**按下标**，尾部乱序 ⇒ 必须照抄）；用官方语义表 `ckz.java` 逐一对照 **7/7 全中**；⚠ **请求载荷字节订正（前后错了两次）** —— 官方 `ckd.java:138` 的 `put(1).put(3)` **分两半**：前 2 字节 `01 03` 是**命令字**（**明文、在密文外**），加密明文只有 `81 <varint size> <条目区>` ⇒ 我们曾把命令字也塞进密文 ⇒ 表侧第一个 tag 变成 `0x01` ⇒ **静默丢帧**；用官方抓包长度做**算术自洽校验**（`0x0137` 2 B→ct 18、`0x0105` 10 B→26、`0x0102` 48 B→64、`0x0103` 294 B→310 ⇒ 条目区 291 B）—— **四条全中**才算对齐。**② D-117** —— 真机 8760 个分钟样本证明分钟块里的步数 / 卡路里 / 距离是「**每分钟增量**」⇒ 驱动层先**累加成累计值**再出样本（否则 `SUM_DELTA` 会把 115−84 当成增量 31 ⇒ **完全错**）；单位确证：距离 = **米**（0.72 m/步）、卡路里 = **小卡**（÷1000 = 千卡，0.052 kcal/步）。**③ D-118** —— 「活动距离」/「活动卡路里」纳入设备能力（`HealthCapability` + `MetricClass` + 仲裁缺省规则 + 界面 15 项 + **当天求和**），但**不与行程量合并、不互算**（活动量 ≠ 行程量）。<br>**理由**：三条都**只影响实现**，需求侧由 `F-WEAR-33` / `F-WEAR-40` / `F-WEAR-46` / `F-WEAR-47` 覆盖（**PRD 需求总数不变**）⇒ 实现先落、PRD 同步订正。<br>**落码**：`HuaweiCommandOrder`（表 + 锚点单测）、`HuaweiSession`（增量累加 + 三个累计状态）、`HealthCapability` / `MetricClass` / 仲裁规则、指标目录 13 → 15 项、Room 升 v9（窗口五列）+ `WindowAggregator` 接线（只存聚合行）。 | **PRD v1.45**（`F-WEAR-46` / `F-WEAR-47`，需求总数 358 → **360**，P0 191 / P1 148 / P2 21）；协议事实落 `EVIDENCE.md` §3.15 / §3.16 |
| v1.44 | 2026-11-18 | — | **华为专有协议驱动与会话 + DI 接线（D-95 新增，D2b）** —— 在 D1（编解码 + RFCOMM 传输层）与 D2a（握手 + KDF）之上把「**驱动**」补齐，让注册表**能认领**它、真机**能连上表**。**纯新增，不改任何现有行为 ⇒ PRD 不动**（仍 v1.33）。<br>**改动**：① **新增 `driver/huawei/` 的三层** —— `HuaweiRfcommChannel`（把 `RfcommTransport`（**字节流**）适配成 `HuaweiChannel`（**整帧**）：读用 `HuaweiFrameReader` 拆帧、写直接编码；⚠ **必须常驻一个收集协程** —— `incoming()` 是 `replay = 0` 的热流，「按需 `first()`」会**丢掉两次订阅之间的字节**）、`HuaweiHealthDriver`（`vendorId = "huawei-watch"`、`transport = RFCOMM`、`claimHint` 名字含 `watch`/`gt`/`band` ⇒ 100）、`HuaweiSession`（实现 `DeviceSession`）。② **认领失败前必须释放传输层**（`channel.close()`）—— SPI 契约：否则注册表接着试别的驱动时这台设备的 RFCOMM 连接还占着（**单连接资源**）。③ **原因映射**：**RFCOMM 连不上 ⇒ `DEVICE_NOT_POWERED`**（⚠ **不用 `NOT_BOUND_TO_THIS_PHONE`** —— 真机实测「已配对但离线」也走这条路，报「绑在别的手机上」会把用户**误导**）；**协议层不认识**（`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；地址缺失 ⇒ `NOT_PAIRED`。④ **本机身份**：`authId` = `SHA-256(ANDROID_ID)` 前 16 个十六进制字符 ⇒ **跨会话稳定**（重连时手表要认得出同一个 peerAuthId ⇒ 不能每次随机）；⚠ 与手表已有绑定记录不一致时需换一套 ⇒ **T3 真机复测的检查点**。⑤ ⚠ **业务命令语义仍未知**（真实载荷从未解密过）⇒ **命令表为空** ⇒ **未知命令只记一条日志（命令字 + 长度，不记载荷内容）、不产出样本**；`startMeasurement` 对尚未确证的能力返回 `false` ⇒ **绝不编造数据**（PRD 红线）。⑥ **日志**（真机验证靠它，**关键字前缀固定 `wearable.huawei.`**）：`wearable.huawei.step`（`0101 …` / `012c pinCodeLen=… decrypt=ok` / `0128 token=OK|MISMATCH` / `0128 returnCodeMac=OK|MISMATCH` / `done`）、`wearable.huawei.frame`（未知命令字 + 长度）、`wearable.huawei.fail`（`DeviceReason` + 一句话）—— ⚠ **绝不打印密钥材料**，只打**长度**与**校验结果**。⑦ **DI**：`BluetoothModule` 增一条 `@Binds @IntoSet @Singleton bindHuaweiHealthDriver(...)` ⇒ 编排层（`:core:data`）**一行不用改**。<br>**理由**：① D-92 的「驱动自带传输层」正好用得上：华为走 **RFCOMM** ⇒ 注册表按传输层剪枝与分组。② **认领失败必须释放传输层** ⇒ 否则下一次试别的驱动会连不上（**BLE / RFCOMM 都是单连接资源**）。③ **「连不上」与「不是我的设备」必须分清**：前者重试有意义、后者要换驱动；混用会让用户拿到**错误的行动指引**。④ **不编造数据**：产出猜出来的样本比没有样本**更糟**（用户会以为设备在测）⇒ 命令表留空 + 只记日志，**确证后再登记**。⑤ **`linkLost` 是简化实现**：通道接口（D2a）没有断链信号 ⇒ 会话用 `emptyFlow()` ⇒ **断链不会触发上层重连**（真机复测遗留项）。<br>**测试**：新增 2 个 JVM 单测文件（**13 条**）—— `HuaweiHealthDriverTest`（**7 条**：RFCOMM 连不上 ⇒ `DEVICE_NOT_POWERED` / `deviceSupportType ≠ 4` ⇒ `UNSUPPORTED` / 地址缺失 ⇒ `NOT_PAIRED` / **认领失败时传输层被释放** / 认领成功时返回会话且**不**释放通道 / 传输层是 RFCOMM / `claimHint` 只排序不过滤）+ `HuaweiSessionTest`（**6 条**：未知命令**不产出样本且不抛** / 通道结束安静结束 / `measurementRenewalMs == null` / `vendorId` 正确 / `startMeasurement` 对未确证能力返回 `false` / 关闭会话会关通道）；并把 D2a 测试里的假通道**抽成共享 fixture**（`HuaweiFakeChannel`）供两批测试共用。<br>**门禁**：`:core:wearable:testDebugUnitTest`（298 条）/ `:core:wearable:lintDebug`（`warningsAsErrors`）/ 全量 `testDebugUnitTest` / `checkStringKeys`（**695 键**不变）/ `:app:hiltJavaCompileDebug` 全绿。WEARABLE 同步升至 **v2.14**。 |
| v1.43 | 2026-11-18 | — | **华为 HiChain3 握手流程（协议层，D2a 新增）** —— 在 D1 的编解码层之上补齐「连上表 → 鉴权 → 进入加密数据通道」的**协议全流程**，并在 PC 上用**真机抓包的字节**把 KDF 链验掉。**纯新增，不改任何现有行为 ⇒ PRD 不动**（仍 v1.33）。<br>**改动**：① **新增协议层**（`core/wearable/driver/huawei/`，**全部纯 Kotlin、零 Android 依赖**）—— `HuaweiChannel`（**通道接口**：D2a 用**假 channel** 离线跑全流程，D2b 只需把 `driver/rfcomm/AndroidRfcommTransport` 接进来，**握手代码一行不改**）、`HuaweiLinkParams`（**0x0101** 请求 + 响应解析）、`HuaweiPinCode`（**0x012C** 请求 + **内置 DIGEST_SECRET** 解密）、`HuaweiHiChain`（**0x0133** 协商 + **0x0128** JSON 四步 + message 号规则）、`HuaweiSessionKeys`（**KDF 链** `key → psk → token → sessionKey → dataKey`）、`HuaweiCryptoChannel`（**加密容器** `0x7c`/`0x7d`/`0x7e`）、`HuaweiJson`（**最小 JSON**：有序写出 + 解析 —— 本模块**无 JSON 依赖**，而 HiChain 报文**就是 JSON**，且**字段顺序逐步不同** ⇒ 通用 JSON 库会破坏字节一致性）、`HuaweiHandshake`（流程入口）。② **核心机制**：**认领标志只有连接并服务发现之后才知道** ⇒ 流程 = 0x0101 协商 → 0x012C 取 pin code → 0x0133 安全协商 → 0x0128 四步 → KDF 派生 → **两处自检**（派生 token 必须与 step1 响应**逐字节相同**；`returnCodeMac` 必须 == `HMAC-SHA256(psk, 00 00 00 00)`）。③ **pin code 由手表回传 ⇒ 用户不需要华为账号 ID**（D 步的架构前提）。④ **message 号以真机为准**：op=0x02 的 step4 是 **19（0x13）而不是 20** —— 规格正文的 `step \| 0x10`（= 20）与它自己的表格（19）**矛盾**，真机是 19 ⇒ **message 号是「流程里的步序号」**（op=0x02 只有三步，step3 跳过 ⇒ 计数器不跳）。⑤ **0x0133 请求 TLV 顺序是 01 / 02 / **05** / 03 / 04 / 06 / 07**（tag 05 在 tag 03 之前），TLV 0x01 的值是 **0x04（认证模式 HiChain3）**、**不是** operationCode。⑥ **失败一律用 `DeviceConnectionException`**：协议层不认识（`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；其余 ⇒ `DEVICE_NOT_POWERED`（**不用 `NOT_BOUND_TO_THIS_PHONE`**）。⑦ **KDF 的 `message` 拼接顺序规格里有两处不一致** ⇒ 派生时**两种顺序都算一遍，取能对上 token 的那个**（**不硬猜**）。<br>**理由**：① **纪律依据 D-84「协议事实必须用真实帧复核」** ⇒ 单测全部用**真机抓包的原始字节**做 KAT（向量由脚本从 `frames_5a.json` **生成**，不是手抄）。② **KDF 链是本批次的核心价值**：用假 channel 跑完整个流程，把派生链的正确性在 PC 上验掉（若 KDF 有任何一步不对，测试会红 —— **没有为了让测试过而改期望值**）。③ **pin code 的机制在抓包里没有被观测到**（`inventory.json`：pin code 是「L1（源码）+ L2（**本次抓包无 0x012C 帧**）」）⇒ **真机 pin code 不可得** ⇒ 「派生 token == 真机 token」**在 PC 上无法证明** ⇒ 改为**自洽的假设备**（按规格公式**独立重算**）⇒ 证明的是**接线正确**、**不是**「真机上的绝对值一致」。④ **JSON 的 hex 是大写**（真机如此）⇒ 写出端固定大写。⑤ **0x0101 响应的 TLV1（协议版本）真机是 0x02**（规格表写 0x01）⇒ 以真机为准（**顺带修正了 D1 的一个测试向量**）。<br>**测试**：新增 5 个 JVM 单测文件（**45 条**）—— `HuaweiLinkParamsTest`（**9 条**：请求字节**逐字节等于**真机 TX / 响应 TLV 逐个对上 / **authVersion 取 TLV5 的 value[1]** / **缺 TLV 0x0C 时 encryptMethod 取 0** / `deviceSupportType ≠ 4` ⇒ `UNSUPPORTED` / 缺 deviceSupportType ⇒ `DEVICE_NOT_POWERED`）、`HuaweiPinCodeTest`（**7 条**：三档 DIGEST_SECRET 选型 / **GCM 与 CBC 两条分支各一条独立向量**（密文由**独立的 Python `cryptography`** 生成 ⇒ 不是自证）/ 错密钥解不出 / 缺 IV 的处理）、`HuaweiHiChainTest`（**13 条**：0x0133 请求**逐字节等于**真机 TX（含 TLV 顺序）/ 响应解析出设备 authId 与 MAC / **0x0128 三步的 JSON 逐字节等于真机 TX** / JSON 字段名与值逐个对上 / **NUL 结尾处理** / **message 号两套规则** / op=0x01 的**外层额外字段**齐全 / op=0x02 没有）、`HuaweiHandshakeTest`（**8 条**：**假 channel 跑完整条握手** / 派生 token 与假设备一致 / **message 顺序兜底** / returnCodeMac 校验通过 / 派生 dataKey 能解密容器 / 真机加密帧用错密钥解不出 / token 对不上时握手失败 / 请求顺序）、`HuaweiCryptoChannelTest`（**8 条**：真机 0x0137 的容器结构 / 长度关系 = 明文 + 16 / 往返 / 错密钥 / 非容器帧 / IV 长度不对）。<br>**门禁**：`:core:wearable:testDebugUnitTest`（285 条）/ `:core:wearable:lintDebug`（`warningsAsErrors`）/ 全量 `testDebugUnitTest` / `checkStringKeys`（**695 键**不变）/ `:app:hiltJavaCompileDebug` 全绿。WEARABLE 同步升至 **v2.13**。 |
| v1.42 | 2026-11-18 | — | **华为专有协议驱动：编解码层 + RFCOMM 传输层（D-93 新增，D1）** —— 新增 `driver/huawei/`（协议编解码，**纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测）与 `driver/rfcomm/`（经典蓝牙传输层，与 `driver/ble/` 平级）。**纯新增，不改任何现有行为 ⇒ PRD 不动**（仍 v1.33）。<br>**改动**：① **`driver/rfcomm/`** —— `RfcommTransport`（接口：`connect(timeoutMs)` / `write(bytes)` / `incoming(): Flow<ByteArray>` / `close()`）+ `AndroidRfcommTransport`（`createRfcommSocketToServiceRecord` → `BluetoothSocket`；服务 UUID `82ff3820-8411-400c-b85a-55bdb32cf060`，**真机实测 L2**）。**超时实现在传输层内部**（8 s）；⚠ Android 的 `socket.connect()` 是**阻塞**的、对端离线时可能**远超 8 s** ⇒ 阻塞调用跑在**独立线程**，超时取消时从**调用方线程** `socket.close()` 打断；`close()` **幂等**且不抛异常；**应用层只看到干净字节流** ⇒ **拆帧缓冲在编解码层、不放传输层**（5A 帧可能跨多次读）。② **`driver/huawei/`** —— `HuaweiFrameCodec`（5A 帧组帧 / 拆帧 / **CRC-16/XMODEM** / 字节流拆帧 / **分片重组**）、`HuaweiTlv`（tag + **VarInt** 长度 + value 的解析与构造）、`HuaweiCrypto`（SHA-256 / HMAC-SHA256 / **HKDF-SHA256** / **AES-GCM（16 字节 IV**、`aad = null`、tag 128 位**）**）。③ **三个易错点**（写进 KDoc + 真机向量钉住）：**length = payload 长度 + 1**；**CRC16 覆盖整个帧**（含 `0x5A` 魔数、不含 CRC 自身）；**VarInt 是大端 7 位组**（`492 → 83 6c`；小端组会解出 13827）。④ **payload 前 2 字节是命令字**（`serviceId << 8 \| commandId`）⇒ 43 字节 payload = 命令字 2 + TLV 41。<br>**理由**：① **目标机在 BLE GATT 上不可用**（真机实测：连接 30 s 超时、服务目录全空）⇒ **走经典蓝牙 RFCOMM**（D-92 的「驱动自带传输层」正好用得上：`DeviceTransport.RFCOMM`）。② **协议字节只放 `driver/huawei/`（厂商私有包）**，通用层只做传输（D-89 的边界）。③ **纪律依据 D-84「协议事实必须用真实帧复核」** ⇒ 单测全部用**真机抓包的原始字节**做已知答案向量（KAT）。④ **AES-GCM 用 16 字节 IV**（华为加密容器 TLV `0x7d` 给的是 16 字节，不是常见的 12 字节）。⑤ **RFCOMM 阻塞 connect 的中断是本路径最大的未验证点** ⇒ 实现上用「独立线程 + 从另一线程 close socket」兜住，但 **`socket.close()` 是否立即打断 L2CAP 层的 connect 需要一台离线对端才能验** ⇒ D2 接入真机时必须复测。<br>**测试**：新增 3 个 JVM 单测文件（**34 条**）—— `HuaweiFrameCodecTest`（**16 条**：4 帧整帧 CRC 校验 / 重新编码字节完全一致 / 命令字 / payload 长度 = length−1 / RX 0x0101 的 43 字节 payload 与头部之后 CRC 之前的字节一致 / 41 字节 TLV 部分 / CRC 算错被拒 / 魔数不对被拒 / 跨两次读拆帧 / 多帧顺序 / 坏字节重同步 / 分片重组 / 重组超限丢弃）、`HuaweiTlvTest`（**9 条**：RX 0x0101 的 8 个 TLV 逐个对上 / 按标签取值 / VarInt 六个边界值 / **大端七位组**（`83 6c` → 492，不是 13827）/ 数据不足返回 null / 构造后可原样解析回来 / **NUL 结尾字符串**去掉 NUL / 没有 NUL 原样返回）、`HuaweiCryptoTest`（**9 条**：SHA-256 / HMAC-SHA256（RFC 4231）/ **HKDF RFC 5869 case 1** / **AES-GCM NIST SP800-38D case 1** / **16 字节 IV**（向量由**独立的 Python `cryptography`** 生成，不是 JVM 自证）/ 密文长度 = 明文 + 16 / 错密钥被 tag 拒绝 / 密文被篡改被拒）。<br>**门禁**：`:core:wearable:testDebugUnitTest`（238 条）/ `:core:wearable:lintDebug`（`warningsAsErrors`）/ 全量 `testDebugUnitTest` / `checkStringKeys`（**695 键**不变）/ `:app:hiltJavaCompileDebug` 全绿。WEARABLE 同步升至 **v2.12**。 |
| v1.41 | 2026-11-18 | — | **探测认领（probe & claim）取代 vendorId 路由 + 删除 BLE 扫描（D-92 新增，T2）** —— 发现来源只剩「**已配对设备**」（只读系统 bond 列表的元数据，**不连接**、毫秒级）；连接不再是「按 `vendorId` 找驱动」，而是**逐个驱动按服务指纹认领**。**PRD 不动**（仍 v1.33）。<br>**改动**：① **SPI 改版** —— `HealthDriver` 去掉 `discover()`、新增 `val transport: DeviceTransport`（GATT / RFCOMM）与 `fun claimHint(meta): Int = 0`（**只读元数据、不连接**；**只排序不过滤** —— 名字缺失 / 改名仍要能认领；**默认实现 ⇒ 新增驱动不必实现**）；新增 `driver/DeviceTransport.kt`。② **注册表重写** —— `HealthDriverRegistry(drivers, lister)`：`discover()` = 只读 bond 列表（`vendorId` 恒为 null、`deviceId` **只按地址派生** ⇒ 认领前后同一个 id）；`connect()` = **探测认领**（元数据 → **剪枝** → **显式排序** `(claimHint desc, vendorId asc)` → **按传输层分组**逐组试）+ **失败负缓存**（60 s 内重复请求直接返回上次结论，**只缓存失败**）。**三条必须守住的规则**：同组第一个「传输层失败」即**中止该组**；**全局阻塞**（权限 / 蓝牙关 / 未配对）**立刻中止整个探测**；认领成功后**强制**把会话的 `device.vendorId` 写成认领它的驱动。⚠ **顺序语义承重 ⇒ 必须显式排序**：Dagger 的 `@IntoSet` 集合**顺序不是契约** ⇒ **不依赖注入顺序**。③ **传输层超时 + 幂等 close** —— `BleGattClient.connect(timeoutMs = 8 s)`（**超时实现在传输层内部** ⇒ 不会对同一个 `BluetoothGatt` 关两次；超时后 `epoch++` 作废迟到回调）；`RingTransport.connect(timeoutMs)` 改**三态**（`CONNECTED` / `SERVICE_MISSING` / `TRANSPORT_FAILED`）—— 以前把「服务缺失」与「连不上」**压成同一个 false**。④ **原因语义修正** —— JRing「GATT 连不上」由 `NOT_BOUND_TO_THIS_PHONE` 改为 **`DEVICE_NOT_POWERED`**（真机实测「已配对但离线」的戒指也走这条路 ⇒ 报「绑在别的手机上」会把用户**误导**）；HRS「连上了但没收到数据」由 `UNSUPPORTED` 改为 **`DEVICE_NOT_POWERED`**（报 UNSUPPORTED 会被当成「不是我的设备」⇒ 注册表继续试别的驱动 ⇒ 用户最后看到「没有驱动认领」）。⑤ **删除 scan 全家桶** —— `BleScanner` / `RingBleScanner` / `BleScanHit` / `RingScanHit` / `BleDeviceMatcher` / `BleBondedDeviceScanner` / `BleBondedHit` / `DeviceReason.NOT_DISCOVERABLE` / `wear_reason_notfound`（+ `_fix`）/ 三处 UI 映射 / 原型的原因映射表 ⇒ **BLE 扫描彻底消失**。⑥ **权限收敛** —— 清单删 `BLUETOOTH_SCAN`（含 `neverForLocation`）；配对页 **Android 12+ 只要 `BLUETOOTH_CONNECT`、Android ≤ 11 不需要任何运行时权限**。⑦ **编排层** —— `connectAndBind` 改成 `registry.connect(device)` 一行，**并补探测后的 epoch 检查**（探测可能耗时 8~16 s，用户这期间退出页面 / 断开 ⇒ 会话仍会被绑定）；`reconnect` **继续用 `registry.driverFor(vendorId)` 直连**（重连绝不能走探测）。<br>**理由**：① **所有者的决定**：去掉 BLE 扫描，只管理「已在系统蓝牙配对、已被 GoHiking 绑定」的设备。② **实测依据**：旧 `BleBondedDeviceScanner` **逐台 GATT 连接**（每台 30 s 超时）⇒ 5 台已配对设备 = **150 s** ⇒ 配对页没法用。③ **认领标志只有连接并服务发现之后才知道**（服务目录里有没有 `0x180D` / `000056ff` / `0xFE86`），且各驱动传输层还可能不同 ⇒ **`vendorId` 是认领的**结果**、不是连接的**输入** ⇒ 「按 vendorId 找驱动」这条路走不通。④ **核心机制**：注册表负责**顺序与终止条件**，驱动负责**用自己的服务指纹认领**。⑤ **「连不上」与「不是我的设备」必须分开** —— 混用会让用户拿到**错误的原因**与**错误的行动指引**（D-87 的「沉默失败」同源）。<br>**测试**：`HealthDriverRegistryTest` **重写为 23 条**（认领成功即返回且强制写上 `vendorId` / 已认领走直连快路径不探测 / `UNSUPPORTED` 继续试下一个 / 传输层失败中止本组换下一组 / 权限·蓝牙关·未配对立刻中止整个探测 / 全部不支持 ⇒ `NO_SUPPORTED_DRIVER` / 传输层失败无认领 ⇒ 上报最后一个失败原因 / `claimHint` 排序确定性（高分先试、同分按 `vendorId` 升序，**不依赖注入顺序**）/ `kind` 剪枝四种 / 失败负缓存命中·过期·成功不缓存 / 发现只读已配对设备且未认领 / 设备标识认领前后一致 / `vendorIds`·`driverFor`）；新增 `JringHealthDriverReasonTest`（4 条：三态 → 原因映射）+ `StandardHrsDiscoveryTest` **重写**（9 条：认领提示 + 四态 → 原因映射）；`FakeHealthDriverTest` 去掉 `discover()` 用例、改为认领提示与传输层。<br>**门禁**：`:core:wearable:testDebugUnitTest` / `:core:wearable:lintDebug` / 全量 `testDebugUnitTest` / `checkStringKeys`（**695 键** = 697 − 2）/ `:app:hiltJavaCompileDebug` / 三个连带模块的 `lintDebug` 全绿。WEARABLE 同步升至 **v2.11**。 |
| v1.40 | 2026-11-18 | — | **已配对设备元数据层 + 数据模型改造（D-91 新增，T2 的前置）** —— 新增 `core/wearable/driver/bt/`（**vendor 无关**）与两块通用能力，**并把 `vendorId` 的语义拆成「候选可空 / 会话非空」两截**。**纯加层 + 改模型 + 改文案，现有 JRing / HRS 驱动的发现与连接逻辑一行不改 ⇒ PRD 不动**（仍 v1.33）。<br>**改动**：① **新增包 `core/wearable/driver/bt/`** —— `BondedDeviceMeta`（纯数据：地址 / 名字 / 设备类型）/ `BondedDeviceMapper`（**纯映射**：系统类型 → `BondedDeviceKind`，`TYPE_LE→LE_ONLY` / `TYPE_CLASSIC→CLASSIC_ONLY` / `TYPE_DUAL→DUAL` / 其它 → `UNKNOWN`）/ `BondedDeviceLister`（Android：读 bond 列表，**只读元数据、不连接**）/ `BondedListing`（纯数据）。② **通用层补两块能力** —— `driver/ble/ConnectTimeouts`（**连接超时的唯一口径**：GATT / RFCOMM 各 **8 s**）/ `driver/ble/BleGattCatalogProbe`（连一次、取目录、**立刻断开**；**复用** `AndroidBleGattClient` 不重复写 GATT 逻辑；⚠ KDoc 里写死硬约束「**绝不能挂在列表渲染 / `discover()` 路径上**」；**本批次只提供能力，不接任何调用方**）。③ **数据模型** —— `HealthDevice.vendorId` 改 **`String?`**（null = **尚未认领**）；`DeviceSession` 增 **`val vendorId: String`**（**非空** = 认领本会话的驱动；由注册表在认领成功后**强制写入**，驱动不必操心）；`DeviceReason` 增 **`NO_SUPPORTED_DRIVER`**（**没有任何驱动认领这台设备**；插在 `UNSUPPORTED` 之后、`UNKNOWN` 之前；`NOT_DISCOVERABLE` **本批次不删**，T2 再删）。④ **文案** —— 新增 `wear_reason_nodriver` / `wear_reason_nodriver_fix`（中英各一对，**键数 695 → 697**）+ `core/designsystem` 的 `reasonTextRes()` / `reasonFixRes()` 两处 `when` 与图标分支（`Icons.Filled.Block`）。⑤ **编译面连带**（vendorId 可空 ⇒ **逐处显式收口、行为不变**）—— `HealthRepositoryImpl`：未认领 ⇒ **提前判空** ⇒ `NO_SUPPORTED_DRIVER`；登记与绑定改用**会话认领的** `DeviceSession.vendorId`（恒非空，而不是可空的 `opened.device.vendorId`）；`WearPairingScreen`：副标题改**提前判空**（**不用 `?: ""` 掩盖空值**；未认领则不显示副标题）；`JringHealthSession` / `HrsSession` / `FakeHealthSession` 各自返回自己驱动的 `vendorId`（**唯一口径**：驱动与会话共用 `VENDOR_ID` 常量，避免第二份字面量）。<br>**理由**：① **去掉 BLE 扫描这条发现来源**（所有者决定）⇒ 只管理「已在系统蓝牙配对、已被 GoHiking 绑定」的设备。② **实测依据**：旧 `BleBondedDeviceScanner` **逐台 GATT 连接**（每台 30 s 超时）⇒ 5 台已配对 LE/DUAL 设备 = **150 s** ⇒ 配对页根本没法用 ⇒ 元数据读取**必须不连接**（毫秒级），连接只发生在**探测认领**阶段。③ **「认领」是结果不是输入**：认领标志只有连接并完成服务发现之后才知道 ⇒ `vendorId` 是认领的**结果**、不是连接的**输入** ⇒ **候选设备可空（null = 尚未认领）/ 会话非空（已认领）**两处语义必须分开。④ **失败原因的判定顺序即语义**：权限缺失（`SecurityException`）→ 蓝牙关闭（**先判这条**：关着时列表没意义，不该报成「没配对」）→ 列表为空 ⇒ `NOT_PAIRED`（**刻意选它**：现有文案「设备还没有配对」/「先在设备的官方 App 里完成配对」**一字不用改**，比「扫不到设备」准确）。⑤ **不过滤非 LE 设备**（枚举**全部**已配对设备，将来 RFCOMM 驱动需要它们）；部分 OEM 对 DUAL 报 `UNKNOWN` ⇒ `UNKNOWN` 时**两组传输层都保留**（宁可多试一条路，也不要因为类型判错就漏掉一台设备）。⑥ **连接超时要集中**（散落 = N 份各自漂移的 magic number，D-37）；8 s =「真实连接 1~3 s ⇒ 留足余量」。<br>**测试**：新增 3 个 JVM 单测文件（**20 条**）—— `BondedDeviceMetaTest`（纯数据：构造 / 相等性 / 枚举取值）/ `BondedDeviceListerTest`（**纯映射**：`TYPE_LE`/`TYPE_CLASSIC`/`TYPE_DUAL`/`TYPE_UNKNOWN` 四种映射、未知值落 `UNKNOWN`、类型常量取值、空白名归一、纯经典蓝牙设备保留）/ `ConnectTimeoutsTest`（两个上限 = 8_000 ms 且显著大于真实连接耗时）。<br>**门禁**：`:core:wearable:testDebugUnitTest` / `:core:wearable:lintDebug`（`warningsAsErrors`）/ 全量 `testDebugUnitTest` / `checkStringKeys`（**695 → 697 键**，中英对齐）/ `:app:hiltJavaCompileDebug` 全绿。WEARABLE 同步升至 **v2.10**。 |
| v1.39 | 2026-11-18 | — | **第一个标准 BLE 服务驱动：心率服务 HRS（D-90 新增）** —— 新增 `core/wearable/driver/standard/`（`vendorId = "standard-hrs"`，服务 `0x180D` / 特征 `0x2A37`），建在 D-89 的通用 BLE 层之上。**纯新增，不改任何现有行为 ⇒ PRD 不动**（仍 v1.33，`F-WEAR-*` 需求条数不变）。<br>**改动**：① **新增 `driver/standard/`** —— `HrsMeasurementParser`（纯 Kotlin：解析 `0x2A37` 心率测量帧；flags bit0 心率格式 uint8/uint16、bit1 接触检测到、bit2 支持接触检测、bit3 能量消耗、bit4 RR 间隔；**多字节字段一律小端**）/ `StandardHrsDriver`（实现 `HealthDriver`：`discover()` **两源合并** = 扫描 + 已配对枚举；`connect()` = 连接 → 服务发现 → 找 `0x180D`/`0x2A37` → 订阅（写 CCCD）→ **等首帧**）/ `HrsSession`（实现 `DeviceSession`）/ `StandardHrsDiscovery`（纯逻辑：两源合并去重 + 失败原因定因）。② **通用层补一块能力** —— `driver/ble/BleBondedDeviceScanner`（**已配对设备枚举**）+ `BleBondedHit`（纯数据）：SPI 要求「发现要支持**扫描 + 已配对枚举**两种来源」，这对**每个驱动都有用**（标准 BLE 手表通常不可发现）⇒ 做成通用层能力而非每个驱动各写一遍；**必须逐个连完就断**（BLE 单连接，连着不放会把 JRing 挤掉），**只试 LE / DUAL 设备**（纯 BR/EDR 的耳机 / 音响 / 车机连了也白连）。③ **⭐ 附带产出（关键取证）**：枚举到的每个设备都打一行**关键字固定为 `wearable.gatt.catalog`** 的日志（`device=… name=… service=… chars=…`）—— **手表暴露的全部 GATT 服务就在这里** ⇒ 据此判定华为专有协议（FE86）走 **GATT**（GoHiking 保持 BLE-only）还是 **RFCOMM**；真机取法 `adb logcat -d` 过滤该关键字。④ **标准服务的三条口径**：**无设备时钟** ⇒ 样本 `measuredAtMs` 恒为 null（D-77 ③）；**无测量窗口** ⇒ `measurementRenewalMs = null`、不启续开协程（D-87 ②）；**不谎报能力** ⇒ HRS 没有电量 ⇒ **不声明 `BATTERY`**（D-76 ③ / D-85 ②）。⑤ **解析口径**：**非法帧直接丢弃**（不产出样本、也不用 null 值样本占位）；**心率 0 bpm 是合法数据**（必须与「帧里没有心率字段」区分开）；**接触检测位在 bit2 = 0 时必须忽略**（不少设备乱置位 bit1）；**多个 RR 值是正常情况**（不是解析错误）。⑥ **DI** —— `di/BluetoothModule` 增一条 `@Binds @IntoSet`（`@Provides` 仍在 `companion object`，D-88 的 Dagger 约束）⇒ 编排层（`:core:data`）一行不用改。⑦ **注册表聚合由「依次」改为「并发」** —— 多驱动下串行 ⇒ 配对页等待 = **各驱动扫描时长之和**（JRing 12 s + HRS 8 s + 已配对枚举 ≈ 20 s+），**用户无法接受**；并发后总耗时 ≈ **max(各驱动)** ≈ 12 s，**与单驱动时持平、不劣化**；`StandardHrsDriver.discover()` 内部的「扫描」与「已配对枚举」同样改并发。**异常隔离与取消语义不变**（单个驱动抛异常仍降级 `UNKNOWN` + Timber 记日志、不影响其它驱动；`CancellationException` 仍直接向上抛）；**结果顺序仍按驱动注册顺序**（`awaitAll` 按索引返回 ⇒ 「去重先到先得」= 「注册顺序靠前」，口径稳定、测试可预期）。**有意接受的取舍**：并发时扫描与 GATT 连接会互相争抢射频（可能让某一路慢一点）—— 总耗时远好于串行，单路慢几百毫秒不影响可用性。⚠ **另按 Bluetooth Core Spec 订正两处**：HRS 多字节字段**一律小端**（任务书向量 #5/#6 把 RR 写成 `04 00` 却是大端读法、与同表向量 #4 的小端自相矛盾 ⇒ 实现取小端，任务书**字面字节**的解码结果另有单测钉住）；能量消耗的单位是 **kJ**（Spec 标称单位，字段名 `energyExpendedKj`）。<br>**测试**：新增 3 个 JVM 单测文件（**33 条**）—— `HrsMeasurementParserTest`（任务书 7 条向量 + 正确字面向量 + 边界：空帧 / 只有 flags / 心率 0 是合法数据 / 字段截断）/ `StandardHrsDiscoveryTest`（两源合并、按地址去重、失败原因优先级、占位型号语言中立）/ `BleBondedHitTest`（纯数据）；并**更新** `HealthDriverRegistryTest`（并发 ⇒ 「结果顺序按注册顺序」「去重先到先得」用**确定性**方式断言：让先注册的驱动**后完成**，再断言顺序仍是注册顺序；另加一条「总耗时取 max 而不是相加」的虚拟时间断言）。<br>**门禁**：`:core:wearable:testDebugUnitTest` / `:core:wearable:lintDebug`（`warningsAsErrors`）/ 全量 `testDebugUnitTest` / `checkStringKeys`（**695 键**不变）/ `:app:hiltJavaCompileDebug` 全绿。WEARABLE 同步升至 **v2.9**。 |
| v1.38 | 2026-11-18 | — | **抽出「厂商无关 BLE 层」`core/wearable/driver/ble/`（D-89 新增）** —— 把 BLE 的**机械活**（GATT 连接 / 服务发现 / 特征定位 / 读写 / 订阅 / 写 CCC / 断链事件 / 关闭）从 JRing 私有包**上提**成通用层，为**第二个品牌（华为手表）**与**标准 BLE 服务驱动（标准心率 HRS `0x180D`）**铺路。**纯新增，不改任何现有行为 ⇒ PRD 不动**（仍 v1.33，`F-WEAR-*` 需求条数不变）。<br>**改动**：① **新增包 `core/wearable/driver/ble/`（8 个文件）** —— `BleScanHit`（扫描命中纯数据 + `BleScanResult`）/ `BleDeviceMatcher`（厂商指纹**接口** + 通用积木：广播名片段 / 广播服务 / 厂商数据 companyId / `anyOf` / `allOf` / `fingerprint(...)`）/ `BleScanner`（`BluetoothLeScanner` 封装，**不抛异常**，失败用 `DeviceReason`）/ `BleGattClient`（**接口**：连接 → 服务发现 → 定位特征 → 读写 → 订阅 → 写 CCC → 断链 → 关闭）/ `AndroidBleGattClient`（真机实现）/ `BleCharacteristicSpec`（特征定位：UUID + 可写 / 可通知 / 是否要写 CCCD）/ `BleGattServiceCatalog`（**全部** service / characteristic 的纯数据 + 解析，含标准 SIG UUID 与 UUID 规范化）/ `BleApiLevel`（**纯函数**的 API 版本分支判定）。② **接口与纯数据类零 Android 依赖** ⇒ 可 JVM 单测。③ **三处易错分支原样搬运**（连同原有注释）：API 33+ `writeCharacteristic(char, byte[], int)` 返回 int vs 旧版 `setValue(bytes)` + 1 参重载；写 CCC 在 API 33+ 用 `writeDescriptor(desc, byte[])`、旧系统**反射**调 `setValue(String)`（`"0100"`）；旧系统取字节**逐字节** `getIntValue(FORMAT_UINT8, i)`（`getValue()` 按默认字符集解码 ⇒ 二进制失真）。④ **断链语义**：主动 `close()` **不触发** `linkLost`（沿用 `AndroidBleRingTransport` 的 `closed` 标志）—— 否则用户自己断开会被上层立刻连回去；另加**连接代次**作废迟到的旧回调。⑤ **本步不改 JRing**：`driver/jring/` 一行未动，JRing 仍用自己那套（迁移是后续独立步骤）⇒ 两层并存，且 **JRing 侧不向新层加任何引用**（不出现半迁移状态）。<br>**边界（纪律）**：**协议字节布局留在厂商私有包**（`HealthDriver.kt:12-13`：不做通用编解码 SPI），**上提的只是传输层**；通用层只认「特征 UUID + 读写 / 订阅动作 + 字节数组」，**不出现「20 字节帧」「JRing UUID」「华为 5A 帧」** 这类协议语义 —— 厂商私有指纹（JRing 的名字片段与 companyId、华为的私有服务）由各厂商驱动在**自己的私有包里**组装（通用层只给积木）。**新增层不依赖 `:core:location`**（D-15/D-17 重复类雷区）。<br>**测试**：新增 5 个 JVM 单测文件（**35 条**）—— `BleGattServiceCatalogTest`（服务 / 特征 UUID 解析、properties 标志位、空目录、重复特征、顺序保持）/ `BleCharacteristicSpecTest`（UUID 相等性、null 特征、多个可写特征时的选择规则）/ `BleDeviceMatcherTest`（三类指纹积木 + 组合语义）/ `BleApiLevelTest`（三条 API 分支的分界点 = API 33）/ `BleScanHitTest`（厂商数据**按字节内容**判等）。<br>**门禁**：`:core:wearable:testDebugUnitTest` / `:core:wearable:lintDebug`（`warningsAsErrors`）/ 全量 `testDebugUnitTest` / `checkStringKeys`（**695 键**不变）/ `:app:hiltJavaCompileDebug` 全绿。WEARABLE 同步升至 **v2.8**。 |
| v1.37 | 2026-11-18 | — | **厂商驱动注册表（D-88 新增）** —— 把 `core/wearable/di/BluetoothModule.kt` 里那句「**将来新增品牌时改成『驱动注册表』，不要在这里堆第二个 `HealthDriver` 绑定**」**落地**（§9.3 新增 **D-88**）。**纯实现层重构，不新增任何用户可见功能 ⇒ PRD 不动**（仍 v1.33，`F-WEAR-*` 条数不变）。<br>**改动**：① `core/wearable` 新增 `driver/HealthDriverRegistry`（持有全部 `HealthDriver`；对外 `vendorIds` / `driverFor(vendorId)` / `discover()` 聚合）——**聚合规则写进 KDoc 属行为契约**：按注册顺序**依次** `discover()`；**单个驱动异常不中断整体**（降级为 `UNKNOWN` + Timber 记日志带 `vendorId`）；设备按 `deviceId` **去重（先到先得）**；最终失败原因取**优先级最高**者（`PERMISSION_MISSING > ADAPTER_OFF > HOST_OCCUPIED > NOT_DISCOVERABLE > NOT_PAIRED > NOT_BOUND_TO_THIS_PHONE > DEVICE_NOT_POWERED > UNSUPPORTED > UNKNOWN` —— 权限缺失 / 蓝牙关闭是**全局阻塞**必须优先暴露，其余**越具体越优先**），全都没扫到且各驱动都没给失败原因 ⇒ `NOT_DISCOVERABLE`。② `BluetoothModule` 由 `object` 改 **abstract class**，JRing 驱动走 **`@Binds @IntoSet`**（作用域**只标在 `@Binds` 方法上**，`JringHealthDriver` 类本身不标 `@Singleton`），注册表由 `@Provides` 收集集合而成（⚠ Kotlin 的 `Set<E>` 声明为协变 ⇒ 参数处会生成 `Set<? extends E>`，**必须 `@JvmSuppressWildcards`**，否则 Dagger 报 `MissingBinding`；⚠ Dagger **不允许**同一抽象模块里既有抽象 `@Binds` 又有实例 `@Provides` ⇒ `@Provides` 放 `companion object`）。③ `HealthRepositoryImpl` 的注入参数由 `HealthDriver` 改为 `HealthDriverRegistry`：**发现**走注册表聚合、**连接**按设备 `vendorId` **路由**（查不到该厂商 ⇒ `UNSUPPORTED`，走既有「置 `UNAVAILABLE` + 原因」失败路径；重连路径查不到 ⇒ 与「重连耗尽」同等处理，置 `UNAVAILABLE` + `DEVICE_NOT_POWERED`）。`HealthRepository` 接口契约不变。<br>**测试**：新增 `HealthDriverRegistryTest`（**15 条** JVM 单测）——含「**单驱动时注册表结果与直接调该驱动完全一致**」的回归保证、并集 / 同 `deviceId` 去重（取靠前驱动）/ 异常隔离 / 失败优先级 / 全空 ⇒ `NOT_DISCOVERABLE` / `driverFor` 命中与未命中。<br>**门禁**：`:core:wearable:testDebugUnitTest` / `:core:data:testDebugUnitTest` / 全量 `testDebugUnitTest`（**555 条**）/ `:core:wearable:lintDebug`（`warningsAsErrors`）/ `checkStringKeys`（**695 键**不变）全绿。WEARABLE 同步升至 **v2.7**。 |
| v1.36 | 2026-11-17 | — | **真机复测清单落地（文档，设计无变化）** —— WEARABLE 升至 **v2.6**，新增 **§16「真机复测清单」30 项**（A 配对与握手 / B 开测量 / C 电量 / D 窗口续开 / E 断链重连 / F 落库与回看 / G 稳定性与边界），只列**PC 上验不了**的项目（编译 / 单测 / lint / Room 迁移不复述），每项给可观察的期望现象与失败取证方式（logcat 关键字 / `btsnoop_hci.log`）。B / C / D / E 即 **D-87** 四个口径的真机验收依据。**设计、代码、需求均无变化**（PRD 仍 v1.33）；本条只是把「怎么才算真机可用」写死，避免拿一次随手试用当验收。<br>**收尾纪律**：任一项失败时，把真机结论收敛成**纯策略可测的常量或表**（退避阶梯 / 超时 / 延时时长），先用单测锁住再改实现，不让「只改一个 magic number」的修复靠下一次真机验证。 |
| v1.35 | 2026-11-17 | — | **连接维持：开测量 / 窗口续开 / 电量补发 / 断链重连（D-87 新增）** —— 补齐三处「沉默失败」的真机前缺口：① READY 后**主动开测量**（`MeasurementArmingPolicy`；能力位图空集仍试开心率），否则 `0x14` / `0x3E` 从未开启、设备一条数据都不推；② `DeviceSession.measurementRenewalMs`（JRing = **150 s** = 180 s 窗口 × 5/6）驱动**窗口续开 + 电量刷新**维护协程，电量新鲜度单独放宽到 5 分钟；③ 握手期电量回包经 `HandshakeResult` + `replay = 1` 补发槽进流（`link.frames` 是 `replay = 0` 的热流 ⇒ 这是「电量永远为 null」的根因）；④ `linkLost`（主动断开由 `closed` 标志抑制）+ `ReconnectPolicy`（1/2/4/8/15/30 s 封顶、10 次 ≈ 180 s）**退避重连**，成功重新握手并重新开测量，耗尽置 `UNAVAILABLE` + `DEVICE_NOT_POWERED`；⑤ `sessionEpoch` 让迟到的旧回调与旧重连协程作废；⑥ 设备详情页打开时**按需连一次**、**离屏不断连**（记录期共享同一会话）。新增 3 个 JVM 单测文件（`MeasurementArmingPolicyTest` / `ReconnectPolicyTest` / `JringHealthSessionTest`）。同步 PRD `F-WEAR-21` 与 WEARABLE v2.5。 |
| v1.34 | 2026-11-17 | — | **健康设备界面的实现期登记（D-86 新增）** —— 四屏落地 + 跨屏组件归口：① **记录页设备指标卡**（`F-WEAR-09/10/11`）—— 无绑定设备或「采集健康数据」关闭 ⇒ **整张卡不画**；非 `READY`（断链 / 时钟未同步 / 不可用）三个指标**一律「—」**，**绝不显示冻结值**，状态行永远存在；② **设置页「健康设备」三屏**（列表 P-22 / 详情 P-23 / 配对 P-24）—— 三屏用 `feature:settings` **内部**局部切页 + `BackHandler`（`app/` 是别人的写域，不改接线层），配对失败按 `DeviceReason` 给**可读且可行动**的原因（权限缺失给跳转系统设置）；③ **隐私组两个开关**（`F-WEAR-12/13`）——「采集健康数据」为主动开关、「保存到运动记录」为从属开关（主关时**置灰并提示**），关闭即时断连、不弹二次确认；④ **记录详情「健康数据」区块**（`F-WEAR-16`）—— 心率均/最高/最低 + 血氧均/最低 + 来源设备名 + Vico 心率曲线（样本 < 3 点不画），**无样本整块不出现**。<br>**D-86（跨屏组件的归属）**：状态与原因的「图标 + 颜色 + 短句」映射收敛到 `:core:designsystem` 的 `WearStatusLine` / `WearStatusPill` / `WearMetricBlock` / `WearCapabilityRow` / `WearLabels`，三屏只写布局 ⇒ **同一状态同一句话同一图标**（`F-WEAR-05/06`）由**一处代码**保证，而不是三处各写一份等它漂移；代价是该模块新增 **`api(project(":core:wearable"))`**（公开签名暴露领域枚举，`implementation` 会让消费方在编译期看不到，同 `core:data` 的 `api(core:wearable)`）。**取舍说明**：组件改为「只吃 primitive（state 名 / 图标 / 文案）」也可让 designsystem 不碰领域层，但那样把映射又推回每个 feature，正是本条要消除的东西。<br>**实现**：feature 侧一律用 `@EntryPoint` 取 `HealthRepository` / `SettingsRepository` **接口**（取不到 ⇒ 优雅降级，不崩溃）；`WearPairingScreen` 走运行时权限（`BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT`，旧系统退回定位权限）；中英双语文案齐备（`checkStringKeys` **695 键**对齐，`F-WEAR-20`）；`feature:history` / `:recording` / `:settings` 补 hilt + ksp 插件与 `core:data` / `core:wearable` 依赖。<br>**门禁**：`assembleDebug` / `testDebugUnitTest` / `lintDebug` / `checkStringKeys` 全绿；**无真机与 AVD ⇒ BLE 只做到「编译 + 打包」验证**，配对与采样需真机复测。 |
| v1.33 | 2026-11-17 | — | **采样落库的配套口径（D-85 新增）** —— 记录期采集链路实现期定的三条：① **降采样基准用手机时钟（`receivedAtMs`）**，落库时间戳仍用设备时间轴（`measuredAtMs ?: receivedAtMs`）—— `shouldPersist` 是减法，拿设备时间轴算间隔时，设备时钟**回拨**会让该能力被**静默吞掉**直到时钟追上（降采样管的是**写频率**，必须用真实流逝时间那只钟）；② **只落 `HEART_RATE` / `SPO2`**（白名单**一处定义**）—— 电量属**设备属性**不是运动指标，落了会让导出的健康数据段出现「用户看不到也不解释」的行；⚠ 能力模型里 `BATTERY` 仍存在（记录页设备卡片要显示实时电量，F-WEAR-09），只是**不落库**；③ **崩溃恢复后继续采集**（不恢复已丢的缓冲）—— 崩溃前的缓冲在内存里本就丢了，恢复后继续采至少能得到恢复之后那一段，「什么都不采」才是信息损失最大的选择。同步 PRD F-WEAR-15 与 WEARABLE §8.3.1。 |
| v1.32 | 2026-11-17 | — | **可穿戴健康设备接入的实现期订正与契约层落地（D-83 / D-84 新增）**。<br>**D-83（落库时机）**：⚠️ **硬约束** —— `RecordingSession.save()` 是**停止时**才 `insert(trip)`，**记录进行中 `trip` 行并不存在**（这正是 `track_point` 故意不建外键的原因），而 Room 会自动开 `PRAGMA foreign_keys` ⇒ **记录期直接写 `health_sample` 必然 FOREIGN KEY constraint failed**。采纳方案：**记录期内存缓冲（已 10 秒降采样）→ `save()` 时与 trip 同事务批量写入**；保留 FK + CASCADE、复用既有事务、写入量比逐条 insert 更小。**已知代价**：记录中进程被杀 ⇒ 该段健康样本丢失（轨迹点不丢）—— 写进 WEARABLE §8.3.1，不默默承担。<br>**D-84（协议实测订正）**：用案卷真实帧复核，推翻旧文档两处协议事实 —— ① `0x0C` 回包尾部 4 字节**不是 CRC-32**（59 条真实帧 × 8 子区间 × 6 变体 ⇒ 0 条通过，更像 nonce）⇒ 驱动**不再把 `crcOk` 当准入条件**（否则丢掉全部设备信息）；② `0x20` 功能位图区间是 **`frame[1..12]`**（无独立 result 字节），旧口径 `frame[2..13]` 会把「不支持 ECG 的机型」映射成支持 ⇒ 三处矛盾；③ `0x03` 时间戳十进制写错（`0x6AFB6EE5` = 1794862821）。同步 `BLE-RING-INTEGRATION.md` 升至 **v1.6**（新增 §1.3 实测订正）。<br>**本版登记**：`core:data` 的**契约层**（`HealthRepository` / `HealthConnection` / `HealthSnapshot` / `BoundHealthDevice` / `HealthResult`）+ Hilt 绑定 + `HealthRepositoryImpl`；`core:datastore` 补两个隐私开关与设备绑定登记（设备身份**本地留存、不导出** —— `SettingsBackupMapper` 是显式白名单）；`core:data → core:wearable` 依赖边（用 `api` 因公开签名暴露了领域类型）。 |
| v1.31 | 2026-11-16 | — | **可穿戴健康设备接入：模块清单回填 + 迁移可验证门禁 + 设备登记模型（D-81 / D-82 新增）**，PRD 同步见 `docs/PRD.md` v1.32。<br>**改动**：① **§2.1 / §2.2 回填** —— `:core:wearable` 写进模块清单与依赖方向图（core 模块 10 → 11 个），新增 **§2.1.3** 模块说明（**只依赖 `:core:common`**、**不依赖 `:core:database`** —— 健康样本落库由 `:core:data` 编排，与 D-59 一致），§2.2 公开接口表补 `:core:wearable` 一行。② **D-81 新增** —— **Room 迁移必须可验证**：修既有 `MIGRATION_3_4` **漏建 `index_blind_walk_tripId`** 的 bug（`schemas/4.json` 声明了该索引 ⇒ Room 迁移校验不通过 ⇒ **v3 升级即崩溃**；CI 的 `room-migrations` job 本来就是红的），并在 CI **新增 `room-migration-test` job**（模拟器只跑 `:core:database:connectedDebugAndroidTest`；**push 到 main/develop 阻断、PR 只报告不阻断**），`core/database/build.gradle.kts` 补 `androidTest` 的 `assets.srcDir(schemas)`（`MigrationTestHelper` 从 assets 读 schema，不挂这行既有插桩测试从来就跑不起来）。③ **D-82 新增** —— 设备登记模型：**v1 只绑定一台设备**，登记落 `core:datastore`，`deviceName` **读取/导出时解析、不落进 `health_sample`** ⇒ **不改表结构**（v7 迁移保持「建表 + 两条索引」）。<br>**配套实现**：`health_sample` 表 + `HealthSampleDao`（含 `GROUP BY` 聚合投影）、Room **v6→v7** 迁移 + `schemas/7.json`、插桩 `MigrationTest` 6→7 四条、导出/导入 `HealthJson` 独立段（无数据时为 `null` 而非空数组）、`BackupBuilder` 计数与 README、`TripJsonRoundTripTest` 9→11 条 + `HealthJsonRoundTripTest` 9 条。 |
| v1.30 | 2026-11-16 | — | **健康数据落到「运动记录」上 + 记录详情新增「健康数据」区块（D-78 改写 / D-80 新增）**，PRD 同步待实现批次。<br>**背景（2026-11-16 所有者两条反馈）**：① 「设置中，隐私中，**保留与导出这项不可调整？应该可选**，是否能够允许将运动过程中的各项数据都**记录到运动记录**中」；② 「在记录中，选择一个运动记录，**这里面没有显示任何智能设备的各项信息**」。<br>**改动**：① **D-78 改写** —— 由「v1 不落库不导出」改为「**健康数据落到运动记录上**」：新增 `health_sample` 表（FK → trip CASCADE，**`TripEntity` 不加列** ⇒ 详情页汇总在查询时聚合）、Room **v6→v7** 迁移 + `schemas/7.json` + 插桩 `MigrationTest`、采样**降采样到每 10 秒一条**（`HealthSamplingPolicy`，纯逻辑）、导出 `HealthJson` **独立段** + `TripJson.health` 可空字段 + `BackupBuilder` 自动带上 + `TripJsonRoundTripTest` 同步（**GPX 不放**）；落库由**「保存到运动记录」开关**控制（默认开，与「采集健康数据」是**两个维度**：前者管连不连、后者管数据去哪）；**不做「导入厂商导出文件」**（同批裁定）⇒ 接入只有直连一条路。② **D-80 新增** —— 记录详情（P-11 概览 Tab）新增「健康数据」区块：形态**复用既有 `OverviewGrid`**（`TripDetailScreen.kt:715-766`）、曲线**复用既有 Vico**（`Charts.kt:49`）、**无样本整块不出现**、纯展示不可编辑、设备解绑不影响已记录数据。<br>**关键取舍**：v2.3 曾以「Room 迁移不可验证」为由拒绝落库；本次**正面解决该问题** —— 不是不落库，而是**在 CI 启用插桩 `MigrationTest`**，把 v6→v7 变成可验证的迁移（顺手补 D-67 的缺口）。<br>**本版只登记设计决策，未动代码**：PRD §7.1/§7.3/§7.5/§9.5/§13 与实现同批次完成。 |
| v1.29 | 2026-11-16 | — | **新增「可穿戴健康设备接入层」设计与 JRing 协议实测档案（D-75 ~ D-79）**，PRD **不变**（仍 v1.31 —— 本轮只出设计与实测档案，功能域 `F-WEAR-*` 待实现时新增）。<br>**背景**：2026-11-16 对 JRing `Smart_Ring_01_18`（MAC `02:0B:6A:C9:72:74`，固件 `0x94`）做完整协议逆向，**达成 L3** —— 自写 Python/bleak 客户端完成「连接 → 服务发现 → 订阅 → 发命令 → 收到响应」完整闭环，全程**不依赖厂商 SDK / 官方 App / 云账号 / 任何 MITM-hook**；实测确认 20 字节私有帧、60+ 命令码、回包字段布局、厂商 CRC-32、96 位能力位图，并实证**设备时钟偏差 ≈16.8 天**（不自行同步则历史数据时间戳整体偏而数值看着合理）。<br>⚠️ **实测机件的硬件异常**：那枚戒指「只有插着充电线时 BLE 才可用」，经所有者 2026-11-16 判定为**该枚设备的个体硬件故障**，**不构成协议结论、也不作为品类通例** ⇒ 本次接入**按正常可穿戴硬件**设计（连续连接 + 实时流 + 测量会话），验证时**换用正常硬件**复测。<br>**改动**：① **§9.3 新增 D-75 ~ D-79**（新增 `:core:wearable` 厂商无关接入层 / 能力驱动且设备自描述优先 / 强制时间同步且 `SYNCING_CLOCK` 独立成态 / v1 不落库不导出且文件导入并入 `F-IO` / 设备步数不进 v1 枚举）；② 新增两份配套文档：[docs/WEARABLE-HEALTH-DEVICE.md](./WEARABLE-HEALTH-DEVICE.md) v2.1（通用层设计 + 完整界面设计：记录页设备指标卡 / 健康设备列表 / 配对流程 / 设备详情 / 导入流程 / 隐私开关）与 [docs/BLE-RING-INTEGRATION.md](./BLE-RING-INTEGRATION.md) v1.3（JRing 驱动实测档案）。<br>**本版只登记设计决策，未动任何代码**：§2.1 模块图 / §2.2 接口表 / PRD 功能域与 §13 索引重算，留待实现时同批次完成（避免文档先于代码产生「已支持」的错觉）。 |
| v1.26 | 2026-11-15 | — | **设置项全部接线 + 8 处「有开关没功能」补齐（D-71）**，PRD 同步升至 **v1.30**（新增 `F-REC-77` / `F-PLAN-48`，§10 加回 `VIBRATE`，§13 重算 310 → **312**）。<br>**方法**：对 `AppSettings` 每个字段做「业务读者」扫描（排除 datastore / 备份映射 / 设置页本身），查出 6 项**零读者**（`alertVibrateEnabled` / `recordAutoPause` / `recordBackgroundEnabled` / `mapType` / `mapTrackWidth` / `mapShowMediaCluster`）与 3 项**既无读也无写**（`barometerHintShown` / `stepAlgorithmWarnAccepted` / `manualAltitudeCalibrationM`）；另有 `AltitudeFuser.calibrateTo()` 有算法有单测但**无 UI 入口**——都是「算得出、存得进、看不见」的同一类问题。<br>**实现**：见 D-71 八条 + 深色主题 265 处颜色改语义色。<br>**门禁**：`checkStringKeys` / `assembleDebug` / `testDebugUnitTest` / `lintDebug` 全绿；新增 `AutoPauseRulesTest`（6 例）、`MapStyleTest`（5 例）。
