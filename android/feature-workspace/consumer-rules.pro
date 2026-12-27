# Blood Aura feature-workspace consumer R8/ProGuard rules.
#
# Covers workspace @Serializable models and public state consumed by Compose
# and JSON persistence: templates, media/watch-party/HDR, gaming/Moonlight/
# StreamDeck/replay/TrackIR, productivity/terminal/remote-desktop/GitHub/
# kanban/calendar/tiling, smarthome, travel/flight, fitness and lifestyle.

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

# ── @Serializable models under com.bloodaura.workspace ──────────────────────
# Preserve every @Serializable model, enum and sealed hierarchy member used by
# workspace snapshots and feature JSON persistence (templates, media/watch
# party/HDR, gaming/Moonlight/StreamDeck/replay/TrackIR, productivity/terminal/
# remote-desktop/GitHub/kanban/calendar/tiling, smarthome, travel/flight,
# fitness and lifestyle).
-keep @kotlinx.serialization.Serializable class com.bloodaura.workspace.** { *; }

# Preserve generated kotlinx.serialization serializers. includedescriptorclasses
# keeps serializer descriptor classes (and their metadata) from being stripped.
-keep,includedescriptorclasses class com.bloodaura.workspace.**$$serializer { *; }

# Preserve Companion objects and their serializer() factories so both direct
# Foo.serializer() calls and reflection-based serializer lookup work.
-keepclassmembers class com.bloodaura.workspace.** {
    *** Companion;
}
-keepclasseswithmembers class com.bloodaura.workspace.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ── Enum serialization helpers ──────────────────────────────────────────────
# EnumSerializer and @Serializable enums rely on values(), valueOf(String) and
# Kotlin's entries accessor under R8.
-keepclassmembers enum com.bloodaura.workspace.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static ** getEntries();
}

# ── Wire annotations (@SerialName) ──────────────────────────────────────────
# Keep @SerialName annotations and any annotated fields in workspace models.
-keep @kotlinx.serialization.SerialName class com.bloodaura.workspace.** { *; }
-keepclassmembers class com.bloodaura.workspace.** {
    @kotlinx.serialization.SerialName <fields>;
}

# ── Public state models for Compose and JSON persistence ────────────────────
# Preserve public constructors, fields and methods on workspace state models
# so Compose state reads/writes and persisted snapshot payloads remain stable.
-keep class com.bloodaura.workspace.** {
    public <init>(...);
    public <fields>;
    public <methods>;
}
