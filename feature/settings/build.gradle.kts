plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp) // Hilt 的 @EntryPoint 注解处理
    alias(libs.plugins.hilt) // 健康设备：@EntryPoint 取 HealthRepository / SettingsRepository（feature 只依赖接口）
}

android {
    namespace = "com.gohiking.feature.settings"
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
    implementation(project(":core:datastore")) // SettingsRepository（F-SET-01）
    implementation(project(":core:common")) // ApplicationScope
    implementation(project(":core:data")) // HealthRepository（健康设备接入层）
    implementation(project(":core:wearable")) // 健康设备领域枚举（DeviceConnectionState / DeviceReason / HealthCapability）

    implementation(libs.androidx.activity.compose) // BackHandler + rememberLauncherForActivityResult（蓝牙权限）
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.javax.inject)
    implementation(libs.timber) // N-25：设置写入失败落日志，不把 DataStore 异常抛成崩溃

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended) // P-15 品牌图标 + 健康设备图标
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit4) // 诊断体积格式化 / 开关映射纯函数 JVM 单测
}