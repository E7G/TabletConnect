-keep class com.xiaomi.** { *; }
-keep class local.tabletshare.account.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod

# The public release does not need local troubleshooting diagnostics.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
}
