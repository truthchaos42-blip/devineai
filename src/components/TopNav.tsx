import { useEffect, useState } from 'react';
import { Download, KeyRound, ShieldCheck, X } from 'lucide-react';

export type ActiveNavSection = 'workspace' | 'rescue_lab' | 'prompt_schema' | 'pixel_parity';

interface TopNavProps {
  activeSection: ActiveNavSection;
  onSelectSection: (section: ActiveNavSection) => void;
  onExportLibrary: () => void;
}

const NAV_ITEMS: Array<{ id: ActiveNavSection; label: string }> = [
  { id: 'workspace', label: 'Workspace' },
  { id: 'rescue_lab', label: 'JSON Rescue Lab' },
  { id: 'prompt_schema', label: 'Prompt & Schema' },
  { id: 'pixel_parity', label: 'Android Companion' },
];

interface LicenseStatus {
  licensed: boolean;
  tier: 'free' | 'pro_lifetime';
  holder?: string;
  issuedAt?: string;
}

export function TopNav({
  activeSection,
  onSelectSection,
  onExportLibrary,
}: TopNavProps) {
  const [license, setLicense] = useState<LicenseStatus>({ licensed: false, tier: 'free' });
  const [licenseModalOpen, setLicenseModalOpen] = useState(false);
  const [keyInput, setKeyInput] = useState('');
  const [licenseError, setLicenseError] = useState<string | null>(null);
  const [licenseBusy, setLicenseBusy] = useState(false);

  useEffect(() => {
    fetch('/api/license')
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (data && typeof data.licensed === 'boolean') {
          setLicense(data);
        }
      })
      .catch(() => {
        // Offline WebView fallback without local server
      });
  }, []);

  useEffect(() => {
    if (!licenseModalOpen) return;
    const onKeyDown = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') setLicenseModalOpen(false);
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [licenseModalOpen]);

  async function handleActivateLicense(e: React.FormEvent) {
    e.preventDefault();
    setLicenseBusy(true);
    setLicenseError(null);
    try {
      const res = await fetch('/api/license', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-Requested-With': 'DevinehelpClient',
        },
        body: JSON.stringify({ key: keyInput }),
      });
      const data = await res.json();
      if (!res.ok || !data.licensed) {
        setLicenseError(data.error || 'Invalid license key.');
      } else {
        setLicense(data);
        setKeyInput('');
        setLicenseModalOpen(false);
      }
    } catch {
      setLicenseError('Local server unavailable.');
    } finally {
      setLicenseBusy(false);
    }
  }

  async function handleDeactivateLicense() {
    setLicenseBusy(true);
    setLicenseError(null);
    try {
      const res = await fetch('/api/license', {
        method: 'DELETE',
        headers: { 'X-Requested-With': 'DevinehelpClient' },
      });
      if (res.ok) {
        setLicense({ licensed: false, tier: 'free' });
      }
    } catch {
      setLicenseError('Local server unavailable.');
    } finally {
      setLicenseBusy(false);
    }
  }

  return (
    <>
    <header className="sticky top-0 z-30 h-14 flex items-center justify-between gap-8 px-4 sm:px-6 bg-white/95 dark:bg-slate-950/95 backdrop-blur border-b border-slate-200 dark:border-slate-800">
      <a
        href="#workspace"
        onClick={(e) => {
          e.preventDefault();
          onSelectSection('workspace');
        }}
        className="inline-flex items-baseline gap-2 text-base sm:text-lg font-bold tracking-tight text-slate-900 dark:text-slate-100 whitespace-nowrap shrink-0 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-500 rounded"
      >
        <span>TraceShield</span>
        <span className="text-[11px] font-medium text-slate-500 dark:text-slate-400">
          by DevineAI
        </span>
      </a>

      <nav
        aria-label="Primary navigation"
        className="hidden md:flex items-center gap-6 text-sm font-medium"
      >
        {NAV_ITEMS.map((item) => {
          const isActive = activeSection === item.id;
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => onSelectSection(item.id)}
              aria-current={isActive ? 'page' : undefined}
              className={`py-1 whitespace-nowrap shrink-0 transition-colors border-b-2 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-500 ${
                isActive
                  ? 'border-sky-600 dark:border-sky-400 text-slate-900 dark:text-white font-semibold'
                  : 'border-transparent text-slate-600 dark:text-slate-400 hover:text-slate-900 dark:hover:text-slate-200 hover:border-slate-300 dark:hover:border-slate-700'
              }`}
            >
              {item.label}
            </button>
          );
        })}
      </nav>

      <div className="flex items-center gap-2.5 shrink-0">
        <button
          type="button"
          onClick={() => setLicenseModalOpen(true)}
          className={`inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium rounded-lg border transition-colors whitespace-nowrap shrink-0 ${
            license.licensed
              ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
              : 'border-slate-300 dark:border-slate-700 text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800'
          }`}
          title={license.licensed ? `Licensed to ${license.holder}` : 'Activate one-time Pro license key'}
        >
          {license.licensed ? (
            <ShieldCheck className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
          ) : (
            <KeyRound className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
          )}
          <span>{license.licensed ? 'Pro Lifetime' : 'Activate Key'}</span>
        </button>

        <button
          type="button"
          onClick={onExportLibrary}
          className="inline-flex items-center gap-2 px-3.5 py-2 text-xs font-semibold text-white bg-sky-600 hover:bg-sky-500 dark:bg-sky-500 dark:hover:bg-sky-400 dark:text-slate-950 rounded-lg transition-colors whitespace-nowrap shrink-0 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-500"
        >
          <Download className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
          <span>Export Library JSON</span>
        </button>
      </div>
    </header>

    {licenseModalOpen && (
      <div
        className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/60 backdrop-blur-xs p-4"
        role="dialog"
        aria-modal="true"
        aria-labelledby="license-modal-title"
        onClick={(e) => {
          if (e.target === e.currentTarget) setLicenseModalOpen(false);
        }}
      >
        <div className="w-full max-w-md rounded-xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 p-5 shadow-xl">
          <div className="flex items-center justify-between mb-3">
            <h2 id="license-modal-title" className="text-sm font-semibold text-slate-900 dark:text-slate-100">
              TraceShield One-Time License
            </h2>
            <button
              type="button"
              onClick={() => setLicenseModalOpen(false)}
              className="p-1 rounded text-slate-500 hover:text-slate-800 dark:hover:text-slate-200"
              aria-label="Close license dialog"
            >
              <X className="w-4 h-4" />
            </button>
          </div>

          {license.licensed ? (
            <div className="space-y-3 text-xs text-slate-600 dark:text-slate-300">
              <p className="font-medium text-emerald-600 dark:text-emerald-400">
                Active: Pro (One-Time Lifetime License)
              </p>
              <p>Licensed to: <span className="font-mono">{license.holder}</span></p>
              {license.issuedAt && <p>Issued: {license.issuedAt}</p>}
              <div className="pt-2 flex justify-end">
                <button
                  type="button"
                  disabled={licenseBusy}
                  onClick={handleDeactivateLicense}
                  className="px-3 py-1.5 text-xs rounded-lg border border-rose-500/40 text-rose-600 dark:text-rose-400 hover:bg-rose-500/10 disabled:opacity-50"
                >
                  {licenseBusy ? 'Removing...' : 'Remove Key'}
                </button>
              </div>
            </div>
          ) : (
            <form onSubmit={handleActivateLicense} className="space-y-3">
              <p className="text-xs text-slate-600 dark:text-slate-400">
                One-time purchase, zero subscriptions. Verified 100% offline with Ed25519—paste your <code className="font-mono">TS1-...</code> key to register your Pro Lifetime license on this PC.
              </p>
              <input
                type="text"
                value={keyInput}
                onChange={(e) => setKeyInput(e.target.value)}
                placeholder="TS1-..."
                className="w-full px-3 py-2 text-xs font-mono rounded-lg border border-slate-300 dark:border-slate-700 bg-slate-50 dark:bg-slate-950 text-slate-900 dark:text-slate-100 focus:outline-2 focus:outline-sky-500"
              />
              {licenseError && (
                <p className="text-xs text-rose-600 dark:text-rose-400">{licenseError}</p>
              )}
              <div className="flex justify-end gap-2">
                <button
                  type="button"
                  onClick={() => setLicenseModalOpen(false)}
                  className="px-3 py-1.5 text-xs rounded-lg border border-slate-300 dark:border-slate-700 text-slate-600 dark:text-slate-300"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={licenseBusy || !keyInput.trim()}
                  className="px-3 py-1.5 text-xs font-semibold rounded-lg bg-sky-600 text-white hover:bg-sky-500 disabled:opacity-50"
                >
                  {licenseBusy ? 'Verifying...' : 'Activate Offline'}
                </button>
              </div>
            </form>
          )}
        </div>
      </div>
    )}
    </>
  );
}
