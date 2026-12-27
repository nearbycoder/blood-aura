# Blood Aura app ProGuard rules.
-keep class com.bloodaura.app.** { *; }
-keepattributes *Annotation*, InnerClasses, Signature
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# kotlinx.serialization
-keepclassmembers class com.bloodaura.core.protocol.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.bloodaura.core.protocol.**$$serializer { *; }
-keepclassmembers class com.bloodaura.workspace.** {
    *** Companion;
}
