# ProGuard / R8 rules for release minification & obfuscation

# Preserve Firestore data models used with DocumentSnapshot.toObject(...)
-keep class com.example.data.model.** { *; }

# Preserve Room entities and generated database implementations
-keep class com.example.sync.local.** { *; }

# Preserve WebRTC JNI native bindings
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Strip verbose debug/verbose logs in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
