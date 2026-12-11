import dotenv from 'dotenv';
import crypto from 'crypto';
import { spawn } from 'child_process';
import express from 'express';
import fs from 'fs/promises';
import fsSync from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';
import { GoogleGenAI, ThinkingLevel, Type } from '@google/genai';
import {
  ANTIGRAVITY_AGENT_ID,
  DEFAULT_ANTIGRAVITY_MAX_TOKENS,
  DEFAULT_ANTIGRAVITY_MODEL,
  HARDENED_SYSTEM_PROMPT,
  type AntigravityModelId,
  type AntigravityTokenBudget,
} from './src/types/triage.ts';
import {
  extractAntigravityStepsAndText,
  generateAgentsPlaybookMarkdown,
} from './src/lib/antigravity.ts';
import {
  exportTriageLibraryJson,
  importTriageLibraryJson,
} from './src/lib/triageLibrary.ts';
import { verifyOfflineLicenseKey } from './src/lib/licenseVerifier.ts';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const DATA_ROOT = process.env.TRACESHIELD_DATA_DIR
  ? path.resolve(process.env.TRACESHIELD_DATA_DIR)
  : __dirname;

dotenv.config({ path: path.resolve(DATA_ROOT, '.env') });

const PORT = Number(process.env.PORT) || 3000;
const HOST = process.env.HOST || '127.0.0.1';
const LAN_TOKEN = (process.env.DEVINEHELP_LAN_TOKEN || '').trim();

// Confined local workspace sync path for PC <-> Pixel 11 two-way rule sharing
const SYNC_BASE_DIR = path.resolve(DATA_ROOT, '.triage');
const SYNC_FILE_PATH = path.resolve(SYNC_BASE_DIR, 'triage-library.json');
const LICENSE_FILE_PATH = path.resolve(SYNC_BASE_DIR, 'license.json');

// Confined local .agents/AGENTS.md path for Antigravity IDE & Android Studio Agent panel
const AGENTS_BASE_DIR = path.resolve(DATA_ROOT, '.agents');
const AGENTS_PLAYBOOK_PATH = path.resolve(AGENTS_BASE_DIR, 'AGENTS.md');

function assertConfinedSyncPath(targetPath: string): void {
  if (!targetPath.startsWith(SYNC_BASE_DIR + path.sep)) {
    throw new Error('Sync path escaped confined workspace directory.');
  }
}

function assertConfinedAgentsPath(targetPath: string): void {
  if (!targetPath.startsWith(AGENTS_BASE_DIR + path.sep)) {
    throw new Error('Agents playbook path escaped confined .agents directory.');
  }
}

const fileWriteQueues = new Map<string, Promise<void>>();
let atomicWriteCounter = 0;

/**
 * Serializes concurrent writes to the same path and writes via temp file + rename
 * so simultaneous PC / Pixel 11 sync requests never truncate or corrupt workspace files.
 */
function serializedAtomicWrite(targetPath: string, content: string): Promise<void> {
  const prev = fileWriteQueues.get(targetPath) ?? Promise.resolve();
  const next = prev
    .catch(() => {
      // Previous write error must not poison subsequent writes
    })
    .then(async () => {
      await fs.mkdir(path.dirname(targetPath), { recursive: true });
      const tmpPath = `${targetPath}.${process.pid}.${++atomicWriteCounter}.tmp`;
      try {
        await fs.writeFile(tmpPath, content, 'utf8');
        try {
          await fs.rename(tmpPath, targetPath);
        } catch (renameErr) {
          const code = (renameErr as NodeJS.ErrnoException).code;
          if (code === 'EPERM' || code === 'EEXIST' || code === 'EBUSY') {
            await fs.copyFile(tmpPath, targetPath);
            await fs.unlink(tmpPath).catch(() => {});
          } else {
            throw renameErr;
          }
        }
      } catch (err) {
        await fs.unlink(tmpPath).catch(() => {});
        throw err;
      }
    });
  fileWriteQueues.set(targetPath, next);
  return next;
}

function isLoopbackRequest(req: express.Request): boolean {
  const remote = req.socket?.remoteAddress || req.ip || '';
  return remote === '127.0.0.1' || remote === '::1' || remote === '::ffff:127.0.0.1';
}

function timingSafeTokenEquals(provided: string, expected: string): boolean {
  const a = Buffer.from(provided, 'utf8');
  const b = Buffer.from(expected, 'utf8');
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

function requireLanAccess(req: express.Request, res: express.Response): boolean {
  if (!LAN_TOKEN || isLoopbackRequest(req)) {
    return true;
  }
  const headerToken = (req.get('X-Devinehelp-Token') || '').trim();
  const authHeader = (req.get('Authorization') || '').trim();
  const bearerToken = authHeader.toLowerCase().startsWith('bearer ')
    ? authHeader.slice(7).trim()
    : '';
  const candidate = headerToken || bearerToken;
  if (!candidate || !timingSafeTokenEquals(candidate, LAN_TOKEN)) {
    res.status(401).json({
      error:
        'LAN access token required. Open Devinehelp with ?lanToken=<token> or send X-Devinehelp-Token.',
    });
    return false;
  }
  return true;
}

function requireClientHeader(
  req: express.Request,
  res: express.Response
): boolean {
  if (!requireLanAccess(req, res)) return false;
  const header = req.get('X-Requested-With');
  if (header !== 'DevinehelpClient') {
    res.status(403).json({ error: 'Missing required X-Requested-With client header.' });
    return false;
  }
  return true;
}

interface ExecResult {
  code: number | null;
  stdout: string;
  stderr: string;
  notInstalled: boolean;
}

function resolveAdbExecutable(): string {
  if (process.platform === 'win32') {
    const sdkAdb = path.join(
      process.env.LOCALAPPDATA || '',
      'Android',
      'Sdk',
      'platform-tools',
      'adb.exe'
    );
    if (fsSync.existsSync(sdkAdb)) {
      return sdkAdb;
    }
  }
  return 'adb';
}

function runFixedAdbCommand(args: readonly string[], timeoutMs: number = 3500): Promise<ExecResult> {
  return new Promise((resolve) => {
    let stdout = '';
    let stderr = '';
    let settled = false;

    const child = spawn(resolveAdbExecutable(), [...args], {
      shell: false,
      windowsHide: true,
    });

    const timer = setTimeout(() => {
      if (!settled) {
        settled = true;
        child.kill();
        resolve({ code: null, stdout, stderr: 'adb command timed out.', notInstalled: false });
      }
    }, timeoutMs);

    child.stdout.on('data', (chunk: Buffer) => {
      if (stdout.length < 120_000) {
        stdout += chunk.toString('utf8');
      }
    });

    child.stderr.on('data', (chunk: Buffer) => {
      if (stderr.length < 16_000) {
        stderr += chunk.toString('utf8');
      }
    });

    child.on('error', (err: NodeJS.ErrnoException) => {
      clearTimeout(timer);
      if (!settled) {
        settled = true;
        resolve({
          code: null,
          stdout: '',
          stderr: err.message,
          notInstalled: err.code === 'ENOENT',
        });
      }
    });

    child.on('close', (code) => {
      clearTimeout(timer);
      if (!settled) {
        settled = true;
        resolve({ code, stdout, stderr, notInstalled: false });
      }
    });
  });
}

interface AdbDeviceInfo {
  serial: string;
  state: string;
  model: string;
}

function parseAdbDevicesOutput(output: string): AdbDeviceInfo[] {
  const lines = output.replace(/\r\n/g, '\n').split('\n');
  const devices: AdbDeviceInfo[] = [];

  for (const raw of lines) {
    const line = raw.trim();
    if (!line || line.startsWith('List of devices') || line.startsWith('*')) continue;
    const parts = line.split(/\s+/);
    if (parts.length < 2) continue;
    const serial = parts[0];
    const state = parts[1];
    const modelPart = parts.find((p) => p.startsWith('model:'));
    const model = modelPart ? modelPart.slice('model:'.length) : 'AndroidDevice';
    devices.push({ serial, state, model });
  }

  return devices;
}

function extractHighSignalAdbCrashSlice(rawOutput: string): string {
  const lines = rawOutput
    .replace(/\r\n/g, '\n')
    .split('\n')
    .filter((l) => l.trim().length > 0 && !l.startsWith('--------- beginning of'));

  if (lines.length === 0) return '';

  // Find the last FATAL EXCEPTION or E AndroidRuntime block if present
  let lastFatalIdx = -1;
  for (let i = lines.length - 1; i >= 0; i--) {
    if (lines[i].includes('FATAL EXCEPTION:')) {
      lastFatalIdx = i;
      break;
    }
  }

  if (lastFatalIdx !== -1) {
    return lines.slice(Math.max(0, lastFatalIdx - 2), lastFatalIdx + 45).join('\n');
  }

  // Otherwise filter recent Error (' E ') lines or tail 60 lines
  const errorLines = lines.filter(
    (l) => /\s+E\s+/.test(l) || l.includes('Exception') || l.includes('Error:')
  );
  if (errorLines.length >= 3) {
    return errorLines.slice(-60).join('\n');
  }

  return lines.slice(-60).join('\n');
}

function createGeminiClient(): GoogleGenAI {
  const apiKey = process.env.GEMINI_API_KEY;
  if (!apiKey || apiKey === 'MY_GEMINI_API_KEY') {
    throw new Error(
      'GEMINI_API_KEY is not configured. Attach a valid Gemini API key in Settings > Secrets, or run local Gemma 4 E2B via Ollama / LM Studio.'
    );
  }
  return new GoogleGenAI({
    apiKey,
    httpOptions: {
      headers: {
        'User-Agent': 'aistudio-build',
      },
    },
  });
}

const TRIAGE_RESPONSE_SCHEMA = {
  type: Type.OBJECT,
  properties: {
    summary: {
      type: Type.STRING,
      description: '1-2 short grounded sentences summarizing the Android error or triage action.',
    },
    severity: {
      type: Type.STRING,
      enum: ['low', 'medium', 'high', 'critical'],
    },
    category: {
      type: Type.STRING,
      enum: ['compose_ui', 'gradle_r8', 'runtime_crash', 'local_ai', 'storage_state'],
    },
    fixSteps: {
      type: Type.ARRAY,
      items: { type: Type.STRING },
      description: '2-5 concise, grounded action items.',
    },
    libraryAction: {
      type: Type.STRING,
      enum: ['none', 'add_rule', 'update_rule', 'pruned_stale'],
    },
    libraryRuleTitle: {
      type: Type.STRING,
      nullable: true,
    },
    libraryRuleSnippet: {
      type: Type.STRING,
      nullable: true,
    },
    staleRuleIdsToPrune: {
      type: Type.ARRAY,
      items: { type: Type.STRING },
    },
  },
  required: [
    'summary',
    'severity',
    'category',
    'fixSteps',
    'libraryAction',
    'libraryRuleTitle',
    'libraryRuleSnippet',
    'staleRuleIdsToPrune',
  ],
};

async function startServer() {
  const app = express();
  app.use(express.json({ limit: '512kb' }));

  app.get('/api/health', (_req, res) => {
    const hasGeminiKey =
      Boolean(process.env.GEMINI_API_KEY) &&
      process.env.GEMINI_API_KEY !== 'MY_GEMINI_API_KEY';
    res.json({
      ok: true,
      geminiConfigured: hasGeminiKey,
      geminiModel: 'gemini-4-hydrogen',
      antigravityAgent: ANTIGRAVITY_AGENT_ID,
      ollamaProxyEnabled: true,
      lanTokenRequired: Boolean(LAN_TOKEN),
    });
  });

  // Local Ollama Proxy so Pixel 11 works seamlessly over Wi-Fi without exposing port 11434
  app.get('/api/ollama/models', async (req, res) => {
    if (!requireLanAccess(req, res)) return;
    try {
      const upstream = await fetch('http://127.0.0.1:11434/v1/models', {
        signal: AbortSignal.timeout(4000),
      });
      const text = await upstream.text();
      res.status(upstream.status).type('application/json').send(text);
    } catch (err) {
      res.status(502).json({
        error:
          err instanceof Error
            ? `PC Ollama unreachable on 127.0.0.1:11434 (${err.message})`
            : 'PC Ollama unreachable on 127.0.0.1:11434.',
      });
    }
  });

  app.post('/api/ollama/chat', async (req, res) => {
    if (!requireClientHeader(req, res)) return;
    const body = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, unknown>;
    if (typeof body.model !== 'string' || !Array.isArray(body.messages)) {
      res.status(400).json({ error: 'Invalid Ollama chat payload: model and messages are required.' });
      return;
    }
    const sanitizedPayload: Record<string, unknown> = {
      model: body.model.slice(0, 128),
      messages: body.messages,
      stream: false, // Prevent unbounded NDJSON stream buffering in upstream.text()
    };
    if (typeof body.temperature === 'number' && Number.isFinite(body.temperature)) {
      sanitizedPayload.temperature = Math.max(0, Math.min(body.temperature, 2));
    }
    if (typeof body.max_tokens === 'number' && Number.isFinite(body.max_tokens)) {
      sanitizedPayload.max_tokens = Math.max(1, Math.min(Math.floor(body.max_tokens), 4096));
    }
    if (body.response_format && typeof body.response_format === 'object') {
      sanitizedPayload.response_format = body.response_format;
    }
    if (typeof body.reasoning_effort === 'string') {
      sanitizedPayload.reasoning_effort = body.reasoning_effort.slice(0, 32);
    }
    if (Array.isArray(body.tools)) {
      sanitizedPayload.tools = body.tools;
    }

    try {
      const upstream = await fetch('http://127.0.0.1:11434/v1/chat/completions', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(sanitizedPayload),
        signal: AbortSignal.timeout(60_000),
      });
      const text = await upstream.text();
      res.status(upstream.status).type('application/json').send(text);
    } catch (err) {
      res.status(502).json({
        error:
          err instanceof Error
            ? `PC Ollama chat proxy failed (${err.message})`
            : 'PC Ollama chat proxy failed.',
      });
    }
  });

  // Live ADB Device Probe (local Windows/macOS/Linux host)
  app.get('/api/adb/status', async (req, res) => {
    if (!requireLanAccess(req, res)) return;
    const result = await runFixedAdbCommand(['devices', '-l']);
    if (result.notInstalled) {
      res.json({
        ok: false,
        adbInstalled: false,
        devices: [],
        detail:
          'adb binary not found on this server host. Run Devinehelp locally on your Windows PC with Android Platform-Tools in PATH to stream live Pixel 11 crashes.',
      });
      return;
    }

    const devices = parseAdbDevicesOutput(result.stdout);
    const readyDevices = devices.filter((d) => d.state === 'device');
    res.json({
      ok: readyDevices.length > 0,
      adbInstalled: true,
      devices,
      detail:
        readyDevices.length > 0
          ? `Connected to ${readyDevices.map((d) => `${d.model} (${d.serial})`).join(', ')}`
          : 'ADB installed, but no authorized Android device is connected over USB or Wireless Debugging.',
    });
  });

  // Capture latest crash / error slice directly from connected Android device
  app.post('/api/adb/capture', async (req, res) => {
    if (!requireClientHeader(req, res)) return;

    const statusRes = await runFixedAdbCommand(['devices', '-l']);
    if (statusRes.notInstalled) {
      res.json({
        ok: false,
        adbInstalled: false,
        error:
          'Android Platform-Tools (adb) not found on this PC. Install Android Platform-Tools or add adb.exe to PATH to pull live device logs.',
      });
      return;
    }

    const devices = parseAdbDevicesOutput(statusRes.stdout).filter(
      (d) => d.state === 'device'
    );
    if (devices.length === 0) {
      res.json({
        ok: false,
        adbInstalled: true,
        error:
          'No authorized Android device detected. Plug in your Android device, enable USB Debugging, and tap Allow on the phone prompt.',
      });
      return;
    }

    const requestedSerial =
      typeof req.body?.serial === 'string' ? req.body.serial.trim() : '';
    const targetDevice =
      (requestedSerial ? devices.find((d) => d.serial === requestedSerial) : undefined) ??
      devices[0];

    const dump = await runFixedAdbCommand([
      '-s',
      targetDevice.serial,
      'logcat',
      '-b',
      'crash,main',
      '-d',
      '-t',
      '120',
    ]);
    if (dump.code !== 0) {
      res.status(502).json({
        ok: false,
        adbInstalled: true,
        device: targetDevice,
        error:
          dump.stderr.trim() ||
          `adb logcat failed for device ${targetDevice.serial} (exit ${dump.code ?? 'timeout'}).`,
      });
      return;
    }

    const extracted = extractHighSignalAdbCrashSlice(dump.stdout);

    if (!extracted) {
      res.json({
        ok: true,
        empty: true,
        device: targetDevice,
        rawLog: '',
        capturedAtIso: new Date().toISOString(),
      });
      return;
    }

    res.json({
      ok: true,
      empty: false,
      device: targetDevice,
      rawLog: extracted,
      capturedAtIso: new Date().toISOString(),
    });
  });

  // Confined Two-Way Workspace File Sync (.triage/triage-library.json + optional .agents/AGENTS.md)
  app.get('/api/library-sync', async (req, res) => {
    if (!requireLanAccess(req, res)) return;
    try {
      assertConfinedSyncPath(SYNC_FILE_PATH);
      const raw = await fs.readFile(SYNC_FILE_PATH, 'utf8');
      const validated = importTriageLibraryJson(raw, [], 'replace');
      const stat = await fs.stat(SYNC_FILE_PATH);
      res.json({
        exists: true,
        updatedAtMs: stat.mtimeMs,
        bundleJson: exportTriageLibraryJson(validated.rules),
        ruleCount: validated.rules.length,
      });
    } catch (err) {
      const code = (err as NodeJS.ErrnoException).code;
      if (code === 'ENOENT') {
        res.json({
          exists: false,
          updatedAtMs: null,
          bundleJson: null,
          ruleCount: 0,
        });
        return;
      }
      res.status(500).json({ error: 'Unable to read workspace triage-library.json.' });
    }
  });

  app.put('/api/library-sync', async (req, res) => {
    if (!requireClientHeader(req, res)) return;
    try {
      assertConfinedSyncPath(SYNC_FILE_PATH);
      const bundleJson =
        typeof req.body?.bundleJson === 'string'
          ? req.body.bundleJson
          : JSON.stringify(req.body ?? {});

      const validated = importTriageLibraryJson(bundleJson, [], 'replace');
      const canonicalJson = exportTriageLibraryJson(validated.rules);

      await serializedAtomicWrite(SYNC_FILE_PATH, canonicalJson);
      const stat = await fs.stat(SYNC_FILE_PATH);

      const shouldSyncPlaybook =
        req.body?.syncPlaybook === true || req.query?.playbook === 'true';
      let playbookSynced = false;
      let playbookError: string | undefined;

      if (shouldSyncPlaybook) {
        try {
          assertConfinedAgentsPath(AGENTS_PLAYBOOK_PATH);
          const markdown = generateAgentsPlaybookMarkdown(validated.rules);
          await serializedAtomicWrite(AGENTS_PLAYBOOK_PATH, markdown);
          playbookSynced = true;
        } catch (pbErr) {
          playbookError =
            pbErr instanceof Error
              ? pbErr.message
              : 'Unable to update .agents/AGENTS.md playbook.';
        }
      }

      res.json({
        ok: true,
        updatedAtMs: stat.mtimeMs,
        ruleCount: validated.rules.length,
        bundleJson: canonicalJson,
        playbookSynced,
        ...(playbookSynced ? { playbookRelativePath: '.agents/AGENTS.md' } : {}),
        ...(playbookError ? { playbookError } : {}),
      });
    } catch (err) {
      const message =
        err instanceof Error ? err.message : 'Invalid triage-library.json payload.';
      res.status(400).json({ error: message });
    }
  });

  // Confined .agents/AGENTS.md Playbook Sync for Google Antigravity IDE & Android Studio Agent
  app.post('/api/antigravity/playbook', async (req, res) => {
    if (!requireClientHeader(req, res)) return;
    try {
      assertConfinedAgentsPath(AGENTS_PLAYBOOK_PATH);
      const bundleJson =
        typeof req.body?.bundleJson === 'string'
          ? req.body.bundleJson
          : JSON.stringify(req.body ?? {});
      const validated = importTriageLibraryJson(bundleJson, [], 'replace');
      const markdown = generateAgentsPlaybookMarkdown(validated.rules);

      await serializedAtomicWrite(AGENTS_PLAYBOOK_PATH, markdown);
      const stat = await fs.stat(AGENTS_PLAYBOOK_PATH);

      res.json({
        ok: true,
        updatedAtMs: stat.mtimeMs,
        ruleCount: validated.rules.length,
        relativePath: '.agents/AGENTS.md',
      });
    } catch (err) {
      const message =
        err instanceof Error ? err.message : 'Unable to write .agents/AGENTS.md playbook.';
      res.status(400).json({ error: message });
    }
  });

  // Managed Antigravity Agent Deep Verification & Patch Synthesis (SSE Stream via Interactions API)
  app.post('/api/triage/antigravity', async (req, res) => {
    if (!requireClientHeader(req, res)) return;

    const agentInput =
      typeof req.body?.agentInput === 'string' ? req.body.agentInput.trim() : '';
    if (!agentInput) {
      res.status(400).json({ error: 'Missing agentInput in request body.' });
      return;
    }
    if (agentInput.length > 24_000) {
      res.status(400).json({ error: 'Antigravity prompt payload exceeds maximum allowed size.' });
      return;
    }

    const allowedModels: readonly AntigravityModelId[] = [
      'gemini-4-hydrogen',
      'gemini-4-neon',
      'gemini-4-carbon',
    ];
    const requestedModel = req.body?.agentModel as AntigravityModelId | undefined;
    const selectedModel: AntigravityModelId =
      requestedModel && allowedModels.includes(requestedModel)
        ? requestedModel
        : DEFAULT_ANTIGRAVITY_MODEL;

    const allowedBudgets: readonly AntigravityTokenBudget[] = [
      '60000',
      '120000',
      '250000',
    ];
    const requestedBudget = req.body?.maxTotalTokens as AntigravityTokenBudget | undefined;
    const selectedBudget: AntigravityTokenBudget =
      requestedBudget && allowedBudgets.includes(requestedBudget)
        ? requestedBudget
        : DEFAULT_ANTIGRAVITY_MAX_TOKENS;

    const safeIdPattern = /^[a-zA-Z0-9._:-]{1,160}$/;
    const previousInteractionId =
      typeof req.body?.previousInteractionId === 'string' &&
      safeIdPattern.test(req.body.previousInteractionId)
        ? req.body.previousInteractionId
        : undefined;
    const environmentId =
      typeof req.body?.environmentId === 'string' &&
      safeIdPattern.test(req.body.environmentId)
        ? req.body.environmentId
        : undefined;

    let ai: GoogleGenAI;
    try {
      ai = createGeminiClient();
    } catch (err) {
      const message =
        err instanceof Error ? err.message : 'GEMINI_API_KEY is not configured.';
      res.status(503).json({ error: message });
      return;
    }

    res.setHeader('Content-Type', 'text/event-stream; charset=utf-8');
    res.setHeader('Cache-Control', 'no-cache, no-transform');
    res.setHeader('Connection', 'keep-alive');
    res.flushHeaders?.();

    const abortController = new AbortController();
    let clientDisconnected = false;
    res.on('close', () => {
      if (!res.writableEnded) {
        clientDisconnected = true;
        abortController.abort();
      }
    });

    const sendSse = (eventType: string, payload: unknown) => {
      if (res.writableEnded || clientDisconnected) return;
      res.write(`event: ${eventType}\ndata: ${JSON.stringify(payload)}\n\n`);
    };

    try {
      sendSse('status', {
        phase: 'starting',
        message: previousInteractionId
          ? `Resuming Antigravity session (${selectedModel})...`
          : `Starting Antigravity (${selectedModel} · ${Number(selectedBudget).toLocaleString()} token cap)...`,
      });

      const stream = await ai.interactions.create(
        {
          agent: ANTIGRAVITY_AGENT_ID,
          input: agentInput,
          environment: environmentId || 'remote',
          ...(previousInteractionId
            ? { previous_interaction_id: previousInteractionId }
            : {}),
          agent_config: {
            type: 'antigravity',
            model: selectedModel,
            max_total_tokens: selectedBudget,
          },
          stream: true,
        },
        { timeout: 300_000, signal: abortController.signal }
      );

      let streamedTextAccumulator = '';
      let finalInteraction: Record<string, unknown> | null = null;
      let liveStepCounter = 0;

      for await (const rawEvent of stream) {
        if (clientDisconnected) break;
        const ev = rawEvent as unknown as Record<string, unknown>;
        const evType = typeof ev.event_type === 'string' ? ev.event_type : '';

        if (evType === 'interaction.created') {
          const inter = (ev.interaction ?? {}) as Record<string, unknown>;
          sendSse('status', {
            phase: 'running',
            interactionId: typeof inter.id === 'string' ? inter.id : undefined,
            environmentId:
              typeof inter.environment_id === 'string' ? inter.environment_id : undefined,
            message: 'Antigravity initialized — inspecting trace & planning verification...',
          });
        } else if (evType === 'step.start') {
          liveStepCounter++;
          const stepObj = (ev.step ?? {}) as Record<string, unknown>;
          const stepType = typeof stepObj.type === 'string' ? stepObj.type : 'step';
          const stepLabel =
            stepType === 'thought'
              ? 'Reasoning through Android stack frames & root-cause invariants'
              : stepType === 'code_execution_call'
                ? 'Executing verification reproducer script'
                : stepType === 'code_execution_result'
                  ? 'Evaluating verification script output'
                  : stepType === 'google_search_call'
                    ? 'Searching Android / Jetpack Compose documentation'
                    : stepType === 'url_context_call'
                      ? 'Reading official documentation context'
                      : stepType === 'model_output'
                        ? 'Synthesizing verified Kotlin patch & triage JSON'
                        : `Running agent step (${stepType})`;

          sendSse('step_live', {
            index: liveStepCounter,
            stepType,
            label: stepLabel,
          });
        } else if (evType === 'step.delta') {
          const delta = (ev.delta ?? {}) as Record<string, unknown>;
          if (delta.type === 'text' && typeof delta.text === 'string') {
            streamedTextAccumulator += delta.text;
            sendSse('delta', {
              preview: streamedTextAccumulator.slice(-260),
              chars: streamedTextAccumulator.length,
            });
          }
        } else if (evType === 'interaction.completed') {
          finalInteraction = (ev.interaction ?? null) as Record<string, unknown> | null;
        }
      }

      if (clientDisconnected) {
        return;
      }

      const rawSteps = finalInteraction?.steps;
      const extracted = extractAntigravityStepsAndText(rawSteps);
      const combinedOutputText =
        extracted.combinedOutputText.trim() ||
        (typeof finalInteraction?.output_text === 'string'
          ? finalInteraction.output_text
          : '') ||
        streamedTextAccumulator;

      if (!combinedOutputText.trim()) {
        sendSse('error', {
          error: 'Antigravity completed without returning text output.',
        });
        res.end();
        return;
      }

      const usage = (finalInteraction?.usage ?? {}) as Record<string, unknown>;
      const totalTokensUsed =
        typeof usage.total_tokens === 'number' ? usage.total_tokens : null;

      sendSse('completed', {
        agentId: ANTIGRAVITY_AGENT_ID,
        interactionId:
          typeof finalInteraction?.id === 'string' ? finalInteraction.id : '',
        environmentId:
          typeof finalInteraction?.environment_id === 'string'
            ? finalInteraction.environment_id
            : environmentId ?? null,
        status:
          typeof finalInteraction?.status === 'string'
            ? finalInteraction.status
            : 'completed',
        agentModel: selectedModel,
        tokenBudgetCap: selectedBudget,
        totalTokensUsed,
        steps: extracted.proofSteps,
        combinedOutputText,
      });
      res.end();
    } catch (err) {
      const rawMsg =
        err instanceof Error
          ? err.message
          : 'Unexpected server error invoking Antigravity agent.';
      const friendlyMsg =
        rawMsg.includes('PERMISSION_DENIED') || rawMsg.includes('403')
          ? `Antigravity permission denied (403): verify a billing-enabled Gemini API key is active in Settings > Secrets. (${rawMsg})`
          : rawMsg.includes('RESOURCE_EXHAUSTED') || rawMsg.includes('429')
            ? `Antigravity quota / rate limit reached (429): ensure a paid-tier Gemini API key is selected in Settings > Secrets. (${rawMsg})`
            : rawMsg;

      sendSse('error', { error: friendlyMsg });
      res.end();
    }
  });

  app.post('/api/triage/gemini', async (req, res) => {
    if (!requireClientHeader(req, res)) return;
    try {
      const userPrompt =
        typeof req.body?.userPrompt === 'string' ? req.body.userPrompt.trim() : '';
      if (!userPrompt) {
        res.status(400).json({ error: 'Missing userPrompt in request body.' });
        return;
      }

      if (userPrompt.length > 16_000) {
        res.status(400).json({ error: 'Prompt payload exceeds maximum allowed size.' });
        return;
      }

      const ai = createGeminiClient();
      const response = await ai.models.generateContent({
        model: 'gemini-4-hydrogen',
        contents: userPrompt,
        config: {
          systemInstruction: HARDENED_SYSTEM_PROMPT,
          responseMimeType: 'application/json',
          responseSchema: TRIAGE_RESPONSE_SCHEMA,
          thinkingConfig: {
            thinkingLevel: ThinkingLevel.LOW,
          },
          seed: 15,
        },
      });

      const rawText = (response.text ?? '').trim();
      if (!rawText) {
        res.status(502).json({ error: 'Gemini API returned an empty response.' });
        return;
      }

      res.json({
        rawText,
        model: 'gemini-4-hydrogen',
      });
    } catch (err) {
      const message =
        err instanceof Error ? err.message : 'Unexpected server error calling Gemini API.';
      const status =
        message.includes('PERMISSION_DENIED') || message.includes('403')
          ? 403
          : message.includes('RESOURCE_EXHAUSTED') || message.includes('429')
            ? 429
            : message.includes('not configured')
              ? 503
              : 500;
      res.status(status).json({ error: message });
    }
  });

  app.get('/api/license', async (req, res) => {
    if (!requireLanAccess(req, res)) return;
    try {
      const raw = await fs.readFile(LICENSE_FILE_PATH, 'utf8');
      const parsed = JSON.parse(raw) as { key?: string };
      if (typeof parsed.key === 'string') {
        const result = verifyOfflineLicenseKey(parsed.key);
        if (result.licensed) {
          res.json(result);
          return;
        }
      }
    } catch {
      // No license file yet -> free tier
    }
    res.json({ licensed: false, tier: 'free' });
  });

  app.post('/api/license', async (req, res) => {
    if (!requireClientHeader(req, res)) return;
    const rawKey = typeof req.body?.key === 'string' ? req.body.key : '';
    const result = verifyOfflineLicenseKey(rawKey);
    if (!result.licensed) {
      res.status(400).json(result);
      return;
    }
    try {
      assertConfinedSyncPath(LICENSE_FILE_PATH);
      await serializedAtomicWrite(
        LICENSE_FILE_PATH,
        JSON.stringify({ key: rawKey.replace(/\s+/g, ''), activatedAt: new Date().toISOString() }, null, 2),
      );
      res.json(result);
    } catch {
      res.status(500).json({ licensed: false, tier: 'free', error: 'Failed to save license file to disk.' });
    }
  });

  app.delete('/api/license', async (req, res) => {
    if (!requireClientHeader(req, res)) return;
    try {
      await fs.unlink(LICENSE_FILE_PATH).catch((err) => {
        if ((err as NodeJS.ErrnoException).code !== 'ENOENT') throw err;
      });
      res.json({ licensed: false, tier: 'free' });
    } catch {
      res.status(500).json({ error: 'Failed to remove license file from disk.' });
    }
  });

  const isProd = process.env.NODE_ENV === 'production';

  if (!isProd) {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distPath = process.env.TRACESHIELD_DIST_DIR
      ? path.resolve(process.env.TRACESHIELD_DIST_DIR)
      : path.resolve(__dirname, 'dist');
    app.use(express.static(distPath));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distPath, 'index.html'));
    });
  }

  app.listen(PORT, HOST, () => {
    console.log(`TraceShield server listening on http://${HOST}:${PORT}`);
  });
}

startServer().catch((err) => {
  console.error('Failed to start server:', err);
  process.exit(1);
});
