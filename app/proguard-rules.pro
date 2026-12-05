# ReaScale ProGuard / R8 规则
#
# [2026-12-05] 本文件原先为混合编码（含非 UTF-8 字节），AGP 9 的 R8 严格要求 UTF-8，
# release 构建会报 "Failed to read file: Input length = 1"。现已统一为 UTF-8 并修复结构
# （此前 -keepclasseswithmembernames 块的闭合括号丢失、ReascaleNcnn 规则重复）。
#
# 保留原则：JNI 符号绑定、反射、序列化、第三方编码库 —— 混淆即崩。

# ---------------- Kotlin 序列化 ----------------
-keep class kotlinx.serialization.** { *; }
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

# ---------------- ONNX Runtime（用户导入 .onnx 模型） ----------------
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# ---------------- NCNN（内置 Real-CUGAN / waifu2x） ----------------
-keep class com.tencent.ncnn.** { *; }
-dontwarn com.tencent.ncnn.**

# ---------------- JNI 桥接 ----------------
# native 方法名与 C++ 侧 JNI 符号一一绑定，禁止混淆或剥离
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class io.reascale.app.core.engine.ReascaleNcnn { *; }
-keep class io.reascale.app.core.encode.JxlStreamWriter { *; }
-keep class io.reascale.app.core.engine.NcnnEngine { *; }
-keep class io.reascale.app.core.engine.OnnxEngine { *; }

# ---------------- 编码库 ----------------
-keep class com.awxkee.jxlcoder.** { *; }
-keep class com.radzivon.bartoshyk.avif.coder.** { *; }
-keep class androidx.heifwriter.** { *; }
