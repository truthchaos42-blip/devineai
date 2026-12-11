# Devinehelp Android Release R8 / ProGuard Rules
# Follows .agents/AGENTS.md Rule #1 (fp-8af6daea) and WebView hardening guardrails.

# Preserve annotations and inner classes for serialization & WebView callbacks
-keepattributes *Annotation*, InnerClasses, Signature

# kotlinx.serialization guardrail (fp-8af6daea): prevent R8 Full Mode from stripping
# Companion serializer() methods on any @Serializable DTOs added to this module.
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-keepclassmembers class **$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve WebView JavascriptInterface methods if added in future builds
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep entry Activity and bridge policy/client classes cleanly traceable
-keep class com.devinehelp.app.MainActivity { *; }
