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
    // 海拔来源的 wire 枚举（`AltitudeSource`：BAROMETER_FUSED / GPS_ONLY / MANUAL_CALIBRATED）——
    // 记录页与记录详情页**共用**这一份口径（审查修复：STD-7-08 / STD-7-10）。
    implementation(project(":core:model"))
    // 健康设备的领域枚举（DeviceConnectionState / DeviceReason / HealthCapability）。
    // 用 api 而非 implementation：组件的**公开签名**暴露了这些类型，
    // 用 implementation 会让消费方（feature/*）在编译期看不到它们 ⇒ 踩坑（同 core:data 的 api(core:wearable)）。
    api(project(":core:wearable"))
    // ⚠ 审查修复：SPC-7-15 —— 手机侧来源通道常量的**唯一出处**是 `core:data` 的
    // `PhoneHealthSources`（数据层拼来源标识的地方）⇒ 设计系统**不再抄第二份字面量**，
    // 改为**直接引用**它（`const val` ⇒ 编译期内联 ⇒ 运行期不产生依赖）。
    // ⚠ 依赖方向无环：`:core:data` 不依赖 `:core:designsystem`。
    implementation(project(":core:data"))

    debugImplementation(libs.androidx.compose.ui.tooling)

    // 指标行 / 指标格的**渲染口径**纯函数 JVM 单测（例：「有值才显示单位」）。
    testImplementation(libs.junit4)
}
