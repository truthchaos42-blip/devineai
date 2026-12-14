# Preserve line numbers and anonymized source attribute for local R8 mapping.txt self-retrace
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# Keep Room database & entities intact across all packages under R8 full mode
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
}
-keep @androidx.room.Entity class *
-keepclassmembers @androidx.room.Entity class * {
    <fields>;
    <init>(...);
}

# Keep SQLCipher JNI & SupportOpenHelperFactory reflection hooks intact under R8 full mode
-keep class net.zetetic.database.** { *; }
-dontwarn net.zetetic.database.**

# Keep ML Kit GenAI KSP @Generable data classes and ServiceLoader GenerableProvider implementations
-keep @com.google.mlkit.genai.schema.annotations.Generable class * {
    <fields>;
    <init>(...);
    public *;
}
-keep class * implements com.google.mlkit.genai.schema.guided.GenerableProvider {
    public <init>();
    public *;
}

# Keep kotlinx.serialization @Serializable DTOs & $Companion serializers across ALL modules (fp-8af6daea)
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-keepclassmembers class **$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Room @ColumnInfo aggregate query projection POJOs in metrics package
-keep class com.devineai.zerophitriage.metrics.LatencyAggregateRow {
    <fields>;
    <init>(...);
}

# Keep core-firewall / core-retrace / core-verifier public APIs for in-app diagnostics & self-retrace
-keep class com.devineai.core.firewall.** { *; }
-keep class com.devineai.core.retrace.** { *; }
-keep class com.devineai.core.verifier.** { *; }

# Keep WearableListenerService entry points for Chaos Eye air-gapped BLE fault runner
-keep class * extends com.google.android.gms.wearable.WearableListenerService {
    public <init>();
    public void onMessageReceived(com.google.android.gms.wearable.MessageEvent);
}
# Full R8 keep rules for Firebase/ML Kit ComponentRegistrar & GenAI/AICore
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
    public java.util.List getComponents();
}
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.android.aicore.** { *; }
-keep class com.google.ai.edge.aicore.** { *; }
-dontwarn com.google.android.aicore.**
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.internal.mlkit_**
