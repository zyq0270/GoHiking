plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp) // Hilt 的 @EntryPoint 注解处理
    alias(libs.plugins.hilt) // 健康设备：@EntryPoint 取 HealthRepository / SettingsRepository（feature 只依赖接口）
}

android {
    namespace = "com.gohiking.feature.recording"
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
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:resources"))
    implementation(project(":core:data")) // RecordingSession / TripRepository（M1 切片：UI 直读会话状态）
    implementation(project(":core:common")) // Formatters（记录页统计展示）
    implementation(project(":core:database")) // TrackPointEntity / TripEntity（地图轨迹与保存弹窗）
    implementation(project(":core:map")) // PolylineArrowTexture（F-PLAN-37 方向箭头纹理）
    implementation(project(":core:location")) // DeviceStatus / LocationProvider.lastFixAtMs（F-REC-76 设备诊断）
    implementation(project(":core:wearable")) // 健康设备领域枚举（DeviceConnectionState / HealthCapability）
    implementation(project(":core:datastore")) // AppSettings.wearCollectEnabled（设备指标卡的显示条件）

    implementation(libs.amap.combined) // 记录页实时轨迹地图（F-REC-03）；高德统一三合一（D-17）

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended) // P-08 控制条图标 + 健康设备图标
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit4) // RecordingDiagnostics 纯逻辑 JVM 单测
}