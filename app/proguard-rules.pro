# ====================================================================
# Safaa Release ProGuard / R8 Hardening Rules
# ====================================================================

-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod,JavascriptInterface

# 1. ONNX Runtime (Native JNI bindings & OrtSession / OnnxTensor reflection)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# 2. WebView @JavascriptInterface Bridge (AndroidBridge)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.example.web.YouTubeAndroidBridge { *; }
-keepclassmembers class com.example.web.YouTubeAndroidBridge { *; }

# 3. NewPipeExtractor & Rhino JavaScript Engine (YouTube extraction)
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.javascript.**
-dontwarn org.jsoup.**

# 4. InnerTube Fallback & Kotlinx Serialization Models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.audio.ModelConfig** { *; }
-keep,includedescriptorclasses class com.example.audio.QualityGateReport** { *; }
-keep,includedescriptorclasses class com.example.data.** { *; }
-keep,includedescriptorclasses class com.example.ui.navigation.** { *; }
-keep,includedescriptorclasses class **$serializer { *; }
-keepclassmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# 5. JTransforms FFT (Arbitrary-length n_fft=6144 STFT/iSTFT)
-keep class org.jtransforms.** { *; }
-keep class pl.edu.icm.jlargearrays.** { *; }
-dontwarn org.jtransforms.**
-dontwarn pl.edu.icm.jlargearrays.**

# 6. OkHttp / Media3 / AndroidX WebKit
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class androidx.webkit.** { *; }
