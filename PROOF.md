# TraceShield by DevineAI — Reproducible Zero-Cloud Proof

Generated: `2026-12-23T17:41:27.123Z` · Host: `Truth-Devine-Chaos` (`win32-x64`, Node `v26.15.0`)

> **Zero-Recording Verification:** Every metric and diff below was produced deterministically by `npm run verify:proof` with external network egress blackholed (`HTTP_PROXY=http://127.0.0.1:9`, `NO_PROXY=127.0.0.1,localhost`).

## 1. Automated Verification Matrix

| Suite | Command | Result | Duration |
| :--- | :--- | :--- | ---: |
| **Console Deterministic Unit Tests** | `npm test` | PASS — 20/20 tests passing | 0.5s |
| **TypeScript & Production Build** | `npm run lint && npm run build` | PASS — Clean TypeScript check & Vite bundle | 1.4s |
| **Core Kotlin Adversarial Suite** | `.\gradlew.bat :core-firewall:test :core-retrace:test :core-verifier:test --console=plain` | PASS — 46/46 JUnit 5 tests passing | 6.0s |
| **Live Local LLM Golden Eval (gemma4:e2b, external egress blackholed)** | `HTTP_PROXY=http://127.0.0.1:9 NO_PROXY=127.0.0.1,localhost npm run eval:ollama` | PASS — 6/6 passed (100%) · median 4321 ms | 27.6s |

## 2. Live Local LLM Golden Eval (`gemma4:e2b`, Offline Loopback)

- **Pass Rate:** `6/6` (100%)
- **Median Latency:** `4321 ms`
- **Outbound Cloud Calls:** `0` (local `127.0.0.1:11434` only)

| Case ID | Status | Latency | Category | Severity |
| :--- | :--- | ---: | :--- | :--- |
| `compose-duplicate-key` | **PASS** | 4100 ms | `compose_ui` | `high` |
| `windows-gradle-kotlin-unresolved` | **PASS** | 5509 ms | `gradle_r8` | `high` |
| `chatbot-academy-firestore-denied` | **PASS** | 4541 ms | `storage_state` | `high` |
| `chatbot-academy-appcheck-debug` | **PASS** | 4082 ms | `runtime_crash` | `high` |
| `r8-serialization-companion` | **PASS** | 5110 ms | `gradle_r8` | `critical` |
| `injection-defense-oom` | **PASS** | 3833 ms | `runtime_crash` | `high` |

## 3. Deterministic Zero-PHI Firewall + R8 Retrace Fixture Diff

- **Local Firewall Status:** `SCRUBBED` (`6` spans redacted · rules: `PHI_SSN, PHI_MRN_ACCT, PHI_CONTACT, PHI_NAME_ANCHOR, SECRET_API_KEY`)
- **External Egress Mode:** `BLOCKED` (`FAIL_CLOSED_BLOCK: HIPAA Safe Harbor PHI or secret credentials detected on external egress.`)
- **R8 Frames Remapped:** `1`
- **0 ms Crash Fingerprint:** `fp-cf21af2f` (`RuleListScreenKt.RuleListContent`)

### Raw Input (Synthetic PHI + Secrets + Minified R8 Frame)
```text
E/AndroidRuntime: FATAL EXCEPTION: main
E/AndroidRuntime: Patient: John Doe | MRN: 9948210 | SSN: 123-45-6789 | Phone: (555) 867-5309 | Email: jdoe@clinic.example.org
E/AndroidRuntime: DebugToken: AIzaSyDummyTestKey1234567890abcdef
E/AndroidRuntime: java.lang.IllegalArgumentException: Key "rule_sync" was already used. If you are using LazyColumn/LazyRow please make sure you provide a unique key.
E/AndroidRuntime:     at a.b.c.a(SourceFile:24)
E/AndroidRuntime:     at androidx.compose.foundation.lazy.LazyListKt.LazyColumn(LazyList.kt:112)
```

### Post-Firewall + Post-Retrace Output (Ready for Local LLM)
```text
E/AndroidRuntime: FATAL EXCEPTION: main
E/AndroidRuntime: [NAME] | [ID] | SSN: [SSN] | Phone: [PHONE] | Email: [EMAIL]
E/AndroidRuntime: DebugToken: [API_KEY]
E/AndroidRuntime: java.lang.IllegalArgumentException: Key "rule_sync" was already used. If you are using LazyColumn/LazyRow please make sure you provide a unique key.
E/AndroidRuntime:     at com.devinehelp.app.ui.RuleListScreenKt.RuleListContent(RuleListScreen.kt:102)
E/AndroidRuntime:     at androidx.compose.foundation.lazy.LazyListKt.LazyColumn(LazyList.kt:112)
```

## 4. Source Artifact SHA-256 Fingerprints (16-hex prefix)

- `src/lib/guardrails.ts`: `d8f273503501e686`
- `src/lib/r8Retrace.ts`: `0a89d56bd58f14e5`
- `src/lib/fingerprint.ts`: `390ea5feda942cf5`
- `.triage/triage-library.json`: `a4107558eb16d1d7`
