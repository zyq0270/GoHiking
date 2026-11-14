plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    // LatLngValue 是 @Serializable（盲步规划折线要随 BlindContext 一起落 recording_state）
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.gohiking.core.model"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit4)
}
