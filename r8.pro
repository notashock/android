# What R8 (the code shrinker, see build.sh) must keep although no Java code calls it. aapt2 adds the screens, services and
# receivers named in the manifest. A new library in libs/ may need rules here: they are in its .aar as proguard.txt, or in its docs.

# Names stay readable, so a stack trace in a bug report does too
-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# Called by the scripts in web pages
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }

# androidx.webkit talks to the phone's WebView through interfaces found by name
-keep class org.chromium.support_lib_boundary.** { *; }

# ExoPlayer finds these by name (DefaultMediaSourceFactory)
-keepclasseswithmembers class androidx.media3.exoplayer.dash.DashMediaSource$Factory { <init>(androidx.media3.datasource.DataSource$Factory); }
-keepclasseswithmembers class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { <init>(androidx.media3.datasource.DataSource$Factory); }

# Annotations and optional parts that are not packed
-dontwarn androidx.annotation.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn androidx.exifinterface.media.ExifInterface
# Newer than the SDK this is built with (Android 15); ExoPlayer checks the version first
-dontwarn android.media.LoudnessCodecController*

# OkHttp (its own rules, META-INF/proguard/okhttp3.pro in the jar) and Okio: parts for other Java platforms, not packed
-dontwarn org.codehaus.mojo.animal_sniffer.*
-dontwarn org.jetbrains.annotations.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
