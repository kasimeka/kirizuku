# JNI methods registered by libkirilua.so's JNI_OnLoad (all 5 must remain even if a caller does not invoke nativeStats).
-keep class moe.shizuku.manager.ext.vm.NativeLuaVm {
    native <methods>;
}

# Callback interface invoked from libkirilua.so via JNI GetMethodID("invoke", "(Ljava/lang/String;Ljava/lang/String;[B)[B").
-keep interface moe.shizuku.manager.ext.vm.HostBridge {
    public byte[] invoke(java.lang.String, java.lang.String, byte[]);
}
-keepclassmembers class * implements moe.shizuku.manager.ext.vm.HostBridge {
    public byte[] invoke(java.lang.String, java.lang.String, byte[]);
}
