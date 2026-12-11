# Keep Room database & entities intact under R8 full mode
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keepclassmembers @androidx.room.Entity class * {
    <fields>;
    <init>(...);
}

# Keep core-firewall / core-retrace / core-verifier public APIs for in-app diagnostics & self-retrace
-keepattributes *Annotation*, InnerClasses, Signature
-keep class com.devineai.core.firewall.** { *; }
-keep class com.devineai.core.retrace.** { *; }
-keep class com.devineai.core.verifier.** { *; }
-keep class * extends com.google.android.gms.wearable.WearableListenerService {
    public <init>();
    public void onMessageReceived(com.google.android.gms.wearable.MessageEvent);
}
