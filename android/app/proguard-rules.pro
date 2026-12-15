# Keep Firebase / ML Kit ComponentRegistrar classes AND their default constructors in AGP 8/9 R8 fullMode!
# Without <init>(), MlKitInitProvider fails to register SharedPrefManager via reflection and crashes InputImage.fromBitmap().
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
    <init>();
    *;
}
-keep interface com.google.firebase.components.ComponentRegistrar { *; }

# Keep Google ML Kit SDK internals, JNI bridges, and bundled VisionKit OCR pipeline classes
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.libraries.vision.visionkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_bundled_common.** { *; }
-keep class com.google.android.odml.** { *; }

# Keep Play Services / Dynamite / JNI annotations
-keep @com.google.android.gms.common.annotation.KeepName class * { *; }
-keepclassmembers class * {
    @com.google.android.gms.common.annotation.KeepName *;
}
-keep @com.google.android.apps.common.proguard.UsedBy* class * { *; }
-keepclassmembers class * {
    @com.google.android.apps.common.proguard.UsedBy* *;
}
