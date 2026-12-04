# Media3 and Compose supply their reflection keep rules as AAR consumer rules.
# libmpv resolves its Java bridge and observers through JNI.
-keep class dev.jdtech.mpv.** { *; }

# Coil 3 / OkHttp / Coroutines / ZXing release safety
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.zxing.**
-dontwarn coil3.PlatformContext
-keep class * implements coil3.util.FetcherServiceLoaderTarget { *; }
-keep class * implements coil3.util.DecoderServiceLoaderTarget { *; }
