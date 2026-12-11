import {
  ANTIGRAVITY_AGENT_ID,
  CATEGORY_LABELS,
  DEFAULT_ANTIGRAVITY_MAX_TOKENS,
  DEFAULT_ANTIGRAVITY_MODEL,
  HARDENED_SYSTEM_PROMPT,
  OPENAI_STRICT_JSON_SCHEMA,
  PINNED_TEMPERATURE,
  SEVERITY_LABELS,
  type AntigravityModelId,
  type AntigravityTokenBudget,
  type InferenceConfig,
  type InferenceProviderId,
  type TriageResponse,
  type TriageRule,
} from '../types/triage';
import {
  buildAntigravityAgentInput,
  detectPrimarySourceFrame,
  parseAntigravityCombinedOutput,
  type AntigravityExecutionMeta,
  type AntigravityProofStep,
} from './antigravity';
import {
  buildTriageUserPrompt,
  prepareLogInput,
  type PreparedLogResult,
  type WindowStrategy,
} from './guardrails';
import { extractAndSanitizeTriageJson, type RescueTriageResult } from './jsonRescue';
import { getLanAuthHeaders } from './bridgeClient';
import type { ParsedR8Mapping } from './r8Retrace';

export interface TriageExecutionResult {
  id: string;
  timestampMs: number;
  providerUsed: InferenceProviderId;
  usedFallback: boolean;
  grammarModeUsed:
    | 'json_schema'
    | 'json_object'
    | 'gemini_schema'
    | 'local_rule'
    | 'antigravity_agent';
  latencyMs: number;
  prepared: PreparedLogResult;
  rescue: RescueTriageResult;
  rawModelText: string;
  antigravity?: AntigravityExecutionMeta;
}

export interface AntigravityLiveProgress {
  message: string;
  liveSteps: Array<{ index: number; stepType: string; label: string }>;
  streamPreview: string;
}

export interface EndpointProbeResult {
  ok: boolean;
  provider: InferenceProviderId;
  latencyMs: number;
  detail: string;
}

function shouldUseServerOllamaProxy(endpointUrl: string): boolean {
  if (typeof window === 'undefined') return false;
  const host = window.location.hostname;
  const isDefaultLocalOllama =
    endpointUrl.includes('localhost:11434') || endpointUrl.includes('127.0.0.1:11434');
  // Over Wi-Fi (LAN IP) or served by Devinehelp server, proxy cleanly through /api/ollama/*
  return isDefaultLocalOllama && host !== '' && host !== 'devinehelp.local';
}

function deriveOpenAiModelsUrl(chatCompletionsUrl: string): string {
  const trimmed = chatCompletionsUrl.trim();
  if (trimmed.includes('/v1/chat/completions')) {
    return trimmed.replace('/v1/chat/completions', '/v1/models');
  }
  return trimmed.replace(/\/+$/, '') + '/v1/models';
}

export function buildLocalOpenAiPayload(
  model: string,
  userPrompt: string,
  useStrictJsonSchema: boolean
) {
  const responseFormat = useStrictJsonSchema
    ? {
        type: 'json_schema',
        json_schema: {
          name: 'devinehelp_triage_response',
          strict: true,
          schema: OPENAI_STRICT_JSON_SCHEMA,
        },
      }
    : { type: 'json_object' };

  return {
    model,
    temperature: PINNED_TEMPERATURE,
    stream: false,
    reasoning_effort: 'none',
    response_format: responseFormat,
    messages: [
      { role: 'system', content: HARDENED_SYSTEM_PROMPT },
      { role: 'user', content: userPrompt },
    ],
  };
}

export async function probeInferenceEndpoint(
  config: InferenceConfig
): Promise<EndpointProbeResult> {
  const startedAt = performance.now();
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 4500);

  try {
    if (config.provider === 'gemini' || config.provider === 'antigravity') {
      const res = await fetch('/api/health', { signal: controller.signal });
      const latencyMs = Math.max(1, Math.round(performance.now() - startedAt));
      if (!res.ok) {
        return {
          ok: false,
          provider: config.provider,
          latencyMs,
          detail: `Server health endpoint returned HTTP ${res.status}.`,
        };
      }
      const data = (await res.json()) as {
        geminiConfigured?: boolean;
        geminiModel?: string;
        antigravityAgent?: string;
      };
      if (config.provider === 'antigravity') {
        return {
          ok: Boolean(data.geminiConfigured),
          provider: 'antigravity',
          latencyMs,
          detail: data.geminiConfigured
            ? `Antigravity ready (${data.antigravityAgent || ANTIGRAVITY_AGENT_ID} · ${config.antigravityModel} · ${Number(config.antigravityMaxTokens).toLocaleString()} cap · ${latencyMs} ms)`
            : 'Server reachable, but paid GEMINI_API_KEY is not configured in Settings > Secrets.',
        };
      }

      return {
        ok: Boolean(data.geminiConfigured),
        provider: 'gemini',
        latencyMs,
        detail: data.geminiConfigured
          ? `Server Gemini API ready (${data.geminiModel || 'gemini-4-hydrogen'} · ${latencyMs} ms)`
          : 'Server reachable, but GEMINI_API_KEY is not set in Settings > Secrets.',
      };
    }

    const baseEndpoint =
      config.provider === 'ollama' ? config.ollamaUrl : config.lmStudioUrl;
    const useProxy =
      config.provider === 'ollama' && shouldUseServerOllamaProxy(baseEndpoint);
    const modelsUrl = useProxy ? '/api/ollama/models' : deriveOpenAiModelsUrl(baseEndpoint);
    const res = await fetch(modelsUrl, {
      method: 'GET',
      headers: useProxy ? { ...getLanAuthHeaders() } : undefined,
      signal: controller.signal,
    });
    const latencyMs = Math.max(1, Math.round(performance.now() - startedAt));

    if (!res.ok) {
      return {
        ok: false,
        provider: config.provider,
        latencyMs,
        detail: `Endpoint responded with HTTP ${res.status} (${modelsUrl}).`,
      };
    }

    const body = (await res.json().catch(() => ({}))) as {
      data?: Array<{ id?: string }>;
    };
    const modelIds = (body.data ?? [])
      .map((m) => m.id)
      .filter((id): id is string => typeof id === 'string');
    const target = config.localModel.trim();
    const hasTarget = modelIds.some(
      (id) => id === target || id.startsWith(target.split(':')[0])
    );

    return {
      ok: true,
      provider: config.provider,
      latencyMs,
      detail: hasTarget
        ? `Connected (${latencyMs} ms) · ${target} available (${modelIds.length} local model${modelIds.length === 1 ? '' : 's'})`
        : `Connected (${latencyMs} ms) · ${modelIds.length} models loaded (pull "${target}" if needed)`,
    };
  } catch {
    const latencyMs = Math.max(1, Math.round(performance.now() - startedAt));
    const label = config.provider === 'ollama' ? 'Ollama (11434)' : 'LM Studio (1234)';
    return {
      ok: false,
      provider: config.provider,
      latencyMs,
      detail: `${label} unreachable from browser (${latencyMs} ms). Start local server with CORS or use adb reverse / Antigravity / Gemini Fallback.`,
    };
  } finally {
    clearTimeout(timeout);
  }
}

export function formatTriageMarkdownReport(result: TriageExecutionResult): string {
  const { data } = result.rescue;
  const lines: string[] = [
    `### Devinehelp Android Triage Report — ${SEVERITY_LABELS[data.severity]} (${CATEGORY_LABELS[data.category]})`,
    '',
    `**Summary:** ${data.summary}`,
    '',
  ];

  if (result.prepared.crashFingerprint) {
    lines.push(
      `**Crash Fingerprint:** \`${result.prepared.crashFingerprint.hash}\` (${result.prepared.crashFingerprint.signature})`,
      ''
    );
  }

  if (result.antigravity?.targetFile) {
    lines.push(`**Primary Target:** \`${result.antigravity.targetFile}\``, '');
  }

  if (data.fixSteps.length > 0) {
    lines.push('**Fix Steps:**');
    data.fixSteps.forEach((step, idx) => {
      lines.push(`${idx + 1}. ${step}`);
    });
    lines.push('');
  }

  if (result.antigravity?.verifiedPatch) {
    lines.push(
      '**Antigravity Verified Patch:**',
      '```kotlin',
      result.antigravity.verifiedPatch,
      '```',
      ''
    );
  } else if (data.libraryRuleSnippet) {
    lines.push('**Rule / Keep Snippet:**', '```kotlin', data.libraryRuleSnippet, '```', '');
  }

  if (result.antigravity?.verificationTest) {
    lines.push(
      '**Regression Verification Test:**',
      '```kotlin',
      result.antigravity.verificationTest,
      '```',
      ''
    );
  }

  const tokenInfo =
    result.antigravity?.totalTokensUsed != null
      ? ` · ${result.antigravity.totalTokensUsed.toLocaleString()} total tokens`
      : '';

  lines.push(
    `_Triaged via ${result.providerUsed} (${result.grammarModeUsed} · ${result.latencyMs} ms${tokenInfo} · ${result.prepared.keptLineCount} lines / ${result.prepared.finalChars} chars)_`
  );

  return lines.join('\n');
}

async function callLocalOpenAiCompatible(
  endpointUrl: string,
  model: string,
  userPrompt: string,
  preferStrictSchema: boolean
): Promise<{ content: string; grammarModeUsed: 'json_schema' | 'json_object' }> {
  const executeCall = async (useSchema: boolean) => {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 60_000);
    const useProxy = shouldUseServerOllamaProxy(endpointUrl);
    const targetUrl = useProxy ? '/api/ollama/chat' : endpointUrl;
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      ...(useProxy ? { 'X-Requested-With': 'DevinehelpClient', ...getLanAuthHeaders() } : {}),
    };
    try {
      const response = await fetch(targetUrl, {
        method: 'POST',
        headers,
        signal: controller.signal,
        body: JSON.stringify(buildLocalOpenAiPayload(model, userPrompt, useSchema)),
      });

      if (!response.ok) {
        const errBody = await response.text().catch(() => '');
        const error = new Error(
          `Local endpoint returned HTTP ${response.status}${errBody ? `: ${errBody.slice(0, 180)}` : ''}`
        ) as Error & { httpStatus?: number };
        error.httpStatus = response.status;
        throw error;
      }

      const payload = (await response.json()) as {
        choices?: Array<{ message?: { content?: string } }>;
      };
      const content = payload?.choices?.[0]?.message?.content;
      if (typeof content !== 'string' || content.trim().length === 0) {
        throw new Error('Local endpoint returned an empty assistant completion.');
      }
      return content;
    } finally {
      clearTimeout(timeout);
    }
  };

  if (preferStrictSchema) {
    try {
      const content = await executeCall(true);
      return { content, grammarModeUsed: 'json_schema' };
    } catch (err) {
      const status = (err as { httpStatus?: number }).httpStatus;
      if (status === 400 || status === 422) {
        const fallbackContent = await executeCall(false);
        return { content: fallbackContent, grammarModeUsed: 'json_object' };
      }
      throw err;
    }
  }

  const content = await executeCall(false);
  return { content, grammarModeUsed: 'json_object' };
}

async function callServerGeminiFallback(userPrompt: string): Promise<string> {
  const response = await fetch('/api/triage/gemini', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Requested-With': 'DevinehelpClient',
      ...getLanAuthHeaders(),
    },
    body: JSON.stringify({
      userPrompt,
    }),
  });

  const data = (await response.json().catch(() => ({}))) as {
    rawText?: string;
    error?: string;
  };

  if (!response.ok) {
    throw new Error(
      data.error || `Server Gemini API fallback failed with HTTP ${response.status}.`
    );
  }

  if (typeof data.rawText !== 'string' || data.rawText.trim().length === 0) {
    throw new Error('Gemini API returned an empty response body.');
  }

  return data.rawText;
}

interface AntigravityCompletedPayload {
  agentId: string;
  interactionId: string;
  environmentId: string | null;
  status: string;
  agentModel: AntigravityModelId;
  tokenBudgetCap: AntigravityTokenBudget;
  totalTokensUsed: number | null;
  steps: AntigravityProofStep[];
  combinedOutputText: string;
}

async function callServerAntigravityAgent(params: {
  agentInput: string;
  agentModel: AntigravityModelId;
  maxTotalTokens: AntigravityTokenBudget;
  previousInteractionId?: string | null;
  environmentId?: string | null;
  onProgress?: (progress: AntigravityLiveProgress) => void;
}): Promise<AntigravityCompletedPayload> {
  const response = await fetch('/api/triage/antigravity', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Requested-With': 'DevinehelpClient',
      ...getLanAuthHeaders(),
    },
    body: JSON.stringify({
      agentInput: params.agentInput,
      agentModel: params.agentModel,
      maxTotalTokens: params.maxTotalTokens,
      previousInteractionId: params.previousInteractionId ?? undefined,
      environmentId: params.environmentId ?? undefined,
    }),
  });

  const contentType = response.headers.get('content-type') ?? '';
  if (!response.ok || !contentType.includes('text/event-stream')) {
    const errBody = (await response.json().catch(() => ({}))) as { error?: string };
    throw new Error(
      errBody.error || `Antigravity request failed with HTTP ${response.status}.`
    );
  }

  if (!response.body) {
    throw new Error('Antigravity SSE stream was empty.');
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  let statusMessage = 'Starting Antigravity verification...';
  const liveSteps: Array<{ index: number; stepType: string; label: string }> = [];
  let streamPreview = '';
  let completedPayload: AntigravityCompletedPayload | null = null;

  const emitProgress = () => {
    params.onProgress?.({
      message: statusMessage,
      liveSteps: [...liveSteps],
      streamPreview,
    });
  };

  const processBlock = (block: string) => {
    const lines = block.replace(/\r\n/g, '\n').split('\n');
    let eventName = 'message';
    const dataLines: string[] = [];

    for (const line of lines) {
      if (line.startsWith('event:')) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart());
      }
    }

    const dataJson = dataLines.join('\n').trim();
    if (!dataJson) return;
    let parsed: Record<string, unknown>;
    try {
      parsed = JSON.parse(dataJson) as Record<string, unknown>;
    } catch {
      return;
    }

    if (eventName === 'status') {
      if (typeof parsed.message === 'string') {
        statusMessage = parsed.message;
        emitProgress();
      }
    } else if (eventName === 'step_live') {
      const index = typeof parsed.index === 'number' ? parsed.index : liveSteps.length + 1;
      const stepType = typeof parsed.stepType === 'string' ? parsed.stepType : 'step';
      const label = typeof parsed.label === 'string' ? parsed.label : 'Running step';
      liveSteps.push({ index, stepType, label });
      statusMessage = label;
      emitProgress();
    } else if (eventName === 'delta') {
      if (typeof parsed.preview === 'string') {
        streamPreview = parsed.preview;
        emitProgress();
      }
    } else if (eventName === 'error') {
      const errMsg =
        typeof parsed.error === 'string'
          ? parsed.error
          : 'Antigravity execution returned an error.';
      throw new Error(errMsg);
    } else if (eventName === 'completed') {
      completedPayload = parsed as unknown as AntigravityCompletedPayload;
    }
  };

  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) {
        buffer += decoder.decode();
        if (buffer.trim()) {
          processBlock(buffer);
          buffer = '';
        }
        break;
      }

      buffer += decoder.decode(value, { stream: true });
      const blocks = buffer.replace(/\r\n/g, '\n').split('\n\n');
      buffer = blocks.pop() ?? '';

      for (const block of blocks) {
        processBlock(block);
      }
    }
  } catch (err) {
    await reader.cancel().catch(() => {});
    throw err;
  } finally {
    reader.releaseLock();
  }

  if (!completedPayload) {
    throw new Error('Antigravity stream closed before returning final results.');
  }

  return completedPayload;
}

export async function runTriageInference(params: {
  rawInput: string;
  trimToLast60Lines: boolean;
  windowStrategy?: WindowStrategy;
  r8Mapping?: ParsedR8Mapping | null;
  explicitPruneRequest: boolean;
  rules: TriageRule[];
  config: InferenceConfig;
  priorDiagnosis?: TriageResponse | null;
  followUpInstruction?: string | null;
  previousInteractionId?: string | null;
  environmentId?: string | null;
  onAntigravityProgress?: (progress: AntigravityLiveProgress) => void;
}): Promise<TriageExecutionResult> {
  const startedAt = performance.now();
  const prepared = prepareLogInput(params.rawInput, {
    trimToLast60Lines: params.trimToLast60Lines,
    windowStrategy: params.windowStrategy ?? 'anchor_smart',
    r8Mapping: params.r8Mapping ?? null,
  });

  if (prepared.sanitizedText.length === 0) {
    throw new Error(
      'Log input is empty after sanitization. Paste an Android Logcat trace, Gradle/R8 error, or prune instruction.'
    );
  }

  if (params.config.provider === 'antigravity') {
    const agentInput = buildAntigravityAgentInput({
      sanitizedLog: prepared.sanitizedText,
      rules: params.rules,
      explicitPruneRequest: params.explicitPruneRequest,
      crashFingerprint: prepared.crashFingerprint,
      priorDiagnosis: params.priorDiagnosis ?? null,
      followUpInstruction: params.followUpInstruction ?? null,
    });

    const completed = await callServerAntigravityAgent({
      agentInput,
      agentModel: params.config.antigravityModel || DEFAULT_ANTIGRAVITY_MODEL,
      maxTotalTokens:
        params.config.antigravityMaxTokens || DEFAULT_ANTIGRAVITY_MAX_TOKENS,
      previousInteractionId: params.previousInteractionId,
      environmentId: params.environmentId,
      onProgress: params.onAntigravityProgress,
    });

    const fallbackTarget = detectPrimarySourceFrame(prepared.sanitizedText);
    const parsed = parseAntigravityCombinedOutput(
      completed.combinedOutputText,
      fallbackTarget
    );

    const latencyMs = Math.max(1, Math.round(performance.now() - startedAt));
    const now = Date.now();

    return {
      id: `ag-${now.toString(36)}-${Math.random().toString(36).slice(2, 6)}`,
      timestampMs: now,
      providerUsed: 'antigravity',
      usedFallback: false,
      grammarModeUsed: 'antigravity_agent',
      latencyMs,
      prepared,
      rescue: parsed.rescue,
      rawModelText: completed.combinedOutputText,
      antigravity: {
        agentId: completed.agentId,
        interactionId: completed.interactionId,
        environmentId: completed.environmentId,
        agentModel: completed.agentModel,
        tokenBudgetCap: completed.tokenBudgetCap,
        totalTokensUsed: completed.totalTokensUsed,
        status: completed.status,
        steps: completed.steps,
        targetFile: parsed.targetFile,
        verifiedPatch: parsed.verifiedPatch,
        verificationTest: parsed.verificationTest,
        verificationNotes: parsed.verificationNotes,
      },
    };
  }

  const userPrompt = buildTriageUserPrompt(
    prepared.sanitizedText,
    params.rules,
    params.explicitPruneRequest,
    Date.now(),
    prepared.crashFingerprint
  );

  let rawModelText = '';
  let providerUsed: InferenceProviderId = params.config.provider;
  let usedFallback = false;
  let grammarModeUsed: TriageExecutionResult['grammarModeUsed'] = 'gemini_schema';

  if (params.config.provider === 'gemini') {
    rawModelText = await callServerGeminiFallback(userPrompt);
    grammarModeUsed = 'gemini_schema';
  } else {
    const targetUrl =
      params.config.provider === 'ollama'
        ? params.config.ollamaUrl.trim()
        : params.config.lmStudioUrl.trim();

    try {
      const localRes = await callLocalOpenAiCompatible(
        targetUrl,
        params.config.localModel.trim() || 'gemma4:e2b',
        userPrompt,
        params.config.useStrictJsonSchema ?? true
      );
      rawModelText = localRes.content;
      grammarModeUsed = localRes.grammarModeUsed;
    } catch (localErr) {
      if (params.config.autoFallbackToGemini) {
        rawModelText = await callServerGeminiFallback(userPrompt);
        providerUsed = 'gemini';
        usedFallback = true;
        grammarModeUsed = 'gemini_schema';
      } else {
        const message =
          localErr instanceof Error ? localErr.message : 'Unable to reach local endpoint.';
        throw new Error(
          `Could not connect to ${params.config.provider === 'ollama' ? 'Ollama' : 'LM Studio'} (${targetUrl}). Ensure ${params.config.localModel} is running with CORS allowed, or enable Gemini API Fallback / Antigravity. Details: ${message}`
        );
      }
    }
  }

  const rescue = extractAndSanitizeTriageJson(rawModelText);
  const latencyMs = Math.max(1, Math.round(performance.now() - startedAt));
  const now = Date.now();

  return {
    id: `run-${now.toString(36)}-${Math.random().toString(36).slice(2, 6)}`,
    timestampMs: now,
    providerUsed,
    usedFallback,
    grammarModeUsed,
    latencyMs,
    prepared,
    rescue,
    rawModelText,
  };
}
