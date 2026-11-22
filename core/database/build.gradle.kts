plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.gohiking.core.database"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        // 迁移测试（MigrationTestHelper）需要仪器化测试运行环境（DEV §7.1）
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // 迁移测试的 schema JSON 必须进 androidTest 的 assets：
    // MigrationTestHelper 从 `<assets>/<数据库全名>/<版本>.json` 读 Room 导出的 schema，
    // 读不到就直接抛 "Cannot find the schema file in the assets folder"。
    // 本仓库未接入 Room Gradle 插件（schema 由 KSP 的 room.schemaLocation 导出到 schemas/），
    // 因此这里手工把 schemas 目录挂进 androidTest 的 assets。
    sourceSets {
        getByName("androidTest") {
            assets.srcDir("$projectDir/schemas")
        }
        // ⚠ 单测侧的迁移测试（Robolectric，JVM 里跑）也要读 Room 导出的 schema
        //   ⇒ 与 androidTest 同一套挂法 ⇒ 读不到就抛 "Cannot find the schema file in the assets folder"。
        getByName("test") {
            assets.srcDir("$projectDir/schemas")
        }
    }
    testOptions {
        // ⚠ Robolectric（单测里跑**真实 Room + 真实 SQLite**）需要合并后的清单与资源
        //   （AGP 8 下不开这个 ⇒ Robolectric 找不到清单 ⇒ 启动即失败）。
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// PRD 7.1：导出 Room schema，供迁移测试使用。
// ⚠ KSP 扩展必须注册在【项目级顶层】（与 android {} 平级）——DEV §7.1（审阅 H-2）。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // DI：DatabaseModule 提供 GhDatabase 与各 DAO（DEV §2.2）
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    // 迁移测试（DEV §3.1 红线：每次加表/字段必须配 MigrationTestHelper 测试）
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    // ⚠ `androidx.test.ext:junit`：`HealthSampleDaoTest` 用了 `androidx.test.ext.junit.runners.AndroidJUnit4`
    //   ⇒ 只声明 runner / core 不够 ⇒ **插桩测试模块编不过** ⇒ 迁移测试（DEV §3.1 红线）就跑不起来。
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit4)

    // ⚠ 单测（PRD `F-WEAR-42` ⑤）：**真实 Room + 真实 SQLite** 验常态落库的去重口径
    //   ⇒ Robolectric 在 JVM 里跑真实的 android.database.sqlite（不用真机 / 模拟器）。
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
