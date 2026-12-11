import { useEffect, useMemo, useRef, useState } from 'react';
import {
  DEFAULT_ANTIGRAVITY_MAX_TOKENS,
  DEFAULT_ANTIGRAVITY_MODEL,
  DEFAULT_LM_STUDIO_URL,
  DEFAULT_LOCAL_MODEL,
  DEFAULT_OLLAMA_URL,
  MAX_LIBRARY_RULES,
  PINNED_TEMPERATURE,
  type InferenceConfig,
  type InferenceProviderId,
  type TriageResponse,
  type TriageRule,
} from './types/triage';
import {
  LIBRARY_STORAGE_KEY,
  applyTriageResponseToLibrary,
  exportTriageLibraryJson,
  importTriageLibraryJson,
  pruneStaleRules,
  recordRuleHit,
  sortRulesByPriority,
  toggleRulePin,
  upsertTriageRule,
  type UpsertRuleInput,
} from './lib/triageLibrary';
import { generateAgentsPlaybookMarkdown } from './lib/antigravity';
import { prepareLogInput, type WindowStrategy } from './lib/guardrails';
import { parseR8Mapping } from './lib/r8Retrace';
import { LOG_PRESETS, createInitialSeedRules } from './lib/presets';
import {
  runTriageInference,
  type AntigravityLiveProgress,
  type TriageExecutionResult,
} from './lib/inferenceClient';
import {
  pickLocalRepoJsonHandle,
  pullWorkspaceLibrarySync,
  pushWorkspaceLibrarySync,
  readRulesFromRepoHandle,
  syncAntigravityPlaybookToWorkspace,
  writeRulesToRepoHandle,
  type LocalRepoFileHandle,
} from './lib/bridgeClient';
import { TopNav, type ActiveNavSection } from './components/TopNav';
import { TriageConsole } from './components/TriageConsole';
import { LibraryPane } from './components/LibraryPane';
import {
  JsonRescueLabView,
  PixelParityView,
  PromptAndSchemaView,
} from './components/ReferenceViews';

type MobileWorkspaceTab = 'triage' | 'library' | 'rescue_lab' | 'pixel_parity';

const CONFIG_STORAGE_KEY = 'android_triage_copilot_config_v1';
const THEME_STORAGE_KEY = 'android_triage_copilot_theme_v1';
const WORKSPACE_SYNC_STORAGE_KEY = 'android_triage_copilot_ws_sync_v1';
const MAX_RECENT_RUNS = 5;

function loadInitialRules(): TriageRule[] {
  try {
    const saved = localStorage.getItem(LIBRARY_STORAGE_KEY);
    if (saved) {
      const parsed = importTriageLibraryJson(saved, [], 'replace');
      return parsed.rules;
    }
  } catch {
    // Fall through to seed rules if localStorage is corrupted
  }
  return sortRulesByPriority(createInitialSeedRules());
}

function loadInitialConfig(): InferenceConfig {
  try {
    const saved = localStorage.getItem(CONFIG_STORAGE_KEY);
    if (saved) {
      const parsed = JSON.parse(saved) as Partial<InferenceConfig>;
      return {
        provider:
          parsed.provider === 'ollama' ||
          parsed.provider === 'lmstudio' ||
          parsed.provider === 'gemini' ||
          parsed.provider === 'antigravity'
            ? parsed.provider
            : 'ollama',
        ollamaUrl: parsed.ollamaUrl || DEFAULT_OLLAMA_URL,
        lmStudioUrl: parsed.lmStudioUrl || DEFAULT_LM_STUDIO_URL,
        localModel: parsed.localModel || DEFAULT_LOCAL_MODEL,
        temperature: PINNED_TEMPERATURE,
        autoFallbackToGemini: parsed.autoFallbackToGemini ?? true,
        useStrictJsonSchema: parsed.useStrictJsonSchema ?? true,
        antigravityModel:
          parsed.antigravityModel === 'gemini-4-hydrogen' ||
          parsed.antigravityModel === 'gemini-4-neon' ||
          parsed.antigravityModel === 'gemini-4-carbon'
            ? parsed.antigravityModel
            : DEFAULT_ANTIGRAVITY_MODEL,
        antigravityMaxTokens:
          parsed.antigravityMaxTokens === '60000' ||
          parsed.antigravityMaxTokens === '120000' ||
          parsed.antigravityMaxTokens === '250000'
            ? parsed.antigravityMaxTokens
            : DEFAULT_ANTIGRAVITY_MAX_TOKENS,
      };
    }
  } catch {
    // Ignore storage read issues
  }
  return {
    provider: 'ollama',
    ollamaUrl: DEFAULT_OLLAMA_URL,
    lmStudioUrl: DEFAULT_LM_STUDIO_URL,
    localModel: DEFAULT_LOCAL_MODEL,
    temperature: PINNED_TEMPERATURE,
    autoFallbackToGemini: true,
    useStrictJsonSchema: true,
    antigravityModel: DEFAULT_ANTIGRAVITY_MODEL,
    antigravityMaxTokens: DEFAULT_ANTIGRAVITY_MAX_TOKENS,
  };
}

export default function App() {
  const [isDark, setIsDark] = useState<boolean>(() => {
    try {
      const stored = localStorage.getItem(THEME_STORAGE_KEY);
      return stored ? stored === 'dark' : true;
    } catch {
      return true;
    }
  });

  const [activeSection, setActiveSection] = useState<ActiveNavSection>('workspace');
  const [mobileTab, setMobileTab] = useState<MobileWorkspaceTab>('triage');

  const [rules, setRules] = useState<TriageRule[]>(() => loadInitialRules());
  const [config, setConfig] = useState<InferenceConfig>(() => loadInitialConfig());

  const [rawInput, setRawInput] = useState<string>(LOG_PRESETS[0].rawLog);
  const [trimToLast60Lines, setTrimToLast60Lines] = useState<boolean>(true);
  const [windowStrategy, setWindowStrategy] = useState<WindowStrategy>('anchor_smart');
  const [r8MappingText, setR8MappingText] = useState<string>('');
  const parsedR8Mapping = useMemo(() => parseR8Mapping(r8MappingText), [r8MappingText]);

  const [explicitPruneRequest, setExplicitPruneRequest] = useState<boolean>(false);
  const [autoApplyLibraryAction, setAutoApplyLibraryAction] = useState<boolean>(true);

  const [workspaceAutoSync, setWorkspaceAutoSync] = useState<boolean>(() => {
    try {
      return localStorage.getItem(WORKSPACE_SYNC_STORAGE_KEY) === 'true';
    } catch {
      return false;
    }
  });
  const [repoFileHandle, setRepoFileHandle] = useState<LocalRepoFileHandle | null>(null);
  const skipNextWorkspacePushRef = useRef<boolean>(false);

  const [isRunning, setIsRunning] = useState<boolean>(false);
  const [antigravityProgress, setAntigravityProgress] =
    useState<AntigravityLiveProgress | null>(null);
  const [validationError, setValidationError] = useState<string | null>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [lastExecution, setLastExecution] = useState<TriageExecutionResult | null>(null);
  const [recentRuns, setRecentRuns] = useState<TriageExecutionResult[]>([]);
  const [lastLibraryNotice, setLastLibraryNotice] = useState<string | null>(null);
  const [libraryBanner, setLibraryBanner] = useState<string | null>(null);

  useEffect(() => {
    const root = document.documentElement;
    if (isDark) {
      root.classList.add('dark');
    } else {
      root.classList.remove('dark');
    }
    try {
      localStorage.setItem(THEME_STORAGE_KEY, isDark ? 'dark' : 'light');
    } catch {
      // Ignore storage quota issues
    }
  }, [isDark]);

  useEffect(() => {
    try {
      localStorage.setItem(LIBRARY_STORAGE_KEY, exportTriageLibraryJson(rules));
    } catch {
      // Ignore storage quota issues
    }

    if (repoFileHandle) {
      void writeRulesToRepoHandle(repoFileHandle, rules).catch(() => {
        setLibraryBanner('Unable to auto-write to bound repo file (permission revoked).');
      });
    }

    if (!workspaceAutoSync) return;

    if (skipNextWorkspacePushRef.current) {
      skipNextWorkspacePushRef.current = false;
      return;
    }

    // Debounced single-endpoint sync updates both .triage/triage-library.json and .agents/AGENTS.md atomically
    const timer = window.setTimeout(() => {
      void pushWorkspaceLibrarySync(rules, { syncPlaybook: true }).catch(() => {
        // Silent background retry next edit
      });
    }, 250);

    return () => {
      window.clearTimeout(timer);
    };
  }, [rules, repoFileHandle, workspaceAutoSync]);

  useEffect(() => {
    try {
      localStorage.setItem(CONFIG_STORAGE_KEY, JSON.stringify(config));
    } catch {
      // Ignore storage quota issues
    }
  }, [config]);

  useEffect(() => {
    try {
      localStorage.setItem(WORKSPACE_SYNC_STORAGE_KEY, String(workspaceAutoSync));
    } catch {
      // Ignore storage quota issues
    }
  }, [workspaceAutoSync]);

  const handleSyncWorkspaceNow = async (initialEnable: boolean = false) => {
    try {
      const remote = await pullWorkspaceLibrarySync();
      if (remote.exists && remote.rules.length > 0) {
        // Merge remote rules with local rules so neither device loses learned rules
        const merged = importTriageLibraryJson(
          exportTriageLibraryJson(remote.rules),
          rules,
          'merge'
        );
        skipNextWorkspacePushRef.current = true;
        setRules(merged.rules);
        await pushWorkspaceLibrarySync(merged.rules, { syncPlaybook: true });
        setLibraryBanner(
          `Synced PC ↔ Pixel 11 workspace library (${merged.rules.length} rules + .agents/AGENTS.md).`
        );
      } else {
        const pushed = await pushWorkspaceLibrarySync(rules, { syncPlaybook: true });
        setLibraryBanner(
          `${initialEnable ? 'Enabled Two-Way Sync and saved' : 'Saved'} ${pushed.ruleCount} rules to .triage/triage-library.json${pushed.playbookSynced ? ' & .agents/AGENTS.md' : ''}.`
        );
      }
    } catch (err) {
      setLibraryBanner(
        err instanceof Error ? err.message : 'Workspace library sync failed.'
      );
    }
  };

  const handleSyncAgentsPlaybookNow = async () => {
    try {
      const res = await syncAntigravityPlaybookToWorkspace(rules);
      setLibraryBanner(
        `Synced ${res.ruleCount} prioritized rules to ${res.relativePath} for Antigravity IDE & Android Studio Agent.`
      );
    } catch (err) {
      setLibraryBanner(
        err instanceof Error ? err.message : 'Failed to write .agents/AGENTS.md.'
      );
    }
  };

  const handleDownloadAgentsPlaybook = () => {
    const markdown = generateAgentsPlaybookMarkdown(rules);
    const blob = new Blob([markdown], { type: 'text/markdown;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = 'AGENTS.md';
    document.body.appendChild(link);
    link.click();
    link.remove();
    URL.revokeObjectURL(url);
    setLibraryBanner(
      `Downloaded AGENTS.md playbook (${rules.length} rules — place inside .agents/AGENTS.md in your Android project).`
    );
  };

  const handleToggleWorkspaceAutoSync = (enabled: boolean) => {
    setWorkspaceAutoSync(enabled);
    if (enabled) {
      void handleSyncWorkspaceNow(true);
    } else {
      setLibraryBanner('Paused Two-Way PC ↔ Pixel 11 workspace sync.');
    }
  };

  const handleBindLocalRepoFile = async (mode: 'open' | 'create') => {
    try {
      const handle = await pickLocalRepoJsonHandle(mode);
      if (mode === 'open') {
        const fileRules = await readRulesFromRepoHandle(handle);
        if (fileRules.length > 0) {
          const merged = importTriageLibraryJson(
            exportTriageLibraryJson(fileRules),
            rules,
            'merge'
          );
          setRules(merged.rules);
          await writeRulesToRepoHandle(handle, merged.rules);
        } else {
          await writeRulesToRepoHandle(handle, rules);
        }
      } else {
        await writeRulesToRepoHandle(handle, rules);
      }
      setRepoFileHandle(handle);
      setLibraryBanner(`Bound directly to ${handle.name} (auto-saving every rule change).`);
    } catch (err) {
      if ((err as { name?: string })?.name === 'AbortError') return;
      setLibraryBanner(
        err instanceof Error
          ? err.message
          : 'Direct file picker unavailable here — use Two-Way PC ↔ Pixel 11 Workspace Sync instead.'
      );
    }
  };

  const handleUpdateConfig = (patch: Partial<InferenceConfig>) => {
    setConfig((prev) => ({
      ...prev,
      ...patch,
      temperature: PINNED_TEMPERATURE,
    }));
  };

  const handleExportLibrary = () => {
    const jsonPayload = exportTriageLibraryJson(rules);
    const blob = new Blob([jsonPayload], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = 'triage-library.json';
    document.body.appendChild(link);
    link.click();
    link.remove();
    URL.revokeObjectURL(url);
    setLibraryBanner(`Exported triage-library.json (${rules.length} rules).`);
  };

  const handleApplyKnownRuleMatch = (matchedRule: TriageRule) => {
    const updatedRules = recordRuleHit(rules, matchedRule.id);
    setRules(updatedRules);
    const updatedTarget = updatedRules.find((r) => r.id === matchedRule.id) ?? matchedRule;

    const prepared = prepareLogInput(rawInput, {
      trimToLast60Lines,
      windowStrategy,
      r8Mapping: parsedR8Mapping.classCount > 0 ? parsedR8Mapping : null,
    });
    const now = Date.now();
    const syntheticResponse: TriageResponse = {
      summary: `Matched known library rule "${updatedTarget.title}" directly via local ${prepared.crashFingerprint && updatedTarget.fingerprint === prepared.crashFingerprint.hash ? `O(1) crash fingerprint (${prepared.crashFingerprint.hash})` : 'signature tokens'} without an LLM round-trip.`,
      severity: updatedTarget.severity,
      category: updatedTarget.category,
      fixSteps: updatedTarget.fixSteps,
      libraryAction: 'update_rule',
      libraryRuleTitle: updatedTarget.title,
      libraryRuleSnippet: updatedTarget.snippet ?? null,
      staleRuleIdsToPrune: [],
    };

    const instantResult: TriageExecutionResult = {
      id: `local-${now.toString(36)}`,
      timestampMs: now,
      providerUsed: config.provider,
      usedFallback: false,
      grammarModeUsed: 'local_rule',
      latencyMs: 1,
      prepared,
      rescue: {
        data: syntheticResponse,
        rescuedFromFences: false,
        extractedBraces: false,
        hadParseError: false,
        normalizedFields: [],
        rawExtracted: JSON.stringify(syntheticResponse, null, 2),
      },
      rawModelText: JSON.stringify(syntheticResponse, null, 2),
    };

    setErrorMessage(null);
    setValidationError(null);
    setLastExecution(instantResult);
    setRecentRuns((prev) => [instantResult, ...prev].slice(0, MAX_RECENT_RUNS));
    const msg = `Applied known rule "${updatedTarget.title}" (hits: ${updatedTarget.hitCount}${updatedTarget.pinned ? ' · pinned' : ''}).`;
    setLastLibraryNotice(msg);
    setLibraryBanner(msg);
  };

  const handleApplyTriageToLibrary = (
    response: TriageResponse,
    forceSaveAsRule: boolean = false
  ) => {
    const activeFp = lastExecution?.prepared.crashFingerprint ?? null;

    if (forceSaveAsRule && response.libraryAction === 'none') {
      const derivedTitle =
        response.libraryRuleTitle ||
        response.summary.slice(0, 72).replace(/[.]+$/, '');
      const result = upsertTriageRule(
        rules,
        {
          title: derivedTitle,
          category: response.category,
          severity: response.severity,
          fixSteps: response.fixSteps,
          snippet: response.libraryRuleSnippet,
          fingerprint: activeFp?.hash ?? null,
          fingerprintLabel: activeFp?.signature ?? null,
        },
        MAX_LIBRARY_RULES
      );
      setRules(result.rules);
      const summary = result.mergedExisting
        ? result.matchType === 'fingerprint'
          ? `Fingerprint-merged (${activeFp?.hash ?? 'exact site'}) into "${result.upsertedRule.title}" (hits: ${result.upsertedRule.hitCount}).`
          : result.matchType === 'fuzzy'
            ? `Fuzzy-merged (${Math.round(result.similarityScore * 100)}% match) into "${result.upsertedRule.title}" (hits: ${result.upsertedRule.hitCount}).`
            : `Merged into existing rule "${result.upsertedRule.title}" (hits: ${result.upsertedRule.hitCount}).`
        : `Saved rule "${result.upsertedRule.title}" to library.`;
      setLastLibraryNotice(summary);
      setLibraryBanner(summary);
      return;
    }

    const applied = applyTriageResponseToLibrary(rules, response, Date.now(), activeFp);
    setRules(applied.rules);
    if (applied.appliedSummary) {
      setLastLibraryNotice(applied.appliedSummary);
      setLibraryBanner(applied.appliedSummary);
    }
  };

  const handleRunTriage = async (
    overrideProvider?: InferenceProviderId,
    escalationOpts?: {
      priorDiagnosis?: TriageResponse | null;
      followUpInstruction?: string | null;
      previousInteractionId?: string | null;
      environmentId?: string | null;
    }
  ) => {
    if (!rawInput.trim()) {
      setValidationError(
        'Paste an Android Logcat stack trace, Gradle/R8 build failure, or prune request before running triage.'
      );
      return;
    }

    const activeConfig = overrideProvider
      ? { ...config, provider: overrideProvider }
      : config;

    setValidationError(null);
    setErrorMessage(null);
    setLastLibraryNotice(null);
    setIsRunning(true);
    setAntigravityProgress(
      activeConfig.provider === 'antigravity'
        ? {
            message: escalationOpts?.previousInteractionId
              ? `Resuming Antigravity session (${activeConfig.antigravityModel})...`
              : `Initializing Antigravity (${activeConfig.antigravityModel} · ${Number(activeConfig.antigravityMaxTokens).toLocaleString()} token cap)...`,
            liveSteps: [],
            streamPreview: '',
          }
        : null
    );

    try {
      const result = await runTriageInference({
        rawInput,
        trimToLast60Lines,
        windowStrategy,
        r8Mapping: parsedR8Mapping.classCount > 0 ? parsedR8Mapping : null,
        explicitPruneRequest,
        rules,
        config: activeConfig,
        priorDiagnosis: escalationOpts?.priorDiagnosis ?? null,
        followUpInstruction: escalationOpts?.followUpInstruction ?? null,
        previousInteractionId: escalationOpts?.previousInteractionId ?? null,
        environmentId: escalationOpts?.environmentId ?? null,
        onAntigravityProgress:
          activeConfig.provider === 'antigravity' ? setAntigravityProgress : undefined,
      });

      setLastExecution(result);
      setRecentRuns((prev) => [result, ...prev].slice(0, MAX_RECENT_RUNS));

      if (autoApplyLibraryAction && result.rescue.data.libraryAction !== 'none') {
        const applied = applyTriageResponseToLibrary(
          rules,
          result.rescue.data,
          Date.now(),
          result.prepared.crashFingerprint
        );
        setRules(applied.rules);
        if (applied.appliedSummary) {
          setLastLibraryNotice(applied.appliedSummary);
          setLibraryBanner(applied.appliedSummary);
        }
      }
    } catch (err) {
      setErrorMessage(
        err instanceof Error ? err.message : 'Unexpected triage inference failure.'
      );
    } finally {
      setIsRunning(false);
      setAntigravityProgress(null);
    }
  };

  const handlePruneStale = () => {
    const { kept, pruned } = pruneStaleRules(rules);
    setRules(kept);
    setLibraryBanner(
      pruned.length > 0
        ? `Deterministically pruned ${pruned.length} stale unpinned rule${pruned.length === 1 ? '' : 's'}.`
        : 'No stale unpinned rules eligible for pruning.'
    );
  };

  const handleUpsertManualRule = (input: UpsertRuleInput) => {
    const res = upsertTriageRule(rules, input, MAX_LIBRARY_RULES);
    setRules(res.rules);
    const evictedMsg =
      res.evicted.length > 0 ? ` Evicted ${res.evicted.length} lowest-priority rule.` : '';
    setLibraryBanner(
      res.mergedExisting
        ? res.matchType === 'fingerprint'
          ? `Fingerprint-merged into "${res.upsertedRule.title}" (hitCount=${res.upsertedRule.hitCount}).${evictedMsg}`
          : res.matchType === 'fuzzy'
            ? `Fuzzy-merged (${Math.round(res.similarityScore * 100)}% match) into "${res.upsertedRule.title}" (hitCount=${res.upsertedRule.hitCount}).${evictedMsg}`
            : `Merged matching title into "${res.upsertedRule.title}" (hitCount=${res.upsertedRule.hitCount}).${evictedMsg}`
        : `Added rule "${res.upsertedRule.title}".${evictedMsg}`
    );
  };

  const handleImportJsonText = (jsonText: string, mode: 'merge' | 'replace') => {
    const imported = importTriageLibraryJson(jsonText, rules, mode);
    setRules(imported.rules);
    const details: string[] = [];
    if (imported.fingerprintMergedCount > 0) {
      details.push(`${imported.fingerprintMergedCount} fingerprint-matched`);
    }
    if (imported.fuzzyMergedCount > 0) {
      details.push(`${imported.fuzzyMergedCount} fuzzy-matched`);
    }
    const detailSuffix = details.length > 0 ? ` (${details.join(', ')})` : '';
    setLibraryBanner(
      `Imported ${imported.importedCount} rules (${imported.deduplicatedCount} deduplicated${detailSuffix}, ${imported.evictedCount} evicted at 25-rule cap).`
    );
  };

  const handleResetSeedRules = () => {
    const seeded = sortRulesByPriority(createInitialSeedRules());
    setRules(seeded);
    setLibraryBanner('Restored default Android & Jetpack Compose seed library (6 rules).');
  };

  const handleSelectNavSection = (section: ActiveNavSection) => {
    setActiveSection(section);
    if (section === 'workspace') {
      setMobileTab('triage');
    } else if (section === 'rescue_lab') {
      setMobileTab('rescue_lab');
    } else if (section === 'pixel_parity') {
      setMobileTab('pixel_parity');
    }
  };

  return (
    <div className="min-h-screen flex flex-col bg-slate-50 dark:bg-slate-950 text-slate-900 dark:text-slate-100">
      <TopNav
        activeSection={activeSection}
        onSelectSection={handleSelectNavSection}
        onExportLibrary={handleExportLibrary}
      />

      {/* Responsive Mobile Tab Switcher for Pixel 11 Companion (< lg viewports) */}
      <div className="lg:hidden px-4 pt-3">
        <div
          role="tablist"
          aria-label="Pixel 11 companion workspace views"
          className="grid grid-cols-4 gap-1 p-1 bg-slate-200/70 dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl"
        >
          <button
            type="button"
            role="tab"
            aria-selected={activeSection === 'workspace' && mobileTab === 'triage'}
            onClick={() => {
              setActiveSection('workspace');
              setMobileTab('triage');
            }}
            className={`min-h-11 px-2 py-2 text-xs font-semibold rounded-lg transition-colors whitespace-nowrap truncate ${
              activeSection === 'workspace' && mobileTab === 'triage'
                ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-xs'
                : 'text-slate-600 dark:text-slate-400'
            }`}
          >
            Triage
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeSection === 'workspace' && mobileTab === 'library'}
            onClick={() => {
              setActiveSection('workspace');
              setMobileTab('library');
            }}
            className={`min-h-11 px-2 py-2 text-xs font-semibold rounded-lg transition-colors whitespace-nowrap truncate tabular-nums ${
              activeSection === 'workspace' && mobileTab === 'library'
                ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-xs'
                : 'text-slate-600 dark:text-slate-400'
            }`}
          >
            Library ({rules.length})
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeSection === 'rescue_lab'}
            onClick={() => {
              setActiveSection('rescue_lab');
              setMobileTab('rescue_lab');
            }}
            className={`min-h-11 px-2 py-2 text-xs font-semibold rounded-lg transition-colors whitespace-nowrap truncate ${
              activeSection === 'rescue_lab'
                ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-xs'
                : 'text-slate-600 dark:text-slate-400'
            }`}
          >
            Rescue Lab
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeSection === 'pixel_parity' || activeSection === 'prompt_schema'}
            onClick={() => {
              setActiveSection('pixel_parity');
              setMobileTab('pixel_parity');
            }}
            className={`min-h-11 px-2 py-2 text-xs font-semibold rounded-lg transition-colors whitespace-nowrap truncate ${
              activeSection === 'pixel_parity' || activeSection === 'prompt_schema'
                ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-xs'
                : 'text-slate-600 dark:text-slate-400'
            }`}
          >
            Pixel 11
          </button>
        </div>
      </div>

      <main className="flex-1 w-full max-w-[1440px] mx-auto px-4 sm:px-6 py-5">
        {activeSection === 'workspace' && (
          <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
            <div
              className={`lg:col-span-7 ${
                mobileTab === 'triage' ? 'block' : 'hidden lg:block'
              }`}
            >
              <TriageConsole
                rawInput={rawInput}
                onChangeRawInput={(val) => {
                  setRawInput(val);
                  if (validationError) setValidationError(null);
                }}
                trimToLast60Lines={trimToLast60Lines}
                onToggleTrimLines={setTrimToLast60Lines}
                windowStrategy={windowStrategy}
                onChangeWindowStrategy={setWindowStrategy}
                r8MappingText={r8MappingText}
                parsedR8Mapping={parsedR8Mapping}
                onChangeR8MappingText={setR8MappingText}
                explicitPruneRequest={explicitPruneRequest}
                onToggleExplicitPrune={setExplicitPruneRequest}
                autoApplyLibraryAction={autoApplyLibraryAction}
                onToggleAutoApplyLibrary={setAutoApplyLibraryAction}
                config={config}
                onUpdateConfig={handleUpdateConfig}
                rules={rules}
                onApplyKnownRuleMatch={handleApplyKnownRuleMatch}
                isRunning={isRunning}
                antigravityProgress={antigravityProgress}
                errorMessage={errorMessage}
                validationError={validationError}
                lastExecution={lastExecution}
                recentRuns={recentRuns}
                onSelectRecentRun={setLastExecution}
                lastLibraryNotice={lastLibraryNotice}
                onRunTriage={handleRunTriage}
                onApplyTriageToLibrary={handleApplyTriageToLibrary}
                isDark={isDark}
                onToggleTheme={() => setIsDark((prev) => !prev)}
              />
            </div>

            <div
              className={`lg:col-span-5 ${
                mobileTab === 'library' ? 'block' : 'hidden lg:block'
              }`}
            >
              <LibraryPane
                rules={rules}
                onRecordHit={(id) => setRules((prev) => recordRuleHit(prev, id))}
                onTogglePin={(id) => setRules((prev) => toggleRulePin(prev, id))}
                onDeleteRule={(id) => {
                  setRules((prev) => prev.filter((r) => r.id !== id));
                  setLibraryBanner('Deleted rule from library.');
                }}
                onPruneStale={handlePruneStale}
                onUpsertManualRule={handleUpsertManualRule}
                onImportJsonText={handleImportJsonText}
                onResetSeedRules={handleResetSeedRules}
                workspaceAutoSync={workspaceAutoSync}
                onToggleWorkspaceAutoSync={handleToggleWorkspaceAutoSync}
                onSyncWorkspaceNow={() => void handleSyncWorkspaceNow(false)}
                onSyncAgentsPlaybookNow={() => void handleSyncAgentsPlaybookNow()}
                onDownloadAgentsPlaybook={handleDownloadAgentsPlaybook}
                linkedRepoFileName={repoFileHandle?.name ?? null}
                onBindLocalRepoFile={(mode) => void handleBindLocalRepoFile(mode)}
                onUnlinkRepoFile={() => {
                  setRepoFileHandle(null);
                  setLibraryBanner('Unlinked local Git repository file handle.');
                }}
                statusBanner={libraryBanner}
              />
            </div>
          </div>
        )}

        {activeSection === 'rescue_lab' && (
          <JsonRescueLabView
            onApplyToLibrary={(rescuedResponse) =>
              handleApplyTriageToLibrary(rescuedResponse, true)
            }
          />
        )}

        {activeSection === 'prompt_schema' && <PromptAndSchemaView />}

        {activeSection === 'pixel_parity' && <PixelParityView rules={rules} />}
      </main>

      <footer className="border-t border-slate-200 dark:border-slate-800 py-4 px-4 sm:px-6 text-xs text-slate-500 dark:text-slate-400">
        <div className="max-w-[1440px] mx-auto flex flex-wrap items-center justify-between gap-3">
          <span>
            Devinehelp · Android Logcat, R8, Antigravity &amp; Local Gemma 4 E2B Workbench
          </span>
          <div className="flex items-center gap-4">
            <button
              type="button"
              onClick={() => setActiveSection('prompt_schema')}
              className="hover:text-slate-900 dark:hover:text-slate-200 transition-colors"
            >
              System Prompt &amp; Schema
            </button>
            <button
              type="button"
              onClick={() => setActiveSection('pixel_parity')}
              className="hover:text-slate-900 dark:hover:text-slate-200 transition-colors"
            >
              Setup Guide &amp; Pixel 11 Parity
            </button>
          </div>
        </div>
      </footer>
    </div>
  );
}
