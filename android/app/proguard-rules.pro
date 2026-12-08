# Keep JNI bridge class and every native method signature intact for libbastion_core.so
-keep class com.bastion.app.nativebridge.BastionNative {
    *;
}

# Keep Kotlin data models serialized via JSONObject
-keep class com.bastion.app.data.** { *; }

# Keep AndroidX CameraX & MLKit Barcode Scanning
-keep class androidx.camera.** { *; }
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
