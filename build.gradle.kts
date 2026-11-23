// GoHiking 根构建脚本：只集中声明插件版本，各模块按需 apply。
// 版本基线见 docs/DEV-DESIGN.md §1.3（M0 锁定：AGP 8.7.3 + Gradle 8.9 + JDK 17 + Kotlin 2.1.0）。
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    // 审查修复：STD-4-03 —— 静态检查基线（DEV §1.2 声明的「ktlint CI 强制」+ detekt 三组规则）
    //   ⇒ 以前**只在文档里声明**、仓库里没有任何接线 ⇒ 违规无人拦截。
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint) apply false
}

// ⚠ 版本目录访问器在 `subprojects {}` 里解析不到 ⇒ 先取到局部变量再用。
val detektVersion: String = libs.versions.detekt.get()
val ktlintVersion: String = libs.versions.ktlint.get()

subprojects {
    // ------------------------------------------------------------------ detekt
    // ⚠ `apply(plugin = ...)` 必须**先于** `configure<DetektExtension>`（扩展此刻才存在）。
    apply(plugin = "io.gitlab.arturbosch.detekt")
    configure<DetektExtension> {
        toolVersion = detektVersion
        // ⚠ 必须 `buildUponDefaultConfig = true` ⇒ 否则官方默认值被整份忽略
        //   ⇒ `config/detekt/detekt.yml` 里没写的规则就**全都不查**。
        buildUponDefaultConfig = true
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        parallel = true
    }
    // ⚠ 排除**生成代码**（KSP / AGP / Room 的产物）⇒ 否则会扫到一堆不存在的代码。
    tasks.withType<Detekt>().configureEach {
        exclude("**/build/**")
        exclude("**/generated/**")
    }

    // ------------------------------------------------------------------ lint
    // ⚠⚠ 审查修复：DEV §7.4 的注释写「app/build.gradle.kts（**各模块同理**）」，
    //   但实际只有 `app` 与 `core:wearable` 两个模块配了 `lint {}` ⇒ 其余 19 个模块
    //   走 AGP 默认（`warningsAsErrors=false`）⇒ **门禁强度取决于模块作者记不记得加**。
    // ⇒ 这里统一：所有 Android 模块 `abortOnError = true`（错误必须阻断），
    //   并把 PRD `F-I18N-41` 要求的三条 i18n 规则**显式设为 error**（任何模块都逃不掉）。
    // ⚠ **不统一开 `warningsAsErrors`**：本仓存量告警量未经逐模块评估，贸然开启会让
    //   19 个模块同时变红、只能靠 baseline 藏起来。目标是把它们清完之后再逐个开（棘轮）。
    plugins.withId("com.android.library") {
        extensions.configure<com.android.build.gradle.LibraryExtension>("android") {
            lint {
                abortOnError = true
                error += setOf("HardcodedText", "MissingTranslation", "ExtraTranslation")
                // 版本基线人工裁定（与 app 模块同口径，避免各模块重复写）
                disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi")
            }
        }
    }

    // ------------------------------------------------------------------ ktlint
    // ⚠ ktlint-gradle **不会**把 `ktlintCheck` 挂到 `check` 上 ⇒ CI 必须**显式**调用。
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    configure<KtlintExtension> {
        // ⚠ 必须**显式锁版本**（插件的默认 CLI 版本会随补丁版漂移）
        version.set(ktlintVersion)
        ignoreFailures.set(false)
        filter {
            exclude("**/build/**")
            exclude("**/generated/**")
        }
    }
}
