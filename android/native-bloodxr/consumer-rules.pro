# =============================================================================
# Blood Aura — :native-bloodxr consumer R8/ProGuard rules (release builds)
# Covers the Blood XR JNI bridge, bxr.abi v1 frame validation/bridge classes and
# world catalog / hot-reload / supervisor / material models.
# =============================================================================

# --- JNI boundary (never rename, shrink or retype) --------------------------
# Exported C symbols follow
# Java_com_bloodaura_bloodxr_BloodXrEngineBridge_native* (static JNI methods).
-keepclasseswithmembernames class com.bloodaura.bloodxr.** {
    native <methods>;
}

# Bridge, companion/static native entry points and host contract.
-keep class com.bloodaura.bloodxr.BloodXrEngineBridge { *; }
-keep class com.bloodaura.bloodxr.BloodXrEngineBridge$* { *; }
-keep class com.bloodaura.bloodxr.BloodXrEngineHost { *; }

# Built-in world descriptors consumed by the host/supervisor.
-keep class com.bloodaura.bloodxr.BloodXrWorldCatalog { *; }
-keep class com.bloodaura.bloodxr.BloodXrWorld { *; }

# bxr.abi v1 frame validator and ABI/bridge constants (JNI + @JvmStatic API).
-keep class com.bloodaura.bloodxr.abi.** { *; }

# World catalog, LAN hot-reload, world supervisor and additive material models.
-keep class com.bloodaura.bloodxr.catalog.** { *; }
-keep class com.bloodaura.bloodxr.dev.** { *; }
-keep class com.bloodaura.bloodxr.runtime.** { *; }
-keep class com.bloodaura.bloodxr.materials.** { *; }

# Preserve annotation metadata (@Serializable, @SerialName, ...), inner/companion
# class links, generic signatures and declared exceptions.
-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature, Exceptions

# --- kotlinx.serialization runtime ------------------------------------------
-keep class kotlinx.serialization.Serializable { *; }
-keep class kotlinx.serialization.Serializer { *; }
-dontwarn kotlinx.serialization.**
-dontnote kotlinx.serialization.**
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# --- @Serializable world/hot-reload/supervisor/material models --------------
# Keep every @Serializable model in com.bloodaura.bloodxr.** for reflection-free
# descriptor access and any future wire/disk serialization.
-keep @kotlinx.serialization.Serializable class com.bloodaura.bloodxr.** { *; }

# Generated serializers (Foo$$serializer) and their descriptor classes.
-keep,includedescriptorclasses class com.bloodaura.bloodxr.**$$serializer { *; }

# Companion.serializer() / object INSTANCE entry points and custom serializers.
-keepclassmembers class com.bloodaura.bloodxr.** {
    *** Companion;
    public static ** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.bloodaura.bloodxr.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.bloodaura.bloodxr.** implements kotlinx.serialization.KSerializer { *; }

# Enum names and values()/valueOf() are required for wire encoding.
-keep enum com.bloodaura.bloodxr.** { *; }
