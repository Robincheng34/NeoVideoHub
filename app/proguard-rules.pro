# ============================================================
# SourceHub TV R8 混淆规则
# 原则：JNI native 方法名/类名绝不混淆；反射与序列化模型保留；
#       通用代码充分混淆压缩。
# ============================================================

# ---- JNI：native 方法及其所属类（混淆会导致 JNI 符号失配崩溃）----
-keepclasseswithmembernames, includedescriptorclasses class * {
    native <methods>;
}
# FFmpeg Media3 封装：native 方法签名由 JNI 按包名+类名+方法名绑定
-keep class androidx.media3.decoder.ffmpeg.** { *; }
# AiSuperRes 的 native 方法（ncnn 桥接）
-keep class com.sourcehub.tv.AiSuperRes { *; }

# ---- Media3 / ExoPlayer：扩展渲染器走反射实例化，保留类与构造器 ----
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.datasource.** { *; }
-keep class androidx.media3.extractor.** { *; }
-keep class androidx.media3.decoder.** { *; }
-dontwarn androidx.media3.**

# ---- 反射：SystemProperties（按字符串类名反射）----
-keep class android.os.SystemProperties { *; }

# ---- Android 组件与自定义 View（XML  inflate 按类名实例化）----
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keep class com.sourcehub.tv.glass.** { *; }

# ---- 数据模型：public 字段被业务直接读写，保留字段避免误判未使用 ----
-keep class com.sourcehub.tv.Api$Movie { *; }
-keep class com.sourcehub.tv.Api$Ep { *; }
-keep class com.sourcehub.tv.Api$Source { *; }
-keep class com.sourcehub.tv.CmsApi$Site { *; }
-keep class com.sourcehub.tv.LiveSource$Channel { *; }
-keep class com.sourcehub.tv.LivePlayLogic$RemovedSources { *; }
-keep class com.sourcehub.tv.FavoritesStorage$Entry { *; }
-keep class com.sourcehub.tv.HistoryStorage$Entry { *; }
-keep class com.sourcehub.tv.CastClient$Device { *; }
-keep class com.sourcehub.tv.ChinaRegion$City { *; }

# ---- BuildConfig ----
-keep class com.sourcehub.tv.BuildConfig { *; }

# ---- 注解与内部类 ----
-keepattributes *Annotation*
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes LineNumberTable, SourceFile

# ---- 通用 / 第三方 ----
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.checkerframework.**
-dontwarn com.google.zxing.**
