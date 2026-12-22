# Keep ML Kit Face Detection & CameraX runtime classes
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.android.gms.**
-keep class androidx.camera.** { *; }
-keepclassmembers class * extends androidx.lifecycle.LifecycleService { *; }
