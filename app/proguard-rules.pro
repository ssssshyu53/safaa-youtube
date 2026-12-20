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

# 2. Integrated Sawn YouTube Extractor, Protobuf, Nanojson, Rhino & Commons
-keep class org.schabi.newpipe.** { *; }
-keep interface org.schabi.newpipe.extractor.** { *; }
-keep class com.github.bravenewpipe.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.apache.commons.lang3.** { *; }
-dontwarn org.apache.commons.lang3.**
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.javascript.**
-dontwarn org.jsoup.**
-keep class org.jsoup.** { *; }
-dontwarn org.slf4j.**
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}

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

# 4. Obfuscated Secure Config & OkHttp / Media3 HLS / DASH / AndroidX WebKit
-keep class com.example.data.SafaaSecureConfig { *; }
-keepclassmembers class com.example.data.SafaaSecureConfig { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class androidx.webkit.** { *; }

# 5. On-Device Visual Shield (Sawn Modesty) + On-Device Musicless + Downloads + Updater
-keep class com.example.vision.** { *; }
-keep class com.example.audio.** { *; }
-keep class com.example.download.** { *; }
-keep class com.example.update.** { *; }
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-keep class androidx.media3.** { *; }
