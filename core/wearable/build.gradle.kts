plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt) // BluetoothModule 的 @Provides @Singleton（WEARABLE §6 DI）
}

android {
    namespace = "com.gohiking.core.wearable"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // 仓库门禁（DEV §7.4）：新模块零告警 —— 告警即错误，不给 CI 留红
        warningsAsErrors = true
        abortOnError = true
        // 版本基线由 DEV §7.1.1 锁定（AGP 8.7.3），lint 数据库比本地新时不因此变红（与 app 同口径）
        disable += "GradleDependency"
        disable += "AndroidGradlePluginVersion"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // GhResult / GhError：下游 core:data 编排健康数据落库时要用（WEARABLE §4 依赖方向）
    api(project(":core:common"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.javax.inject)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.timber)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
