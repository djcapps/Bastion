# Keep JNI bridge class and every native method signature intact for libbastion_core.so
-keep class com.bastion.app.nativebridge.BastionNative {
    *;
}

# Keep the desktop JNI entry points when shrinking.
-keep class com.bastion.app.rdp.RdpNative { *; }
