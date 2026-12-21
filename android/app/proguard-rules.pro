# 保留序列化相关注解与内部类元数据
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontnote kotlinx.serialization.**

# kotlinx.serialization：保留生成的 serializer 与模型 Companion / 序列化字段
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class xyz.promptvault.app.data.**$$serializer { *; }
-keep class xyz.promptvault.app.data.** { *; }
-keep class xyz.promptvault.app.BuildConfig { *; }

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Coil
-dontwarn coil.**
