# Devinehelp Android Release R8 / ProGuard Rules
# Follows .agents/AGENTS.md Rule #1 (fp-8af6daea) and WebView hardening guardrails.

# Preserve annotations, inner classes, and line numbers for serialization, R8 retrace & WebView callbacks
-keepattributes *Annotation*, InnerClasses, Signature, SourceFile, LineNumberTable

# kotlinx.serialization guardrail (fp-8af6daea): prevent R8 Full Mode from stripping
# Companion serializer() methods on any @Serializable DTOs added to this module.
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-keepclassmembers class **$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve WebView JavascriptInterface bridge class & annotated methods under R8 Full Mode
-keep public class com.devinehelp.app.DevinehelpSecurityBridge {
    public <init>(...);
    @android.webkit.JavascriptInterface public <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.devineai.core.firewall.** { *; }
-keep class com.devineai.core.retrace.** { *; }

# Keep entry Activity and bridge policy/client classes cleanly traceable
-keep class com.devinehelp.app.MainActivity { *; }
