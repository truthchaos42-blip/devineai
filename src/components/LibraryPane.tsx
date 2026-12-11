import { useMemo, useRef, useState } from 'react';
import {
  Calculator,
  Download,
  FolderSync,
  Link2,
  Pin,
  PinOff,
  Plus,
  RefreshCw,
  RotateCcw,
  Search,
  Scissors,
  Terminal,
  Trash2,
  Upload,
  Zap,
} from 'lucide-react';
import {
  CATEGORY_LABELS,
  MAX_LIBRARY_RULES,
  SEVERITY_LABELS,
  TRIAGE_CATEGORIES,
  TRIAGE_SEVERITIES,
  type TriageCategory,
  type TriageRule,
  type TriageSeverity,
} from '../types/triage';
import { calculateRuleScore, isRuleStale, type UpsertRuleInput } from '../lib/triageLibrary';

interface LibraryPaneProps {
  rules: TriageRule[];
  onRecordHit: (ruleId: string) => void;
  onTogglePin: (ruleId: string) => void;
  onDeleteRule: (ruleId: string) => void;
  onPruneStale: () => void;
  onUpsertManualRule: (input: UpsertRuleInput) => void;
  onImportJsonText: (jsonText: string, mode: 'merge' | 'replace') => void;
  onResetSeedRules: () => void;
  workspaceAutoSync: boolean;
  onToggleWorkspaceAutoSync: (enabled: boolean) => void;
  onSyncWorkspaceNow: () => void;
  onSyncAgentsPlaybookNow: () => void;
  onDownloadAgentsPlaybook: () => void;
  linkedRepoFileName: string | null;
  onBindLocalRepoFile: (mode: 'open' | 'create') => void;
  onUnlinkRepoFile: () => void;
  statusBanner: string | null;
}

const CATEGORY_FILTERS: Array<{ id: 'all' | TriageCategory; label: string }> = [
  { id: 'all', label: 'All' },
  { id: 'compose_ui', label: 'Compose' },
  { id: 'gradle_r8', label: 'Gradle & R8' },
  { id: 'runtime_crash', label: 'Runtime' },
  { id: 'local_ai', label: 'Local AI' },
  { id: 'storage_state', label: 'Storage' },
];

export function LibraryPane({
  rules,
  onRecordHit,
  onTogglePin,
  onDeleteRule,
  onPruneStale,
  onUpsertManualRule,
  onImportJsonText,
  onResetSeedRules,
  workspaceAutoSync,
  onToggleWorkspaceAutoSync,
  onSyncWorkspaceNow,
  onSyncAgentsPlaybookNow,
  onDownloadAgentsPlaybook,
  linkedRepoFileName,
  onBindLocalRepoFile,
  onUnlinkRepoFile,
  statusBanner,
}: LibraryPaneProps) {
  const [searchQuery, setSearchQuery] = useState('');
  const [categoryFilter, setCategoryFilter] = useState<'all' | TriageCategory>('all');
  const [expandedScoreId, setExpandedScoreId] = useState<string | null>(null);
  const [showAddForm, setShowAddForm] = useState(false);
  const [showImportDrawer, setShowImportDrawer] = useState(false);
  const [showSyncDrawer, setShowSyncDrawer] = useState(false);

  // Manual rule form state
  const [newTitle, setNewTitle] = useState('');
  const [newCategory, setNewCategory] = useState<TriageCategory>('compose_ui');
  const [newSeverity, setNewSeverity] = useState<TriageSeverity>('high');
  const [newStepsText, setNewStepsText] = useState('');
  const [newSnippet, setNewSnippet] = useState('');
  const [formError, setFormError] = useState<string | null>(null);

  // Import JSON state
  const [importText, setImportText] = useState('');
  const [importMode, setImportMode] = useState<'merge' | 'replace'>('merge');
  const [importError, setImportError] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const nowMs = Date.now();

  const stats = useMemo(() => {
    let pinnedCount = 0;
    let staleCount = 0;
    for (const r of rules) {
      if (r.pinned) pinnedCount++;
      if (isRuleStale(r, nowMs)) staleCount++;
    }
    return { pinnedCount, staleCount };
  }, [rules, nowMs]);

  const filteredRules = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return rules.filter((rule) => {
      if (categoryFilter !== 'all' && rule.category !== categoryFilter) {
        return false;
      }
      if (!q) return true;
      return (
        rule.title.toLowerCase().includes(q) ||
        rule.fixSteps.some((s) => s.toLowerCase().includes(q)) ||
        (rule.snippet && rule.snippet.toLowerCase().includes(q)) ||
        (rule.fingerprint && rule.fingerprint.toLowerCase().includes(q))
      );
    });
  }, [rules, categoryFilter, searchQuery]);

  const handleManualSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const trimmedTitle = newTitle.trim();
    const steps = newStepsText
      .split('\n')
      .map((s) => s.trim())
      .filter(Boolean);

    if (!trimmedTitle) {
      setFormError('Enter a descriptive rule title.');
      return;
    }
    if (steps.length === 0) {
      setFormError('Enter at least one concise fix step (one per line).');
      return;
    }

    onUpsertManualRule({
      title: trimmedTitle,
      category: newCategory,
      severity: newSeverity,
      fixSteps: steps,
      snippet: newSnippet.trim() || null,
    });

    setNewTitle('');
    setNewStepsText('');
    setNewSnippet('');
    setFormError(null);
    setShowAddForm(false);
  };

  const handleFileChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    try {
      const text = await file.text();
      onImportJsonText(text, importMode);
      setImportError(null);
      setShowImportDrawer(false);
    } catch (err) {
      setImportError(err instanceof Error ? err.message : 'Failed to import JSON file.');
    } finally {
      e.target.value = '';
    }
  };

  const handlePasteImport = () => {
    if (!importText.trim()) {
      setImportError('Paste valid triage-library.json content before importing.');
      return;
    }
    try {
      onImportJsonText(importText, importMode);
      setImportText('');
      setImportError(null);
      setShowImportDrawer(false);
    } catch (err) {
      setImportError(err instanceof Error ? err.message : 'Invalid JSON payload.');
    }
  };

  const capacityPct = Math.min(100, Math.round((rules.length / MAX_LIBRARY_RULES) * 100));
  const syncActive = workspaceAutoSync || Boolean(linkedRepoFileName);

  return (
    <section
      aria-labelledby="library-pane-heading"
      className="border border-slate-200 dark:border-slate-800 rounded-xl bg-white dark:bg-slate-900 flex flex-col"
    >
      {/* Header & Capacity Bar */}
      <div className="p-4 sm:p-5 border-b border-slate-200 dark:border-slate-800 space-y-3">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2
              id="library-pane-heading"
              className="text-lg font-bold text-slate-900 dark:text-slate-100 tracking-tight"
            >
              Slim Triage Library
            </h2>
            <p className="mt-0.5 text-xs text-slate-500 dark:text-slate-400 tabular-nums">
              {rules.length} / {MAX_LIBRARY_RULES} rules · {stats.pinnedCount} pinned ·{' '}
              {stats.staleCount} stale eligible
              {syncActive ? ' · Two-way sync active' : ''}
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-1.5">
            <button
              type="button"
              onClick={onPruneStale}
              disabled={stats.staleCount === 0}
              className="inline-flex items-center justify-center gap-1.5 px-3 py-2 text-xs font-semibold text-amber-800 dark:text-amber-300 bg-amber-100/80 dark:bg-amber-950/60 hover:bg-amber-200/80 dark:hover:bg-amber-900/60 disabled:opacity-40 rounded-lg transition-colors whitespace-nowrap shrink-0"
            >
              <Scissors className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
              <span>Prune Stale ({stats.staleCount})</span>
            </button>

            <button
              type="button"
              onClick={() => {
                setShowAddForm((prev) => !prev);
                setShowImportDrawer(false);
                setShowSyncDrawer(false);
              }}
              aria-expanded={showAddForm}
              className="inline-flex items-center justify-center gap-1.5 px-3 py-2 text-xs font-semibold text-slate-800 dark:text-slate-100 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg transition-colors whitespace-nowrap shrink-0"
            >
              <Plus className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
              <span>Add Rule</span>
            </button>

            <button
              type="button"
              onClick={() => {
                setShowSyncDrawer((prev) => !prev);
                setShowAddForm(false);
                setShowImportDrawer(false);
              }}
              aria-expanded={showSyncDrawer}
              className={`inline-flex items-center justify-center gap-1.5 px-3 py-2 text-xs font-medium rounded-lg transition-colors whitespace-nowrap shrink-0 ${
                syncActive
                  ? 'text-sky-800 dark:text-sky-200 bg-sky-100/80 dark:bg-sky-950/60 hover:bg-sky-200/80 dark:hover:bg-sky-900/60'
                  : 'text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700'
              }`}
            >
              <FolderSync className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
              <span>Sync</span>
            </button>

            <button
              type="button"
              onClick={() => {
                setShowImportDrawer((prev) => !prev);
                setShowAddForm(false);
                setShowSyncDrawer(false);
              }}
              aria-expanded={showImportDrawer}
              className="inline-flex items-center justify-center gap-1.5 px-3 py-2 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg transition-colors whitespace-nowrap shrink-0"
            >
              <Upload className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
              <span>Import</span>
            </button>

            <button
              type="button"
              onClick={onResetSeedRules}
              aria-label="Reset seed triage rules"
              title="Reset seed rules"
              className="inline-flex items-center justify-center gap-1.5 px-2.5 py-2 text-xs font-medium text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200 bg-slate-100 dark:bg-slate-800 rounded-lg transition-colors whitespace-nowrap shrink-0"
            >
              <RotateCcw className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
              <span>Reset Seed</span>
            </button>
          </div>
        </div>

        {/* Capacity Meter */}
        <div
          role="progressbar"
          aria-label="Rule library capacity"
          aria-valuenow={rules.length}
          aria-valuemin={0}
          aria-valuemax={MAX_LIBRARY_RULES}
          className="w-full h-1.5 bg-slate-100 dark:bg-slate-800 rounded-full overflow-hidden"
        >
          <div
            className={`h-full transition-transform duration-200 origin-left ${
              rules.length >= MAX_LIBRARY_RULES
                ? 'bg-amber-500'
                : 'bg-sky-600 dark:bg-sky-400'
            }`}
            style={{ width: `${capacityPct}%` }}
          />
        </div>

        {statusBanner && (
          <p
            role="status"
            className="text-xs font-medium text-sky-700 dark:text-sky-300"
          >
            {statusBanner}
          </p>
        )}

        {/* Two-Way Sync Drawer (Workspace PC <-> Pixel 11 + Direct Git Repo File Binding) */}
        {showSyncDrawer && (
          <div className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-3 text-xs">
            <div className="space-y-1.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <label className="inline-flex items-center gap-2 font-semibold text-slate-800 dark:text-slate-200 cursor-pointer select-none">
                  <input
                    type="checkbox"
                    checked={workspaceAutoSync}
                    onChange={(e) => onToggleWorkspaceAutoSync(e.target.checked)}
                    className="w-4 h-4 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500"
                  />
                  <span>Two-Way PC ↔ Pixel 11 Workspace Sync</span>
                </label>

                <button
                  type="button"
                  onClick={onSyncWorkspaceNow}
                  className="inline-flex items-center gap-1 px-2.5 py-1 text-xs font-medium text-slate-800 dark:text-slate-200 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-md whitespace-nowrap shrink-0"
                >
                  <RefreshCw className="w-3 h-3" aria-hidden="true" />
                  <span>Sync Now</span>
                </button>
              </div>
              <p className="text-[11px] text-slate-500 dark:text-slate-400 leading-relaxed">
                Automatically mirrors your 25-rule library to <code className="font-mono">.triage/triage-library.json</code> and <code className="font-mono">.agents/AGENTS.md</code> on the host server so Windows PC, Pixel 11, and Antigravity share rules automatically.
              </p>
            </div>

            <div className="pt-2.5 border-t border-slate-200 dark:border-slate-800 space-y-2">
              <p className="font-semibold text-slate-800 dark:text-slate-200">
                Antigravity IDE &amp; Android Studio Agent Playbook (<code className="font-mono">.agents/AGENTS.md</code>)
              </p>
              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  onClick={onSyncAgentsPlaybookNow}
                  className="inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium text-sky-800 dark:text-sky-200 bg-sky-50 dark:bg-sky-950/60 hover:bg-sky-100 dark:hover:bg-sky-900/60 rounded-lg whitespace-nowrap shrink-0"
                >
                  <Terminal className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>Sync .agents/AGENTS.md</span>
                </button>
                <button
                  type="button"
                  onClick={onDownloadAgentsPlaybook}
                  className="inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium text-slate-800 dark:text-slate-200 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg whitespace-nowrap shrink-0"
                >
                  <Download className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>Download AGENTS.md</span>
                </button>
              </div>
            </div>

            <div className="pt-2.5 border-t border-slate-200 dark:border-slate-800 space-y-2">
              <p className="font-semibold text-slate-800 dark:text-slate-200">
                Direct Android Git Repo File Binding (Desktop Chrome / Edge)
              </p>
              {linkedRepoFileName ? (
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="font-mono text-emerald-700 dark:text-emerald-400">
                    Bound to: {linkedRepoFileName} (auto-writing changes)
                  </span>
                  <button
                    type="button"
                    onClick={onUnlinkRepoFile}
                    className="px-2.5 py-1 text-xs font-medium text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200"
                  >
                    Unlink
                  </button>
                </div>
              ) : (
                <div className="flex flex-wrap items-center gap-2">
                  <button
                    type="button"
                    onClick={() => onBindLocalRepoFile('open')}
                    className="inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium text-slate-800 dark:text-slate-200 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg"
                  >
                    <Link2 className="w-3.5 h-3.5" aria-hidden="true" />
                    <span>Link Existing Repo JSON...</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => onBindLocalRepoFile('create')}
                    className="inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium text-sky-700 dark:text-sky-300 bg-sky-50 dark:bg-sky-950/60 hover:bg-sky-100 dark:hover:bg-sky-900/60 rounded-lg"
                  >
                    <span>Create Repo JSON...</span>
                  </button>
                </div>
              )}
            </div>
          </div>
        )}

        {/* Manual Upsert Rule Form */}
        {showAddForm && (
          <form
            onSubmit={handleManualSubmit}
            className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-3"
          >
            <div className="grid grid-cols-1 sm:grid-cols-3 gap-2.5">
              <div className="sm:col-span-3">
                <label
                  htmlFor="manual-rule-title"
                  className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
                >
                  Rule Title (deduplicates exact, fuzzy, and crash-fingerprint matches)
                </label>
                <input
                  id="manual-rule-title"
                  type="text"
                  value={newTitle}
                  onChange={(e) => setNewTitle(e.target.value)}
                  placeholder="e.g., Compose rememberSaveable Custom Saver Parcelable Crash"
                  className="w-full px-3 py-2 text-xs bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500"
                />
              </div>

              <div>
                <label
                  htmlFor="manual-rule-category"
                  className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
                >
                  Category
                </label>
                <select
                  id="manual-rule-category"
                  value={newCategory}
                  onChange={(e) => setNewCategory(e.target.value as TriageCategory)}
                  className="w-full px-3 py-2 text-xs bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100"
                >
                  {TRIAGE_CATEGORIES.map((cat) => (
                    <option key={cat} value={cat}>
                      {CATEGORY_LABELS[cat]}
                    </option>
                  ))}
                </select>
              </div>

              <div>
                <label
                  htmlFor="manual-rule-severity"
                  className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
                >
                  Severity
                </label>
                <select
                  id="manual-rule-severity"
                  value={newSeverity}
                  onChange={(e) => setNewSeverity(e.target.value as TriageSeverity)}
                  className="w-full px-3 py-2 text-xs bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100"
                >
                  {TRIAGE_SEVERITIES.map((sev) => (
                    <option key={sev} value={sev}>
                      {SEVERITY_LABELS[sev]}
                    </option>
                  ))}
                </select>
              </div>
            </div>

            <div>
              <label
                htmlFor="manual-rule-steps"
                className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
              >
                Fix Steps (one action per line)
              </label>
              <textarea
                id="manual-rule-steps"
                rows={3}
                value={newStepsText}
                onChange={(e) => setNewStepsText(e.target.value)}
                placeholder={'Implement mapSaver or @Parcelize on state holder.\nVerify state restoration with StateRestorationTester.'}
                className="w-full p-2.5 text-xs bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100"
              />
            </div>

            <div>
              <label
                htmlFor="manual-rule-snippet"
                className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
              >
                Optional Kotlin / ProGuard Snippet
              </label>
              <input
                id="manual-rule-snippet"
                type="text"
                value={newSnippet}
                onChange={(e) => setNewSnippet(e.target.value)}
                placeholder="@Parcelize data class FilterUiState(...) : Parcelable"
                className="w-full px-3 py-2 text-xs font-mono bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100"
              />
            </div>

            {formError && (
              <p role="alert" className="text-xs text-red-600 dark:text-red-400">
                {formError}
              </p>
            )}

            <div className="flex items-center justify-end gap-2">
              <button
                type="button"
                onClick={() => {
                  setShowAddForm(false);
                  setFormError(null);
                }}
                className="px-3 py-1.5 text-xs font-medium text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200"
              >
                Cancel
              </button>
              <button
                type="submit"
                className="px-4 py-1.5 text-xs font-semibold text-white bg-sky-600 hover:bg-sky-500 dark:bg-sky-500 dark:text-slate-950 rounded-lg transition-colors"
              >
                Save &amp; Score Rule
              </button>
            </div>
          </form>
        )}

        {/* Portable JSON Import Drawer */}
        {showImportDrawer && (
          <div className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="text-xs font-semibold text-slate-800 dark:text-slate-200">
                Import <code className="font-mono">triage-library.json</code>
              </span>

              <div className="inline-flex items-center gap-1 p-0.5 bg-slate-100 dark:bg-slate-950 rounded-md border border-slate-200 dark:border-slate-800">
                <button
                  type="button"
                  onClick={() => setImportMode('merge')}
                  className={`px-2.5 py-1 text-xs font-medium rounded ${
                    importMode === 'merge'
                      ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white'
                      : 'text-slate-500'
                  }`}
                >
                  Merge &amp; Deduplicate
                </button>
                <button
                  type="button"
                  onClick={() => setImportMode('replace')}
                  className={`px-2.5 py-1 text-xs font-medium rounded ${
                    importMode === 'replace'
                      ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white'
                      : 'text-slate-500'
                  }`}
                >
                  Replace Library
                </button>
              </div>
            </div>

            <div className="flex items-center gap-2">
              <input
                ref={fileInputRef}
                type="file"
                accept=".json,application/json"
                onChange={handleFileChange}
                className="hidden"
              />
              <button
                type="button"
                onClick={() => fileInputRef.current?.click()}
                className="px-3 py-1.5 text-xs font-medium text-slate-800 dark:text-slate-200 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg"
              >
                Choose JSON File...
              </button>
              <span className="text-xs text-slate-500">or paste JSON below:</span>
            </div>

            <textarea
              aria-label="Paste triage-library.json content"
              rows={4}
              value={importText}
              onChange={(e) => setImportText(e.target.value)}
              placeholder='{"schemaVersion": 1, "rules": [...]}'
              className="w-full p-2.5 text-xs font-mono bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100"
            />

            {importError && (
              <p role="alert" className="text-xs text-red-600 dark:text-red-400">
                {importError}
              </p>
            )}

            <div className="flex items-center justify-end gap-2">
              <button
                type="button"
                onClick={() => {
                  setShowImportDrawer(false);
                  setImportError(null);
                }}
                className="px-3 py-1.5 text-xs font-medium text-slate-600 dark:text-slate-400"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={handlePasteImport}
                className="px-3.5 py-1.5 text-xs font-semibold text-white bg-sky-600 hover:bg-sky-500 dark:bg-sky-500 dark:text-slate-950 rounded-lg"
              >
                Import Pasted JSON
              </button>
            </div>
          </div>
        )}

        {/* Search & Segmented Category Filter */}
        <div className="pt-1 space-y-2.5">
          <div className="relative">
            <label htmlFor="library-search" className="sr-only">
              Search triage rules
            </label>
            <Search
              className="w-3.5 h-3.5 text-slate-400 absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none"
              aria-hidden="true"
            />
            <input
              id="library-search"
              type="search"
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
              placeholder="Search rules by title, fingerprint (fp-...), fix step, or snippet..."
              className="w-full pl-8 pr-3 py-2 text-xs bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 placeholder:text-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500"
            />
          </div>

          <div
            role="group"
            aria-label="Filter rules by category"
            className="flex flex-wrap items-center gap-1 p-1 bg-slate-100 dark:bg-slate-950 border border-slate-200/80 dark:border-slate-800 rounded-lg"
          >
            {CATEGORY_FILTERS.map((cat) => {
              const active = categoryFilter === cat.id;
              return (
                <button
                  key={cat.id}
                  type="button"
                  onClick={() => setCategoryFilter(cat.id)}
                  aria-pressed={active}
                  className={`px-2.5 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 ${
                    active
                      ? 'bg-white dark:bg-slate-800 text-slate-900 dark:text-white shadow-xs'
                      : 'text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200'
                  }`}
                >
                  {cat.label}
                </button>
              );
            })}
          </div>
        </div>
      </div>

      {/* Flat High-Density Rule Rows (No Nested Cards) */}
      {filteredRules.length === 0 ? (
        <div className="p-8 text-center space-y-2">
          <p className="text-sm font-semibold text-slate-800 dark:text-slate-200">
            {rules.length === 0
              ? 'Triage library is empty'
              : 'No rules match current filter'}
          </p>
          <p className="text-xs text-slate-500 dark:text-slate-400">
            {rules.length === 0
              ? 'Add a rule manually, import triage-library.json, or run triage to populate up to 25 self-pruning rules.'
              : 'Clear your search query or switch category filter to view all rules.'}
          </p>
          {rules.length > 0 ? (
            <button
              type="button"
              onClick={() => {
                setSearchQuery('');
                setCategoryFilter('all');
              }}
              className="mt-2 px-3.5 py-1.5 text-xs font-semibold text-sky-700 dark:text-sky-300 bg-sky-50 dark:bg-sky-950/50 rounded-lg"
            >
              Reset Filters
            </button>
          ) : (
            <button
              type="button"
              onClick={onResetSeedRules}
              className="mt-2 px-3.5 py-1.5 text-xs font-semibold text-white bg-sky-600 rounded-lg"
            >
              Load Default Android Rules
            </button>
          )}
        </div>
      ) : (
        <ul className="divide-y divide-slate-200 dark:divide-slate-800">
          {filteredRules.map((rule) => {
            const score = calculateRuleScore(rule, nowMs);
            const showMath = expandedScoreId === rule.id;

            return (
              <li
                key={rule.id}
                className="p-4 sm:px-5 hover:bg-slate-50/70 dark:hover:bg-slate-800/30 transition-colors space-y-2"
              >
                <div className="flex items-start justify-between gap-3">
                  <h3 className="min-w-0 flex-1 text-sm font-semibold text-slate-900 dark:text-slate-100 leading-snug">
                    {rule.title}
                  </h3>

                  {/* Row Actions */}
                  <div className="flex items-center gap-1 shrink-0">
                    <button
                      type="button"
                      onClick={() => onRecordHit(rule.id)}
                      aria-label={`Record hit for '${rule.title}'`}
                      title="Record hit (+1 usage)"
                      className="min-h-8 inline-flex items-center gap-1 px-2.5 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-300 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-md transition-colors whitespace-nowrap"
                    >
                      <Zap className="w-3 h-3 text-sky-600 dark:text-sky-400" aria-hidden="true" />
                      <span className="font-mono tabular-nums">+1</span>
                    </button>

                    <button
                      type="button"
                      onClick={() => onTogglePin(rule.id)}
                      aria-label={
                        rule.pinned
                          ? `Unpin '${rule.title}'`
                          : `Pin '${rule.title}'`
                      }
                      title={rule.pinned ? 'Unpin rule' : 'Pin rule (+1000 score)'}
                      className={`min-h-8 min-w-8 inline-flex items-center justify-center p-1.5 rounded-md transition-colors ${
                        rule.pinned
                          ? 'text-sky-600 dark:text-sky-400 bg-sky-50 dark:bg-sky-950/60'
                          : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800'
                      }`}
                    >
                      {rule.pinned ? (
                        <Pin className="w-3.5 h-3.5" aria-hidden="true" />
                      ) : (
                        <PinOff className="w-3.5 h-3.5" aria-hidden="true" />
                      )}
                    </button>

                    <button
                      type="button"
                      onClick={() =>
                        setExpandedScoreId((prev) => (prev === rule.id ? null : rule.id))
                      }
                      aria-expanded={showMath}
                      aria-label={`Inspect score formula for '${rule.title}'`}
                      title="Inspect priority score math"
                      className="min-h-8 min-w-8 inline-flex items-center justify-center p-1.5 text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 rounded-md transition-colors"
                    >
                      <Calculator className="w-3.5 h-3.5" aria-hidden="true" />
                    </button>

                    <button
                      type="button"
                      onClick={() => onDeleteRule(rule.id)}
                      aria-label={`Delete '${rule.title}'`}
                      title="Delete rule"
                      className="min-h-8 min-w-8 inline-flex items-center justify-center p-1.5 text-slate-400 hover:text-red-600 dark:hover:text-red-400 hover:bg-red-50 dark:hover:bg-red-950/40 rounded-md transition-colors"
                    >
                      <Trash2 className="w-3.5 h-3.5" aria-hidden="true" />
                    </button>
                  </div>
                </div>

                {/* Unboxed Metadata Line (Zero-Pill Discipline + Tabular Numerals) */}
                <p className="text-xs text-slate-500 dark:text-slate-400 tabular-nums leading-relaxed">
                  <span
                    className={
                      rule.severity === 'critical'
                        ? 'text-red-700 dark:text-red-400 font-semibold'
                        : rule.severity === 'high'
                          ? 'text-amber-700 dark:text-amber-400 font-medium'
                          : 'text-slate-700 dark:text-slate-300'
                    }
                  >
                    {SEVERITY_LABELS[rule.severity]}
                  </span>{' '}
                  <span className="whitespace-nowrap">
                    · {CATEGORY_LABELS[rule.category]}
                  </span>{' '}
                  <span className="whitespace-nowrap">
                    ·{' '}
                    <span className="font-mono text-slate-700 dark:text-slate-200">
                      Score {score.totalScore}
                    </span>
                  </span>{' '}
                  <span className="whitespace-nowrap">
                    · {rule.hitCount} hit{rule.hitCount === 1 ? '' : 's'}
                  </span>{' '}
                  <span className="whitespace-nowrap">
                    · Used {score.daysSinceUse}d ago
                  </span>
                  {rule.fingerprint && (
                    <>
                      {' '}
                      <span
                        title={rule.fingerprintLabel ?? rule.fingerprint}
                        className="whitespace-nowrap font-mono text-slate-600 dark:text-slate-300"
                      >
                        · {rule.fingerprint}
                      </span>
                    </>
                  )}
                  {rule.pinned && (
                    <>
                      {' '}
                      <span className="whitespace-nowrap">
                        ·{' '}
                        <span className="text-sky-700 dark:text-sky-400 font-medium">
                          Pinned
                        </span>
                      </span>
                    </>
                  )}
                  {score.isStale && (
                    <>
                      {' '}
                      <span className="whitespace-nowrap">
                        ·{' '}
                        <span className="text-amber-700 dark:text-amber-400 font-medium">
                          Stale eligible
                        </span>
                      </span>
                    </>
                  )}
                </p>

                {/* Priority Formula Breakdown */}
                {showMath && (
                  <div className="px-3 py-2 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-[11px] font-mono text-slate-600 dark:text-slate-300 tabular-nums">
                    severityWeight(+{score.severityWeight}) + usageScore(+{score.usageScore}) - recencyPenalty({score.recencyPenalty}) + freshnessBonus(+{score.freshnessBonus}) + pinBonus(+{score.pinBonus}) ={' '}
                    <strong className="text-slate-900 dark:text-white">
                      {score.totalScore}
                    </strong>{' '}
                    (age {score.ageDays}d)
                  </div>
                )}

                {/* Concise Fix Steps */}
                <ul className="space-y-1 text-xs text-slate-600 dark:text-slate-300">
                  {rule.fixSteps.map((step, i) => (
                    <li key={i} className="leading-relaxed">
                      <span className="font-mono text-slate-400 mr-1.5 tabular-nums">
                        {i + 1}.
                      </span>
                      {step}
                    </li>
                  ))}
                </ul>

                {rule.snippet && (
                  <pre className="p-2.5 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-[11px] font-mono text-slate-700 dark:text-slate-300 whitespace-pre-wrap break-words">
                    {rule.snippet}
                  </pre>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
