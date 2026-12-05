// ReaScale app module
// NCNN Vulkan 集成（复刻参考 app 架构）

import java.util.Properties

plugins {
    id("com.android.application")
    // [2026-12-05 AGP9] 移除 org.jetbrains.kotlin.android：AGP 9 内置 Kotlin 支持，
    // 该插件与新 DSL 不兼容（官方要求删除）
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// [P0-FIX 2026-12-05] 签名口令不再入库：优先环境变量，其次 local.properties（已 gitignore）。
// 两者都缺失时回退空串 → release 签名会失败，而不是悄悄沿用仓库里的明文口令。
val keystoreProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun signingSecret(envKey: String, propKey: String): String =
    (System.getenv(envKey) ?: keystoreProps.getProperty(propKey) ?: "").trim()

android {
    namespace = "io.reascale.app"
    // [2026-12-05 AGP9] compileSdk 36 -> 37：BOM 2026.11.01（compose 1.13 / material3 1.5.0）
    // 的 AAR 元数据要求 compileSdk >= 37（AGP 9.1 支持 API 37，最高 37.x）。
    // 本机已安装 platforms;android-37.0。
    // targetSdk 仍保持 36（Play 当前要求 >= 36；targetSdk 决定运行时行为，按需单独升）。
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    // [FIX 2026-08-26] 发布签名：密钥库在仓库根 keystore/ 目录（已 gitignore，不入库）
    // [P0-FIX 2026-12-05] 口令改从环境变量 / local.properties 读取，彻底移出仓库
    signingConfigs {
        create("release") {
            storeFile = file("../keystore/reascale-release.jks")
            storePassword = signingSecret("REASCALE_STORE_PASSWORD", "reascale.storePassword")
            keyAlias = signingSecret("REASCALE_KEY_ALIAS", "reascale.keyAlias").ifEmpty { "reascale" }
            keyPassword = signingSecret("REASCALE_KEY_PASSWORD", "reascale.keyPassword")
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    defaultConfig {
        applicationId = "io.reascale.app"
        minSdk = 26
        // [P0-FIX 2026-12-05] 35 → 36：Play 自 2026-08-31 起要求新应用/更新 target API 36，
        // 35 会在 Play Console 上传阶段被直接拒收（扩展期已于 2026-11-01 结束）。
        targetSdk = 36
        versionCode = 63
        // [P0-FIX 2026-12-05] 去掉 -a75 alpha 后缀：进生产轨道不能带 alpha 标记
        versionName = "0.4.0"
        vectorDrawables { useSupportLibrary = true }
        // [FIX 2026-08-18] 仪器测试需要显式 runner（androidTest 用）
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // [FIX 2026-08-18] 流式 JXL 编码器 JNI（dlopen libjxl.so）
    defaultConfig.externalNativeBuild {
        cmake {
            cppFlags += "-std=c++17"
            targets += listOf("reascale_ncnn", "jxl_stream_writer")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 发布签名：本地 keystore（不入库）
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
            // 环境限制：NDK 工具链是 x86_64 宿主，无法在 aarch64 执行
            // 跳过 strip debug symbols 步骤
            packaging {
                jniLibs {
                    useLegacyPackaging = true
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // [FIX 2026-08-17] Kotlin 2.3 移除 kotlinOptions DSL，改用 compilerOptions
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
    }

    // [FIX 2026-08-11] 启用 CMake 编译 libreascale_ncnn.so（从 cpp 源码 + libncnn.a 静态库）
    // 之前是预编译 .so，C++ 改动无法生效
    externalNativeBuild {
        cmake {
            path = file("CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Compose BOM（统一管理版本）
    // [UPGRADE 2026-12-05] BOM 2024.09.02 -> 2026.11.01：material3 1.3.0 -> 1.5.0
    // 目的：拿到完整的 Material 3 Expressive（MaterialExpressiveTheme / MotionScheme 弹簧动效 /
    // ButtonGroup / WavyProgressIndicator / expressive list item）。
    // 前置条件（已同时满足）：AGP >= 9.1.0（见根 build.gradle.kts）+ Gradle >= 9.3.1（见 wrapper）。
    // 升级前备份：git tag backup-before-agp9-20261205-1636
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // AndroidX core
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")

    // Compose
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.8.1")

    // Coil 3（缩略图）
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")

    // 序列化（profile.json）
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.2")

    // 数据存储（DataStore）
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // M1 业务：协程 + 生命周期
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // 2026-08-17：ONNX Runtime 已移除（统一走 NCNN 原生推理，见 ImageProcessor.defaultEngineProvider）
    // 原 fileTree("libs"){ include("*.aar") } 的 onnxruntime aar 已删除，libs 目录不再被引用
    // M2 图片 I/O：ExifInterface、DocumentFile
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.documentfile:documentfile:1.0.1")
    // [FIX 2026-08-17] 次世代格式编码：AvifWriter（HEIC 用平台 HeifWriter，API 28+）
    implementation("androidx.heifwriter:heifwriter:1.1.0")
    // [FIX 2026-08-17] JXL 编码：awxkee/jxl-coder（libjxl，Maven Central）
    implementation("io.github.awxkee:jxl-coder:2.2.0")
    // [FIX 2026-08-17] AVIF 编码：awxkee/avif-coder（libavif+libaom 软件编码，不依赖设备 AV1 硬件）
    // 2.2.0（minSdk 24，无 compileSdk 36 要求）；2.2.1 要求 compileSdk 36
    implementation("io.github.awxkee:avif-coder:2.2.0")
    // 2026-08-18：ONNX 推理恢复：onnxruntime-android 1.23.2（用户导入 .onnx 模型）
    // （2026-08-17 曾移除：统一走 NCNN；现恢复双后端。libs 目录不再被引用）
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")

    // M7 队列（占位声明，M7 阶段才启用 Worker）
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // M7 持久化（占位声明，M7 启用 Room 时需同时加 kapt 插件 + room-compiler）
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")

    // 单元测试
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")

    // 仪器测试
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}