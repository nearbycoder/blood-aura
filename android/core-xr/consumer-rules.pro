# Blood Aura core-XR consumer R8/ProGuard rules.
#
# Covers the shared Aura protocol and the core runtime contracts consumed by
# every module: protocol commands/modes, optical calibration, biometrics,
# privacy shield, LAN remote/clipboard, beam handoff, travel stabilizer,
# backup bundles, audio EQ/HRTF and the compute puck power governor.

# ── Metadata required for kotlinx.serialization and R8 full mode ────────────
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Keep kotlinx.serialization internals quiet and its Json serializer factories
# available to generated code in release builds.
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ── @Serializable models under com.bloodaura.core ───────────────────────────
# Preserve every @Serializable class, enum and sealed hierarchy member,
# including its constructors, properties and companion. This protects the
# protocol command classes/modes, optical calibration, biometrics, privacy
# shield, LAN remote/clipboard, beam handoff, travel stabilizer, backup
# bundles, audio EQ/HRTF and power governor models.
-keep @kotlinx.serialization.Serializable class com.bloodaura.core.** { *; }

# Preserve generated kotlinx.serialization serializers. includedescriptorclasses
# keeps serializer descriptor classes (and their metadata) from being stripped.
-keep,includedescriptorclasses class com.bloodaura.core.**$$serializer { *; }

# Preserve Companion objects and their serializer() factories so both direct
# Foo.serializer() calls and reflection-based serializer lookup work.
-keepclassmembers class com.bloodaura.core.** {
    *** Companion;
}
-keepclasseswithmembers class com.bloodaura.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ── Enum serialization helpers ──────────────────────────────────────────────
# EnumSerializer and @Serializable enums rely on values(), valueOf(String) and
# Kotlin's entries accessor under R8.
-keepclassmembers enum com.bloodaura.core.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static ** getEntries();
}

# ── Wire annotations (@SerialName) ──────────────────────────────────────────
# Keep @SerialName annotations and any annotated fields in the core module,
# including protocol enum entries and command properties.
-keep @kotlinx.serialization.SerialName class com.bloodaura.core.** { *; }
-keepclassmembers class com.bloodaura.core.** {
    @kotlinx.serialization.SerialName <fields>;
}

# ── Shared Aura protocol command hierarchy ──────────────────────────────────
# Preserve the sealed AuraCommand hierarchy, protocol enums, workspace state
# models and protocol codec entry points exactly as defined in the wire spec.
-keep class com.bloodaura.core.protocol.** { *; }
