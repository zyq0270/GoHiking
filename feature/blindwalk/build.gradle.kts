plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.gohiking.feature.blindwalk"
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
    implementation(project(":core:model")) // BlindTarget / WalkType
    implementation(project(":core:resources")) // blind_* 字符串
    implementation(project(":core:data")) // RecordingSession（复用记录链路）
    implementation(project(":core:common")) // Formatters + TtsSpeaker（PRE-1 后）
    implementation(project(":core:database")) // TripEntity / BlindWalkEntity
    implementation(project(":core:map")) // RouteSearchClient / AmapSearchClient / BlindTargetResolver
    implementation(project(":core:location")) // CompassProvider（PRE-6）/ GeoMath
    implementation(project(":core:datastore")) // SettingsRepository

    implementation(libs.amap.combined) // 行走页底图（与 feature:recording 同款）

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.runtime.saveable)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.timber) // 底图定位图层开关失败要落日志，不能静默吞掉（与其它 feature 模块同款）

    debugImplementation(libs.androidx.compose.ui.tooling)

    // JVM 单测（纯逻辑：夜间 / 走不到 / 罗盘三级 / 直线副行 / 存线路折线 / mode）
    testImplementation(libs.junit4)
}
