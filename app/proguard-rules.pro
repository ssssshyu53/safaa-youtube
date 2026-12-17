# ====================================================================
# Safaa Release ProGuard / R8 Hardening Rules
# ====================================================================

-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod,JavascriptInterface

# 1. WebView @JavascriptInterface Bridge (AndroidBridge)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.example.web.YouTubeAndroidBridge { *; }
-keepclassmembers class com.example.web.YouTubeAndroidBridge { *; }

# 2. NewPipeExtractor & Rhino JavaScript Engine (YouTube extraction)
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.javascript.**
-dontwarn org.jsoup.**

# 3. Cloud Vocal API, InnerTube Fallback & Kotlinx Serialization Models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.data.** { *; }
-keep,includedescriptorclasses class com.example.ui.navigation.** { *; }
-keep,includedescriptorclasses class **$serializer { *; }
-keepclassmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# 4. Obfuscated Secure Config & OkHttp / Media3 HLS / AndroidX WebKit
-keep class com.example.data.SafaaSecureConfig { *; }
-keepclassmembers class com.example.data.SafaaSecureConfig { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class androidx.webkit.** { *; }

# 5. On-Device Visual Shield + On-Device Musicless Audio Separation + Downloads + Updater
-keep class com.example.vision.** { *; }
-keep class com.example.audio.** { *; }
-keep class com.example.download.** { *; }
-keep class com.example.update.** { *; }
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-keep class androidx.media3.** { *; }
