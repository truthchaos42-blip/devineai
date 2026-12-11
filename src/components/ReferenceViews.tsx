import { useMemo, useState } from 'react';
import { Check, Copy, Wrench } from 'lucide-react';
import {
  HARDENED_SYSTEM_PROMPT,
  OPENAI_STRICT_JSON_SCHEMA,
  TARGET_JSON_SCHEMA_DOC,
  type TriageResponse,
  type TriageRule,
} from '../types/triage';
import { extractAndSanitizeTriageJson } from '../lib/jsonRescue';
import { PIXEL_11_KOTLIN_PARITY_CODE } from '../lib/presets';
import { exportTriageLibraryJson } from '../lib/triageLibrary';

const SAMPLE_MESSY_GEMMA_OUTPUT = `Sure! Looking at your Logcat trace, here is the triage result:
\`\`\`json
{
  "summary": "Jetpack Compose rememberSaveable crashed serializing mutableStateOf without a custom Saver on configuration change.",
  "severity": "HIGH",
  "category": "compose-ui",
  "fixSteps": "1. Annotate state model with @Parcelize.\\n2. Pass custom listSaver or mapSaver to rememberSaveable.",
  "libraryAction": "add_rule",
  "libraryRuleTitle": "Compose rememberSaveable Missing Parcelable Saver",
  "libraryRuleSnippet": "@Parcelize data class EditorUiState(val filter: String) : Parcelable",
  "staleRuleIdsToPrune": null,
}
\`\`\`
Let me know if you need anything else.`;

const WINDOWS_OLLAMA_SETUP_SNIPPET = `setx OLLAMA_ORIGINS "*"
ollama pull gemma4:e2b
ollama serve`;

const WINDOWS_DEVINEHELP_RUN_SNIPPET = `npm install
npm run dev`;

const ADB_REVERSE_BRIDGE_SNIPPET = `adb devices
adb reverse tcp:11434 tcp:11434
adb reverse tcp:1234 tcp:1234
adb reverse tcp:3000 tcp:3000
adb reverse --list`;

export function JsonRescueLabView({
  onApplyToLibrary,
}: {
  onApplyToLibrary: (response: TriageResponse) => void;
}) {
  const [rawCandidate, setRawCandidate] = useState(SAMPLE_MESSY_GEMMA_OUTPUT);
  const [appliedNotice, setAppliedNotice] = useState(false);

  const rescued = useMemo(
    () => extractAndSanitizeTriageJson(rawCandidate),
    [rawCandidate]
  );

  return (
    <section className="max-w-6xl mx-auto space-y-5">
      <div className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-5">
        <h1 className="text-xl font-bold text-slate-900 dark:text-slate-100 tracking-tight">
          JSON Rescue Sandbox (<code className="font-mono text-base">extractAndSanitizeTriageJson</code>)
        </h1>
        <p className="mt-1 text-sm text-slate-600 dark:text-slate-400">
          Test malformed local Gemma 4 E2B completions containing markdown code fences, conversational preambles, trailing commas, uppercase enums, or non-array fields.
        </p>

        <div className="mt-5 grid grid-cols-1 lg:grid-cols-2 gap-5 items-stretch">
          <div className="flex flex-col">
            <label
              htmlFor="rescue-raw-input"
              className="text-xs font-semibold text-slate-800 dark:text-slate-200 mb-1.5"
            >
              Raw Untrusted Model Output
            </label>
            <textarea
              id="rescue-raw-input"
              rows={15}
              value={rawCandidate}
              onChange={(e) => setRawCandidate(e.target.value)}
              className="flex-1 w-full p-3.5 text-xs font-mono leading-relaxed bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500"
            />
          </div>

          <div className="flex flex-col justify-between border border-slate-200 dark:border-slate-800 rounded-lg p-4 bg-slate-50 dark:bg-slate-950 space-y-3">
            <div className="space-y-2">
              <div className="flex flex-wrap items-center gap-1.5 text-xs text-slate-600 dark:text-slate-400 tabular-nums">
                <span className="font-semibold text-slate-900 dark:text-slate-100">
                  Sanitized Schema Output
                </span>
                <span aria-hidden="true">·</span>
                <span>
                  Fences stripped: {rescued.rescuedFromFences ? 'Yes' : 'No'}
                </span>
                <span aria-hidden="true">·</span>
                <span>
                  Parse error fallback: {rescued.hadParseError ? 'Yes' : 'No'}
                </span>
              </div>

              {rescued.normalizedFields.length > 0 && (
                <p className="text-xs text-sky-700 dark:text-sky-300 font-mono">
                  Normalized fields: {rescued.normalizedFields.join(', ')}
                </p>
              )}

              <pre className="p-3 rounded-lg bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 text-xs font-mono text-slate-800 dark:text-slate-200 overflow-x-auto max-h-72">
                {JSON.stringify(rescued.data, null, 2)}
              </pre>
            </div>

            <div className="flex items-center justify-between gap-3 pt-2 border-t border-slate-200 dark:border-slate-800">
              <button
                type="button"
                onClick={() => setRawCandidate(SAMPLE_MESSY_GEMMA_OUTPUT)}
                className="text-xs font-medium text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200"
              >
                Reset Sample Payload
              </button>

              <button
                type="button"
                onClick={() => {
                  onApplyToLibrary(rescued.data);
                  setAppliedNotice(true);
                  setTimeout(() => setAppliedNotice(false), 2000);
                }}
                className="inline-flex items-center gap-1.5 px-3.5 py-2 text-xs font-semibold text-white bg-sky-600 hover:bg-sky-500 dark:bg-sky-500 dark:text-slate-950 rounded-lg transition-colors"
              >
                <Wrench className="w-3.5 h-3.5" aria-hidden="true" />
                <span>
                  {appliedNotice ? 'Upserted to Library' : 'Upsert Rescued Rule to Library'}
                </span>
              </button>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}

export function PromptAndSchemaView() {
  const [copiedKey, setCopiedKey] = useState<'prompt' | 'schema' | 'gbnf' | null>(null);
  const schemaString = useMemo(
    () => JSON.stringify(TARGET_JSON_SCHEMA_DOC, null, 2),
    []
  );
  const gbnfSchemaString = useMemo(
    () => JSON.stringify(OPENAI_STRICT_JSON_SCHEMA, null, 2),
    []
  );

  const copyText = async (text: string, key: 'prompt' | 'schema' | 'gbnf') => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedKey(key);
      setTimeout(() => setCopiedKey(null), 1800);
    } catch {
      // Ignore clipboard failures
    }
  };

  return (
    <section className="max-w-6xl mx-auto grid grid-cols-1 lg:grid-cols-2 gap-5 items-stretch">
      <div className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-5 flex flex-col">
        <div className="flex items-center justify-between gap-3 pb-3 border-b border-slate-200 dark:border-slate-800">
          <div>
            <h1 className="text-base font-bold text-slate-900 dark:text-slate-100">
              Hardened System Prompt
            </h1>
            <p className="text-xs text-slate-500 dark:text-slate-400">
              Pinned across Ollama, LM Studio, and Gemini API fallback
            </p>
          </div>
          <button
            type="button"
            onClick={() => copyText(HARDENED_SYSTEM_PROMPT, 'prompt')}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg whitespace-nowrap shrink-0"
          >
            {copiedKey === 'prompt' ? (
              <>
                <Check className="w-3.5 h-3.5 text-emerald-500" aria-hidden="true" />
                <span>Copied</span>
              </>
            ) : (
              <>
                <Copy className="w-3.5 h-3.5" aria-hidden="true" />
                <span>Copy Prompt</span>
              </>
            )}
          </button>
        </div>
        <pre className="mt-4 flex-1 p-3.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs font-mono leading-relaxed text-slate-800 dark:text-slate-200 whitespace-pre-wrap">
          {HARDENED_SYSTEM_PROMPT}
        </pre>
      </div>

      <div className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-5 flex flex-col space-y-4">
        <div>
          <div className="flex items-center justify-between gap-3 pb-3 border-b border-slate-200 dark:border-slate-800">
            <div>
              <h2 className="text-base font-bold text-slate-900 dark:text-slate-100">
                Target JSON Schema (Gemini + Local GBNF)
              </h2>
              <p className="text-xs text-slate-500 dark:text-slate-400">
                Enforced on Gemini via responseSchema and locally via strict json_schema
              </p>
            </div>
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                onClick={() => copyText(schemaString, 'schema')}
                className="inline-flex items-center gap-1 px-2.5 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg whitespace-nowrap shrink-0"
              >
                {copiedKey === 'schema' ? (
                  <>
                    <Check className="w-3.5 h-3.5 text-emerald-500" aria-hidden="true" />
                    <span>Copied</span>
                  </>
                ) : (
                  <>
                    <Copy className="w-3.5 h-3.5" aria-hidden="true" />
                    <span>Gemini Schema</span>
                  </>
                )}
              </button>

              <button
                type="button"
                onClick={() => copyText(gbnfSchemaString, 'gbnf')}
                className="inline-flex items-center gap-1 px-2.5 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg whitespace-nowrap shrink-0"
              >
                {copiedKey === 'gbnf' ? (
                  <>
                    <Check className="w-3.5 h-3.5 text-emerald-500" aria-hidden="true" />
                    <span>Copied</span>
                  </>
                ) : (
                  <>
                    <Copy className="w-3.5 h-3.5" aria-hidden="true" />
                    <span>Ollama GBNF</span>
                  </>
                )}
              </button>
            </div>
          </div>
          <pre className="mt-4 p-3.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs font-mono leading-relaxed text-slate-800 dark:text-slate-200 overflow-x-auto max-h-96">
            {gbnfSchemaString}
          </pre>
        </div>
      </div>
    </section>
  );
}

export function PixelParityView({ rules }: { rules: TriageRule[] }) {
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const portableJson = useMemo(() => exportTriageLibraryJson(rules), [rules]);

  const copyBlock = async (id: string, text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedId(id);
      setTimeout(() => setCopiedId(null), 1800);
    } catch {
      // Ignore clipboard error
    }
  };

  return (
    <section className="max-w-6xl mx-auto space-y-5">
      {/* Foolproof Step-by-Step Setup Checklist */}
      <div className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-5 space-y-4">
        <div className="pb-3 border-b border-slate-200 dark:border-slate-800">
          <h1 className="text-lg font-bold text-slate-900 dark:text-slate-100 tracking-tight">
            Step-by-Step Setup Guide: Windows PC &amp; Pixel 11
          </h1>
          <p className="mt-0.5 text-xs text-slate-500 dark:text-slate-400">
            Follow these 4 plain-English steps to connect local Gemma 4 E2B, live ADB crash capture, R8 deobfuscation, and two-way Pixel 11 sync.
          </p>
        </div>

        <ol className="grid grid-cols-1 lg:grid-cols-2 gap-6 text-xs text-slate-700 dark:text-slate-300">
          <li className="space-y-2">
            <div className="flex items-center justify-between gap-2">
              <span className="font-bold text-slate-900 dark:text-slate-100">
                Step 1. Install &amp; Start Local AI on Windows PC
              </span>
              <button
                type="button"
                onClick={() => copyBlock('step1', WINDOWS_OLLAMA_SETUP_SNIPPET)}
                className="inline-flex items-center gap-1 px-2.5 py-1 text-[11px] font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded"
              >
                {copiedId === 'step1' ? <Check className="w-3 h-3 text-emerald-500" /> : <Copy className="w-3 h-3" />}
                <span>{copiedId === 'step1' ? 'Copied' : 'Copy'}</span>
              </button>
            </div>
            <p className="leading-relaxed">
              Install Ollama from ollama.com, open Windows PowerShell, and run these 3 lines (quit Ollama from the bottom-right tray icon first if it is already running):
            </p>
            <pre className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 font-mono text-[11px] overflow-x-auto">
              {WINDOWS_OLLAMA_SETUP_SNIPPET}
            </pre>
          </li>

          <li className="space-y-2">
            <div className="flex items-center justify-between gap-2">
              <span className="font-bold text-slate-900 dark:text-slate-100">
                Step 2. Run Devinehelp Locally (For Live USB ADB)
              </span>
              <button
                type="button"
                onClick={() => copyBlock('step2', WINDOWS_DEVINEHELP_RUN_SNIPPET)}
                className="inline-flex items-center gap-1 px-2.5 py-1 text-[11px] font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded"
              >
                {copiedId === 'step2' ? <Check className="w-3 h-3 text-emerald-500" /> : <Copy className="w-3 h-3" />}
                <span>{copiedId === 'step2' ? 'Copied' : 'Copy'}</span>
              </button>
            </div>
            <p className="leading-relaxed">
              Download/unzip this project on your PC (with Node.js installed), open PowerShell inside the folder, run below, and open <code className="font-mono">http://localhost:3000</code>:
            </p>
            <pre className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 font-mono text-[11px] overflow-x-auto">
              {WINDOWS_DEVINEHELP_RUN_SNIPPET}
            </pre>
          </li>

          <li className="space-y-2 pt-3 border-t border-slate-200 dark:border-slate-800">
            <div className="flex items-center justify-between gap-2">
              <span className="font-bold text-slate-900 dark:text-slate-100">
                Step 3. Connect Your Pixel 11 via USB Cable
              </span>
              <button
                type="button"
                onClick={() => copyBlock('step3', ADB_REVERSE_BRIDGE_SNIPPET)}
                className="inline-flex items-center gap-1 px-2.5 py-1 text-[11px] font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded"
              >
                {copiedId === 'step3' ? <Check className="w-3 h-3 text-emerald-500" /> : <Copy className="w-3 h-3" />}
                <span>{copiedId === 'step3' ? 'Copied' : 'Copy'}</span>
              </button>
            </div>
            <p className="leading-relaxed">
              On Pixel 11: Settings → About phone → tap <strong>Build number</strong> 7 times → System → Developer options → turn on <strong>USB debugging</strong>. Plug into PC, tap <strong>Allow</strong> on phone, and run:
            </p>
            <pre className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 font-mono text-[11px] overflow-x-auto">
              {ADB_REVERSE_BRIDGE_SNIPPET}
            </pre>
          </li>

          <li className="space-y-2 pt-3 border-t border-slate-200 dark:border-slate-800">
            <span className="font-bold text-slate-900 dark:text-slate-100 block">
              Step 4. Open on Pixel 11, Turn On Sync &amp; Drop mapping.txt
            </span>
            <ul className="space-y-1.5 leading-relaxed list-disc pl-4">
              <li>
                <strong>Open on Pixel 11:</strong> Open Chrome on your phone and go to <code className="font-mono">http://localhost:3000</code>.
              </li>
              <li>
                <strong>Two-Way Sync:</strong> Click <strong>Sync</strong> in the Slim Triage Library and check <strong>Two-Way PC ↔ Pixel 11 Workspace Sync</strong> on both devices.
              </li>
              <li>
                <strong>Auto-Grab Crashes &amp; R8:</strong> Click <strong>Pull ADB Crash</strong> (or check <strong>Live Watch</strong>) on PC, and upload <code className="font-mono">app/build/outputs/mapping/release/mapping.txt</code> under <strong>R8 Mapping</strong> for release builds.
              </li>
            </ul>
          </li>
        </ol>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5 items-stretch">
        <div className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-5 flex flex-col">
          <div className="flex items-center justify-between gap-3 pb-3 border-b border-slate-200 dark:border-slate-800">
            <div>
              <h2 className="text-base font-bold text-slate-900 dark:text-slate-100">
                Pixel 11 Native Kotlin Room + Fingerprint Parity
              </h2>
              <p className="text-xs text-slate-500 dark:text-slate-400">
                FNV-1a crash fingerprinting, fuzzy Jaccard dedup, auto-pin, and 25-rule score math
              </p>
            </div>
            <button
              type="button"
              onClick={() => copyBlock('kotlin', PIXEL_11_KOTLIN_PARITY_CODE)}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg whitespace-nowrap shrink-0"
            >
              {copiedId === 'kotlin' ? (
                <>
                  <Check className="w-3.5 h-3.5 text-emerald-500" aria-hidden="true" />
                  <span>Copied Kotlin</span>
                </>
              ) : (
                <>
                  <Copy className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>Copy Kotlin Entity</span>
                </>
              )}
            </button>
          </div>
          <pre className="mt-4 flex-1 p-3.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs font-mono leading-relaxed text-slate-800 dark:text-slate-200 overflow-x-auto max-h-[500px]">
            {PIXEL_11_KOTLIN_PARITY_CODE}
          </pre>
        </div>

        <div className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-5 flex flex-col space-y-3">
          <div className="pb-3 border-b border-slate-200 dark:border-slate-800">
            <h2 className="text-base font-bold text-slate-900 dark:text-slate-100 tabular-nums">
              Live Portable <code className="font-mono">triage-library.json</code> ({rules.length} / 25 rules)
            </h2>
            <p className="text-xs text-slate-500 dark:text-slate-400">
              Includes deterministic crash-site <code className="font-mono">fingerprint</code> hashes for O(1) matching
            </p>
          </div>
          <pre className="flex-1 p-3.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 font-mono text-[11px] overflow-auto max-h-[500px]">
            {portableJson}
          </pre>
        </div>
      </div>
    </section>
  );
}
