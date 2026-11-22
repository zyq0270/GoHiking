plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp) // Hilt 的 @EntryPoint 注解处理
    alias(libs.plugins.hilt) // 健康页：@EntryPoint 取 HealthRepository（feature 只依赖契约，不碰实现）
}

android {
    namespace = "com.gohiking.feature.health"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:designsystem")) // WearMetricRow / WearMetricFoldRow / WearStatusLine / 指标映射表
    implementation(project(":core:resources")) // 指标名 / 单位 / 分组标题 / 「无数据」文案（全仓唯一出处）
    implementation(project(":core:data")) // HealthRepository（契约）/ HealthSnapshot / HealthConnection
    implementation(project(":core:datastore")) // SettingsRepository（⚠ 睡眠阶段优先级；审查整改 D-151）
    implementation(project(":core:wearable")) // MetricClass（指标全集）/ HealthCapability / DeviceConnectionState

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    // 审查修复：STD-5-02 诊断日志走 Timber（⚠ DEV §1.1「日志｜Timber，Tag 用类名」）
    implementation(libs.timber)

    // 健康页的**指标历史曲线**（与记录详情「健康数据」区块的心率曲线同款 ⇒ 同一视觉语言，F-WEAR-09）
    implementation(libs.vico.compose.m3) // DEV §1.3 锁定 2.1.4（与 feature:history 同版本）

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit4) // 指标组装纯函数 JVM 单测
}
