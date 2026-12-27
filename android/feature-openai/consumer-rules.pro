# =============================================================================
# Blood Aura — :feature-openai consumer R8/ProGuard rules (release builds)
# Covers PKCE OAuth tokens/responses, Responses API payloads, custom tool
# plugins, agentic workflow plans, compaction snapshots and quota snapshots.
# =============================================================================

# Preserve annotation metadata (@Serializable, @SerialName, @SerialInfo, ...),
# inner/companion class links, generic signatures and declared exceptions.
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

# --- @Serializable DTOs and generated serializers ---------------------------
# Keep every @Serializable model in com.bloodaura.openai.** with all properties
# and annotations intact for both compile-time and reflective serializer lookup.
-keep @kotlinx.serialization.Serializable class com.bloodaura.openai.** { *; }

# Generated serializers (Foo$$serializer) and their descriptor classes.
-keep,includedescriptorclasses class com.bloodaura.openai.**$$serializer { *; }

# Companion.serializer() / object INSTANCE entry points and custom serializers.
-keepclassmembers class com.bloodaura.openai.** {
    *** Companion;
    public static ** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.bloodaura.openai.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.bloodaura.openai.** implements kotlinx.serialization.KSerializer { *; }

# Enum names and values()/valueOf() are required for wire encoding.
-keep enum com.bloodaura.openai.** { *; }

# --- OkHttp / JSR-305 / optional TLS providers -------------------------------
# Safe guards for dependencies of OkHttp 4.x that are not bundled on Android.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
