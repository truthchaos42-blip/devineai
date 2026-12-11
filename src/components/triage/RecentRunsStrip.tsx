import { Clock } from 'lucide-react';
import { CATEGORY_LABELS } from '../../types/triage';
import type { TriageExecutionResult } from '../../lib/inferenceClient';

interface RecentRunsStripProps {
  recentRuns: TriageExecutionResult[];
  activeRunId: string | null;
  onSelectRun: (run: TriageExecutionResult) => void;
}

export function RecentRunsStrip({
  recentRuns,
  activeRunId,
  onSelectRun,
}: RecentRunsStripProps) {
  if (recentRuns.length <= 1) return null;

  return (
    <div className="flex items-center gap-1.5 pb-3 border-b border-slate-200 dark:border-slate-800 overflow-x-auto">
      <Clock className="w-3.5 h-3.5 text-slate-400 shrink-0" aria-hidden="true" />
      <span className="text-xs text-slate-500 dark:text-slate-400 shrink-0 mr-1">
        Recent:
      </span>
      {recentRuns.map((run, idx) => {
        const active = activeRunId === run.id;
        return (
          <button
            key={run.id}
            type="button"
            onClick={() => onSelectRun(run)}
            className={`px-2.5 py-1 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 tabular-nums ${
              active
                ? 'bg-slate-900 text-white dark:bg-slate-800 dark:text-white'
                : 'bg-slate-100 dark:bg-slate-950 text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200'
            }`}
          >
            #{recentRuns.length - idx} · {CATEGORY_LABELS[run.rescue.data.category]}
          </button>
        );
      })}
    </div>
  );
}
