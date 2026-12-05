// Top-level build file
plugins {
    // [2026-12-05] AGP 8.5.2 -> 9.1.1：为了拿到 material3 1.5.0（Material 3 Expressive），
    // 其 AAR 元数据要求 AGP >= 9.1.0；AGP 9.1.x 又要求 Gradle >= 9.3.1（见 gradle-wrapper.properties）。
    // 升级前已备份：git tag backup-before-agp9-20261205-1636
    id("com.android.application") version "9.1.1" apply false
    // [2026-12-05 AGP9] 移除 org.jetbrains.kotlin.android：
    // AGP 9.0 起内置 Kotlin 支持，该插件与新 DSL 不兼容（官方明确要求删除）。
    // Kotlin 版本由 AGP 内置 KGP 决定；Compose / 序列化编译器插件仍单独声明。
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.0" apply false
}
