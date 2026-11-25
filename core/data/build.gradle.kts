plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt) // RecordingService @AndroidEntryPoint 需要（library 模块同样要应用插件）
}

android {
    namespace = "com.gohiking.core.data"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // 单测用真实的 preferences DataStore（临时文件）验「长期密钥的读写 / 解绑清理」；
        // DataStore 内部会碰到 android.util.Log ⇒ 不加这个默认会抛「not mocked」。
        unitTests.isReturnDefaultValues = true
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
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(libs.androidx.datastore.preferences)
    implementation(project(":core:location"))
    implementation(project(":core:resources")) // 通知文案（DEV 决策 8：字符串集中）
    // 可穿戴健康设备接入层（DEV §9.3 D-78/D-82）。
    // 用 api 而非 implementation：HealthRepository 的**公开签名**暴露了
    // DeviceConnectionState / DeviceReason / HealthDevice / HealthSummary 等类型，
    // 用 implementation 会让消费方（feature/*）在编译期看不到这些类型 ⇒ 踩坑。
    // core:wearable 自身只依赖 core:common，不依赖 core:database ⇒ 无循环依赖。
    api(project(":core:wearable"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.room.ktx) // withTransaction
    implementation(libs.androidx.core.ktx) // ServiceCompat / ContextCompat / startForegroundService
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.timber)
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    // 单测要造真实的 preferences DataStore（验长期密钥的读写 / 解绑清理）
    testImplementation(libs.androidx.datastore.preferences)
}
