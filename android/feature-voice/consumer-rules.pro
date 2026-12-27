# =============================================================================
# Blood Aura — :feature-voice consumer R8/ProGuard rules (release builds)
# Covers offline Whisper STT tiers, wake-word templates, 9-language interpreter,
# offline NLU, transcript journal, dictation, accessibility bridge, voice
# macros, spatial tool execution and latency telemetry.
# =============================================================================

# Preserve annotation metadata (@Serializable, @SerialName, @SerialInfo, ...),
# inner/companion class links, generic signatures and declared exceptions.
-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature, Exceptions

# --- Legacy/public orchestrator contract -------------------------------------
-keep class com.bloodaura.voice.VoiceToVoiceOrchestrator { public *; }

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

# --- @Serializable models and generated serializers -------------------------
# Keep STT tiers, wake-word templates, interpreter/journal/dictation models,
# NLU payloads and other @Serializable types in com.bloodaura.voice.**.
-keep @kotlinx.serialization.Serializable class com.bloodaura.voice.** { *; }

# Generated serializers (Foo$$serializer) and their descriptor classes.
-keep,includedescriptorclasses class com.bloodaura.voice.**$$serializer { *; }

# Companion.serializer() / object INSTANCE entry points and custom serializers
# (e.g. AuraCommandSerializer / AuraCommandListSerializer).
-keepclassmembers class com.bloodaura.voice.** {
    *** Companion;
    public static ** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.bloodaura.voice.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.bloodaura.voice.** implements kotlinx.serialization.KSerializer { *; }

# Enum names and values()/valueOf() are required for wire encoding.
-keep enum com.bloodaura.voice.** { *; }

# --- OkHttp / JSR-305 / optional TLS providers -------------------------------
# VoiceToVoiceOrchestrator links OkHttp; guard optional platform references.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
