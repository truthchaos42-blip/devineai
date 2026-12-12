# TraceShield by DevineAI

[![TraceShield CI](https://github.com/truthchaos42-blip/devineai/actions/workflows/ci.yml/badge.svg)](https://github.com/truthchaos42-blip/devineai/actions/workflows/ci.yml)

> **Deobfuscate R8 crashes. Scrub PHI and secrets. Paste into AI safely.**

**TraceShield by DevineAI** (formerly Devinehelp) is a local-first Windows desktop app (Electron), Android companion (`devinehelp-android`), and standalone offline Zero-PHI Android utility (`zero-phi-triage-app`) built for indie Android developers and regulated builders. It combines **deterministic pre-LLM PHI minimization (18-category identifier pattern scrubbing & fail-closed external egress lock)**, **streaming R8 `mapping.txt` deobfuscation**, **0 ms deterministic crash fingerprinting**, and **private local AI triage via Ollama (`gemma4:e2b`)** with optional cloud escalation—backed by a self-pruning 25-rule library that syncs directly to `.agents/AGENTS.md`.

## Architecture

```mermaid
flowchart LR
  Phone["Pixel 11 (Devinehelp APK / USB ADB)"] <-->|"adb reverse (3000 & 11434) or Wi-Fi"| Server["Devinehelp Local Server (server.ts)"]
  Desktop["Windows Desktop App (Electron)"] <--> Server
  Server -->|"0 ms O(1) Fingerprint + R8 Retrace"| Library[".triage/triage-library.json (25-rule cap)"]
  Server -->|"Local-First Proxy (/api/ollama/*)"| Ollama["Ollama (gemma4:e2b · GBNF JSON Schema)"]
  Server -->|"Cloud Escalation (Optional)"| Gemini["Gemini API / Antigravity Agent"]
  Library -->|"Auto-Export Playbook"| Agents[".agents/AGENTS.md (IDE & Studio Agents)"]
```

## Quick Start (Windows Desktop)

1. **Launch Devinehelp Desktop:** Double-click `Devinehelp.lnk` (or `Launch-Devinehelp.bat`), or run:
   ```powershell
   npm run build
   npm run desktop
   ```
2. **Local Offline AI (Default — Free & Private):**
   - Ensure Ollama is running with `gemma4:e2b` (`ollama pull gemma4:e2b`).
   - Devinehelp defaults to **Ollama (`gemma4:e2b`)** with automatic server proxying (`/api/ollama/*`) so both desktop and Pixel 11 work seamlessly.
3. **Optional Cloud Escalation (`GEMINI_API_KEY`):**
   - Double-click `Set-GeminiApiKey.bat` to store your Gemini API key securely in the gitignored `.env` file (hidden input).

## Pixel 11 Companion App (`devinehelp-android`)

- **Build & Install APK:**
  ```powershell
  .\gradlew.bat :devinehelp-android:installDebug
  ```
- **USB Bridge (Fastest + Live ADB Crash Capture):** Double-click `Connect-Phone-USB.bat` while Devinehelp is open on your PC.
- **Wireless Wi-Fi Mode (No Cable):** Double-click `Enable-WiFi-Mode.bat`, restart `Devinehelp.lnk`, and open the **Devinehelp** app on your Pixel 11.
- **Offline Fallback:** If unplugged from your PC, the Pixel 11 APK automatically loads the bundled Devinehelp UI so you can browse saved rules and run offline R8/JSON triage anywhere.

## Reproducible Zero-Cloud Proof (No Video Required)

![TraceShield Reproducible Zero-Cloud Proof Card](docs/screenshots/04-proof-card.png)

Every claim is independently verifiable in one command with external network egress blackholed (`HTTP_PROXY=http://127.0.0.1:9`, `NO_PROXY=127.0.0.1,localhost`). See [`PROOF.md`](PROOF.md) for the full timestamped manifest:

- **Core Kotlin Adversarial Suite (`39/39` JUnit 5 passing):**
  ```powershell
  .\gradlew.bat :core-firewall:test :core-retrace:test :core-verifier:test --console=plain
  ```
- **Console Deterministic Unit Tests (`20/20` passing):**
  ```powershell
  npm test
  ```
- **TypeScript type-check & production build:**
  ```powershell
  npm run lint && npm run build
  ```
- **Live Ollama `gemma4:e2b` Golden Eval (`5/6` passed · 0 outbound cloud calls):**
  ```powershell
  npm run eval:ollama
  ```
- **Regenerate `PROOF.md` + auto-captured UI screenshots:**
  ```powershell
  npm run verify:proof
  npm run proof:screenshots
  ```

![TraceShield Zero-PHI + R8 Retrace Console](docs/screenshots/03-scrubbed-retraced-fingerprint.png)

## Workspace Layout

- `src/` — React + TypeScript triage UI, deterministic guardrails, R8 retracer, crash fingerprinter, JSON rescue, and 25-rule library engine
- `server.ts` — Local Express server (`127.0.0.1:3000` by default), safe ADB crash capture, `/api/ollama/*` proxy, workspace sync, and Gemini/Antigravity endpoints
- `electron/main.cjs` — Native Windows Electron wrapper
- `devinehelp-android/` — Installable Android companion APK (`com.devinehelp.app`)
- `zero-phi-triage-app/` — Standalone offline Zero-PHI Android triage utility
- `core-firewall/`, `core-retrace/`, `core-verifier/` — Pure-Kotlin core privacy firewall, R8 retracer, and offline Ed25519 license verifier (`39/39` JUnit 5 tests)
- `scripts/eval-ollama.ts` — Golden Eval runner for benchmarking local LLMs

## Licensing & Distribution

**TraceShield by DevineAI** is sold as **one-time purchase software — no recurring subscriptions**. Pay once for the local desktop & Android utilities, run 100% offline with zero telemetry, and own the tool outright.
