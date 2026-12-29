# ProGuard rules for AntiGem VFX Studio
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.antigem.vfxstudio.core.BrowserBridge$JsBridgeInterface { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
