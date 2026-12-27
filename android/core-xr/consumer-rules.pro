# Keep kotlinx.serialization generated serializers for the shared Aura protocol.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.bloodaura.core.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.bloodaura.core.**$$serializer { *; }
