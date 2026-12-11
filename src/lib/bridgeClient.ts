import type { TriageRule } from '../types/triage';
import { exportTriageLibraryJson, importTriageLibraryJson } from './triageLibrary';

const LAN_TOKEN_STORAGE_KEY = 'devinehelp_lan_token_v1';

/**
 * Captures optional ?lanToken=<token> from initial Pixel 11 LAN bookmark URL into localStorage
 * and scrubs it from the address bar so it does not linger in browser history.
 */
export function getLanAuthHeaders(): Record<string, string> {
  if (typeof window === 'undefined') return {};
  try {
    const url = new URL(window.location.href);
    const fromQuery = url.searchParams.get('lanToken')?.trim();
    if (fromQuery) {
      localStorage.setItem(LAN_TOKEN_STORAGE_KEY, fromQuery);
      url.searchParams.delete('lanToken');
      window.history.replaceState({}, document.title, url.pathname + url.search + url.hash);
      return { 'X-Devinehelp-Token': fromQuery };
    }
    const stored = localStorage.getItem(LAN_TOKEN_STORAGE_KEY)?.trim();
    return stored ? { 'X-Devinehelp-Token': stored } : {};
  } catch {
    return {};
  }
}

export interface AdbDeviceSummary {
  serial: string;
  state: string;
  model: string;
}

export interface AdbStatusResponse {
  ok: boolean;
  adbInstalled: boolean;
  devices: AdbDeviceSummary[];
  detail: string;
}

export interface AdbCaptureResponse {
  ok: boolean;
  empty?: boolean;
  adbInstalled?: boolean;
  device?: AdbDeviceSummary;
  rawLog?: string;
  capturedAtIso?: string;
  error?: string;
}

export async function fetchAdbStatus(): Promise<AdbStatusResponse> {
  const res = await fetch('/api/adb/status', {
    headers: { ...getLanAuthHeaders() },
  });
  if (!res.ok) {
    return {
      ok: false,
      adbInstalled: false,
      devices: [],
      detail: `ADB status endpoint returned HTTP ${res.status}.`,
    };
  }
  return (await res.json()) as AdbStatusResponse;
}

export async function captureAdbCrash(): Promise<AdbCaptureResponse> {
  const res = await fetch('/api/adb/capture', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Requested-With': 'DevinehelpClient',
      ...getLanAuthHeaders(),
    },
    body: JSON.stringify({}),
  });
  const data = (await res.json().catch(() => ({}))) as AdbCaptureResponse;
  if (!res.ok) {
    return {
      ok: false,
      adbInstalled: data.adbInstalled,
      error: data.error || `ADB capture returned HTTP ${res.status}.`,
    };
  }
  return data;
}

export interface WorkspaceSyncPullResult {
  exists: boolean;
  updatedAtMs: number | null;
  rules: TriageRule[];
}

export async function pullWorkspaceLibrarySync(): Promise<WorkspaceSyncPullResult> {
  const res = await fetch('/api/library-sync', {
    headers: { ...getLanAuthHeaders() },
  });
  if (!res.ok) {
    throw new Error(`Workspace sync read failed (HTTP ${res.status}).`);
  }
  const data = (await res.json()) as {
    exists: boolean;
    updatedAtMs: number | null;
    bundleJson: string | null;
  };
  if (!data.exists || !data.bundleJson) {
    return { exists: false, updatedAtMs: null, rules: [] };
  }
  const imported = importTriageLibraryJson(data.bundleJson, [], 'replace');
  return {
    exists: true,
    updatedAtMs: data.updatedAtMs,
    rules: imported.rules,
  };
}

export async function pushWorkspaceLibrarySync(
  rules: TriageRule[],
  options: { syncPlaybook?: boolean } = {}
): Promise<{
  updatedAtMs: number;
  ruleCount: number;
  playbookSynced: boolean;
  playbookError?: string;
}> {
  const bundleJson = exportTriageLibraryJson(rules);
  const res = await fetch('/api/library-sync', {
    method: 'PUT',
    headers: {
      'Content-Type': 'application/json',
      'X-Requested-With': 'DevinehelpClient',
      ...getLanAuthHeaders(),
    },
    body: JSON.stringify({
      bundleJson,
      syncPlaybook: Boolean(options.syncPlaybook),
    }),
  });
  const data = (await res.json().catch(() => ({}))) as {
    ok?: boolean;
    updatedAtMs?: number;
    ruleCount?: number;
    playbookSynced?: boolean;
    playbookError?: string;
    error?: string;
  };
  if (!res.ok || !data.ok) {
    throw new Error(data.error || `Workspace sync write failed (HTTP ${res.status}).`);
  }
  return {
    updatedAtMs: data.updatedAtMs ?? Date.now(),
    ruleCount: data.ruleCount ?? rules.length,
    playbookSynced: Boolean(data.playbookSynced),
    playbookError: data.playbookError,
  };
}

export async function syncAntigravityPlaybookToWorkspace(
  rules: TriageRule[]
): Promise<{ updatedAtMs: number; ruleCount: number; relativePath: string }> {
  const bundleJson = exportTriageLibraryJson(rules);
  const res = await fetch('/api/antigravity/playbook', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Requested-With': 'DevinehelpClient',
      ...getLanAuthHeaders(),
    },
    body: JSON.stringify({ bundleJson }),
  });
  const data = (await res.json().catch(() => ({}))) as {
    ok?: boolean;
    updatedAtMs?: number;
    ruleCount?: number;
    relativePath?: string;
    error?: string;
  };
  if (!res.ok || !data.ok) {
    throw new Error(
      data.error || `Failed to write .agents/AGENTS.md (HTTP ${res.status}).`
    );
  }
  return {
    updatedAtMs: data.updatedAtMs ?? Date.now(),
    ruleCount: data.ruleCount ?? rules.length,
    relativePath: data.relativePath ?? '.agents/AGENTS.md',
  };
}

// Chrome File System Access API minimal typing for direct repo file binding
export interface LocalRepoFileHandle {
  name: string;
  getFile: () => Promise<File>;
  createWritable: () => Promise<{
    write: (data: string) => Promise<void>;
    close: () => Promise<void>;
  }>;
}

export function supportsFileSystemAccessApi(): boolean {
  return (
    typeof window !== 'undefined' &&
    'showSaveFilePicker' in window &&
    'showOpenFilePicker' in window
  );
}

export async function pickLocalRepoJsonHandle(
  mode: 'open' | 'create'
): Promise<LocalRepoFileHandle> {
  const win = window as unknown as {
    showOpenFilePicker?: (opts: unknown) => Promise<LocalRepoFileHandle[]>;
    showSaveFilePicker?: (opts: unknown) => Promise<LocalRepoFileHandle>;
  };

  if (mode === 'open' && win.showOpenFilePicker) {
    const handles = await win.showOpenFilePicker({
      multiple: false,
      types: [
        {
          description: 'Devinehelp Triage Library JSON',
          accept: { 'application/json': ['.json'] },
        },
      ],
    });
    if (!handles[0]) throw new Error('No file selected.');
    return handles[0];
  }

  if (win.showSaveFilePicker) {
    return await win.showSaveFilePicker({
      suggestedName: 'triage-library.json',
      types: [
        {
          description: 'Devinehelp Triage Library JSON',
          accept: { 'application/json': ['.json'] },
        },
      ],
    });
  }

  throw new Error(
    'Direct file binding requires top-level desktop Chrome/Edge (not inside an embedded preview iframe). Use Two-Way Workspace Sync instead.'
  );
}

export async function writeRulesToRepoHandle(
  handle: LocalRepoFileHandle,
  rules: TriageRule[]
): Promise<void> {
  const writable = await handle.createWritable();
  await writable.write(exportTriageLibraryJson(rules));
  await writable.close();
}

export async function readRulesFromRepoHandle(
  handle: LocalRepoFileHandle
): Promise<TriageRule[]> {
  const file = await handle.getFile();
  const text = await file.text();
  if (!text.trim()) return [];
  return importTriageLibraryJson(text, [], 'replace').rules;
}
