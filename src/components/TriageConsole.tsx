import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Activity,
  AlertCircle,
  AlertTriangle,
  ChevronDown,
  ChevronUp,
  FileCode2,
  Moon,
  Play,
  Radio,
  RotateCcw,
  Settings2,
  ShieldAlert,
  Smartphone,
  Sparkles,
  Sun,
  Zap,
} from 'lucide-react';
import {
  PINNED_TEMPERATURE,
  type AntigravityModelId,
  type AntigravityTokenBudget,
  type InferenceConfig,
  type InferenceProviderId,
  type TriageResponse,
  type TriageRule,
} from '../types/triage';
import {
  ANTIGRAVITY_BUDGET_OPTIONS,
  ANTIGRAVITY_MODEL_OPTIONS,
} from '../lib/antigravity';
import { prepareLogInput, type WindowStrategy } from '../lib/guardrails';
import { findMatchingLibraryRules } from '../lib/triageLibrary';
import { LOG_PRESETS, type LogPreset } from '../lib/presets';
import {
  SAMPLE_R8_MAPPING_TEXT,
  type ParsedR8Mapping,
} from '../lib/r8Retrace';
import { captureAdbCrash } from '../lib/bridgeClient';
import {
  probeInferenceEndpoint,
  type AntigravityLiveProgress,
  type EndpointProbeResult,
  type TriageExecutionResult,
} from '../lib/inferenceClient';
import {
  EndpointSettingsDrawer,
  R8MappingDrawer,
} from './triage/EndpointAndR8Drawers';
import { RecentRunsStrip } from './triage/RecentRunsStrip';
import { DiagnosisResultCard } from './triage/DiagnosisResultCard';

interface TriageConsoleProps {
  rawInput: string;
  onChangeRawInput: (value: string) => void;
  trimToLast60Lines: boolean;
  onToggleTrimLines: (value: boolean) => void;
  windowStrategy: WindowStrategy;
  onChangeWindowStrategy: (strategy: WindowStrategy) => void;
  r8MappingText: string;
  parsedR8Mapping: ParsedR8Mapping;
  onChangeR8MappingText: (value: string) => void;
  explicitPruneRequest: boolean;
  onToggleExplicitPrune: (value: boolean) => void;
  autoApplyLibraryAction: boolean;
  onToggleAutoApplyLibrary: (value: boolean) => void;
  config: InferenceConfig;
  onUpdateConfig: (patch: Partial<InferenceConfig>) => void;
  rules: TriageRule[];
  onApplyKnownRuleMatch: (rule: TriageRule) => void;
  isRunning: boolean;
  antigravityProgress: AntigravityLiveProgress | null;
  errorMessage: string | null;
  validationError: string | null;
  lastExecution: TriageExecutionResult | null;
  recentRuns: TriageExecutionResult[];
  onSelectRecentRun: (run: TriageExecutionResult) => void;
  lastLibraryNotice: string | null;
  onRunTriage: (
    overrideProvider?: InferenceProviderId,
    escalationOpts?: {
      priorDiagnosis?: TriageResponse | null;
      followUpInstruction?: string | null;
      previousInteractionId?: string | null;
      environmentId?: string | null;
    }
  ) => void;
  onApplyTriageToLibrary: (response: TriageResponse, forceSaveAsRule?: boolean) => void;
  isDark: boolean;
  onToggleTheme: () => void;
}

const PROVIDERS: Array<{ id: InferenceProviderId; label: string }> = [
  { id: 'ollama', label: 'Ollama (11434)' },
  { id: 'gemini', label: 'Gemini Fallback' },
  { id: 'antigravity', label: 'Antigravity Agent' },
  { id: 'lmstudio', label: 'LM Studio (1234)' },
];

export function TriageConsole({
  rawInput,
  onChangeRawInput,
  trimToLast60Lines,
  onToggleTrimLines,
  windowStrategy,
  onChangeWindowStrategy,
  r8MappingText,
  parsedR8Mapping,
  onChangeR8MappingText,
  explicitPruneRequest,
  onToggleExplicitPrune,
  autoApplyLibraryAction,
  onToggleAutoApplyLibrary,
  config,
  onUpdateConfig,
  rules,
  onApplyKnownRuleMatch,
  isRunning,
  antigravityProgress,
  errorMessage,
  validationError,
  lastExecution,
  recentRuns,
  onSelectRecentRun,
  lastLibraryNotice,
  onRunTriage,
  onApplyTriageToLibrary,
  isDark,
  onToggleTheme,
}: TriageConsoleProps) {
  const [showEndpointSettings, setShowEndpointSettings] = useState(false);
  const [showR8Drawer, setShowR8Drawer] = useState(false);
  const [showGuardrailControls, setShowGuardrailControls] = useState(false);
  const [showSanitizedPreview, setShowSanitizedPreview] = useState(false);
  const [isProbing, setIsProbing] = useState(false);
  const [probeResult, setProbeResult] = useState<EndpointProbeResult | null>(null);

  const [isPullingAdb, setIsPullingAdb] = useState(false);
  const [liveAdbWatch, setLiveAdbWatch] = useState(false);
  const [adbNotice, setAdbNotice] = useState<{ ok: boolean; message: string } | null>(null);
  const lastAdbCapturedTextRef = useRef<string>('');

  const preparedPreview = useMemo(
    () =>
      prepareLogInput(rawInput, {
        trimToLast60Lines,
        windowStrategy,
        r8Mapping: parsedR8Mapping.classCount > 0 ? parsedR8Mapping : null,
      }),
    [rawInput, trimToLast60Lines, windowStrategy, parsedR8Mapping]
  );

  const instantMatches = useMemo(() => {
    if (explicitPruneRequest || !preparedPreview.sanitizedText) return [];
    return findMatchingLibraryRules(
      preparedPreview.sanitizedText,
      rules,
      1,
      preparedPreview.crashFingerprint
    );
  }, [
    preparedPreview.sanitizedText,
    preparedPreview.crashFingerprint,
    rules,
    explicitPruneRequest,
  ]);

  const handleSelectPreset = (preset: LogPreset) => {
    if (preset.recommendsSampleR8Mapping && parsedR8Mapping.classCount === 0) {
      onChangeR8MappingText(SAMPLE_R8_MAPPING_TEXT);
    }
    onChangeRawInput(preset.rawLog);
    onToggleExplicitPrune(Boolean(preset.explicitPrune));
  };

  const handlePullAdbCrash = async (isBackgroundPoll: boolean = false) => {
    if (!isBackgroundPoll) setIsPullingAdb(true);
    try {
      const res = await captureAdbCrash();
      if (!res.ok) {
        setAdbNotice({
          ok: false,
          message: res.error || 'Unable to capture ADB crash log.',
        });
        if (res.adbInstalled === false) {
          setLiveAdbWatch(false);
        }
        return;
      }

      if (res.empty || !res.rawLog) {
        if (!isBackgroundPoll) {
          setAdbNotice({
            ok: true,
            message: `Connected to ${res.device?.model || 'Android device'} — crash buffer is currently clean.`,
          });
        }
        return;
      }

      if (res.rawLog !== lastAdbCapturedTextRef.current || !isBackgroundPoll) {
        lastAdbCapturedTextRef.current = res.rawLog;
        onChangeRawInput(res.rawLog);
        onToggleExplicitPrune(false);
        setAdbNotice({
          ok: true,
          message: `Captured live Logcat slice from ${res.device?.model || 'device'} (${res.device?.serial || 'usb'}).`,
        });
      }
    } finally {
      if (!isBackgroundPoll) setIsPullingAdb(false);
    }
  };

  useEffect(() => {
    if (!liveAdbWatch) return;
    void handlePullAdbCrash(true);
    const interval = setInterval(() => {
      void handlePullAdbCrash(true);
    }, 4000);
    return () => clearInterval(interval);
  }, [liveAdbWatch]);

  const handleProbeEndpoint = async () => {
    setIsProbing(true);
    try {
      const res = await probeInferenceEndpoint(config);
      setProbeResult(res);
    } finally {
      setIsProbing(false);
    }
  };

  return (
    <section
      aria-labelledby="triage-console-heading"
      className="flex flex-col gap-5"
    >
      {/* Workspace Toolbar & Provider Selection */}
      <div className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3 pb-4 border-b border-slate-200 dark:border-slate-800">
          <div>
            <h1
              id="triage-console-heading"
              className="text-lg font-bold text-slate-900 dark:text-slate-100 tracking-tight"
            >
              Android Logcat, R8 &amp; AI Triage Console
            </h1>
            <p className="mt-0.5 text-xs text-slate-500 dark:text-slate-400 tabular-nums">
              {config.provider === 'antigravity'
                ? `Antigravity (${config.antigravityModel} · ${Number(config.antigravityMaxTokens).toLocaleString()} token cap) · R8 Retrace & Fingerprinting`
                : `Target ${config.localModel} · Temp ${PINNED_TEMPERATURE.toFixed(2)} · GBNF JSON Schema · R8 Retrace & Fingerprinting`}
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={handleProbeEndpoint}
              disabled={isProbing}
              className="inline-flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 disabled:opacity-50 rounded-lg transition-colors whitespace-nowrap shrink-0"
            >
              <Activity className="w-3.5 h-3.5 text-sky-600 dark:text-sky-400" aria-hidden="true" />
              <span>{isProbing ? 'Probing...' : 'Test Connection'}</span>
            </button>

            <button
              type="button"
              onClick={() => {
                setShowR8Drawer((prev) => !prev);
                setShowEndpointSettings(false);
              }}
              aria-expanded={showR8Drawer}
              className={`inline-flex items-center gap-1.5 px-3 py-2 text-xs font-medium rounded-lg transition-colors whitespace-nowrap shrink-0 tabular-nums ${
                parsedR8Mapping.classCount > 0
                  ? 'text-sky-800 dark:text-sky-200 bg-sky-100/80 dark:bg-sky-950/60 hover:bg-sky-200/80 dark:hover:bg-sky-900/60'
                  : 'text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700'
              }`}
            >
              <FileCode2 className="w-3.5 h-3.5" aria-hidden="true" />
              <span>
                R8 Mapping
                {parsedR8Mapping.classCount > 0 ? ` (${parsedR8Mapping.classCount})` : ''}
              </span>
            </button>

            <button
              type="button"
              onClick={() => {
                setShowEndpointSettings((prev) => !prev);
                setShowR8Drawer(false);
              }}
              aria-expanded={showEndpointSettings}
              className="inline-flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg transition-colors whitespace-nowrap shrink-0"
            >
              <Settings2 className="w-3.5 h-3.5" aria-hidden="true" />
              <span>Endpoints</span>
            </button>

            <button
              type="button"
              onClick={onToggleTheme}
              aria-label={isDark ? 'Switch to light theme' : 'Switch to dark theme'}
              className="inline-flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg transition-colors whitespace-nowrap shrink-0"
            >
              {isDark ? (
                <>
                  <Sun className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>Light</span>
                </>
              ) : (
                <>
                  <Moon className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>Dark</span>
                </>
              )}
            </button>
          </div>
        </div>

        {/* Segmented Inference Target Selector */}
        <div className="mt-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
          <div
            role="group"
            aria-label="Inference target provider"
            className="inline-flex items-center gap-1 p-1 bg-slate-100 dark:bg-slate-950 border border-slate-200/80 dark:border-slate-800 rounded-lg overflow-x-auto"
          >
            {PROVIDERS.map((p) => {
              const active = config.provider === p.id;
              return (
                <button
                  key={p.id}
                  type="button"
                  onClick={() => {
                    onUpdateConfig({ provider: p.id });
                    setProbeResult(null);
                  }}
                  aria-pressed={active}
                  className={`px-3 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 ${
                    active
                      ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-xs'
                      : 'text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200'
                  }`}
                >
                  {p.label}
                </button>
              );
            })}
          </div>

          {config.provider === 'antigravity' ? (
            <div className="flex flex-wrap items-center gap-2">
              <label htmlFor="antigravity-model-select" className="sr-only">
                Antigravity model tier
              </label>
              <select
                id="antigravity-model-select"
                value={config.antigravityModel}
                onChange={(e) =>
                  onUpdateConfig({
                    antigravityModel: e.target.value as AntigravityModelId,
                  })
                }
                className="px-2.5 py-1.5 text-xs font-medium bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-800 dark:text-slate-200 focus:outline-none focus:ring-2 focus:ring-sky-500"
              >
                {ANTIGRAVITY_MODEL_OPTIONS.map((m) => (
                  <option key={m.id} value={m.id}>
                    {m.label}
                  </option>
                ))}
              </select>

              <label htmlFor="antigravity-budget-select" className="sr-only">
                Antigravity token budget cap
              </label>
              <select
                id="antigravity-budget-select"
                value={config.antigravityMaxTokens}
                onChange={(e) =>
                  onUpdateConfig({
                    antigravityMaxTokens: e.target.value as AntigravityTokenBudget,
                  })
                }
                className="px-2.5 py-1.5 text-xs font-mono tabular-nums bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-800 dark:text-slate-200 focus:outline-none focus:ring-2 focus:ring-sky-500"
              >
                {ANTIGRAVITY_BUDGET_OPTIONS.map((b) => (
                  <option key={b.id} value={b.id}>
                    {b.label}
                  </option>
                ))}
              </select>
            </div>
          ) : (
            config.provider !== 'gemini' && (
              <label className="inline-flex items-center gap-2 text-xs text-slate-600 dark:text-slate-300 cursor-pointer select-none whitespace-nowrap">
                <input
                  type="checkbox"
                  checked={config.autoFallbackToGemini}
                  onChange={(e) =>
                    onUpdateConfig({ autoFallbackToGemini: e.target.checked })
                  }
                  className="w-4 h-4 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500"
                />
                <span>Auto-fallback to Gemini API if local offline</span>
              </label>
            )
          )}
        </div>

        {probeResult && (
          <p
            role="status"
            className={`mt-2.5 text-xs font-medium tabular-nums ${
              probeResult.ok
                ? 'text-emerald-700 dark:text-emerald-400'
                : 'text-amber-700 dark:text-amber-300'
            }`}
          >
            {probeResult.ok ? 'Endpoint ready: ' : 'Preflight notice: '}
            {probeResult.detail}
          </p>
        )}

        {showR8Drawer && (
          <R8MappingDrawer
            r8MappingText={r8MappingText}
            parsedR8Mapping={parsedR8Mapping}
            onChangeR8MappingText={onChangeR8MappingText}
          />
        )}

        {showEndpointSettings && (
          <EndpointSettingsDrawer config={config} onUpdateConfig={onUpdateConfig} />
        )}

        {/* Preset Loader & Live ADB Crash Capture Strip */}
        <div className="mt-4 pt-4 border-t border-slate-200 dark:border-slate-800">
          <div className="flex flex-wrap items-center justify-between gap-2 mb-2">
            <span className="text-xs font-medium text-slate-600 dark:text-slate-400">
              Load sample trace or capture live USB / Wireless ADB crash
            </span>

            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                onClick={() => handlePullAdbCrash(false)}
                disabled={isPullingAdb}
                className="inline-flex items-center gap-1.5 px-2.5 py-1 text-xs font-medium text-slate-800 dark:text-slate-200 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 disabled:opacity-50 rounded-md transition-colors whitespace-nowrap shrink-0"
              >
                <Smartphone className="w-3.5 h-3.5 text-sky-600 dark:text-sky-400" aria-hidden="true" />
                <span>{isPullingAdb ? 'Pulling ADB...' : 'Pull ADB Crash'}</span>
              </button>

              <label className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-600 dark:text-slate-300 cursor-pointer select-none whitespace-nowrap">
                <input
                  type="checkbox"
                  checked={liveAdbWatch}
                  onChange={(e) => setLiveAdbWatch(e.target.checked)}
                  className="w-3.5 h-3.5 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500"
                />
                <Radio className="w-3 h-3 text-sky-600 dark:text-sky-400" aria-hidden="true" />
                <span>Live Watch (4s)</span>
              </label>

              <button
                type="button"
                onClick={() => {
                  onChangeRawInput('');
                  onToggleExplicitPrune(false);
                }}
                className="inline-flex items-center gap-1 text-xs font-medium text-slate-500 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-200 transition-colors whitespace-nowrap shrink-0"
              >
                <RotateCcw className="w-3 h-3" aria-hidden="true" />
                <span>Clear input</span>
              </button>
            </div>
          </div>

          {adbNotice && (
            <p
              role="status"
              className={`mb-2 text-xs font-medium ${
                adbNotice.ok
                  ? 'text-emerald-700 dark:text-emerald-400'
                  : 'text-amber-700 dark:text-amber-300'
              }`}
            >
              {adbNotice.message}
            </p>
          )}

          <div className="flex flex-wrap gap-1.5">
            {LOG_PRESETS.map((preset) => (
              <button
                key={preset.id}
                type="button"
                onClick={() => handleSelectPreset(preset)}
                className="px-2.5 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800/90 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-md transition-colors whitespace-nowrap shrink-0"
              >
                {preset.label}
              </button>
            ))}
          </div>
        </div>

        {/* Logcat Textarea & Progressive Disclosure Guardrail Controls */}
        <div className="mt-4">
          <div className="flex flex-wrap items-center justify-between gap-2 mb-1.5">
            <label
              htmlFor="logcat-input"
              className="text-xs font-semibold text-slate-800 dark:text-slate-200"
            >
              Pasted Logcat, Gradle/R8 Output, or Library Prune Prompt
            </label>

            <button
              type="button"
              onClick={() => setShowGuardrailControls((prev) => !prev)}
              aria-expanded={showGuardrailControls}
              className="inline-flex items-center gap-1 px-2 py-1 text-[11px] font-medium text-slate-600 dark:text-slate-300 bg-slate-100 dark:bg-slate-800/80 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-md transition-colors whitespace-nowrap"
            >
              <span>
                Guardrails (
                {trimToLast60Lines
                  ? windowStrategy === 'anchor_smart'
                    ? 'Anchor-Smart'
                    : 'Tail-60'
                  : 'Full'}
                {explicitPruneRequest ? ' · Prune' : ''})
              </span>
              {showGuardrailControls ? (
                <ChevronUp className="w-3 h-3" aria-hidden="true" />
              ) : (
                <ChevronDown className="w-3 h-3" aria-hidden="true" />
              )}
            </button>
          </div>

          {showGuardrailControls && (
            <div className="mb-2 p-2.5 rounded-lg border border-slate-200 dark:border-slate-800 bg-slate-50/80 dark:bg-slate-950/70 flex flex-wrap items-center gap-3 text-xs text-slate-600 dark:text-slate-400">
              <label className="inline-flex items-center gap-1.5 cursor-pointer select-none whitespace-nowrap">
                <input
                  type="checkbox"
                  checked={trimToLast60Lines}
                  onChange={(e) => onToggleTrimLines(e.target.checked)}
                  className="w-3.5 h-3.5 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500"
                />
                <span>60-line cap</span>
              </label>

              {trimToLast60Lines && (
                <div
                  role="group"
                  aria-label="60-line windowing strategy"
                  className="inline-flex items-center gap-0.5 p-0.5 bg-slate-100 dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-md"
                >
                  <button
                    type="button"
                    onClick={() => onChangeWindowStrategy('anchor_smart')}
                    aria-pressed={windowStrategy === 'anchor_smart'}
                    className={`px-2 py-0.5 text-[11px] font-medium rounded transition-colors whitespace-nowrap ${
                      windowStrategy === 'anchor_smart'
                        ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-2xs'
                        : 'text-slate-500 hover:text-slate-800 dark:hover:text-slate-300'
                    }`}
                  >
                    Anchor-Smart
                  </button>
                  <button
                    type="button"
                    onClick={() => onChangeWindowStrategy('tail_only')}
                    aria-pressed={windowStrategy === 'tail_only'}
                    className={`px-2 py-0.5 text-[11px] font-medium rounded transition-colors whitespace-nowrap ${
                      windowStrategy === 'tail_only'
                        ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-2xs'
                        : 'text-slate-500 hover:text-slate-800 dark:hover:text-slate-300'
                    }`}
                  >
                    Tail-Only
                  </button>
                </div>
              )}

              <label className="inline-flex items-center gap-1.5 cursor-pointer select-none whitespace-nowrap">
                <input
                  type="checkbox"
                  checked={explicitPruneRequest}
                  onChange={(e) => onToggleExplicitPrune(e.target.checked)}
                  className="w-3.5 h-3.5 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500"
                />
                <span>Explicit stale prune</span>
              </label>
            </div>
          )}

          <textarea
            id="logcat-input"
            rows={9}
            value={rawInput}
            onChange={(e) => onChangeRawInput(e.target.value)}
            placeholder="Paste AndroidRuntime FATAL EXCEPTION stack trace, obfuscated R8 crash, or Gradle task failure..."
            className="w-full p-3.5 text-xs font-mono leading-relaxed bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 placeholder:text-slate-400 dark:placeholder:text-slate-600 focus:outline-none focus:ring-2 focus:ring-sky-500 resize-y"
          />
        </div>

        {/* Live prepareLogInput Guardrail, R8 Retrace & Fingerprint Telemetry */}
        <div className="mt-3 flex flex-wrap items-center justify-between gap-2 text-xs text-slate-500 dark:text-slate-400 tabular-nums">
          <p className="leading-relaxed">
            <span>
              Lines: {preparedPreview.keptLineCount} / {preparedPreview.originalLineCount}
            </span>{' '}
            <span className="whitespace-nowrap">
              ·{' '}
              <span
                className={
                  preparedPreview.wasCharTruncated
                    ? 'text-amber-600 dark:text-amber-400 font-medium'
                    : ''
                }
              >
                Chars: {preparedPreview.finalChars.toLocaleString()} / 2,000
              </span>
            </span>{' '}
            <span className="whitespace-nowrap">
              · ~{preparedPreview.estimatedTokens} tokens
            </span>
            {(preparedPreview.retraceFramesRemapped > 0 ||
              preparedPreview.retraceClassesRemapped > 0) && (
              <>
                {' '}
                <span className="whitespace-nowrap text-emerald-700 dark:text-emerald-400 font-medium">
                  · R8 retraced ({preparedPreview.retraceFramesRemapped} frame
                  {preparedPreview.retraceFramesRemapped === 1 ? '' : 's'},{' '}
                  {preparedPreview.retraceClassesRemapped} class
                  {preparedPreview.retraceClassesRemapped === 1 ? '' : 'es'})
                </span>
              </>
            )}
            {preparedPreview.crashFingerprint && (
              <>
                {' '}
                <span className="whitespace-nowrap font-mono text-slate-700 dark:text-slate-300">
                  · {preparedPreview.crashFingerprint.hash}
                </span>
              </>
            )}
            {preparedPreview.windowModeUsed === 'anchor_window' && (
              <>
                {' '}
                <span className="whitespace-nowrap text-sky-700 dark:text-sky-400 font-medium">
                  · Anchor window rescued ({preparedPreview.matchedAnchors.join(', ')})
                </span>
              </>
            )}
            {preparedPreview.strippedBoilerplateCount > 0 && (
              <>
                {' '}
                <span className="whitespace-nowrap text-emerald-700 dark:text-emerald-400">
                  · {preparedPreview.strippedBoilerplateCount} boilerplate line
                  {preparedPreview.strippedBoilerplateCount === 1 ? '' : 's'} stripped
                </span>
              </>
            )}
            <span
              className={`whitespace-nowrap font-medium ${
                preparedPreview.phiRedactionCount > 0
                  ? 'text-amber-700 dark:text-amber-300'
                  : 'text-emerald-700 dark:text-emerald-400'
              }`}
            >
              {' '}
              · Zero-PHI:{' '}
              {preparedPreview.phiRedactionCount > 0
                ? `${preparedPreview.phiRedactionCount} scrubbed (${preparedPreview.phiRuleIds.join(', ')})`
                : 'Clean'}
            </span>
          </p>

          <button
            type="button"
            onClick={() => setShowSanitizedPreview((prev) => !prev)}
            aria-expanded={showSanitizedPreview}
            className="inline-flex items-center gap-1 text-xs font-medium text-slate-600 dark:text-slate-300 hover:text-sky-600 dark:hover:text-sky-400 transition-colors whitespace-nowrap shrink-0"
          >
            <span>Inspect sanitized payload</span>
            {showSanitizedPreview ? (
              <ChevronUp className="w-3.5 h-3.5" aria-hidden="true" />
            ) : (
              <ChevronDown className="w-3.5 h-3.5" aria-hidden="true" />
            )}
          </button>
        </div>

        {/* 0ms Pre-Triage Instant Known Library Match Hint */}
        {instantMatches.length > 0 && (
          <div
            role="region"
            aria-label="Instant local library match"
            className="mt-3 p-3 rounded-lg border border-sky-200 dark:border-sky-900/70 bg-sky-50/70 dark:bg-sky-950/25 flex flex-col sm:flex-row sm:items-center sm:justify-between gap-2.5"
          >
            <div className="min-w-0 flex-1">
              <p className="text-xs font-semibold text-slate-900 dark:text-slate-100 flex items-start sm:items-center gap-1.5">
                <Sparkles className="w-3.5 h-3.5 text-sky-600 dark:text-sky-400 shrink-0 mt-0.5 sm:mt-0" aria-hidden="true" />
                <span className="sm:truncate">
                  Known Library Match: {instantMatches[0].rule.title}
                </span>
              </p>
              <p className="mt-0.5 text-[11px] text-slate-600 dark:text-slate-400 tabular-nums">
                {instantMatches[0].matchSource === 'fingerprint'
                  ? `100% O(1) crash-site fingerprint match (${instantMatches[0].matchedTokens[0]})`
                  : `${Math.round(instantMatches[0].coverage * 100)}% signature overlap (${instantMatches[0].matchedTokens.join(', ')})`}{' '}
                · 0 ms local lookup · {instantMatches[0].rule.hitCount} prior hit
                {instantMatches[0].rule.hitCount === 1 ? '' : 's'}
              </p>
            </div>

            <button
              type="button"
              onClick={() => onApplyKnownRuleMatch(instantMatches[0].rule)}
              className="inline-flex items-center justify-center gap-1.5 px-3 py-1.5 text-xs font-semibold text-sky-800 dark:text-sky-200 bg-white dark:bg-slate-900 border border-sky-300 dark:border-sky-800 hover:bg-sky-100/60 dark:hover:bg-slate-800 rounded-lg transition-colors whitespace-nowrap shrink-0 self-start sm:self-auto"
            >
              <Zap className="w-3.5 h-3.5 text-sky-600 dark:text-sky-400" aria-hidden="true" />
              <span>Use Known Rule (+1 Hit)</span>
            </button>
          </div>
        )}

        {preparedPreview.strippedInjectionLines.length > 0 && (
          <div
            role="status"
            className="mt-3 p-3 rounded-lg border border-amber-300/70 dark:border-amber-800/80 bg-amber-50/70 dark:bg-amber-950/30 text-xs text-amber-900 dark:text-amber-200 flex items-start gap-2.5"
          >
            <ShieldAlert className="w-4 h-4 text-amber-600 dark:text-amber-400 shrink-0 mt-0.5" aria-hidden="true" />
            <div>
              <p className="font-semibold">
                Injection guardrail stripped {preparedPreview.strippedInjectionLines.length}{' '}
                untrusted instruction line
                {preparedPreview.strippedInjectionLines.length === 1 ? '' : 's'}
              </p>
              <p className="mt-0.5 text-amber-800/90 dark:text-amber-300/80 font-mono text-[11px] break-all">
                Removed: {preparedPreview.strippedInjectionLines.join(' | ')}
              </p>
            </div>
          </div>
        )}

        {showSanitizedPreview && (
          <div className="mt-3 p-3 rounded-lg border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-950">
            <p className="text-xs font-medium text-slate-700 dark:text-slate-300 mb-1.5">
              Sanitized Input Sent by <code className="font-mono">prepareLogInput()</code> (
              {preparedPreview.windowModeUsed}
              {preparedPreview.crashFingerprint
                ? ` · ${preparedPreview.crashFingerprint.signature}`
                : ''}
              )
            </p>
            <pre className="text-[11px] font-mono text-slate-700 dark:text-slate-300 whitespace-pre-wrap break-words max-h-48 overflow-y-auto">
              {preparedPreview.sanitizedText || '(empty input)'}
            </pre>
          </div>
        )}

        {validationError && (
          <div
            role="alert"
            className="mt-3 p-3 rounded-lg border border-red-300 dark:border-red-900 bg-red-50 dark:bg-red-950/40 text-xs text-red-800 dark:text-red-200 flex items-center gap-2"
          >
            <AlertCircle className="w-4 h-4 text-red-600 dark:text-red-400 shrink-0" aria-hidden="true" />
            <span>{validationError}</span>
          </div>
        )}

        {/* Primary Action Row */}
        <div className="mt-4 pt-4 border-t border-slate-200 dark:border-slate-800 flex flex-wrap items-center justify-between gap-3">
          <label className="inline-flex items-center gap-2 text-xs text-slate-600 dark:text-slate-300 cursor-pointer select-none">
            <input
              type="checkbox"
              checked={autoApplyLibraryAction}
              onChange={(e) => onToggleAutoApplyLibrary(e.target.checked)}
              className="w-4 h-4 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500"
            />
            <span>Auto-apply library actions (fingerprint + fuzzy dedup · cap = 25)</span>
          </label>

          <button
            type="button"
            disabled={isRunning}
            onClick={() => onRunTriage()}
            className="inline-flex items-center justify-center gap-2 px-5 py-2.5 text-sm font-semibold text-white bg-slate-900 hover:bg-slate-800 dark:bg-sky-500 dark:text-slate-950 dark:hover:bg-sky-400 disabled:opacity-50 rounded-lg transition-colors whitespace-nowrap shrink-0 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-500"
          >
            <Play className="w-4 h-4 shrink-0" aria-hidden="true" />
            <span>
              {isRunning
                ? antigravityProgress
                  ? 'Antigravity Verifying...'
                  : 'Triaging Log...'
                : config.provider === 'antigravity'
                  ? 'Run Antigravity Triage'
                  : 'Run Triage'}
            </span>
          </button>
        </div>
      </div>

      {/* Triage Result Surface */}
      <div
        aria-live="polite"
        className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 p-4 sm:p-5 space-y-4"
      >
        {!isRunning && (
          <RecentRunsStrip
            recentRuns={recentRuns}
            activeRunId={lastExecution?.id ?? null}
            onSelectRun={onSelectRecentRun}
          />
        )}

        {isRunning ? (
          antigravityProgress ? (
            <div
              className="space-y-3 py-1"
              role="status"
              aria-label="Antigravity live verification progress"
            >
              <div className="flex items-center gap-2 text-xs font-semibold text-sky-700 dark:text-sky-300">
                <Sparkles className="w-4 h-4 animate-pulse shrink-0" aria-hidden="true" />
                <span>{antigravityProgress.message}</span>
              </div>

              {antigravityProgress.liveSteps.length > 0 && (
                <ol className="space-y-1.5 text-xs font-mono text-slate-600 dark:text-slate-300 tabular-nums">
                  {antigravityProgress.liveSteps.map((step) => (
                    <li key={step.index} className="flex items-start gap-2">
                      <span className="text-sky-600 dark:text-sky-400 shrink-0">
                        0{step.index}.
                      </span>
                      <span>{step.label}</span>
                    </li>
                  ))}
                </ol>
              )}

              {antigravityProgress.streamPreview ? (
                <pre className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-[11px] font-mono text-slate-600 dark:text-slate-400 whitespace-pre-wrap break-words max-h-36 overflow-y-auto">
                  {antigravityProgress.streamPreview}
                </pre>
              ) : (
                <div className="space-y-2 pt-1">
                  <div className="h-4 w-3/4 bg-slate-100 dark:bg-slate-800/70 rounded animate-pulse" />
                  <div className="h-8 w-full bg-slate-100 dark:bg-slate-800/50 rounded animate-pulse" />
                </div>
              )}
            </div>
          ) : (
            <div className="space-y-3 py-2" role="status" aria-label="Running triage inference">
              <div className="h-4 w-56 bg-slate-200 dark:bg-slate-800 rounded animate-pulse" />
              <div className="h-5 w-full bg-slate-100 dark:bg-slate-800/70 rounded animate-pulse" />
              <div className="h-5 w-4/5 bg-slate-100 dark:bg-slate-800/70 rounded animate-pulse" />
              <div className="pt-2 space-y-2">
                <div className="h-8 w-full bg-slate-100 dark:bg-slate-800/50 rounded animate-pulse" />
                <div className="h-8 w-full bg-slate-100 dark:bg-slate-800/50 rounded animate-pulse" />
              </div>
            </div>
          )
        ) : errorMessage ? (
          <div role="alert" className="space-y-3">
            <div className="flex items-start gap-2.5 text-red-700 dark:text-red-300">
              <AlertTriangle className="w-5 h-5 shrink-0 mt-0.5" aria-hidden="true" />
              <div className="space-y-1">
                <h2 className="text-sm font-bold">Inference Request Failed</h2>
                <p className="text-xs text-slate-700 dark:text-slate-300 leading-relaxed">
                  {errorMessage}
                </p>
              </div>
            </div>
            <div className="flex flex-wrap items-center gap-2 pt-1">
              {config.provider !== 'antigravity' && (
                <button
                  type="button"
                  onClick={() => onRunTriage('antigravity')}
                  className="px-3.5 py-2 text-xs font-semibold text-white bg-slate-900 hover:bg-slate-800 dark:bg-sky-500 dark:text-slate-950 dark:hover:bg-sky-400 rounded-lg transition-colors whitespace-nowrap shrink-0"
                >
                  Run with Antigravity Agent
                </button>
              )}
              {config.provider !== 'gemini' && (
                <button
                  type="button"
                  onClick={() => onRunTriage('gemini')}
                  className="px-3.5 py-2 text-xs font-semibold text-slate-800 dark:text-slate-200 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg transition-colors whitespace-nowrap shrink-0"
                >
                  Retry with Fast Gemini Schema
                </button>
              )}
            </div>
          </div>
        ) : lastExecution ? (
          <DiagnosisResultCard
            execution={lastExecution}
            config={config}
            isRunning={isRunning}
            lastLibraryNotice={lastLibraryNotice}
            onRunTriage={onRunTriage}
            onApplyTriageToLibrary={onApplyTriageToLibrary}
          />
        ) : (
          <div className="py-6 text-center space-y-2">
            <h2 className="text-sm font-semibold text-slate-800 dark:text-slate-200">
              Ready for Deterministic Android Triage &amp; Local/Cloud AI
            </h2>
            <p className="text-xs text-slate-500 dark:text-slate-400 max-w-md mx-auto leading-relaxed">
              Apply a 0 ms local crash-fingerprint match for free, run private local triage via Ollama Gemma 4 E2B, or escalate to Gemini / Antigravity for verified Kotlin patches.
            </p>
          </div>
        )}
      </div>
    </section>
  );
}
