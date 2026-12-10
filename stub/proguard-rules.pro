# The manifest generated on device names these classes (the manager's StubApk.kt).
-keep class moe.shizuku.stub.StubBinderRequestReceiver { <init>(); }
-keep class moe.shizuku.stub.StubBinderRequestActivity { <init>(); }
-keep class moe.shizuku.stub.StubAutomationReceiver { <init>(); }

-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void check*(...);
}
