# Keep Room database & entities intact under R8 full mode
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keepclassmembers @androidx.room.Entity class * {
    <fields>;
    <init>(...);
}

# Keep core-firewall / core-retrace / core-verifier public APIs for in-app diagnostics & self-retrace (fp-8af6daea)
-keepattributes *Annotation*, InnerClasses, Signature, SourceFile, LineNumberTable

-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-keepclassmembers class **$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.devineai.core.firewall.** { *; }
-keep class com.devineai.core.retrace.** { *; }
-keep class com.devineai.core.verifier.** { *; }
-keep class * extends com.google.android.gms.wearable.WearableListenerService {
    public <init>();
    public void onMessageReceived(com.google.android.gms.wearable.MessageEvent);
}
