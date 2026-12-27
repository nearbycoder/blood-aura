# =============================================================================
# Blood Aura — :native-neutts consumer R8/ProGuard rules (release builds)
# Covers the NeuTTS Mini 1 JNI bridge and its voice/lexicon/prosody/queue/clone
# @Serializable models.
# =============================================================================

# --- JNI boundary (never rename, shrink or retype) --------------------------
# Exported C symbols follow Java_com_bloodaura_neutts_NeuTtsJni_native*.
-keepclasseswithmembernames class com.bloodaura.neutts.** {
    native <methods>;
}

# Raw JNI entry object and lifecycle wrapper (plus nested NativeModel/Voice).
-keep class com.bloodaura.neutts.NeuTtsJni { *; }
-keep class com.bloodaura.neutts.NeuTtsNativeBridge { *; }
-keep class com.bloodaura.neutts.NeuTtsNativeBridge$* { *; }
-keep class com.bloodaura.neutts.NeuTtsException { *; }

# Native synthesis callbacks are resolved from C++ via GetMethodID:
#   onAudio  ([F)Z
#   onWord   (ILjava/lang/String;DD)V
-keep interface com.bloodaura.neutts.NeuTtsStreamCallbacks { *; }
-keepclassmembers class * implements com.bloodaura.neutts.NeuTtsStreamCallbacks {
    boolean onAudio(float[]);
    void onWord(int, java.lang.String, double, double);
}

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

# --- @Serializable voice/lexicon/prosody/queue/clone models -----------------
# Keep every @Serializable model in com.bloodaura.neutts.** (catalog, lexicon,
# spatial queue, prosody, phrase cache, clone metadata, ...).
-keep @kotlinx.serialization.Serializable class com.bloodaura.neutts.** { *; }

# Generated serializers (Foo$$serializer) and their descriptor classes.
-keep,includedescriptorclasses class com.bloodaura.neutts.**$$serializer { *; }

# Companion.serializer() / object INSTANCE entry points and custom serializers.
-keepclassmembers class com.bloodaura.neutts.** {
    *** Companion;
    public static ** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.bloodaura.neutts.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.bloodaura.neutts.** implements kotlinx.serialization.KSerializer { *; }

# Enum names and values()/valueOf() are required for wire encoding.
-keep enum com.bloodaura.neutts.** { *; }

# --- OkHttp / JSR-305 / optional TLS providers -------------------------------
# Safe guards for the OkHttp dependency and optional Android TLS providers.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
