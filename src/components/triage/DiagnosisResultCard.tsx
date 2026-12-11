import { useEffect, useState } from 'react';
import {
  BookmarkPlus,
  Check,
  ChevronDown,
  ChevronUp,
  Code2,
  Copy,
  FileText,
  Send,
  Terminal,
} from 'lucide-react';
import {
  CATEGORY_LABELS,
  SEVERITY_LABELS,
  type InferenceConfig,
  type InferenceProviderId,
  type TriageResponse,
} from '../../types/triage';
import { buildAntigravityIdeTaskBrief } from '../../lib/antigravity';
import {
  formatTriageMarkdownReport,
  type TriageExecutionResult,
} from '../../lib/inferenceClient';

interface DiagnosisResultCardProps {
  execution: TriageExecutionResult;
  config: InferenceConfig;
  isRunning: boolean;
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
}

export function DiagnosisResultCard({
  execution,
  config,
  isRunning,
  lastLibraryNotice,
  onRunTriage,
  onApplyTriageToLibrary,
}: DiagnosisResultCardProps) {
  const [checkedSteps, setCheckedSteps] = useState<Record<number, boolean>>({});
  const [showProofSteps, setShowProofSteps] = useState(true);
  const [showRawModelOutput, setShowRawModelOutput] = useState(false);
  const [followUpInput, setFollowUpInput] = useState('');
  const [copiedSteps, setCopiedSteps] = useState(false);
  const [copiedMarkdown, setCopiedMarkdown] = useState(false);
  const [copiedIdeBrief, setCopiedIdeBrief] = useState(false);
  const [copiedPatch, setCopiedPatch] = useState(false);
  const [copiedTest, setCopiedTest] = useState(false);

  useEffect(() => {
    setCheckedSteps({});
  }, [execution.id]);

  const severityTone = (severity: TriageResponse['severity']) => {
    switch (severity) {
      case 'critical':
        return 'text-red-700 dark:text-red-400 font-semibold';
      case 'high':
        return 'text-amber-700 dark:text-amber-400 font-semibold';
      case 'medium':
        return 'text-sky-700 dark:text-sky-400 font-medium';
      default:
        return 'text-slate-600 dark:text-slate-400 font-medium';
    }
  };

  const providerLabel = (id: InferenceProviderId) => {
    if (id === 'antigravity') return `Antigravity · ${config.antigravityModel}`;
    if (id === 'ollama') return `Ollama · ${config.localModel}`;
    if (id === 'lmstudio') return `LM Studio · ${config.localModel}`;
    return 'Gemini API (Server Schema)';
  };

  const copyWithFlag = async (text: string, setFlag: (val: boolean) => void) => {
    try {
      await navigator.clipboard.writeText(text);
      setFlag(true);
      setTimeout(() => setFlag(false), 1800);
    } catch {
      // Ignore clipboard failure in restricted contexts
    }
  };

  const handleCopyIdeTaskBrief = () => {
    const brief = buildAntigravityIdeTaskBrief({
      summary: execution.rescue.data.summary,
      severity: execution.rescue.data.severity,
      category: execution.rescue.data.category,
      fixSteps: execution.rescue.data.fixSteps,
      snippet: execution.rescue.data.libraryRuleSnippet,
      sanitizedLog: execution.prepared.sanitizedText,
      crashFingerprint: execution.prepared.crashFingerprint,
      antigravityMeta: execution.antigravity ?? null,
    });
    void copyWithFlag(brief, setCopiedIdeBrief);
  };

  const data = execution.rescue.data;

  return (
    <div className="space-y-4">
      {/* AI Trust & Escalation Tier Banner */}
      <div
        className={`px-3 py-2 rounded-lg border text-xs flex flex-wrap items-center justify-between gap-2 ${
          execution.grammarModeUsed === 'local_rule'
            ? 'border-emerald-300/70 dark:border-emerald-800/80 bg-emerald-50/70 dark:bg-emerald-950/30 text-emerald-900 dark:text-emerald-200'
            : execution.providerUsed === 'antigravity'
              ? 'border-violet-300/70 dark:border-violet-800/80 bg-violet-50/70 dark:bg-violet-950/30 text-violet-900 dark:text-violet-200'
              : execution.providerUsed === 'gemini'
                ? 'border-indigo-300/70 dark:border-indigo-800/80 bg-indigo-50/70 dark:bg-indigo-950/30 text-indigo-900 dark:text-indigo-200'
                : 'border-sky-300/70 dark:border-sky-800/80 bg-sky-50/70 dark:bg-sky-950/30 text-sky-900 dark:text-sky-200'
        }`}
      >
        <span className="font-semibold">
          {execution.grammarModeUsed === 'local_rule'
            ? 'Verified Local Rule Match · 0 ms deterministic lookup'
            : execution.providerUsed === 'antigravity'
              ? 'Cloud Deep Verification · Antigravity Agent'
              : execution.providerUsed === 'gemini'
                ? 'Cloud Schema Triage · Gemini API'
                : `Local AI Draft · ${config.localModel} (Private & Free)`}
        </span>

        {(execution.providerUsed === 'ollama' || execution.providerUsed === 'lmstudio') &&
          execution.grammarModeUsed !== 'local_rule' && (
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                onClick={() => onRunTriage('gemini')}
                className="px-2.5 py-1 text-[11px] font-semibold bg-white/90 dark:bg-slate-900 text-slate-900 dark:text-slate-100 border border-sky-300 dark:border-sky-700 hover:bg-sky-100/70 dark:hover:bg-slate-800 rounded-md transition-colors whitespace-nowrap"
              >
                Verify with Gemini
              </button>
              <button
                type="button"
                onClick={() => onRunTriage('antigravity', { priorDiagnosis: data })}
                className="px-2.5 py-1 text-[11px] font-semibold bg-slate-900 dark:bg-sky-400 text-white dark:text-slate-950 hover:bg-slate-800 dark:hover:bg-sky-300 rounded-md transition-colors whitespace-nowrap"
              >
                Deep Patch (Antigravity)
              </button>
            </div>
          )}
      </div>

      {/* Unboxed Metadata Kicker */}
      <div className="flex flex-wrap items-center justify-between gap-2 pb-3 border-b border-slate-200 dark:border-slate-800">
        <p className="text-xs tabular-nums leading-relaxed">
          <span className={severityTone(data.severity)}>
            {SEVERITY_LABELS[data.severity]} Severity
          </span>{' '}
          <span className="whitespace-nowrap font-medium text-slate-800 dark:text-slate-200">
            · {CATEGORY_LABELS[data.category]}
          </span>{' '}
          <span className="whitespace-nowrap text-slate-500 dark:text-slate-400">
            · {providerLabel(execution.providerUsed)}
            {execution.usedFallback ? ' (auto-fallback)' : ''}
          </span>{' '}
          <span className="whitespace-nowrap font-mono text-slate-500 dark:text-slate-400">
            · {execution.grammarModeUsed} · {execution.latencyMs} ms
          </span>
          {execution.antigravity?.totalTokensUsed != null && (
            <>
              {' '}
              <span className="whitespace-nowrap font-mono text-sky-700 dark:text-sky-300">
                · {execution.antigravity.totalTokensUsed.toLocaleString()} /{' '}
                {Number(execution.antigravity.tokenBudgetCap).toLocaleString()} tokens
              </span>
            </>
          )}
        </p>

        <div className="flex flex-wrap items-center gap-1.5 shrink-0">
          <button
            type="button"
            onClick={handleCopyIdeTaskBrief}
            className="inline-flex items-center gap-1.5 px-2.5 py-1 text-xs font-medium text-sky-800 dark:text-sky-200 bg-sky-50 dark:bg-sky-950/60 hover:bg-sky-100 dark:hover:bg-sky-900/60 rounded-md transition-colors whitespace-nowrap shrink-0"
          >
            {copiedIdeBrief ? (
              <>
                <Check className="w-3.5 h-3.5 text-emerald-600 dark:text-emerald-400" aria-hidden="true" />
                <span>Copied IDE Task</span>
              </>
            ) : (
              <>
                <Code2 className="w-3.5 h-3.5" aria-hidden="true" />
                <span>Copy Antigravity Task</span>
              </>
            )}
          </button>

          {data.fixSteps.length > 0 && (
            <button
              type="button"
              onClick={() =>
                void copyWithFlag(
                  data.fixSteps.map((step, i) => `${i + 1}. ${step}`).join('\n'),
                  setCopiedSteps
                )
              }
              className="inline-flex items-center gap-1.5 px-2.5 py-1 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-md transition-colors whitespace-nowrap shrink-0"
            >
              {copiedSteps ? (
                <>
                  <Check className="w-3.5 h-3.5 text-emerald-600 dark:text-emerald-400" aria-hidden="true" />
                  <span>Copied</span>
                </>
              ) : (
                <>
                  <Copy className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>Copy Steps</span>
                </>
              )}
            </button>
          )}

          <button
            type="button"
            onClick={() =>
              void copyWithFlag(formatTriageMarkdownReport(execution), setCopiedMarkdown)
            }
            className="inline-flex items-center gap-1.5 px-2.5 py-1 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-md transition-colors whitespace-nowrap shrink-0"
          >
            {copiedMarkdown ? (
              <>
                <Check className="w-3.5 h-3.5 text-emerald-600 dark:text-emerald-400" aria-hidden="true" />
                <span>Copied MD</span>
              </>
            ) : (
              <>
                <FileText className="w-3.5 h-3.5" aria-hidden="true" />
                <span>Copy Markdown</span>
              </>
            )}
          </button>
        </div>
      </div>

      {/* Grounded Summary */}
      <div>
        <h2 className="text-xs font-medium text-slate-500 dark:text-slate-400 mb-1">
          Grounded Diagnosis Summary
        </h2>
        <p className="text-sm sm:text-base font-medium text-slate-900 dark:text-slate-100 leading-relaxed">
          {data.summary}
        </p>
      </div>

      {/* Actionable Fix Steps */}
      {data.fixSteps.length > 0 ? (
        <div>
          <h3 className="text-xs font-medium text-slate-500 dark:text-slate-400 mb-2">
            Recommended Fix Steps ({data.fixSteps.length})
          </h3>
          <ol className="divide-y divide-slate-200 dark:divide-slate-800 border border-slate-200 dark:border-slate-800 rounded-lg">
            {data.fixSteps.map((step, index) => {
              const done = Boolean(checkedSteps[index]);
              return (
                <li key={index} className="p-3 flex items-start gap-3">
                  <input
                    id={`fix-step-${index}`}
                    type="checkbox"
                    checked={done}
                    onChange={() =>
                      setCheckedSteps((prev) => ({
                        ...prev,
                        [index]: !prev[index],
                      }))
                    }
                    className="mt-0.5 w-4 h-4 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500 shrink-0"
                  />
                  <label
                    htmlFor={`fix-step-${index}`}
                    className={`text-xs sm:text-sm leading-relaxed cursor-pointer ${
                      done
                        ? 'line-through text-slate-400 dark:text-slate-500'
                        : 'text-slate-800 dark:text-slate-200'
                    }`}
                  >
                    <span className="font-mono text-xs text-slate-400 dark:text-slate-500 mr-2 tabular-nums">
                      0{index + 1}.
                    </span>
                    {step}
                  </label>
                </li>
              );
            })}
          </ol>
        </div>
      ) : (
        <p className="text-xs text-slate-500 dark:text-slate-400">
          No code fix steps returned for this input.
        </p>
      )}

      {/* Antigravity Deep Verification Escalation OR Verified Patch & Session */}
      {execution.antigravity ? (
        <div className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-slate-600 dark:text-slate-300 tabular-nums">
            <p className="font-semibold text-slate-900 dark:text-slate-100">
              Antigravity Verification
              {execution.antigravity.targetFile ? ` · ${execution.antigravity.targetFile}` : ''}
            </p>
            {execution.antigravity.verificationNotes && (
              <span className="text-slate-500 dark:text-slate-400">
                {execution.antigravity.verificationNotes}
              </span>
            )}
          </div>

          {execution.antigravity.verifiedPatch && (
            <div className="space-y-1.5">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs font-medium text-slate-700 dark:text-slate-300">
                  Verified Kotlin / Gradle / R8 Patch
                </span>
                <button
                  type="button"
                  onClick={() =>
                    void copyWithFlag(execution.antigravity!.verifiedPatch!, setCopiedPatch)
                  }
                  className="inline-flex items-center gap-1 px-2 py-1 text-[11px] font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded whitespace-nowrap"
                >
                  {copiedPatch ? (
                    <>
                      <Check className="w-3 h-3 text-emerald-500" aria-hidden="true" />
                      <span>Copied Patch</span>
                    </>
                  ) : (
                    <>
                      <Copy className="w-3 h-3" aria-hidden="true" />
                      <span>Copy Patch</span>
                    </>
                  )}
                </button>
              </div>
              <pre className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs font-mono text-slate-800 dark:text-slate-200 whitespace-pre-wrap break-words overflow-x-auto">
                {execution.antigravity.verifiedPatch}
              </pre>
            </div>
          )}

          {execution.antigravity.verificationTest && (
            <div className="space-y-1.5">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs font-medium text-slate-700 dark:text-slate-300">
                  Regression Verification Test
                </span>
                <button
                  type="button"
                  onClick={() =>
                    void copyWithFlag(execution.antigravity!.verificationTest!, setCopiedTest)
                  }
                  className="inline-flex items-center gap-1 px-2 py-1 text-[11px] font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded whitespace-nowrap"
                >
                  {copiedTest ? (
                    <>
                      <Check className="w-3 h-3 text-emerald-500" aria-hidden="true" />
                      <span>Copied Test</span>
                    </>
                  ) : (
                    <>
                      <Copy className="w-3 h-3" aria-hidden="true" />
                      <span>Copy Test</span>
                    </>
                  )}
                </button>
              </div>
              <pre className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs font-mono text-slate-800 dark:text-slate-200 whitespace-pre-wrap break-words overflow-x-auto">
                {execution.antigravity.verificationTest}
              </pre>
            </div>
          )}

          {execution.antigravity.steps.length > 0 && (
            <div className="pt-1">
              <button
                type="button"
                onClick={() => setShowProofSteps((prev) => !prev)}
                aria-expanded={showProofSteps}
                className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-600 dark:text-slate-300 hover:text-slate-900 dark:hover:text-white transition-colors tabular-nums"
              >
                <Terminal className="w-3.5 h-3.5 text-sky-600 dark:text-sky-400" aria-hidden="true" />
                <span>
                  Execution Proof Timeline ({execution.antigravity.steps.length} step
                  {execution.antigravity.steps.length === 1 ? '' : 's'})
                </span>
                {showProofSteps ? (
                  <ChevronUp className="w-3.5 h-3.5" aria-hidden="true" />
                ) : (
                  <ChevronDown className="w-3.5 h-3.5" aria-hidden="true" />
                )}
              </button>

              {showProofSteps && (
                <ol className="mt-2 divide-y divide-slate-200 dark:divide-slate-800 border border-slate-200 dark:border-slate-800 rounded-lg bg-slate-50/70 dark:bg-slate-950/60">
                  {execution.antigravity.steps.map((step) => (
                    <li key={step.index} className="p-2.5 text-xs space-y-1">
                      <p className="font-semibold text-slate-800 dark:text-slate-200 tabular-nums">
                        0{step.index}. {step.label}
                      </p>
                      <p className="font-mono text-[11px] text-slate-600 dark:text-slate-400 whitespace-pre-wrap break-words">
                        {step.detail}
                      </p>
                    </li>
                  ))}
                </ol>
              )}
            </div>
          )}

          {execution.antigravity.interactionId && (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                const trimmed = followUpInput.trim();
                if (!trimmed || isRunning) return;
                onRunTriage('antigravity', {
                  followUpInstruction: trimmed,
                  previousInteractionId: execution.antigravity?.interactionId ?? null,
                  environmentId: execution.antigravity?.environmentId ?? null,
                });
                setFollowUpInput('');
              }}
              className="flex flex-col sm:flex-row items-stretch sm:items-center gap-2 pt-1"
            >
              <label htmlFor="antigravity-followup-input" className="sr-only">
                Follow-up instruction in current Antigravity session
              </label>
              <input
                id="antigravity-followup-input"
                type="text"
                value={followUpInput}
                onChange={(e) => setFollowUpInput(e.target.value)}
                placeholder="Refine patch or ask Antigravity to test an edge case in this session..."
                className="flex-1 px-3 py-2 text-xs bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500"
              />
              <button
                type="submit"
                disabled={!followUpInput.trim() || isRunning}
                className="inline-flex items-center justify-center gap-1.5 px-3.5 py-2 text-xs font-semibold text-white bg-slate-900 hover:bg-slate-800 dark:bg-sky-500 dark:text-slate-950 dark:hover:bg-sky-400 disabled:opacity-40 rounded-lg transition-colors whitespace-nowrap shrink-0"
              >
                <Send className="w-3.5 h-3.5" aria-hidden="true" />
                <span>Refine in Session</span>
              </button>
            </form>
          )}
        </div>
      ) : (
        <div className="pt-3 border-t border-slate-200 dark:border-slate-800 flex flex-col sm:flex-row sm:items-center sm:justify-between gap-2.5">
          <p className="text-xs text-slate-600 dark:text-slate-400">
            Need an executable verification check, unified Kotlin patch, and regression unit test?
          </p>
          <button
            type="button"
            disabled={isRunning}
            onClick={() => onRunTriage('antigravity', { priorDiagnosis: data })}
            className="inline-flex items-center justify-center gap-1.5 px-3.5 py-2 text-xs font-semibold text-white bg-slate-900 hover:bg-slate-800 dark:bg-sky-500 dark:text-slate-950 dark:hover:bg-sky-400 disabled:opacity-50 rounded-lg transition-colors whitespace-nowrap shrink-0 self-start sm:self-auto"
          >
            <Terminal className="w-3.5 h-3.5" aria-hidden="true" />
            <span>Verify &amp; Patch with Antigravity</span>
          </button>
        </div>
      )}

      {/* Library Action Proposal & Snippet */}
      <div className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-2.5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="text-xs text-slate-600 dark:text-slate-300 flex flex-wrap items-center gap-1.5">
            <span className="font-semibold text-slate-800 dark:text-slate-200">
              Library Action:
            </span>
            <code className="font-mono text-sky-700 dark:text-sky-300">
              {data.libraryAction}
            </code>
            {data.libraryRuleTitle && (
              <>
                <span aria-hidden="true">·</span>
                <span className="font-medium">{data.libraryRuleTitle}</span>
              </>
            )}
          </div>

          <button
            type="button"
            onClick={() => onApplyTriageToLibrary(data, true)}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-semibold text-slate-800 dark:text-slate-100 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg transition-colors whitespace-nowrap shrink-0"
          >
            <BookmarkPlus className="w-3.5 h-3.5" aria-hidden="true" />
            <span>
              {data.libraryAction === 'pruned_stale'
                ? 'Execute Prune IDs'
                : 'Upsert Rule to Library'}
            </span>
          </button>
        </div>

        {data.libraryRuleSnippet && (
          <pre className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs font-mono text-slate-800 dark:text-slate-200 whitespace-pre-wrap break-words">
            {data.libraryRuleSnippet}
          </pre>
        )}

        {data.staleRuleIdsToPrune.length > 0 && (
          <p className="text-xs font-mono text-amber-700 dark:text-amber-300">
            Target stale IDs: {data.staleRuleIdsToPrune.join(', ')}
          </p>
        )}

        {lastLibraryNotice && (
          <p role="status" className="text-xs font-medium text-emerald-700 dark:text-emerald-400">
            {lastLibraryNotice}
          </p>
        )}
      </div>

      {/* JSON Rescue Diagnostics Disclosure */}
      <div className="pt-2 border-t border-slate-200 dark:border-slate-800">
        <button
          type="button"
          onClick={() => setShowRawModelOutput((prev) => !prev)}
          aria-expanded={showRawModelOutput}
          className="inline-flex items-center gap-1.5 text-xs font-medium text-slate-500 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200 transition-colors"
        >
          <span>
            JSON Rescue Diagnostics (
            {execution.rescue.rescuedFromFences ? 'stripped fences' : 'clean JSON'}
            {execution.rescue.normalizedFields.length > 0
              ? ` · normalized: ${execution.rescue.normalizedFields.join(', ')}`
              : ' · 0 fields normalized'}
            )
          </span>
          {showRawModelOutput ? (
            <ChevronUp className="w-3.5 h-3.5" aria-hidden="true" />
          ) : (
            <ChevronDown className="w-3.5 h-3.5" aria-hidden="true" />
          )}
        </button>

        {showRawModelOutput && (
          <pre className="mt-2 p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-[11px] font-mono text-slate-700 dark:text-slate-300 whitespace-pre-wrap break-words max-h-56 overflow-y-auto">
            {execution.rawModelText}
          </pre>
        )}
      </div>
    </div>
  );
}
