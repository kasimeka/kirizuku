# The manifests generated on device name these classes (the manager's StubApk.kt and ExtensionAppApk.kt).
-keep class moe.shizuku.stub.StubBinderRequestReceiver { <init>(); }
-keep class moe.shizuku.stub.StubBinderRequestActivity { <init>(); }
-keep class moe.shizuku.stub.StubAutomationReceiver { <init>(); }
-keep class moe.shizuku.stub.StubExtensionActivity { <init>(); }

-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void check*(...);
}
