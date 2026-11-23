# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

去爬山 GoHiking —— Android 户外记录 App（地图 / 轨迹 / 照片聚合 / 盲步 / 可穿戴健康接入）。
Kotlin + Compose + Room + Hilt，多模块 Gradle。

---

## 1. 先决条件：JDK 17（本仓库最常见的失败原因）

系统默认 `java` 往往是 **JDK 25**（Android Studio 自带的 JBR），而本项目锁定 **Gradle 8.9**，两者组合会直接失败：

```
What went wrong:
25.0.2
```

这个报错**看不出是 JDK 的问题**，极易误判成构建坏了。跑任何 Gradle 命令前先确认：

```bash
java -version          # 必须是 17
export JAVA_HOME="C:\Users\hxzha\.jdks\jbr-17.0.14"   # 本机独立安装的 17
export PATH="$JAVA_HOME/bin:$PATH"
```

版本基线（`gradle/libs.versions.toml` 是唯一出处）：AGP 8.7.3 / Gradle 8.9 / Kotlin 2.1.0 / KSP 2.1.0-1.0.29 / Room 2.6.1 / Compose BOM 2024.12.01。

高德 Key 走 `local.properties` 注入（`AMAP_KEY_DEBUG` / `AMAP_KEY_RELEASE`），**不入库**；缺失时 `assembleRelease` 会在构建期失败（不是运行时白屏）。

---

## 2. 常用命令

```bash
# 构建
./gradlew assembleDebug

# 提交前完整门禁（本地与 CI 同口径）
./gradlew assembleDebug :app:lintDebug :core:resources:checkStringKeys \
  testDebugUnitTest detektMain detektTest ktlintCheck

# 单个测试类 / 单个用例
./gradlew :core:wearable:testDebugUnitTest --tests "*SleepNightMergerTest"
./gradlew :core:wearable:testDebugUnitTest --tests "*SleepNightMergerTest.分夜按时间连通分量*"

# Room 迁移闸门（不需要 Android，几秒）
python tools/db-verify/verify_room_migrations.py

# JVM 用例数基线门禁（覆盖率目标的代理，见脚本头注释）
python tools/check_test_baseline.py

# 16 KB 页对齐自检（release APK）
python tools/verify_16kb_alignment.py --apk app/build/outputs/apk/release/GoHiking-release-v<版本>.apk
```

`detektTest` 必须单独跑 —— detekt 插件默认**不扫测试源集**，而本仓库的 `config/detekt/detekt.yml` 明确要求测试树同样禁 `!!`（`UnsafeCallOnNullableType`）。只跑 `detektMain` 会让那句声明落空。

---

## 3. 架构：分层与「唯一出处」

### 3.1 模块依赖规则（DEV §2.1）

⚠ **这些规则目前靠人工评审把关** —— DEV §2.1 写着「CI 用 `import` 静态检查强制」，但**仓库里并没有那个检查脚本**
⇒ ⇒ **别假设构建会拦你**：违反依赖规则时**构建照样绿**，只能靠评审发现。

```
:app  →  :feature:*  →  :core:*（自下而上）
```

硬约束：

- `:core:*` **不得**依赖 `:feature:*`；
- `:feature:*` **之间不得互相依赖**（跨 feature 通信走 `:core:data` 的 Repository 或导航参数）；
- `:feature:*` **不得**直接依赖 `:core:wearable` 的**驱动实现类**（`driver.huawei.*` 等）—— 设备信息一律经 `:core:data` 的仓储接口取，**厂商中立**（App 侧只认能力，不认品牌）；
- **只有 `:core:data` 的 Impl 做跨模块编排**，接口放 `:core:data` 的 `repository/` 包，实现放 `impl/`；
- `:core:common` 只依赖 `:core:model`（纯 Kotlin）。

`:core:wearable` 内部分两半：**厂商中立**（`domain/` `arbitration/` `sleep/` `driver/deadline/` 等）与**厂商私有**（`driver/huawei/` `driver/jring/` `driver/luckring/`）。协议字节只允许出现在厂商私有包；通用层反向 import 厂商包会造出假依赖。

### 3.2 feature 模块怎么拿到 core 的实现

feature 模块**不参与 Dagger 图的构造**，只在组合期用 `@EntryPoint` 从 `SingletonComponent` 取已绑定的实现（见 `feature/health/.../HealthFeatureEntryPoint.kt`）。取不到时返回 `null` 并**降级成「无数据」**，不崩、也不伪造一个空仓库。

新增 feature 模块若要拿 core 实现，照这个模式加 `@EntryPoint`，不要在 feature 里建 Hilt 图。

### 3.3 一份口径：UI 不复述领域规则

领域规则写在**领域层**（`core:wearable/domain`），UI 只消费。典型反例（已修）：记录页曾按「本机有没有气压计」自己推海拔来源 ⇒ **来源会说谎**；现在由 `AltitudeFuser.source` 如实发布。同类红线：

- **坐标系**：照片 EXIF / GPX / Fused 定位是 WGS-84，**显示与判距前必须转 GCJ-02**（PRD F-MEDIA-43 红线）；
- **不编数据**：传感器/网络不可用显示「—」并降级，**绝不**用哨兵值（0、「浅睡」）冒充；
- **缺失即缺失**：`null` 要原样传下去，界面据此走降级形态。

### 3.4 Room 迁移纪律（DEV §3.1）

改表形状 ⇒ **同时**做四件事，缺一不可：

1. `GhDatabase.version` **+1**（当前 v12）；
2. `core/database/.../Migrations.kt` 加一段 `Migration(from, to)`（**不改已发布版本**）；
3. **提交** Room 导出的 `core/database/schemas/.../N.json`（KSP 生成，改完实体跑 `:core:database:kspDebugKotlin` 重新导出）；
4. 配迁移测试（`src/androidTest` 的 `MigrationTestHelper`；需模拟器 ⇒ 本机跑不了 ⇒ 另配 Robolectric 版，见 `core/database/src/test/.../HealthSampleDedupMigrationTest.kt`）。

索引名必须与 Room 导出的 JSON 逐字一致（Room 规则 `index_<表名>_<列名>`，复合索引按声明顺序用 `_` 连），差一个字符 ⇒ 运行期抛 "Migration didn't properly handle" ⇒ **用户升级即崩溃**。

`python tools/db-verify/verify_room_migrations.py` 用 Python + sqlite3 复现同一条校验（不需要 Android），**改完迁移必跑**。

### 3.5 i18n

- 字符串**只放** `core/resources` 的 `values/`（英）+ `values-zh-rCN/`（中）；`:core:resources:checkStringKeys` 强制两目录键集合对齐；
- **枚举值不翻译**（wire 串直接上屏）；
- 命名 `<域>_<对象>_<用途>`；带位置占位符、**禁止拼接**。

### 3.6 数据源与仲裁

`:core:wearable/arbitration` 是数值仲裁层：来源身份用 `DataSourceId`（wire 串 `KIND|vendorId|deviceId|channel`）、`MetricClass`（指标全集）、`MetricFamily`（数据族）、策略（`FALLBACK` / `MEDIAN` / `MAX` / `MIN`…）、滞回与冻结等。睡眠**不进数值仲裁**，走自己的区间仲裁 `domain/mergeSleepNights`（按**阶段优先级**逐片择优）。

---

## 4. 文档即事实源

| 文档 | 角色 |
|---|---|
| `docs/PRD.md` | **需求基线**，需求编号 `F-<域>-<nn>`，唯一需求来源 |
| `docs/DEV-DESIGN.md` | **实现规格基线**：模块/接口/算法参数/构建基线 + §9.3「设计补充登记」 |
| `docs/archive/README.md` | **文档生命周期台账**（活文档 vs 已归档 + 归档规矩） |

规矩（CONTRIBUTING §2 是硬要求）：

- **文档先行**：需求变更**先**改 `docs/PRD.md`（升版本 + 补修订记录），实现细节进 `docs/DEV-DESIGN.md`；PRD **不承载实现细节**，一律用需求编号引用；
- **需求编号不复用**：废弃编号保留占位；新增前先扫全表最大号再自增（撞过一次）；
- **实现层新增项登记**：PRD 没写但实现必须做的决定 ⇒ 登记 `DEV-DESIGN §9.3` 的 **D-nn** 条目；
- **PRD 与 DEV 冲突以 PRD 为准**；
- **文档生命周期**：`docs/` 根**只放活文档**；使命完成的文档用 **`git mv`** 移到 `docs/archive/`（**never `rm`**），在 `docs/archive/README.md` 补台账行，并**手工清扫裸文件名**（前缀匹配抓不到）；移完重跑死链检查，零命中才算完。

PRD / DEV 升版本时，**头部版本号、修订记录、§13 需求索引总数**要三处同步（历史上漏过：索引写 380、汇总实际 382）。

---

## 5. 版本与提交

- 版本号**唯一来源** `gradle.properties` 的 `gohiking.versionName` / `gohiking.versionCode`；**PR 里不要改**（维护者按里程碑批次统一升）；变更在 `CHANGELOG.md` 的 `[Unreleased]` 记录；
- 提交信息：`type(scope): 描述` + 正文说明动机与关键决策 + **需求编号**（如 `feat(settings): 仲裁页睡眠条目可编辑（F-WEAR-39 ⑤、D-151）`）；`type` 取 `feat` / `fix` / `refactor` / `docs` / `test` / `chore`；
- `docs/` 与 `CHANGELOG.md` 的改动**与对应代码同提交**（CONTRIBUTING 要求文档先行）。

---

## 6. 踩过的坑（读多个文件才能看出来的）

- **JDK 25 伪装成构建坏了**（见 §1）；
- **16 KB 页对齐**：高德三合一 SDK 自带的 `libamap3dmap.so` 仍是 4 KB 对齐 ⇒ Android 15+ / Play 商店会拒 ⇒ **App 侧无法修**（只能 `tools/verify_16kb_alignment.py` 把它可见化，CI 用 `--allow-list` 只报告不阻断）；
- **插件版本与 Kotlin 强绑定**：`ksp` 必须是 `<kotlin>-<ksp>` 形式（2.1.0 → 2.1.0-1.0.29）、`kotlin-compose` 插件必须与 `kotlin` **完全一致**（2.1.0）⇒ 改 Kotlin 版本时**这两个要一起改**；
- **detekt 的 `style` 组已关** ⇒ 行宽由 **ktlint** 独家管（`max_line_length=120`）；`!!` 由 detekt 管（带类型解析的 `detektMain` / `detektTest`）；
- **feature 要读 `core:datastore` 的设置**（如睡眠阶段优先级）⇒ 走 `@EntryPoint` 取 `SettingsRepository`（`feature/health` 的 `HealthFeatureEntryPoint` 是样板），**不要**在 feature 里 new repository 或建 Hilt 图；
- **仪器化测试本机跑不了**（无 `ANDROID_HOME`、无 AVD）⇒ 迁移类断言要么用 Robolectric 版，要么靠 CI 的 `room-migration-test` job（它会装模拟器）。

---

## 7. 审查 / 整改链

仓库里成体系的审查文档链（`docs/archive/GoHiking-代码审查报告-*.md`、`docs/archive/代码审查整改台账-*.md`、`docs/archive/代码审查整改核验报告-*.md`；台账见 `docs/archive/README.md`）：**发现 → 处置 → 独立核验 → 归档**四段式，每段自带编号（`STD-<分区>-<nn>` / `SPC-<分区>-<nn>`）。新增一轮整改时沿用这套编号与台账结构，并在 `docs/archive/README.md` 补台账行。
