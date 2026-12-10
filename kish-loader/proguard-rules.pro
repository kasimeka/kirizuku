# app_process runs this by name.
-keep class kish {
    public static void main(java.lang.String[]);
}

# Only the Kotlin standard library's parameter checks: nothing else of it is used.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void check*(...);
}
