plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.gohiking.core.designsystem"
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
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended) // 健康设备图标（蓝牙 / 能力 / 设备）
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(project(":core:resources"))
    // 健康设备的领域枚举（DeviceConnectionState / DeviceReason / HealthCapability）。
    // 用 api 而非 implementation：组件的**公开签名**暴露了这些类型，
    // 用 implementation 会让消费方（feature/*）在编译期看不到它们 ⇒ 踩坑（同 core:data 的 api(core:wearable)）。
    api(project(":core:wearable"))

    debugImplementation(libs.androidx.compose.ui.tooling)

    // 指标行 / 指标格的**渲染口径**纯函数 JVM 单测（例：「有值才显示单位」）。
    testImplementation(libs.junit4)
}
