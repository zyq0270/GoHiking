// 审查修复 STD-4-03（静态检查基线接线前清理）：本模块已按 DEV §1.2 代码规范基线清理
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.gohiking.core.map"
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
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    // 盲步 F-BLIND-02 的目标生成器要用 core/location/geo/GeoMath 的
    // destinationPoint / bearingDeg（PRE-7）。DEV §2.1 的目标依赖图本就是
    // location → elevation → map（map 依赖 location），此项让代码向目标图靠拢。
    // api（不是 implementation）：ProviderLocationSource 的公开签名里出现了
    // LocationProvider / LocationFix，consumer（feature:blindwalk 等）编译期必须看得到。
    api(project(":core:location"))
    // 高德官方三合一：地图 + 定位 + 搜索（D-17）。单独引 3dmap/search 会重复类冲突。
    api(libs.amap.combined)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.timber) // DEV §1.1：日志统一走 Timber（Tag 由 GhTimberTree 归一为外层类名）

    // 盲步解算器（BlindTargetResolver）是纯几何，可完整单测（盲步设计文档 §8.1）
    testImplementation(libs.junit4)
}
