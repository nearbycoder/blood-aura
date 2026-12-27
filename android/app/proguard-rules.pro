# Blood Aura production R8 / ProGuard rules (release APK builds).
# Consumed alongside proguard-android-optimize.txt in app/build.gradle.kts.

# Readable crash stack traces: keep source file names and line numbers.
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature
-renamesourcefileattribute SourceFile

# App manifest components under com.bloodaura.app (MainActivity, Application,
# activities, services, receivers, providers, backup agents).
-keep public class com.bloodaura.app.MainActivity { *; }
-keep public class com.bloodaura.app.BloodAuraApplication { *; }
-keep public class com.bloodaura.app.** extends android.app.Activity { *; }
-keep public class com.bloodaura.app.** extends android.app.Service { *; }
-keep public class com.bloodaura.app.** extends android.content.BroadcastReceiver { *; }
-keep public class com.bloodaura.app.** extends android.content.ContentProvider { *; }
-keep public class com.bloodaura.app.** extends android.app.Application { *; }
-keep public class com.bloodaura.app.** extends android.app.backup.BackupAgent { *; }

# kotlinx.serialization core annotations and generated serializers.
-keep class kotlinx.serialization.Serializable { *; }
-keep class kotlinx.serialization.Serializer { *; }
-keep class kotlinx.serialization.KSerializer { *; }
-keep class kotlinx.serialization.ExperimentalSerializationApi { *; }
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.bloodaura.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.bloodaura.**$$serializer { *; }
-dontnote kotlinx.serialization.**
-dontwarn kotlinx.serialization.**

# OpenXR / Jetpack XR entrypoints (Android XR runtime, SceneCore, ARCore,
# Compose for XR and compileOnly extensions-xr).
-keep class androidx.xr.** { *; }
-keep class com.google.android.xr.** { *; }
-keep class com.android.extensions.xr.** { *; }
-keep class org.khronos.openxr.** { *; }
-keepclassmembers class androidx.xr.** {
    <init>(...);
    native <methods>;
}
-dontwarn androidx.xr.**
-dontwarn com.google.android.xr.**
-dontwarn com.android.extensions.xr.**
-dontwarn org.khronos.openxr.**

# Keep JNI native methods across all Blood Aura modules.
-keepclasseswithmembernames class com.bloodaura.** {
    native <methods>;
}

# Strip verbose debug logging from release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Optional TLS providers not bundled on Android.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
