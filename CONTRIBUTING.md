# 贡献指南（CONTRIBUTING）

感谢关注「去爬山 GoHiking」！提交代码前请先读完这份指南——项目有一套**刻意收紧的工程约束**，遵守它们能让每个 PR 的评审成本低得多。

## 1. 开发环境

| 项 | 要求 |
| --- | --- |
| JDK | **17**（运行 Gradle 的 JDK 有版本上限，由 Gradle 8.9 决定；不要用 Android Studio 默认的 JBR 25） |
| Android SDK | 35 |
| 高德 Key | `local.properties` 注入 `AMAP_KEY_DEBUG`（见 README「快速开始」），**不得提交仓库** |

### 1.1 JDK 17 在哪（Windows，踩坑记录）

⚠ **`Android Studio\jbr` 会随 Android Studio 升级而变新** —— 2026-11 时它已是 **JDK 25**，
用它跑 Gradle 会直接失败，报错长这样（**看不出是 JDK 的问题**，很容易误判成构建坏了）：

```
* What went wrong:
25.0.2
* Try:
> Run with --stacktrace option to get more details.
```

⇒ **用独立的 JDK 17**，本机路径：

```
C:\Users\hxzha\.jdks\jbr-17.0.14
```

PowerShell 里跑构建前先设：

```powershell
$env:JAVA_HOME="C:\Users\hxzha\.jdks\jbr-17.0.14"
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
```

（也可写进系统环境变量 `JAVA_HOME`。）换机器时用 `java -version` **确认是 17** 再开工 ——
Android Studio 自己用的 jbr 永远不要拿去跑 Gradle。

⚠ **PowerShell 里跑 `gradlew` 必须加调用运算符 `&`**：

```powershell
& "./gradlew.bat" :core:wearable:testDebugUnitTest --console=plain
```

不加 `&` 的话 `:core:xxx` 会被 PowerShell 当成**标签**解析，报
`ParserError: 表达式或语句中包含意外的标记`。

## 2. 硬性规则（改错会被打回）

1. **文档先行**：需求变更必须先改 `docs/PRD.md`（升版本号 + 补修订记录），实现细节进 `docs/DEV-DESIGN.md`；两者冲突以 PRD 为准。PRD 不承载实现细节，一律用需求编号（`F-XXX-nn`）引用。
2. **需求编号不复用**：废弃编号保留占位；新增编号前**先扫全表最大号再自增**（历史上撞号过一次）。
3. **实现层新增项登记**：凡 PRD 没写但实现必须做的决定，登记到 `docs/DEV-DESIGN.md` §9.3（D-nn 编号）。
4. **版本基线锁定**：AGP 8.7.3 / Gradle 8.9 / JDK 17 / Kotlin 2.1.0（DEV §7.1.1）。升级依赖前先确认 Kotlin metadata 兼容性（vico 3.x 因需 Kotlin 2.4 被拒之门外，见 §9.2.1 T-10 修订）。
5. **坐标系统一 GCJ-02**：照片 EXIF / GPX / Fused 定位是 WGS-84，显示与判距前必须转换；**禁止跨坐标系混算**（PRD F-MEDIA-43 红线）。
6. **数据不编造**：传感器/网络不可用显示「—」并降级，绝不伪造数值。
7. **i18n 一等公民**：字符串集中在 `core/resources`，`values/` 英文兜底、`values-zh-rCN/` 中文；枚举值不翻译。`checkStringKeys` 门禁强制两目录键集合对齐。
8. **高德 SDK 隐私红线**：`updatePrivacyShow/updatePrivacyAgree` 必须在用户同意后才调用，且先于任何 MapView 创建。
9. **文档生命周期**：`docs/` 根**只放活文档**（当前 6 个：`PRD.md` / `DEV-DESIGN.md` / `PROTOTYPE-ALIGNMENT.md` / `FEASIBILITY-TERRAIN.md` / `WEARABLE-HEALTH-DEVICE.md` / `BLE-RING-INTEGRATION.md`；⚠ 另有 `docs/北京爬山攻略.md` 与 `docs/image-*.png` 属**本机内容资料**，已由 `.gitignore` 刻意排除、**不入库**，不参与归档判定）。**完成使命的文档（功能已发布、审查已闭环、报告已过时）移入 `docs/archive/`**，并在 `docs/archive/README.md` 补台账行（文档 / 判定依据 / 被谁引用）。归档用 **`git mv`**，**never `rm`**，内容一字未删；移动时**必须同步改写全部入站引用**（`docs/<name>` → `docs/archive/<name>`，含源码 KDoc、CHANGELOG、基线文档、跨文档链接），并**手工清扫裸文件名**（前缀匹配抓不到）；改完重跑死链检查，**零命中**才算完。判定标准以 `CHANGELOG.md` / 基线文档 / 所有者结论为准 —— **不要信文档自己的状态标记**（它会过期）。归档 ≠ 已解决：归档时仍未关闭的遗留必须逐条写进台账。

## 3. 提交前门禁（全绿才算完成）

```bash
JAVA_HOME=<jdk17> ./gradlew assembleDebug :app:lintDebug :core:resources:checkStringKeys \
  testDebugUnitTest detektMain detektTest ktlintCheck
```

> ⚠⚠ **订正（2026-11-23）**：本清单此前与 CI 的**阻塞 job 不一致** ——
> 按它跑会漏掉 `detektMain` / `detektTest` / `ktlintCheck` 三个门禁，
> 也漏掉 `:core:wearable`（最易回归的模块）的单测。现已与 `build.yml` 对齐：
>
> | 门禁 | 说明 |
> |---|---|
> | `testDebugUnitTest` | **全模块**单测（不再只列 5 个模块） |
> | `detektMain` / `detektTest` | `main` 与**测试源集**都要扫（detekt 默认不扫测试树） |
> | `ktlintCheck` | 行宽 120 等风格（detekt 的 `style` 组已关，行宽只由 ktlint 管） |
> | `python tools/check_test_baseline.py` | ⚠ **CI test job 的阻塞项**（JVM 用例数下限，**2026-11-24 第三轮审阅补入**）—— 不跑它则「本地全绿 ≠ CI 全绿」，删用例的提交会在 CI 才变红 |
> | `verifyReleaseAssets` | **仅在出 release 包时需要**：`assembleRelease` / `bundleRelease` 会自动带上，同时校验 APK 与 AAB |
>
> 出包（发版）时另需：
>
> ```bash
> ./gradlew assembleRelease   # 自动 finalizedBy :app:verifyReleaseAssets（assets 少一条即失败）
> ./gradlew bundleRelease     # 同样校验 AAB 内 assets
> ```

- 算法层（抽稀/统计/聚类/坐标转换/IO 编解码）**必须带单元测试**；
- UI 层改动请附截图或简述真机验证结论；
- **改了 Room 实体或 `Migrations.kt` 必须跑迁移校验**（不需要 Android，几秒完成）：

  ```bash
  python tools/db-verify/verify_room_migrations.py
  ```

  它会按 `N-1.json` 建库、执行 `Migrations.kt` 里的 SQL，再与 `N.json` 逐项比对
  （表名/列/类型/NOT NULL/主键/索引名与列顺序）。Room 运行时做的就是这件事，
  不一致会抛 `Migration didn't properly handle`，用户升级即崩溃 —— 最常见的翻车是
  **索引名对不上**（Room 规则：`index_<表名>_<列名>`，复合索引按声明顺序用 `_` 连接）。
  新增的 schema JSON（如 `3.json`）是构建产物，**记得一并提交**。

## 4. 提交规范

- commit message：`type(scope): 描述`，正文说明动机与关键决策，附需求编号（如 `feat(media): 照片网格聚类（F-MEDIA-10~13，DEV §4.6）`）；
- type 取 `feat` / `fix` / `refactor` / `docs` / `test` / `chore`；
- 版本号**不要**在 PR 里改（维护者按里程碑批次统一升 `gradle.properties` 并整理 CHANGELOG）。

## 5. 分支与发布

- 主分支 `main`；功能分支 `feat/<主题>`；
- 打 `v*` tag 推送即触发 CI 构建 release APK 并创建 GitHub Release（说明自动取自 CHANGELOG 对应小节）。

## 6. 协议

提交即表示同意以 [Apache-2.0](LICENSE) 协议授权你的贡献。
