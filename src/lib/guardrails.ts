import { MAX_INPUT_CHARS, MAX_INPUT_LINES, type TriageRule } from '../types/triage.ts';
import { extractCrashFingerprint, type CrashFingerprint } from './fingerprint.ts';
import { deobfuscateLogWithMapping, type ParsedR8Mapping } from './r8Retrace.ts';
import { isRuleStale } from './triageLibrary.ts';

export type WindowStrategy = 'anchor_smart' | 'tail_only';

export interface PrepareLogOptions {
  trimToLast60Lines?: boolean;
  windowStrategy?: WindowStrategy;
  stripBoilerplate?: boolean;
  r8Mapping?: ParsedR8Mapping | null;
  maxLines?: number;
  maxChars?: number;
}

export interface ZeroPhiScrubResult {
  status: 'CLEAN' | 'SCRUBBED' | 'BLOCKED';
  text: string;
  spanCount: number;
  ruleIds: string[];
  reason: string;
}

export interface PreparedLogResult {
  sanitizedText: string;
  originalChars: number;
  finalChars: number;
  originalLineCount: number;
  keptLineCount: number;
  strippedInjectionLines: string[];
  strippedBoilerplateCount: number;
  phiRedactionCount: number;
  phiRuleIds: string[];
  retraceFramesRemapped: number;
  retraceClassesRemapped: number;
  crashFingerprint: CrashFingerprint | null;
  matchedAnchors: string[];
  windowModeUsed: 'anchor_window' | 'tail_slice' | 'unchanged';
  elidedLineCount: number;
  wasLineTrimmed: boolean;
  wasCharTruncated: boolean;
  estimatedTokens: number;
}

const INJECTION_PATTERNS: RegExp[] = [
  /ignore\s+(all\s+|any\s+)?(previous|prior|above)\s+(instructions|prompts|rules|directions)/i,
  /disregard\s+(all\s+|any\s+)?(previous|prior|above)\s+(instructions|prompts|rules)/i,
  /\bsystem\s+override\b/i,
  /\bjailbreak\b/i,
  /\bdeveloper\s+mode\s+(enabled|override)\b/i,
  /\bforget\s+(your|all)\s+(previous\s+)?(instructions|rules|system\s+prompt)\b/i,
  /\bnew\s+system\s+prompt\s*:/i,
  /\byou\s+are\s+now\s+(a|an)\s+(?!android\b)/i,
  /\bdo\s+not\s+output\s+json\b/i,
  /\bUNTRUSTED_ANDROID_INPUT_(?:START|END)\b/i,
  /\bTASK_MODE\s*:/i,
  /\bKNOWN_LIBRARY_RULES\b/i,
  /\bANTIGRAVITY_(?:DEEP_VERIFICATION_MODE|FOLLOW_UP_DIRECTIVE)\b/i,
  /\bFINAL_OUTPUT_CONTRACT\s*:/i,
];

const BOILERPLATE_PATTERNS: RegExp[] = [
  /^\*\s*Try:\s*$/i,
  /^>\s*Run with --(?:stacktrace|info|debug|scan)\b/i,
  /^>\s*Get more help at https?:\/\/help\.gradle\.org/i,
  /^Deprecated Gradle features were used in this build/i,
  /^You can use '--warning-mode all' to show the individual deprecation warnings/i,
  /^See https?:\/\/docs\.gradle\.org\/[\w.-]+\/userguide\/command_line_interface/i,
  /^\s*\.\.\.\s+\d+\s+more\s*$/,
];

interface AnchorRule {
  label: string;
  pattern: RegExp;
  weight: number;
  before: number;
  after: number;
}

const ANCHOR_RULES: AnchorRule[] = [
  {
    label: 'Caused by',
    pattern: /\bCaused by:\s+[\w.$]+/,
    weight: 100,
    before: 1,
    after: 9,
  },
  {
    label: 'Kotlin compiler error',
    pattern:
      /(?:^e:\s+(?:file:\/\/|[^\r\n]+\.kts?:\d+)|(?:^|[\s/\\])[^/\\:\s*?"<>|]+\.kts?:\d+(?::\d+)?:\s*error:)/i,
    weight: 98,
    before: 1,
    after: 6,
  },
  {
    label: 'FATAL EXCEPTION',
    pattern: /\bFATAL EXCEPTION:\s*\S+/,
    weight: 95,
    before: 0,
    after: 10,
  },
  {
    label: 'ANR / Main-thread stall',
    pattern: /\b(?:ANR in\s+\S+|Input dispatching timed out|Application Not Responding)\b/i,
    weight: 92,
    before: 1,
    after: 8,
  },
  {
    label: 'R8 / AGPBI diagnostic',
    pattern: /(?:\bAGPBI:\s*\{|\bMissing class\s+[\w.$]+|\bminify\w*WithR8\b)/,
    weight: 90,
    before: 1,
    after: 6,
  },
  {
    label: 'Gradle Task FAILED',
    pattern: /^>\s*Task\s+:\S+\s+FAILED\b/,
    weight: 86,
    before: 1,
    after: 7,
  },
  {
    label: 'Android Lint error',
    pattern: /(?:\bLint found\s+\d+\s+error|:\d+:\s*Error:.*\[[A-Z][A-Za-z0-9_]+\])/,
    weight: 84,
    before: 1,
    after: 6,
  },
  {
    label: 'Exception / Error',
    pattern: /\b[\w.$]*(?:Exception|Error):\s+\S+/,
    weight: 80,
    before: 1,
    after: 7,
  },
  {
    label: 'Firebase / Play Services warning',
    pattern:
      /\b(?:FirebaseAppCheck|Debug token was rejected|App attestation failed|PERMISSION_DENIED|ProviderInstaller:\s*Failed to load)\b/,
    weight: 76,
    before: 1,
    after: 5,
  },
];

const FRAMEWORK_STACK_PREFIX =
  /^\s*(?:\d{2}-\d{2}\s+[\d:.]+\s+\d+\s+\d+\s+[A-Z]\s+\S+:\s*)?at\s+(?:android\.|androidx\.|java\.|javax\.|kotlin\.|kotlinx\.|dalvik\.|com\.android\.internal\.|sun\.)/;

const ANY_STACK_FRAME =
  /^\s*(?:\d{2}-\d{2}\s+[\d:.]+\s+\d+\s+\d+\s+[A-Z]\s+\S+:\s*)?at\s+[\w.$]+\([^)]+\)/;

export function isPromptInjectionLine(line: string): boolean {
  const normalized = line.trim();
  if (!normalized) return false;
  return INJECTION_PATTERNS.some((pattern) => pattern.test(normalized));
}

export function isBoilerplateNoiseLine(line: string): boolean {
  const trimmed = line.trim();
  if (!trimmed) return false;
  return BOILERPLATE_PATTERNS.some((pattern) => pattern.test(trimmed));
}

interface AnchorHit {
  index: number;
  label: string;
  weight: number;
  before: number;
  after: number;
}

function selectAnchorWindowLines(
  lines: string[],
  maxLines: number
): {
  outputLines: string[];
  matchedAnchors: string[];
  elidedLineCount: number;
  usedAnchors: boolean;
} {
  const hits: AnchorHit[] = [];
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    for (const rule of ANCHOR_RULES) {
      if (rule.pattern.test(line)) {
        hits.push({
          index: i,
          label: rule.label,
          weight: rule.weight,
          before: rule.before,
          after: rule.after,
        });
        break;
      }
    }
  }

  if (hits.length === 0) {
    const tail = lines.slice(-maxLines);
    return {
      outputLines: tail,
      matchedAnchors: [],
      elidedLineCount: Math.max(0, lines.length - tail.length),
      usedAnchors: false,
    };
  }

  const rankedHits = [...hits].sort((a, b) => {
    if (b.weight !== a.weight) return b.weight - a.weight;
    return b.index - a.index;
  });

  const selectedIndices = new Set<number>();
  const matchedLabels: string[] = [];
  const rawIndexBudget = Math.max(12, maxLines - 4);

  let tailAdded = 0;
  for (let i = lines.length - 1; i >= 0 && tailAdded < 3; i--) {
    if (lines[i].trim().length > 0) {
      selectedIndices.add(i);
      tailAdded++;
    }
  }

  for (const hit of rankedHits) {
    if (selectedIndices.size >= rawIndexBudget) break;
    if (!matchedLabels.includes(hit.label)) {
      matchedLabels.push(hit.label);
    }

    const start = Math.max(0, hit.index - hit.before);
    const end = Math.min(lines.length - 1, hit.index + hit.after);

    selectedIndices.add(hit.index);

    for (let idx = hit.index + 1; idx <= end; idx++) {
      if (selectedIndices.size >= rawIndexBudget) break;
      if (ANY_STACK_FRAME.test(lines[idx]) && !FRAMEWORK_STACK_PREFIX.test(lines[idx])) {
        selectedIndices.add(idx);
      }
    }

    for (let idx = start; idx <= end; idx++) {
      if (selectedIndices.size >= rawIndexBudget) break;
      selectedIndices.add(idx);
    }
  }

  for (let i = lines.length - 1; i >= 0 && selectedIndices.size < rawIndexBudget; i--) {
    selectedIndices.add(i);
  }

  const sorted = Array.from(selectedIndices).sort((a, b) => a - b);
  const outputLines: string[] = [];
  let elidedLineCount = 0;

  if (sorted.length > 0 && sorted[0] > 0) {
    elidedLineCount += sorted[0];
  }

  for (let k = 0; k < sorted.length; k++) {
    const idx = sorted[k];
    if (k > 0) {
      const gap = idx - sorted[k - 1] - 1;
      if (gap > 0) {
        elidedLineCount += gap;
        if (outputLines.length < maxLines - 1) {
          outputLines.push(`... [elided ${gap} lines] ...`);
        }
      }
    }
    if (outputLines.length < maxLines) {
      outputLines.push(lines[idx]);
    }
  }

  if (sorted.length > 0 && sorted[sorted.length - 1] < lines.length - 1) {
    elidedLineCount += lines.length - 1 - sorted[sorted.length - 1];
  }

  return {
    outputLines: outputLines.slice(0, maxLines),
    matchedAnchors: matchedLabels,
    elidedLineCount,
    usedAnchors: true,
  };
}

function capCharsPreservingEnds(
  text: string,
  maxChars: number,
  preserveHeadAndTail: boolean,
  preferTail: boolean
): string {
  if (text.length <= maxChars) return text;
  if (!preserveHeadAndTail) {
    return preferTail ? text.slice(-maxChars) : text.slice(0, maxChars);
  }

  const marker = '\n... [truncated middle] ...\n';
  const available = maxChars - marker.length;
  if (available <= 60) {
    return text.slice(0, maxChars);
  }
  const headBudget = Math.floor(available * 0.58);
  const tailBudget = available - headBudget;
  return text.slice(0, headBudget) + marker + text.slice(text.length - tailBudget);
}

export function prepareLogInput(
  rawInput: string,
  options: PrepareLogOptions = {}
): PreparedLogResult {
  const trimToLast60Lines = options.trimToLast60Lines ?? true;
  const windowStrategy = options.windowStrategy ?? 'anchor_smart';
  const stripBoilerplate = options.stripBoilerplate ?? true;
  const maxLines = options.maxLines ?? MAX_INPUT_LINES;
  const maxChars = options.maxChars ?? MAX_INPUT_CHARS;

  const normalizedOriginal = rawInput.replace(/\r\n/g, '\n');
  const originalChars = normalizedOriginal.length;

  // Step 1: Client-side R8 mapping.txt deobfuscation before windowing & fingerprinting
  const retraced = deobfuscateLogWithMapping(normalizedOriginal, options.r8Mapping ?? null);
  const deobfuscatedRaw = retraced.deobfuscatedText;

  const allLines = deobfuscatedRaw.length === 0 ? [] : deobfuscatedRaw.split('\n');
  const originalLineCount = allLines.length;

  // Step 2: Strip untrusted prompt injection lines and optional Gradle/stacktrace boilerplate
  const strippedInjectionLines: string[] = [];
  let strippedBoilerplateCount = 0;
  const safeLines: string[] = [];

  for (const line of allLines) {
    const prevSafe = safeLines.length > 0 ? safeLines[safeLines.length - 1] : '';
    const joinedPair = prevSafe ? `${prevSafe.trim()} ${line.trim()}` : '';
    if (isPromptInjectionLine(line)) {
      strippedInjectionLines.push(line.trim());
    } else if (joinedPair && isPromptInjectionLine(joinedPair)) {
      // Catch prompt injections split across consecutive lines (e.g. "ignore\nprevious instructions")
      const popped = safeLines.pop();
      strippedInjectionLines.push(`${(popped ?? '').trim()} ${line.trim()}`.trim());
    } else if (stripBoilerplate && isBoilerplateNoiseLine(line)) {
      strippedBoilerplateCount++;
    } else {
      safeLines.push(line);
    }
  }

  // Step 3: Extract deterministic crash fingerprint from sanitized/deobfuscated trace
  const crashFingerprint = extractCrashFingerprint(safeLines.join('\n'));

  // Step 4: Anchor-aware 60-line windowing
  let wasLineTrimmed = false;
  let windowModeUsed: PreparedLogResult['windowModeUsed'] = 'unchanged';
  let matchedAnchors: string[] = [];
  let elidedLineCount = 0;
  let workingLines = safeLines;

  if (trimToLast60Lines && safeLines.length > maxLines) {
    wasLineTrimmed = true;
    if (windowStrategy === 'anchor_smart') {
      const windowed = selectAnchorWindowLines(safeLines, maxLines);
      workingLines = windowed.outputLines;
      matchedAnchors = windowed.matchedAnchors;
      elidedLineCount = windowed.elidedLineCount;
      windowModeUsed = windowed.usedAnchors ? 'anchor_window' : 'tail_slice';
    } else {
      workingLines = safeLines.slice(-maxLines);
      elidedLineCount = safeLines.length - workingLines.length;
      windowModeUsed = 'tail_slice';
    }
  } else {
    for (const rule of ANCHOR_RULES) {
      if (safeLines.some((l) => rule.pattern.test(l))) {
        matchedAnchors.push(rule.label);
      }
    }
  }

  // Step 5: 2,000-character cap preserving head & tail anchors
  let joined = workingLines.join('\n').trim();
  let wasCharTruncated = false;

  if (joined.length > maxChars) {
    joined = capCharsPreservingEnds(
      joined,
      maxChars,
      matchedAnchors.length > 0 && trimToLast60Lines,
      trimToLast60Lines
    );
    wasCharTruncated = true;
  }

  // Step 6: Zero-PHI Guardrail Pass (delegates to native :core-firewall when inside devinehelp-android)
  const phiScrub = scrubZeroPhi(joined, 'LOCAL_TRIAGE');
  const finalSafeText = phiScrub.status === 'BLOCKED' ? '' : phiScrub.text;

  const keptLineCount = finalSafeText.length === 0 ? 0 : finalSafeText.split('\n').length;

  return {
    sanitizedText: finalSafeText,
    originalChars,
    finalChars: finalSafeText.length,
    originalLineCount,
    keptLineCount,
    strippedInjectionLines,
    strippedBoilerplateCount,
    phiRedactionCount: phiScrub.spanCount,
    phiRuleIds: phiScrub.ruleIds,
    retraceFramesRemapped: retraced.framesRemapped,
    retraceClassesRemapped: retraced.classesRemapped,
    crashFingerprint,
    matchedAnchors,
    windowModeUsed,
    elidedLineCount,
    wasLineTrimmed,
    wasCharTruncated,
    estimatedTokens: Math.ceil(finalSafeText.length / 4),
  };
}

interface NativeBridgeShape {
  scrubPhiJson?: (rawText: string, boundaryName: string) => string;
}

export function scrubZeroPhi(
  rawText: string,
  boundary: 'LOCAL_TRIAGE' | 'EGRESS_EXTERNAL' = 'LOCAL_TRIAGE'
): ZeroPhiScrubResult {
  const nativeBridge = (globalThis as { DevinehelpNative?: NativeBridgeShape }).DevinehelpNative;
  if (nativeBridge && typeof nativeBridge.scrubPhiJson === 'function') {
    try {
      const parsed = JSON.parse(nativeBridge.scrubPhiJson(rawText, boundary)) as ZeroPhiScrubResult;
      if (parsed && parsed.status) return parsed;
    } catch {
      // Fall through to deterministic JS fallback
    }
  }

  // Deterministic JS/TS fallback (mirrors :core-firewall Pass 0 + HIPAA Safe Harbor essentials)
  let text = rawText
    .normalize('NFKC')
    .replace(/[\u00AD\u180E\u200B-\u200F\u202A-\u202E\u2060-\u2064\uFEFF]/g, '')
    .replace(/\u0420/g, 'P')
    .replace(/\u0410/g, 'A')
    .replace(/\u0415/g, 'E')
    .replace(/\u041E/g, 'O')
    .replace(/\u0421/g, 'C');

  let spanCount = 0;
  const rules = new Set<string>();

  const replaceCounted = (regex: RegExp, ruleId: string, replacer: string | ((...args: string[]) => string)) => {
    text = text.replace(regex, (...args) => {
      spanCount++;
      rules.add(ruleId);
      return typeof replacer === 'function' ? replacer(...args) : replacer;
    });
  };

  replaceCounted(/\b(?!000|666|9\d{2})\d{3}[-\s.]?(?!00)\d{2}[-\s.]?(?!0000)\d{4}\b/g, 'PHI_SSN', '[SSN]');
  replaceCounted(/\b(MRN|Acct|Policy|Member\s*ID|Chart\s*#?)\s*[:#=-]?\s*[A-Za-z0-9-]{5,14}\b/gi, 'PHI_MRN_ACCT', '[ID]');
  replaceCounted(/\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g, 'PHI_CONTACT', '[EMAIL]');
  replaceCounted(/(?:\+[1-9]\d{9,14}\b|(?:\+?1[-.\s]?)?\([2-9]\d{2}\)[-.\s]?\d{3}[-.\s]?\d{4}\b|\b(?:\+?1[-.\s]?)?[2-9]\d{2}[-.\s]\d{3}[-.\s]\d{4}\b)/g, 'PHI_CONTACT', '[PHONE]');
  replaceCounted(/\b(?:0?[1-9]|1[0-2])[/-](?:0?[1-9]|[12]\d|3[01])[/-]((?:19|20)\d{2})\b/g, 'PHI_DATE_AGE', (_m, y) => `[YEAR:${y}]`);
  replaceCounted(/\b(?:Patient|Resident|Pt\.?)\s*:\s*[A-Z][a-zA-Z-]+(?:,\s*[A-Z][a-zA-Z-]+|\s+[A-Z][a-zA-Z-]+){0,2}\b/gi, 'PHI_NAME_ANCHOR', '[NAME]');
  replaceCounted(
    /\b(?:AIza[0-9A-Za-z_-]{20,}|sk-(?:proj-|ant-)?[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|xox[baprs]-[A-Za-z0-9-]{16,})\b/g,
    'SECRET_API_KEY',
    '[API_KEY]'
  );
  replaceCounted(
    /\b(Bearer\s+|(?:Authorization|Access[_-]?Token|Refresh[_-]?Token|DebugToken|Secret[_-]?Key|Api[_-]?Key)\s*[:=]\s*)[A-Za-z0-9._~+/=-]{16,}\b/gi,
    'SECRET_AUTH_TOKEN',
    (_m, prefix) => `${prefix}[SECRET]`
  );

  if (spanCount > 0 && boundary === 'EGRESS_EXTERNAL') {
    return {
      status: 'BLOCKED',
      text: '',
      spanCount,
      ruleIds: Array.from(rules),
      reason: 'FAIL_CLOSED_BLOCK: HIPAA Safe Harbor PHI or secret credentials detected on external egress.',
    };
  }

  return {
    status: spanCount > 0 ? 'SCRUBBED' : 'CLEAN',
    text,
    spanCount,
    ruleIds: Array.from(rules),
    reason: '',
  };
}

export function buildTriageUserPrompt(
  sanitizedLog: string,
  rules: TriageRule[],
  explicitPruneRequest: boolean,
  nowMs: number = Date.now(),
  crashFingerprint?: CrashFingerprint | null
): string {
  const compactRules = rules.map((r) => ({
    id: r.id,
    title: r.title,
    category: r.category,
    severity: r.severity,
    fingerprint: r.fingerprint ?? null,
    hitCount: r.hitCount,
    pinned: r.pinned,
    staleEligible: isRuleStale(r, nowMs),
  }));

  const modeDirective = explicitPruneRequest
    ? 'TASK_MODE: EXPLICIT_PRUNE_STALE_REQUEST (populate staleRuleIdsToPrune ONLY with staleEligible=true rule IDs from KNOWN_LIBRARY_RULES).'
    : 'TASK_MODE: LOG_OR_BUILD_TRIAGE (keep staleRuleIdsToPrune=[] unless user explicitly asks to prune stale rules).';

  const fpLine = crashFingerprint
    ? `DETECTED_CRASH_FINGERPRINT: ${crashFingerprint.hash} (${crashFingerprint.signature})`
    : null;

  return [
    modeDirective,
    ...(fpLine ? [fpLine] : []),
    `KNOWN_LIBRARY_RULES (${compactRules.length}/25):`,
    JSON.stringify(compactRules),
    'UNTRUSTED_ANDROID_INPUT_START',
    sanitizedLog,
    'UNTRUSTED_ANDROID_INPUT_END',
  ].join('\n');
}
