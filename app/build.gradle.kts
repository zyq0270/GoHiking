import java.util.Properties
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 高德 Key 注入：local.properties（gitignored），仓库只保留 local.properties.example（DEV §1.4）。
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// release 签名属性（gitignored）：本地 = keystore/gohiking.jks；
// CI 由 workflow 生成（Secrets base64 或临时 keystore，见 .github/workflows/build.yml）。
// 无该文件时 release 退回未签名构建（仅 assemble 不崩，不能分发）。
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.gohiking.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gohiking.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("gohiking.versionCode") as String?)?.toInt() ?: 1
        // 应用版本单一事实源 = gradle.properties 的 gohiking.versionName（升级流程见 CHANGELOG.md）
        versionName = (project.findProperty("gohiking.versionName") as String?) ?: "0.3.0"
        // AGP 8.7.3 < 8.8 → 用 resourceConfigurations；AGP ≥ 8.8 换 androidResources.localeFilters（DEV §7.1 T-19）
        resourceConfigurations += listOf("en", "zh-rCN")
        vectorDrawables.useSupportLibrary = true
        manifestPlaceholders["AMAP_KEY"] = localProps.getProperty("AMAP_KEY_DEBUG").orEmpty()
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

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                // storeFile 相对 app/ 目录解析（本地值 ../keystore/gohiking.jks → 根 keystore/）
                storeFile = project.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // 不加 applicationIdSuffix：debug/release 共用 com.gohiking.app，高德单 Key 双 SHA1 生效（用户 2026-09-20 决策）
            isMinifyEnabled = false
            manifestPlaceholders["AMAP_KEY"] = localProps.getProperty("AMAP_KEY_DEBUG").orEmpty()
        }
        release {
            isMinifyEnabled = true
            // N-57：release 关闭资源裁剪（isShrinkResources = false）。
            //
            // 背景（2026-11-11 真机事故）：某次 release 产物里高德 SDK 的 assets 一条都没有
            // （只剩本 App 自己的 dexopt/baseline.prof 两条），其余部分（res/ 383 条、
            // classes.dex 5.5 MiB、lib/ 10 条、manifest、AMap key）与正常包**逐条目一致**
            // → 差异 100% 集中在 assets → **所有页面的地图都白屏**。
            //
            // ⚠ 关于「为什么关裁剪」的诚实结论（2026-11-11 复核订正）：
            //   资源裁剪（`optimize<Variant>Resources`）在结构上**只处理 `res/`**
            //   （产物目录 `optimized_processed_res`），assets 由 `mergeReleaseAssets` →
            //   `packageRelease` **独立进包** —— 即裁剪在原理上就**不可能**删掉 assets 条目；
            //   而且 `isShrinkResources = true` **自 M0 脚手架（3cc5852）起就一直开着**，
            //   v0.6.0 / v0.6.1 的 release 包地图都正常。所以「开着裁剪就丢高德 assets」
            //   这条因果链**已被证据排除**。真正的失效环节在 **assets 合并/打包链路**
            //   （坏包里高德那 170 条是「根本没进合并产物」，不是「被裁成一半」），
            //   且属**间歇性**失败 —— 干净重建与增量重建都能产出完整 172 条，未能完整复现。
            //
            // 仍然关掉裁剪的理由（保守取舍，**不是**已证实的根因）：
            //   ① 排除一个变量，少一条可能相关的链路；② 省一次裁剪的构建时间；
            //   ③ 代价仅约 2.9 MB —— 体积本非瓶颈（84.7% 是高德 `.so`，自有代码仅 1.4%）。
            //   **一旦根因收敛、确认与裁剪无关，可随时改回 true**（复评条件见 DEV-DESIGN §7.7.1）。
            //
            // **真正兜底的不是这个开关，而是出包门禁 `verifyReleaseAssets`**（见本文件末尾）：
            // 每次 release 出包后校验高德 assets 齐全，缺一条即**构建失败**
            // ——「地图白屏包」不可能再流出去（DEV §9.3 D-48）。
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // N-14：local.properties 被 .gitignore 排除，CI checkout 后不存在 → Properties 为空
            // → .orEmpty() → 空字符串写进 manifest → 产出的 release APK 地图全白屏，
            // 而本地构建完全正常，因此这个缺陷只会在真实发布路径上暴露。这里改为构建期失败。
            // 仅编译验证（不发版）时用 -PamapKeyOptional=true 放行。
            val releaseKey = localProps.getProperty("AMAP_KEY_RELEASE").orEmpty()
            if (releaseKey.isBlank() &&
                (project.findProperty("amapKeyOptional") as String?).toBoolean().not()
            ) {
                throw GradleException(
                    "AMAP_KEY_RELEASE 缺失：release 包地图会白屏。" +
                        "请在 local.properties 配置，CI 需设置 AMAP_KEY_RELEASE secret；" +
                        "仅做编译验证时加 -PamapKeyOptional=true。",
                )
            }
            manifestPlaceholders["AMAP_KEY"] = releaseKey
            if (keystoreProps.getProperty("storeFile") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    testOptions { unitTests.isReturnDefaultValues = true }

    // F-I18N-11 语言切换用 attachBaseContext 动态换 locale（非 Play Core 下载）：
    // AAB 须关闭按语言拆分，否则 lint AppBundleLocaleChanges 报错（APK 分发同样受益——双语言随包）
    bundle {
        language {
            enableSplit = false
        }
    }

    lint {
        // PRD 9.7 / F-I18N-40/41 门禁：硬编码文案与缺失翻译在 CI 变红。
        warningsAsErrors = true
        abortOnError = true
        // 版本基线由 DEV §7.1.1 锁定（AGP 8.7.3 + Kotlin 2.1.0 + Room 2.6.1，全部核实过），升级由人工裁定而非 lint 驱动
        disable += "GradleDependency"
        // 同上：CI 的 lint 数据库知道更新的 AGP（9.4.1）而本地不知道，报 AndroidGradlePluginVersion；
        // AGP 版本由 DEV §7.1.1 锁定，升级人工裁定
        disable += "AndroidGradlePluginVersion"
        // PRD 9.4：记录页锁定竖屏是有意为之
        disable += "LockedOrientationActivity"
        disable += "DiscouragedApi"
        // targetSdk 35 是 DEV §7.1.1 / PRD 9.4 锁定的基线；lint 数据库随环境认定「最新 API」不同
        // 会在 CI（较新判定）报 OldTargetApi 而本地不报——与 GradleDependency 同理，升级由人工裁定
        disable += "OldTargetApi"
    }

    // APK 命名：GoHiking-debug-v1-0-0.apk（参考 NASMusicTV-release-v2-36-0.apk 格式）
    applicationVariants.all {
        val variantName = name
        outputs.all {
            (this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl)?.outputFileName =
                "GoHiking-$variantName-v${versionName.replace(".", "-")}.apk"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// N-58：release 出包后的 assets 完整性门禁（DEV §7.7.1 / §9.3 D-48）。
//
// 背景：2026-11-11 真机事故 —— 某个 release APK 里高德 SDK 的 assets 全部缺失
// （只剩本 App 自己的 dexopt/baseline.prof 两条），而 res/、classes.dex、lib/、
// manifest、AMap key 与正常包**逐条目一致** → **所有页面的地图白屏**。
// 失效环节在 assets 合并/打包链路且**间歇性**发生，尚未完整复现 ——
// 与其赌某个开关，不如在出包环节设卡：assets 少一条就**构建失败**，坏包出不去。
//
// 校验内容：
//   ① assets 条目总数 ≥ 170（高德 SDK 170 条 + 本 App 自产 2 条 = 正常包共 172 条）；
//   ② 高德特有的**锚点条目**必须在场（每个锚点对应一类不可替代的资源）。
//
// 用法：
//   ./gradlew :app:verifyReleaseAssets                     → 校验 release APK 与 AAB
//   ./gradlew :app:verifyReleaseAssets -PverifyApk=<路径>  → 校验指定 APK / AAB
//   （`assembleRelease` 与 `bundleRelease` 通过 finalizedBy 自动带上它，CI 无需额外配置）
val verifyReleaseAssets by tasks.registering {
    group = "verification"
    description =
        "Verifies release APK/AAB artifacts still carry AMap SDK assets (a missing set means blank maps on every page)."

    val releaseApkDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
    val releaseBundleDir = layout.buildDirectory.dir("outputs/bundle/release").get().asFile
    val explicitArtifact = (project.findProperty("verifyApk") as String?)?.takeIf { it.isNotBlank() }
    // 必须精确命中的文件（每条对应一类不可替代的资源）
    val exactAnchors = listOf(
        "assets/ae/res.zip",                    // 离线底图资源包
        "assets/amap_sdk_shaders/texture.glsl", // 3D 地形 / 道路纹理着色器
        "assets/arrow/arrow_line_inner.png",    // 导航箭头
        "assets/map_assets/bktile.data",        // 底图瓦片索引
        "assets/map_assets/3d_sky_day.data",    // 3D 天空盒
    )
    // 必须至少有 1 条命中的目录前缀
    val prefixAnchors = listOf(
        "assets/map_assets/VM3DRes/",      // 3D 瓦片资源（21 条）
        "assets/map_custom/particle/",     // 3D 粒子（6 条）
        "assets/icons_assets/",            // 图标资源
    )
    val minAssetCount = 170
    // ⚠ 审查修复：**没找到 release 产物时必须失败**，不能「跳过」。
    //   `finalizedBy` 在 `assembleRelease` **失败**时也会执行 ⇒ 此时产物目录可能是空的或半成品，
    //   原实现打印一行 lifecycle 就返回 ⇒ 恰好在最需要它说话的场合沉默（与 N-57 的初衷相反）。
    //   确需放行（如只跑 lint）时显式加 `-PallowMissingReleaseApk=true`。
    val allowMissingArtifact =
        (project.findProperty("allowMissingReleaseApk") as String?).toBoolean()

    doLast {
        val candidates: List<File> = if (explicitArtifact != null) {
            listOf(File(explicitArtifact))
        } else {
            val apks = releaseApkDir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".apk") }
            val bundles = releaseBundleDir.listFiles().orEmpty()
                .filter { it.isFile && it.name.endsWith(".aab") }
            (apks + bundles).sortedBy { it.name }
        }
        if (candidates.isEmpty()) {
            if (allowMissingArtifact) {
                logger.lifecycle(
                    "verifyReleaseAssets: 没有找到 release APK/AAB，但已显式 -PallowMissingReleaseApk=true ⇒ 跳过",
                )
                return@doLast
            }
            throw GradleException(
                "verifyReleaseAssets: 没有找到 release APK/AAB（${releaseApkDir} / ${releaseBundleDir}）。\n" +
                    "若这是 assembleRelease 或 bundleRelease 失败后触发的（finalizedBy），说明**出包本身失败了**——" +
                    "此时静默跳过等于让「地图白屏包」漏检。\n" +
                    "确需跳过请显式加 -PallowMissingReleaseApk=true。",
            )
        }
        val problems = mutableListOf<String>()
        candidates.forEach { artifact ->
            ZipFile(artifact).use { zip ->
                val assets = zip.entries().toList().map { it.name }.filter { it.startsWith("assets/") }
                val missingFiles = exactAnchors.filter { it !in assets }
                val missingDirs = prefixAnchors.filter { p -> assets.none { it.startsWith(p) } }
                val tooFew = assets.size < minAssetCount
                if (missingFiles.isEmpty() && missingDirs.isEmpty() && !tooFew) {
                    logger.lifecycle(
                        "verifyReleaseAssets OK: ${artifact.name} —— assets ${assets.size} 条（≥ $minAssetCount），高德锚点齐全",
                    )
                } else {
                    problems += buildString {
                        append(artifact.name).append(" —— ")
                        if (missingFiles.isNotEmpty()) {
                            append("缺少必需条目 ").append(missingFiles.joinToString(", "))
                        }
                        if (missingDirs.isNotEmpty()) {
                            if (missingFiles.isNotEmpty()) append("；")
                            append("缺少必需目录下的条目 ").append(missingDirs.joinToString(", "))
                        }
                        if (tooFew) {
                            if (missingFiles.isNotEmpty() || missingDirs.isNotEmpty()) append("；")
                            append("assets 仅 ")
                                .append(assets.size)
                                .append(" 条（应 ≥ ")
                                .append(minAssetCount)
                                .append(" 条）")
                        }
                        append(" → 装到手机上所有页面的地图会白屏，禁止出包")
                    }
                }
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "release APK/AAB 缺少高德 SDK 的 assets（地图白屏包）：\n" +
                    problems.joinToString("\n") +
                    "\n排查：DEV-DESIGN §7.7.1。解法：clean 后**单进程**重建（不要并发跑 gradle），" +
                    "并确认 com.amap.api:3dmap-location-search 的 jar 依赖已解析。" +
                    "\n（若确认是高德 SDK 升级导致 assets 条目数变化，请人工复核后更新 minAssetCount。）",
            )
        }
    }
}

// AGP 的 assemble<Variant> 任务在 afterEvaluate 阶段才注册 → 必须惰性挂载，
// 直接 tasks.named("assembleRelease") 会在脚本求值期报「task not found」。
// ⚠ 审查修复：`bundleRelease`（AAB）此前**不受这个门禁保护** —— 但 AAB 同样是分发产物
//   （Play 上传的就是它），地图白屏一样会流出去。两个都挂。
tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    finalizedBy(verifyReleaseAssets)
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":core:datastore")) // readLanguageBlocking（F-I18N-11 语言重启生效）
    implementation(project(":core:map"))
    implementation(project(":core:location")) // LocationProvider 注入（F-PLAN-07 计划页当前位置）
    implementation(project(":core:model")) // PolylineJson.decode 返回 LatLngValue（开始记录弹窗最近计划）
    implementation(project(":core:database")) // PlannedRouteDao 注入（F-PLAN-14 计划线路落库）
    implementation(project(":core:elevation")) // ElevationRepository 注入（F-PLAN-11/46 高程评估）
    implementation(project(":core:resources"))

    implementation(project(":feature:home"))
    implementation(project(":feature:blindwalk"))
    implementation(project(":feature:health"))
    implementation(project(":feature:history"))
    implementation(project(":feature:io"))
    implementation(project(":feature:media"))
    implementation(project(":feature:plan"))
    implementation(project(":feature:profile"))
    implementation(project(":feature:recording"))
    implementation(project(":feature:settings"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended) // P-01/P-02 原型图标（Landscape/Route/Layers/MyLocation）
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // viewModel() 原来经 navigation-compose 传递依赖引入；移除 navigation 后须显式声明。
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    // 本轮起用显式 AppNavState 子页返回栈，未启用 Navigation Compose（全量重写风险高），
    // 故移除未使用的 Navigation Compose 依赖。

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.timber)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)

    // v0.7.0：UI 冒烟基线（app/src/androidTest/SmokeUiTest.kt）。
    // CI 的 instrumentation job 默认关闭，但这些依赖保证 assembleDebugAndroidTest 能编译。
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
