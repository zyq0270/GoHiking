plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.gohiking.core.datastore"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // 单测用真实的 preferences DataStore（临时文件）验「写入 → 读回」；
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
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.javax.inject) // JSR-330 @Inject（Hilt 可识别，模块内不引 hilt-android）
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
