import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const BROWSER_CANDIDATES = [
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
];

const SYNTHETIC_MAPPING = [
  'com.devinehelp.app.ui.RuleListScreenKt -> a.b.c:',
  '    10:42:void RuleListContent(java.util.List):88:120 -> a',
].join('\n');

const SYNTHETIC_RAW_CRASH = [
  'E/AndroidRuntime: FATAL EXCEPTION: main',
  'E/AndroidRuntime: Patient: John Doe | MRN: 9948210 | SSN: 123-45-6789 | Phone: (555) 867-5309 | Email: jdoe@clinic.example.org',
  'E/AndroidRuntime: DebugToken: AIzaSyDummyTestKey1234567890abcdef',
  'E/AndroidRuntime: java.lang.IllegalArgumentException: Key "rule_sync" was already used. If you are using LazyColumn/LazyRow please make sure you provide a unique key.',
  'E/AndroidRuntime:     at a.b.c.a(SourceFile:24)',
  'E/AndroidRuntime:     at androidx.compose.foundation.lazy.LazyListKt.LazyColumn(LazyList.kt:112)',
].join('\n');

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

async function isServerUp(url) {
  try {
    const res = await fetch(url, { signal: AbortSignal.timeout(1500) });
    return res.ok;
  } catch {
    return false;
  }
}

async function waitForHttp(url, timeoutMs = 20_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await isServerUp(url)) return;
    await sleep(300);
  }
  throw new Error(`Timed out waiting for ${url}`);
}

class CdpClient {
  constructor(wsUrl) {
    this.ws = new WebSocket(wsUrl);
    this.nextId = 1;
    this.pending = new Map();
    this.ready = new Promise((resolve, reject) => {
      this.ws.addEventListener('open', resolve);
      this.ws.addEventListener('error', reject);
    });
    this.ws.addEventListener('message', (ev) => {
      const msg = JSON.parse(String(ev.data));
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) reject(new Error(msg.error.message));
        else resolve(msg.result);
      }
    });
  }

  async send(method, params = {}) {
    await this.ready;
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  close() {
    this.ws.close();
  }
}

function buildProofCardHtml(report) {
  const esc = (s) =>
    String(s)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;');

  const suitesHtml = (report.suites || [])
    .map(
      (s) => `
      <div class="metric-card">
        <div class="metric-top">
          <span class="badge ${s.passed ? 'badge-pass' : 'badge-fail'}">${s.passed ? 'PASS' : 'FAIL'}</span>
          <span class="duration">${(s.durationMs / 1000).toFixed(1)}s</span>
        </div>
        <div class="metric-title">${esc(s.name)}</div>
        <div class="metric-sub">${esc(s.summary)}</div>
      </div>`
    )
    .join('');

  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<title>TraceShield Proof Card</title>
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body {
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    background: #0b1120;
    color: #e2e8f0;
    padding: 32px;
    width: 1400px;
  }
  .header {
    display: flex;
    justify-content: space-between;
    align-items: flex-end;
    border-bottom: 1px solid #1e293b;
    padding-bottom: 18px;
    margin-bottom: 22px;
  }
  .brand { font-size: 26px; font-weight: 700; color: #f8fafc; letter-spacing: -0.02em; }
  .brand span { color: #38bdf8; }
  .subtitle { font-size: 13px; color: #94a3b8; margin-top: 4px; }
  .pill {
    background: #052e16;
    color: #4ade80;
    border: 1px solid #166534;
    padding: 6px 12px;
    border-radius: 999px;
    font-size: 12px;
    font-weight: 600;
  }
  .grid {
    display: grid;
    grid-template-columns: repeat(4, 1fr);
    gap: 14px;
    margin-bottom: 22px;
  }
  .metric-card {
    background: #111827;
    border: 1px solid #1f2937;
    border-radius: 12px;
    padding: 14px 16px;
  }
  .metric-top { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
  .badge { font-size: 11px; font-weight: 700; padding: 2px 8px; border-radius: 6px; }
  .badge-pass { background: #052e16; color: #4ade80; border: 1px solid #166534; }
  .badge-fail { background: #450a0a; color: #f87171; border: 1px solid #991b1b; }
  .duration { font-size: 11px; color: #64748b; font-variant-numeric: tabular-nums; }
  .metric-title { font-size: 13px; font-weight: 600; color: #f1f5f9; margin-bottom: 4px; }
  .metric-sub { font-size: 12px; color: #38bdf8; font-weight: 500; }
  .diff-grid {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 16px;
  }
  .panel {
    background: #0f172a;
    border: 1px solid #1e293b;
    border-radius: 12px;
    padding: 16px;
  }
  .panel-title {
    font-size: 12px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.05em;
    margin-bottom: 10px;
    display: flex;
    justify-content: space-between;
  }
  .panel-raw .panel-title { color: #f87171; }
  .panel-clean .panel-title { color: #4ade80; }
  pre {
    font-family: "Cascadia Code", Consolas, monospace;
    font-size: 11.5px;
    line-height: 1.5;
    white-space: pre-wrap;
    word-break: break-word;
    color: #cbd5e1;
  }
  .footer {
    margin-top: 18px;
    display: flex;
    justify-content: space-between;
    font-size: 11px;
    color: #64748b;
  }
</style>
</head>
<body>
  <div class="header">
    <div>
      <div class="brand">TraceShield <span>by DevineAI</span> — Reproducible Zero-Cloud Proof</div>
      <div class="subtitle">Local-First Zero-PHI Firewall · Streaming R8 Retracer · 0 ms Fingerprint · Ollama gemma4:e2b</div>
    </div>
    <div class="pill">0 Outbound Cloud Bytes · Proxy Blackholed (127.0.0.1 Only)</div>
  </div>
  <div class="grid">${suitesHtml}</div>
  <div class="diff-grid">
    <div class="panel panel-raw">
      <div class="panel-title"><span>Before: Raw PHI + Secret + Minified R8 Frame</span><span>UNSAFE FOR CLOUD</span></div>
      <pre>${esc(report.syntheticFixture?.rawInput || '')}</pre>
    </div>
    <div class="panel panel-clean">
      <div class="panel-title"><span>After: :core-firewall + :core-retrace + ${esc(report.syntheticFixture?.crashFingerprint?.hash || '')}</span><span>${esc(report.syntheticFixture?.redactedSpanCount || 0)} SPANS REDACTED · ${esc(report.syntheticFixture?.framesRemapped || 0)} FRAME RETRACED</span></div>
      <pre>${esc(report.syntheticFixture?.sanitizedRetracedOutput || '')}</pre>
    </div>
  </div>
  <div class="footer">
    <span>Generated: ${esc(report.generatedAt)} · Host: ${esc(report.host)}</span>
    <span>devineai.dev · gary@devineai.dev</span>
  </div>
</body>
</html>`;
}

async function main() {
  const browserExe = BROWSER_CANDIDATES.find((p) => existsSync(p));
  if (!browserExe) {
    throw new Error('Neither Chrome nor Edge found for headless screenshot capture.');
  }

  mkdirSync('docs/screenshots', { recursive: true });

  let serverProc = null;
  const alreadyUp = await isServerUp('http://127.0.0.1:3000');
  if (!alreadyUp) {
    console.log('Starting local TraceShield server on http://127.0.0.1:3000...');
    serverProc = spawn('npx', ['tsx', 'server.ts'], {
      shell: true,
      stdio: 'ignore',
      detached: false,
    });
    await waitForHttp('http://127.0.0.1:3000', 25_000);
  }

  const userDataDir = mkdtempSync(path.join(os.tmpdir(), 'traceshield-cdp-'));
  const cdpPort = 9229;
  const browserProc = spawn(
    browserExe,
    [
      '--headless=new',
      `--remote-debugging-port=${cdpPort}`,
      '--window-size=1440,920',
      `--user-data-dir=${userDataDir}`,
      'about:blank',
    ],
    { stdio: 'ignore' }
  );

  try {
    await waitForHttp(`http://127.0.0.1:${cdpPort}/json/list`, 15_000);
    const targets = await (await fetch(`http://127.0.0.1:${cdpPort}/json/list`)).json();
    const pageTarget = targets.find((t) => t.type === 'page') || targets[0];
    const cdp = new CdpClient(pageTarget.webSocketDebuggerUrl);
    await cdp.send('Page.enable');
    await cdp.send('Runtime.enable');
    await cdp.send('Fetch.enable', { patterns: [{ urlPattern: '*' }] });
    let blockedExternalCount = 0;
    cdp.ws.addEventListener('message', (ev) => {
      const msg = JSON.parse(String(ev.data));
      if (msg.method === 'Fetch.requestPaused') {
        const { requestId, request } = msg.params;
        const u = request.url || '';
        const isLocal =
          u.startsWith('http://127.0.0.1') ||
          u.startsWith('http://localhost') ||
          u.startsWith('file://') ||
          u.startsWith('data:') ||
          u.startsWith('blob:');
        if (isLocal) {
          cdp.send('Fetch.continueRequest', { requestId }).catch(() => {});
        } else {
          blockedExternalCount++;
          cdp.send('Fetch.failRequest', { requestId, errorReason: 'BlockedByClient' }).catch(() => {});
        }
      }
    });
    await cdp.send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 920,
      deviceScaleFactor: 2,
      mobile: false,
    });

    console.log('Capturing 01-console-offline-ready.png...');
    await cdp.send('Page.navigate', { url: 'http://127.0.0.1:3000' });
    for (let i = 0; i < 30; i++) {
      const check = await cdp.send('Runtime.evaluate', {
        expression: `Boolean(document.querySelector('textarea'))`,
        returnByValue: true,
      });
      if (check?.result?.value) break;
      await sleep(350);
    }
    await sleep(600);
    let shot = await cdp.send('Page.captureScreenshot', { format: 'png' });
    writeFileSync('docs/screenshots/01-console-offline-ready.png', Buffer.from(shot.data, 'base64'));

    console.log('Injecting synthetic HIPAA PHI + R8 mapping...');
    await cdp.send('Runtime.evaluate', {
      expression: `(() => {
        const btns = Array.from(document.querySelectorAll('button'));
        const r8Btn = btns.find((b) => b.textContent && b.textContent.includes('R8 Mapping'));
        if (r8Btn) r8Btn.click();
      })()`,
    });
    await sleep(400);

    await cdp.send('Runtime.evaluate', {
      expression: `(() => {
        const setNativeValue = (el, value) => {
          const setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set;
          setter.call(el, value);
          el.dispatchEvent(new Event('input', { bubbles: true }));
        };
        const areas = Array.from(document.querySelectorAll('textarea'));
        const r8Area = areas.find((a) => (a.placeholder || '').toLowerCase().includes('mapping') || (a.placeholder || '').includes('->'));
        const logArea = areas.find((a) => a !== r8Area);
        if (r8Area) setNativeValue(r8Area, ${JSON.stringify(SYNTHETIC_MAPPING)});
        if (logArea) setNativeValue(logArea, ${JSON.stringify(SYNTHETIC_RAW_CRASH)});
      })()`,
    });
    await sleep(600);
    shot = await cdp.send('Page.captureScreenshot', { format: 'png' });
    writeFileSync('docs/screenshots/02-phi-and-r8-input.png', Buffer.from(shot.data, 'base64'));

    console.log('Triggering Run Triage and capturing 03-scrubbed-retraced-fingerprint.png...');
    await cdp.send('Runtime.evaluate', {
      expression: `(() => {
        const btns = Array.from(document.querySelectorAll('button'));
        const runBtn = btns.find((b) => b.textContent && b.textContent.includes('Run Triage'));
        if (runBtn) runBtn.click();
      })()`,
    });
    await sleep(3500);
    shot = await cdp.send('Page.captureScreenshot', { format: 'png' });
    writeFileSync('docs/screenshots/03-scrubbed-retraced-fingerprint.png', Buffer.from(shot.data, 'base64'));

    if (existsSync('docs/proof-report.json')) {
      console.log('Rendering and capturing 04-proof-card.png...');
      const report = JSON.parse(readFileSync('docs/proof-report.json', 'utf8'));
      writeFileSync('docs/proof-card.html', buildProofCardHtml(report), 'utf8');
      await cdp.send('Emulation.setDeviceMetricsOverride', {
        width: 1400,
        height: 820,
        deviceScaleFactor: 2,
        mobile: false,
      });
      await cdp.send('Page.navigate', {
        url: pathToFileURL(path.resolve('docs/proof-card.html')).href,
      });
      await sleep(700);
      shot = await cdp.send('Page.captureScreenshot', { format: 'png' });
      writeFileSync('docs/screenshots/04-proof-card.png', Buffer.from(shot.data, 'base64'));
    }

    cdp.close();
    console.log('Captured screenshots in docs/screenshots/.');
  } finally {
    try {
      browserProc.kill();
    } catch {}
    if (serverProc) {
      try {
        serverProc.kill();
      } catch {}
    }
    try {
      rmSync(userDataDir, { recursive: true, force: true });
    } catch {}
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
