# Devinehelp Android & Jetpack Compose Triage Playbook (`.agents/AGENTS.md`)

Generated for **Google Antigravity** (antigravity-preview-09-2026) & **Android Studio Agent Panel**.
Active Rule Count: 6 / 25 self-pruning rules.

## Core Android Guardrails for Antigravity
- Ground every edit in actual Kotlin, Gradle, or R8 `mapping.txt` symbols; never invent classes or dependencies.
- When touching `LazyColumn` / `LazyRow`, always provide stable unique `key` lambdas.
- When adding `@Serializable` DTOs or reflective models in R8-minified modules, verify explicit `-keep` rules.
- Before completing a crash fix, check the matching Crash Fingerprint (`fp-...`) below and run `./gradlew testDebugUnitTest`.

## Learned Project Crash & Build Rules (Priority Order)

### 1. R8 Full Mode Strips kotlinx.serialization Companion Serializer
Critical · Gradle & R8 · Score 1070.75 · 4 hits · Pinned · Fingerprint `fp-8af6daea`
Signature: `SerializationException @ LibrarySyncRepository.importJson`

1. Add keep rules for @kotlinx.serialization.Serializable classes and $Companion serializer() methods in proguard-rules.pro.
2. Verify org.jetbrains.kotlin.plugin.serialization matches the project Kotlin version in libs.versions.toml.
3. Re-test assembleRelease with ./gradlew :app:minifyReleaseWithR8 --info.

```kotlin
-keepattributes *Annotation*, InnerClasses
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> { static <1>$Companion Companion; }
```

### 2. Compose LazyColumn Duplicate Item Key Crash
High · Compose UI · Score 1049 · 3 hits · Pinned · Fingerprint `fp-3dc9cea2`
Signature: `IllegalArgumentException @ RuleListScreenKt.RuleListContent`

1. Ensure items(rules, key = { it.id }) uses a guaranteed unique immutable ID rather than normalized title or list index.
2. Deduplicate upstream StateFlow emissions with distinctBy { it.id } before rendering.

```kotlin
items(items = uiState.rules, key = { rule -> rule.id }) { rule -> RuleRow(rule) }
```

### 3. Gemma 4 E2B Context Window Overflow in MediaPipe / Ollama
High · Local AI · Score 39.75 · 2 hits · Fingerprint `fp-e957819c`
Signature: `LlmInferenceException @ LlmInferenceSession.generateResponseAsync`

1. Run prepareLogInput to trim logcat input to 60 anchor-windowed lines and cap payload at 2,000 characters (~500 tokens).
2. Pin temperature to 0.15 and increase maxTokens / num_ctx to >= 2048 so input + JSON response fit safely.

```kotlin
val sanitized = prepareLogInput(rawLog, trimToLast60Lines = true, maxChars = 2000)
```

### 4. Room Schema Identity Hash Mismatch After Entity Update
High · Storage & State · Score 30 · 0 hits · Fingerprint `fp-fc231605`
Signature: `IllegalStateException @ TriageDatabase_Impl$1.onValidateSchema`

1. Increment @Database(version = ...) in TriageDatabase.kt and add an explicit AutoMigration or Migration(old, new).
2. Export Room schemas via room.schemaLocation("$projectDir/schemas") to track column changes in Git.

```kotlin
@Database(entities = [TriageRuleEntity::class], version = 2, exportSchema = true)
```

### 5. Unused VectorDrawable Tint Inflation Notice in API 29 Emulator
Low · Compose UI · Score -21.25 · 0 hits

1. Use Icon(painter = painterResource(id), tint = MaterialTheme.colorScheme.onSurface) in Compose.

### 6. Deprecated AsyncTask Main Thread Warning in Legacy Demo
Low · Runtime Crash · Score -27 · 1 hit

1. Replace deprecated AsyncTask call with viewModelScope.launch(Dispatchers.IO).
2. Switch UI updates back to Main via withContext(Dispatchers.Main).

<!-- AI-HUB-MEMORY-RULES:START -->
## Shared AI-Hub Memory Rules (Auto-Compiled)

_Compiled from `C:\AI-Hub\hot\memory.db` at `2026-12-12 12:38Z` (23 active rule facts). Do not edit inside these markers manually._

- **`ai_team_operating_regulations`**: AI Team Operating Regulations: (1) Enforce a 4:1 shipping-to-tooling ratio (80% user-facing output/recruiter proof, 20% AI infrastructure); (2) Respect model-size boundariesâ€”Hermes (gemma4:e2b + --no-agent scripts) owns deterministic floor ops (file tidy, nightly audit/sync, pre-push gatekeeper, log trimming, SBAR briefs) while Antigravity owns scoped @file multi-file builds, tests, R8, and deploys; (3) Prune shared memory monthly to stay <=45 active facts; (4) Require objective automated proof (passing test, live HTTP check, decode check, or hardware log) before calling any task done; (5) Run a 5-minute daily Gemini Web grill on one shipped technical detail to lock in interview mastery. _[rules,workflow,ai_hub,hermes,antigravity,coaching]_
- **`android_build_guardrails`**: Always provide explicit -keep rules for @Serializable DTOs/$Companion serializers in R8 full mode, unique stable keys with distinctBy{it.id} in LazyColumn, and explicit Room migrations with exported schemas. _[android,r8,compose]_
- **`antigravity_quota_sync_protocol`**: Antigravity Quota & Cross-Surface Sync Protocol: (1) Execution + Tight Code-Grounded Grill Scopeâ€”use Antigravity for multi-file edits, builds, tests, local hook verification, and tight code-grounded Report-Grill-Refine loops (1-2 focused turns on Low/Medium effort directly tied to immediate code changes); defer long open-ended architecture brainstorming or non-code discussions to Gemini Web. (2) Token disciplineâ€”default reasoning effort Low/Medium (High only for multi-file root-cause debugging); disable unused MCP servers and keep only local-memory-hub active unless explicitly required; scope context with explicit @file references, never scan full directories, and trim logcats to <=60 lines / 2,000 chars; never invoke /swarm unless explicitly requested. (3) Mandatory end-of-session Drive syncâ€”before concluding any build or milestone session, store the updated SBAR handoff in local-memory-hub and run 'python C:\AI-Hub\sync\memory_dump.py export' so G:\My Drive\AI Hub\memory-dump\memories.md stays synced for Gemini Web and AI Studio. _[rules,antigravity,quota,sync,workflow]_
- **`antigravity_token_guardrails_rule`**: Antigravity guardrails: pin reasoning effort to Low or Medium (High only for multi-file root-cause bugs), keep only local-memory-hub MCP enabled, never invoke /swarm unless explicitly requested, cap logcat inputs at 60 lines / 2000 chars, start a fresh thread when switching projects or moving from unit tests to R8/chaos, and keep AI Credit Overages set to Never. _[rules,antigravity,quota,guardrails]_
- **`clinical_ops_hooks_active`**: Global Antigravity hooks (~/.gemini/config/hooks.json) enforce Five Rights safety (C:\AI-Hub\ops\five_rights_hook.py) and SBAR shift handoff injection (C:\AI-Hub\ops\sbar_session_start.py); nightly/manual verification runs via C:\AI-Hub\ops\fact_crosscheck.py. _[ai_hub,hooks,clinical]_
- **`crash_fp_3dc9cea2`**: [fp-3dc9cea2 | IllegalArgumentException @ RuleListScreenKt.RuleListContent] Projects: devinehelp. Fix: Compose LazyColumn Duplicate Item Key Crash: Ensure items(rules, key = { it.id }) uses a guaranteed unique immutable ID rather than normalized title or list index. Deduplicate upstream StateFlow emissions with distinctBy { it.id } before rendering. Snippet: items(items = uiState.rules, key = { rule -> rule.id }) { rule -> RuleRow(rule) } _[crash,android,high,fp-3dc9cea2,devinehelp]_
- **`crash_fp_8af6daea`**: [fp-8af6daea | SerializationException @ LibrarySyncRepository.importJson] Projects: devinehelp. Fix: R8 Full Mode Strips kotlinx.serialization Companion Serializer: Add keep rules for @kotlinx.serialization.Serializable classes and $Companion serializer() methods in proguard-rules.pro. Verify org.jetbrains.kotlin.plugin.serialization matches the project Kotlin version in libs.versions.toml. Snippet: -keepattributes *Annotation*, InnerClasses
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> { static <1>$Companion Companion; } _[crash,android,critical,fp-8af6daea,devinehelp]_
- **`crash_fp_e957819c`**: [fp-e957819c | LlmInferenceException @ LlmInferenceSession.generateResponseAsync] Projects: devinehelp. Fix: Gemma 4 E2B Context Window Overflow in MediaPipe / Ollama: Run prepareLogInput to trim logcat input to 60 anchor-windowed lines and cap payload at 2,000 characters (~500 tokens). Pin temperature to 0.15 and increase maxTokens / num_ctx to >= 2048 so input + JSON response fit safely. Snippet: val sanitized = prepareLogInput(rawLog, trimToLast60Lines = true, maxChars = 2000) _[crash,android,high,fp-e957819c,devinehelp]_
- **`crash_fp_fc231605`**: [fp-fc231605 | IllegalStateException @ TriageDatabase_Impl$1.onValidateSchema] Projects: devinehelp. Fix: Room Schema Identity Hash Mismatch After Entity Update: Increment @Database(version = ...) in TriageDatabase.kt and add an explicit AutoMigration or Migration(old, new). Export Room schemas via room.schemaLocation("$projectDir/schemas") to track column changes in Git. Snippet: @Database(entities = [TriageRuleEntity::class], version = 2, exportSchema = true) _[crash,android,high,fp-fc231605,devinehelp]_
- **`devineai_build_cadence_rule`**: Early-stage DevineAI builds follow a 3:1 Academy-to-Thesis cadence: build 3 interactive learning apps (Chatbot Academy pattern: bite-sized modules, live sandbox, automated rubric/eval, zero-setup local mode, Zero-PHI) to leave behind training tools, then build 1 unconstrained Thesis App graded on the 100-pt Tiered Rubric (S 93+, A 85-92, B 75-84, C 65-74, D <65). Thesis #1 baseline: PocketTriage (78/100, Tier B+); Thesis #2 target: Tier A (85+). _[rules,strategy,academy,thesis,devineai]_
- **`devineai_report_grill_refine_rule`**: Human-in-the-loop build loop: after every initial app build, deliver a detailed technical post-build report (architecture/data flow, verified tests, and honest v1 weaknesses), then grill Gary with focused engineering and clinical-safety questions to deepen his mastery before refining the app together. _[rules,workflow,learning,coaching,devineai]_
- **`employment_status_current`**: Gary is currently UNEMPLOYED (since 2026-11-20) and actively hunting for employment across multiple channels; NEVER assume, reference, or add QMAP or clinical shifts to schedules, plans, audits, or datasets (clinical/QMAP work is past background only, not a current job or schedule constraint). _[rules,status,career,employment,preferences,workflow]_
- **`gemini_schema_best_practices`**: Keep 2026 Gemini API responseSchema definitions flat, mark optional fields nullable:true instead of omitting from required, and put numeric/formatting rules in description strings rather than min/max bounds. _[ai,gemini,schemas]_
- **`hardware_ajazz_akp153e_streamdock`**: Ajazz AKP153E Stream Dock (APK153E_293SV3) runs Chaos Eye Desk Agent (streamdock-akp153/chaos-eye-desk/brain.py on 127.0.0.1:3135 + native HTML5 canvas dev.devineai.chaoseye.sdPlugin driving 15 glass keys + 3-slot right LCD strip across Auto Fluid, Living 630x378 Chaos Eye, 4-4-4-4 Breathe, Pixel Lab, Dream Lab, and 1-line Thought Bar); always launch Stream Dock AJAZZ.exe from WinSta0\Default via Launch-ChaosEye-On-Desktop.bat or Startup ChaosEye-DeskAgent.vbs, never from an agent terminal. _[hardware,streamdock,chaos_eye,workflow,android,ai_hub,rules]_
- **`hardware_mobile_fleet`**: Primary mobile test device is Google Pixel 11; secondary devices are Google Pixel 9 and Google Pixel Watch 5. _[hardware,android]_
- **`pixel_watch_5_wff_playbook`**: Pixel Watch 5 Watch Face Format (WFF, :chaos-eye-watchface) & Wear OS rules verified on godric_lte hardware: (1) set enableKotlin=false, android:hasCode='false', isShrinkResources=false, FlavorsSupported=false, Editable=true, MultipleInstancesAllowed=true, and use raster .png drawables for preview/config icons; (2) ColorOption colors MUST use 8-digit #ffRRGGBB hex paired with tintColor='[CONFIGURATION.themeColor.N]' on parent DigitalClock/PartText/PartDraw/PartImage over #ffffffff white base fills/strokes/fonts; (3) wrap every Scene ListConfiguration inside a Group, use [MONTH_S] (never [MON_S]), support SHORT_TEXT+RANGED_VALUE+GOAL_PROGRESS+MONOCHROMATIC_IMAGE+SMALL_IMAGE for universal complications/shortcuts, clean uninstall+install when changing UserConfigurations schema, and edit sideloaded faces directly on the Watch screen (tap bottom option pill -> press Crown to save). _[wearos,watchface,wff,pixel_watch_5,rules,android,devineai]_
- **`privacy_zero_phi_rule`**: Never store or send patient/resident PHI, real resident names, room/suite numbers (which map 1-to-1 in small facilities), ages 90+, API keys, passwords, or LAN tokens in AI prompts or shared memory; use non-identifying synthetic session labels (e.g. Shift-Session-A or Wing-Unit). _[privacy,clinical,rules]_
- **`project_chatbot_academy`**: Chatbot Academy is a Jetpack Compose + Firebase educational app teaching rule-based vs LLM prompts, context/RAG grounding, sampling guardrails, and JSON responseSchema tool calling. _[projects,chatbot_academy,android]_
- **`project_devinehelp_stack`**: Devinehelp runs a local PC Express/Vite/Electron server on port 3000 with multi-device ADB capture, atomic single-endpoint workspace/playbook sync (syncPlaybook=true), optional DEVINEHELP_LAN_TOKEN auth (X-Devinehelp-Token), and a hardened Android WebView companion app (devinehelp-android). _[projects,devinehelp,android]_
- **`project_pockettriage`**: PocketTriage (traos.pockettriage) is an offline-first Kotlin/Compose Android app using Gemini Nano via AICore (firebase-ai-ondevice) with ONLY_ON_DEVICE strict mode, PREFER_ON_DEVICE fallback to gemini-3.1-flash-lite, and single-use allowCloudOnce overrides. _[projects,pockettriage,android]_
- **`project_thesis2_core_modules`**: Thesis #2 pure-Kotlin core modules (:core-firewall, :core-retrace, :core-verifier) live in root settings.gradle.kts with JUnit 5 (28/28 passing across adversarial matrix F-01..F-10, R-01..R-07, V-01..V-07) and buildDirs routed to ~/.gradle-builds/<module>. _[projects,thesis2,android,kotlin,r8,privacy]_
- **`surface_routing_quota_rule`**: Route tasks by quota bucket: Local stack (Ollama gemma4:e2b CPU + ops hooks) for diff reviews, log trimming (max 60 lines / 2000 chars), and crash lookups; Gemini Web for 8:00 AM Code Coach grilling, Thesis #2 specs, Drive docs, and job search; AI Studio (Tier 1 midnight PT reset) for prompt tuning and flat 2026 responseSchema checks; Antigravity strictly for scoped @file multi-file builds, tests, R8 verification, and adb_chaos.py. _[rules,workflow,quota,ai_hub]_
- **`traceshield_pricing_model`**: TraceShield by DevineAI is sold strictly as one-time purchase software (no recurring subscriptions), matching its 100% local-first offline architecture. _[traceshield,devineai,pricing,business,rules]_

<!-- AI-HUB-MEMORY-RULES:END -->
