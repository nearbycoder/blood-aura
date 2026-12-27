# Keep JNI entry points and native callback method names.
-keep class com.bloodaura.neutts.NeuTtsJni { *; }
-keep interface com.bloodaura.neutts.NeuTtsStreamCallbacks { *; }
-keepclassmembers class * implements com.bloodaura.neutts.NeuTtsStreamCallbacks {
    boolean onAudio(float[]);
    void onWord(int, java.lang.String, double, double);
}
