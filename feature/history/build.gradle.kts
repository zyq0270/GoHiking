plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp) // Hilt 的 @EntryPoint 注解处理
    alias(libs.plugins.hilt) // 健康数据：@EntryPoint 取 HealthRepository（feature 只依赖接口）
}

android {
    namespace = "com.gohiking.feature.history"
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
    implementation(project(":core:data")) // TripRepository（P-10 最小切片）
    // TripEntity / TripSummaryRow / BlindWalkDao / PlannedRouteDao / TrackPointDao
    implementation(project(":core:database"))
    implementation(project(":core:datastore")) // SettingsRepository / AppSettings.ioExtraFormats（GPX 开关）
    implementation(project(":core:common")) // Formatters / PolylineSimplifier / PolylineJson
    implementation(project(":core:map")) // AmapMapType（PRD 2080 深色主题底图切夜间样式）
    implementation(project(":core:wearable")) // 健康数据领域类型（HealthSummary / HealthPoint）
    // 计步来源的 wire 常量（`StepWire`：SENSOR_COUNTER / MANUAL …）—— **权威出处**
    // ⇒ UI 层不再抄一份字面量（审查修复：STD-7-10）。
    implementation(project(":core:location"))

    implementation(libs.amap.combined) // 详情页地图（F-HIS-21）；高德统一三合一（D-17）
    implementation(libs.vico.compose.m3) // 详情页图表（F-HIS-23/24，M4-A；DEV §1.3 锁定 2.1.4）
    implementation(libs.coil.compose) // 照片缩略图条（F-HIS-28 / F-MEDIA-40）
    implementation(libs.coil.video) // 视频首帧（F-MEDIA-22）

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended) // P-10 空态/缩略图图标
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.timber) // 日志（不把技术堆栈弹给用户，M-10）
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit4) // HistoryLogic 纯逻辑 JVM 单测（契约 v0.7 §四.5）
}