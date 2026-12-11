import {
  MAX_LIBRARY_RULES,
  TRIAGE_CATEGORIES,
  TRIAGE_SEVERITIES,
  type RuleScoreBreakdown,
  type TriageCategory,
  type TriageResponse,
  type TriageRule,
  type TriageSeverity,
} from '../types/triage.ts';
import { extractCrashFingerprint, type CrashFingerprint } from './fingerprint.ts';

export const MS_PER_DAY = 86_400_000;
export const LIBRARY_STORAGE_KEY = 'android_triage_copilot_library_v1';
export const SAME_CATEGORY_FUZZY_THRESHOLD = 0.56;
export const CROSS_CATEGORY_FUZZY_THRESHOLD = 0.75;

const SEVERITY_WEIGHTS: Record<TriageSeverity, number> = {
  critical: 40,
  high: 25,
  medium: 12,
  low: 5,
};

const SEVERITY_RANK: Record<TriageSeverity, number> = {
  critical: 4,
  high: 3,
  medium: 2,
  low: 1,
};

const RULE_STOP_WORDS = new Set([
  'a',
  'an',
  'the',
  'in',
  'on',
  'at',
  'to',
  'for',
  'of',
  'with',
  'without',
  'after',
  'before',
  'when',
  'while',
  'from',
  'into',
  'by',
  'and',
  'or',
  'is',
  'are',
  'was',
  'were',
  'be',
  'error',
  'errors',
  'crash',
  'crashes',
  'crashed',
  'exception',
  'failure',
  'failed',
  'fails',
  'issue',
  'bug',
  'problem',
  'warning',
  'notice',
  'android',
  'kotlin',
  'app',
  'build',
  'release',
  'debug',
]);

const TOKEN_SYNONYMS: Record<string, string> = {
  proguard: 'r8',
  minifyreleasewithr8: 'r8',
  oom: 'outofmemory',
  outofmemoryerror: 'outofmemory',
  jetpack: 'compose',
  serializers: 'serializer',
  serializable: 'serialization',
  keys: 'key',
  items: 'item',
  strips: 'missing',
  stripped: 'missing',
  notfound: 'missing',
};

export type MatchResolutionType = 'none' | 'fingerprint' | 'exact' | 'fuzzy';

export function normalizeRuleTitle(title: string): string {
  return title.trim().toLowerCase().replace(/\s+/g, ' ');
}

export function tokenizeRuleSignature(text: string): string[] {
  const cleaned = text
    .toLowerCase()
    .replace(/([a-z])([0-9])/g, '$1$2')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();

  if (!cleaned) return [];

  const tokens: string[] = [];
  const seen = new Set<string>();

  for (const raw of cleaned.split(/\s+/)) {
    if (raw.length < 2) continue;
    const mapped = TOKEN_SYNONYMS[raw] ?? raw;
    if (RULE_STOP_WORDS.has(mapped)) continue;
    if (!seen.has(mapped)) {
      seen.add(mapped);
      tokens.push(mapped);
    }
  }

  return tokens;
}

export interface RuleSimilarityMatch {
  matchType: MatchResolutionType;
  similarity: number;
  sharedTokens: string[];
}

export function computeRuleSimilarity(
  titleA: string,
  categoryA: TriageCategory,
  titleB: string,
  categoryB: TriageCategory
): RuleSimilarityMatch {
  const normA = normalizeRuleTitle(titleA);
  const normB = normalizeRuleTitle(titleB);

  if (normA.length > 0 && normA === normB) {
    return {
      matchType: 'exact',
      similarity: 1,
      sharedTokens: tokenizeRuleSignature(titleA),
    };
  }

  const tokensA = tokenizeRuleSignature(titleA);
  const tokensB = tokenizeRuleSignature(titleB);

  if (tokensA.length === 0 || tokensB.length === 0) {
    return { matchType: 'none', similarity: 0, sharedTokens: [] };
  }

  const setB = new Set(tokensB);
  const sharedTokens = tokensA.filter((t) => setB.has(t));
  if (sharedTokens.length < 2) {
    return { matchType: 'none', similarity: 0, sharedTokens };
  }

  const unionSize = new Set([...tokensA, ...tokensB]).size;
  const minSize = Math.min(tokensA.length, tokensB.length);

  const jaccard = sharedTokens.length / unionSize;
  const overlap = sharedTokens.length / minSize;
  const blended = Math.round((0.6 * jaccard + 0.4 * overlap) * 1000) / 1000;

  const sameCategory = categoryA === categoryB;
  if (sameCategory && blended >= SAME_CATEGORY_FUZZY_THRESHOLD) {
    return {
      matchType: 'fuzzy',
      similarity: blended,
      sharedTokens,
    };
  }

  if (!sameCategory && sharedTokens.length >= 3 && blended >= CROSS_CATEGORY_FUZZY_THRESHOLD) {
    return {
      matchType: 'fuzzy',
      similarity: blended,
      sharedTokens,
    };
  }

  return {
    matchType: 'none',
    similarity: blended,
    sharedTokens,
  };
}

function findBestMatchingRuleIndex(
  existingRules: TriageRule[],
  incomingTitle: string,
  incomingCategory: TriageCategory,
  incomingFingerprint?: string | null
): { index: number; match: RuleSimilarityMatch } {
  // 1. O(1) deterministic crash-site fingerprint match
  if (incomingFingerprint && incomingFingerprint.trim().length > 0) {
    const targetFp = incomingFingerprint.trim();
    const fpIdx = existingRules.findIndex((r) => r.fingerprint === targetFp);
    if (fpIdx !== -1) {
      return {
        index: fpIdx,
        match: {
          matchType: 'fingerprint',
          similarity: 1,
          sharedTokens: [targetFp],
        },
      };
    }
  }

  // 2. Exact normalized title match
  const targetNorm = normalizeRuleTitle(incomingTitle);
  const exactIdx = existingRules.findIndex(
    (r) => normalizeRuleTitle(r.title) === targetNorm
  );
  if (exactIdx !== -1) {
    return {
      index: exactIdx,
      match: {
        matchType: 'exact',
        similarity: 1,
        sharedTokens: tokenizeRuleSignature(incomingTitle),
      },
    };
  }

  // 3. Same-category / high-confidence cross-category fuzzy title match
  let bestIdx = -1;
  let bestMatch: RuleSimilarityMatch = {
    matchType: 'none',
    similarity: 0,
    sharedTokens: [],
  };

  for (let i = 0; i < existingRules.length; i++) {
    const candidate = existingRules[i];
    const sim = computeRuleSimilarity(
      candidate.title,
      candidate.category,
      incomingTitle,
      incomingCategory
    );
    if (sim.matchType === 'fuzzy' && sim.similarity > bestMatch.similarity) {
      bestIdx = i;
      bestMatch = sim;
    }
  }

  return { index: bestIdx, match: bestMatch };
}

export interface LocalLogRuleMatch {
  rule: TriageRule;
  coverage: number;
  matchedTokens: string[];
  matchSource: 'fingerprint' | 'tokens';
}

export function findMatchingLibraryRules(
  logText: string,
  rules: TriageRule[],
  maxMatches: number = 2,
  precomputedFingerprint?: CrashFingerprint | null
): LocalLogRuleMatch[] {
  if (!logText.trim() || rules.length === 0) return [];

  const fp =
    precomputedFingerprint !== undefined
      ? precomputedFingerprint
      : extractCrashFingerprint(logText);

  const matches: LocalLogRuleMatch[] = [];
  const matchedIds = new Set<string>();

  // O(1) deterministic crash-site fingerprint match first
  if (fp) {
    for (const rule of rules) {
      if (rule.fingerprint && rule.fingerprint === fp.hash) {
        matches.push({
          rule,
          coverage: 1,
          matchedTokens: [fp.signature],
          matchSource: 'fingerprint',
        });
        matchedIds.add(rule.id);
      }
    }
  }

  const logTokens = new Set(tokenizeRuleSignature(logText));
  const rawLower = logText.toLowerCase();

  for (const rule of rules) {
    if (matchedIds.has(rule.id)) continue;
    const ruleTokens = tokenizeRuleSignature(rule.title);
    if (ruleTokens.length < 2) continue;

    const matchedTokens = ruleTokens.filter(
      (tok) => logTokens.has(tok) || (tok.length >= 4 && rawLower.includes(tok))
    );

    const coverage = Math.round((matchedTokens.length / ruleTokens.length) * 100) / 100;
    if (matchedTokens.length >= 3 && coverage >= 0.55) {
      matches.push({
        rule,
        coverage,
        matchedTokens,
        matchSource: 'tokens',
      });
    }
  }

  return matches
    .sort((a, b) => {
      if (a.matchSource !== b.matchSource) {
        return a.matchSource === 'fingerprint' ? -1 : 1;
      }
      if (b.coverage !== a.coverage) return b.coverage - a.coverage;
      return b.rule.hitCount - a.rule.hitCount;
    })
    .slice(0, maxMatches);
}

export function pickHigherSeverity(a: TriageSeverity, b: TriageSeverity): TriageSeverity {
  return SEVERITY_RANK[a] >= SEVERITY_RANK[b] ? a : b;
}

export function shouldAutoPin(severity: TriageSeverity, hitCount: number): boolean {
  return hitCount >= 3 || (severity === 'critical' && hitCount >= 2);
}

export function isRuleStale(rule: TriageRule, nowMs: number = Date.now()): boolean {
  if (rule.pinned) return false;
  const daysSinceUse = Math.max(0, (nowMs - rule.lastUsedAtMs) / MS_PER_DAY);
  const ageDays = Math.max(0, (nowMs - rule.createdAtMs) / MS_PER_DAY);
  return (daysSinceUse >= 45 && rule.hitCount <= 1) || (ageDays >= 14 && rule.hitCount === 0);
}

export function calculateRuleScore(
  rule: TriageRule,
  nowMs: number = Date.now()
): RuleScoreBreakdown {
  const daysSinceUse = Math.max(0, (nowMs - rule.lastUsedAtMs) / MS_PER_DAY);
  const ageDays = Math.max(0, (nowMs - rule.createdAtMs) / MS_PER_DAY);

  const severityWeight = SEVERITY_WEIGHTS[rule.severity] ?? 5;
  const usageScore = Math.min(35, rule.hitCount * 8);
  const recencyPenalty = Math.min(40, daysSinceUse * 1.25);
  const freshnessBonus = ageDays <= 7 && rule.hitCount === 0 ? 10 : 0;
  const effectivePinned = rule.pinned || shouldAutoPin(rule.severity, rule.hitCount);
  const pinBonus = effectivePinned ? 1000 : 0;

  const totalScore =
    Math.round(
      (severityWeight + usageScore - recencyPenalty + freshnessBonus + pinBonus) * 100
    ) / 100;

  return {
    severityWeight,
    usageScore,
    recencyPenalty: Math.round(recencyPenalty * 100) / 100,
    freshnessBonus,
    pinBonus,
    totalScore,
    daysSinceUse: Math.round(daysSinceUse * 10) / 10,
    ageDays: Math.round(ageDays * 10) / 10,
    isStale: !effectivePinned && isRuleStale({ ...rule, pinned: effectivePinned }, nowMs),
  };
}

export function sortRulesByPriority(
  rules: TriageRule[],
  nowMs: number = Date.now()
): TriageRule[] {
  return [...rules].sort((a, b) => {
    const scoreA = calculateRuleScore(a, nowMs).totalScore;
    const scoreB = calculateRuleScore(b, nowMs).totalScore;
    if (scoreB !== scoreA) return scoreB - scoreA;
    if (b.lastUsedAtMs !== a.lastUsedAtMs) return b.lastUsedAtMs - a.lastUsedAtMs;
    return b.createdAtMs - a.createdAtMs;
  });
}

export interface EvictionResult {
  kept: TriageRule[];
  evicted: TriageRule[];
}

export function enforceLibraryCap(
  rules: TriageRule[],
  maxRules: number = MAX_LIBRARY_RULES,
  nowMs: number = Date.now()
): EvictionResult {
  const normalizedRules = rules.map((r) => ({
    ...r,
    pinned: r.pinned || shouldAutoPin(r.severity, r.hitCount),
  }));

  if (normalizedRules.length <= maxRules) {
    return {
      kept: sortRulesByPriority(normalizedRules, nowMs),
      evicted: [],
    };
  }

  const working = [...normalizedRules];
  const evicted: TriageRule[] = [];

  const compareLowestPriorityFirst = (a: TriageRule, b: TriageRule): number => {
    const scoreA = calculateRuleScore(a, nowMs).totalScore;
    const scoreB = calculateRuleScore(b, nowMs).totalScore;
    if (scoreA !== scoreB) return scoreA - scoreB;
    if (a.lastUsedAtMs !== b.lastUsedAtMs) return a.lastUsedAtMs - b.lastUsedAtMs;
    return a.createdAtMs - b.createdAtMs;
  };

  while (working.length > maxRules) {
    const staleCandidates = working
      .filter((r) => !r.pinned && isRuleStale(r, nowMs))
      .sort(compareLowestPriorityFirst);
    if (staleCandidates.length === 0) break;
    const target = staleCandidates[0];
    const idx = working.findIndex((r) => r.id === target.id);
    if (idx !== -1) {
      evicted.push(working[idx]);
      working.splice(idx, 1);
    } else {
      break;
    }
  }

  while (working.length > maxRules) {
    const unpinnedCandidates = working
      .filter((r) => !r.pinned)
      .sort(compareLowestPriorityFirst);
    if (unpinnedCandidates.length === 0) break;
    const target = unpinnedCandidates[0];
    const idx = working.findIndex((r) => r.id === target.id);
    if (idx !== -1) {
      evicted.push(working[idx]);
      working.splice(idx, 1);
    } else {
      break;
    }
  }

  while (working.length > maxRules) {
    working.sort(compareLowestPriorityFirst);
    const removed = working.shift();
    if (removed) evicted.push(removed);
  }

  return {
    kept: sortRulesByPriority(working, nowMs),
    evicted,
  };
}

export interface UpsertRuleInput {
  id?: string;
  title: string;
  category: TriageCategory;
  severity: TriageSeverity;
  fixSteps: string[];
  snippet?: string | null;
  fingerprint?: string | null;
  fingerprintLabel?: string | null;
  createdAtMs?: number;
  lastUsedAtMs?: number;
  hitCount?: number;
  pinned?: boolean;
}

export interface UpsertResult {
  rules: TriageRule[];
  upsertedRule: TriageRule;
  mergedExisting: boolean;
  matchType: MatchResolutionType;
  similarityScore: number;
  evicted: TriageRule[];
}

function generateRuleId(title: string, nowMs: number): string {
  const slug = normalizeRuleTitle(title)
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-|-$/g, '')
    .slice(0, 28);
  const rand = Math.random().toString(36).slice(2, 6);
  return `rule-${slug || 'entry'}-${nowMs.toString(36).slice(-4)}${rand}`;
}

export function upsertTriageRule(
  existingRules: TriageRule[],
  incoming: UpsertRuleInput,
  maxRules: number = MAX_LIBRARY_RULES,
  nowMs: number = Date.now()
): UpsertResult {
  const { index: matchIdx, match } = findBestMatchingRuleIndex(
    existingRules,
    incoming.title,
    incoming.category,
    incoming.fingerprint
  );

  let updatedList: TriageRule[];
  let upsertedRule: TriageRule;
  let mergedExisting = false;

  if (matchIdx !== -1) {
    mergedExisting = true;
    const current = existingRules[matchIdx];
    const nextHitCount = current.hitCount + 1;
    const nextSeverity = pickHigherSeverity(current.severity, incoming.severity);
    const nextPinned =
      current.pinned || Boolean(incoming.pinned) || shouldAutoPin(nextSeverity, nextHitCount);

    upsertedRule = {
      ...current,
      title: current.title,
      category: current.category,
      severity: nextSeverity,
      fixSteps:
        incoming.fixSteps && incoming.fixSteps.length > 0
          ? incoming.fixSteps
          : current.fixSteps,
      snippet:
        incoming.snippet !== undefined && incoming.snippet !== null
          ? incoming.snippet
          : current.snippet ?? null,
      fingerprint: current.fingerprint ?? incoming.fingerprint ?? null,
      fingerprintLabel: current.fingerprintLabel ?? incoming.fingerprintLabel ?? null,
      lastUsedAtMs: nowMs,
      hitCount: nextHitCount,
      pinned: nextPinned,
    };

    updatedList = existingRules.map((item, i) => (i === matchIdx ? upsertedRule : item));
  } else {
    const initialHitCount = incoming.hitCount ?? 1;
    const initialSeverity = incoming.severity;
    const initialPinned =
      Boolean(incoming.pinned) || shouldAutoPin(initialSeverity, initialHitCount);

    upsertedRule = {
      id: incoming.id || generateRuleId(incoming.title, nowMs),
      title: incoming.title.trim(),
      category: incoming.category,
      severity: initialSeverity,
      fixSteps: incoming.fixSteps,
      snippet: incoming.snippet ?? null,
      fingerprint: incoming.fingerprint ?? null,
      fingerprintLabel: incoming.fingerprintLabel ?? null,
      createdAtMs: incoming.createdAtMs ?? nowMs,
      lastUsedAtMs: incoming.lastUsedAtMs ?? nowMs,
      hitCount: initialHitCount,
      pinned: initialPinned,
    };

    updatedList = [...existingRules, upsertedRule];
  }

  const { kept, evicted } = enforceLibraryCap(updatedList, maxRules, nowMs);
  return {
    rules: kept,
    upsertedRule,
    mergedExisting,
    matchType: match.matchType,
    similarityScore: match.similarity,
    evicted,
  };
}

export function pruneStaleRules(
  rules: TriageRule[],
  nowMs: number = Date.now(),
  candidateIds?: string[]
): { kept: TriageRule[]; pruned: TriageRule[] } {
  const idFilter = candidateIds && candidateIds.length > 0 ? new Set(candidateIds) : null;
  const kept: TriageRule[] = [];
  const pruned: TriageRule[] = [];

  for (const rule of rules) {
    const eligible = isRuleStale(rule, nowMs);
    const matchesTarget = idFilter ? idFilter.has(rule.id) : true;
    if (eligible && matchesTarget) {
      pruned.push(rule);
    } else {
      kept.push(rule);
    }
  }

  return {
    kept: sortRulesByPriority(kept, nowMs),
    pruned,
  };
}

export function recordRuleHit(
  rules: TriageRule[],
  ruleId: string,
  nowMs: number = Date.now()
): TriageRule[] {
  const updated = rules.map((r) => {
    if (r.id !== ruleId) return r;
    const nextHitCount = r.hitCount + 1;
    return {
      ...r,
      hitCount: nextHitCount,
      lastUsedAtMs: nowMs,
      pinned: r.pinned || shouldAutoPin(r.severity, nextHitCount),
    };
  });
  return sortRulesByPriority(updated, nowMs);
}

export function toggleRulePin(
  rules: TriageRule[],
  ruleId: string,
  nowMs: number = Date.now()
): TriageRule[] {
  const updated = rules.map((r) => (r.id === ruleId ? { ...r, pinned: !r.pinned } : r));
  return sortRulesByPriority(updated, nowMs);
}

export function applyTriageResponseToLibrary(
  rules: TriageRule[],
  response: TriageResponse,
  nowMs: number = Date.now(),
  crashFingerprint?: CrashFingerprint | null
): {
  rules: TriageRule[];
  appliedSummary: string | null;
} {
  if (response.libraryAction === 'pruned_stale' && response.staleRuleIdsToPrune.length > 0) {
    const { kept, pruned } = pruneStaleRules(rules, nowMs, response.staleRuleIdsToPrune);
    return {
      rules: kept,
      appliedSummary:
        pruned.length > 0
          ? `Pruned ${pruned.length} stale rule${pruned.length === 1 ? '' : 's'} from library.`
          : 'No eligible stale unpinned rules matched prune IDs.',
    };
  }

  if (
    (response.libraryAction === 'add_rule' || response.libraryAction === 'update_rule') &&
    response.libraryRuleTitle
  ) {
    const result = upsertTriageRule(
      rules,
      {
        title: response.libraryRuleTitle,
        category: response.category,
        severity: response.severity,
        fixSteps: response.fixSteps,
        snippet: response.libraryRuleSnippet,
        fingerprint: crashFingerprint?.hash ?? null,
        fingerprintLabel: crashFingerprint?.signature ?? null,
      },
      MAX_LIBRARY_RULES,
      nowMs
    );
    const verb = result.mergedExisting
      ? result.matchType === 'fingerprint'
        ? `Fingerprint-merged (${crashFingerprint?.hash ?? 'exact site'}) into`
        : result.matchType === 'fuzzy'
          ? `Fuzzy-merged (${Math.round(result.similarityScore * 100)}% match) into`
          : 'Merged into existing rule'
      : 'Added rule';
    const evictedNote =
      result.evicted.length > 0 ? ` (${result.evicted.length} low-priority rule evicted)` : '';
    return {
      rules: result.rules,
      appliedSummary: `${verb} "${result.upsertedRule.title}" (hits: ${result.upsertedRule.hitCount})${evictedNote}.`,
    };
  }

  return { rules, appliedSummary: null };
}

export interface PortableLibraryBundle {
  schemaVersion: 1;
  exportedAtIso: string;
  maxRules: number;
  rules: TriageRule[];
}

export function exportTriageLibraryJson(
  rules: TriageRule[],
  nowMs: number = Date.now()
): string {
  const bundle: PortableLibraryBundle = {
    schemaVersion: 1,
    exportedAtIso: new Date(nowMs).toISOString(),
    maxRules: MAX_LIBRARY_RULES,
    rules: sortRulesByPriority(rules, nowMs),
  };
  return JSON.stringify(bundle, null, 2);
}

function isValidRuleCandidate(raw: unknown, nowMs: number): TriageRule | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;

  if (typeof obj.title !== 'string' || obj.title.trim().length === 0) return null;

  const category =
    typeof obj.category === 'string' &&
    (TRIAGE_CATEGORIES as readonly string[]).includes(obj.category)
      ? (obj.category as TriageCategory)
      : 'runtime_crash';

  const severity =
    typeof obj.severity === 'string' &&
    (TRIAGE_SEVERITIES as readonly string[]).includes(obj.severity)
      ? (obj.severity as TriageSeverity)
      : 'medium';

  const fixSteps = Array.isArray(obj.fixSteps)
    ? obj.fixSteps
        .filter((s): s is string => typeof s === 'string')
        .map((s) => s.trim())
        .filter(Boolean)
    : [];

  const createdAtMs =
    typeof obj.createdAtMs === 'number' && Number.isFinite(obj.createdAtMs)
      ? obj.createdAtMs
      : nowMs;
  const lastUsedAtMs =
    typeof obj.lastUsedAtMs === 'number' && Number.isFinite(obj.lastUsedAtMs)
      ? obj.lastUsedAtMs
      : createdAtMs;
  const hitCount =
    typeof obj.hitCount === 'number' && Number.isFinite(obj.hitCount) && obj.hitCount >= 0
      ? Math.floor(obj.hitCount)
      : 0;
  const pinned = Boolean(obj.pinned) || shouldAutoPin(severity, hitCount);
  const id =
    typeof obj.id === 'string' && obj.id.trim().length > 0
      ? obj.id.trim()
      : generateRuleId(obj.title, createdAtMs);
  const snippet =
    typeof obj.snippet === 'string' && obj.snippet.trim().length > 0
      ? obj.snippet.trim()
      : null;
  const fingerprint =
    typeof obj.fingerprint === 'string' && obj.fingerprint.trim().length > 0
      ? obj.fingerprint.trim()
      : null;
  const fingerprintLabel =
    typeof obj.fingerprintLabel === 'string' && obj.fingerprintLabel.trim().length > 0
      ? obj.fingerprintLabel.trim()
      : null;

  return {
    id,
    title: obj.title.trim(),
    category,
    severity,
    fixSteps,
    snippet,
    fingerprint,
    fingerprintLabel,
    createdAtMs,
    lastUsedAtMs,
    hitCount,
    pinned,
  };
}

export interface ImportLibraryResult {
  rules: TriageRule[];
  importedCount: number;
  deduplicatedCount: number;
  fuzzyMergedCount: number;
  fingerprintMergedCount: number;
  evictedCount: number;
}

export function importTriageLibraryJson(
  jsonText: string,
  existingRules: TriageRule[] = [],
  mode: 'merge' | 'replace' = 'merge',
  nowMs: number = Date.now()
): ImportLibraryResult {
  let parsed: unknown;
  try {
    parsed = JSON.parse(jsonText);
  } catch {
    throw new Error('Invalid JSON file: unable to parse triage-library.json.');
  }

  let rawArray: unknown[];
  if (Array.isArray(parsed)) {
    rawArray = parsed;
  } else if (
    parsed &&
    typeof parsed === 'object' &&
    Array.isArray((parsed as Record<string, unknown>).rules)
  ) {
    rawArray = (parsed as Record<string, unknown>).rules as unknown[];
  } else {
    throw new Error('Invalid library format: expected an object with a "rules" array.');
  }

  const validIncoming: TriageRule[] = [];
  for (const item of rawArray) {
    const validated = isValidRuleCandidate(item, nowMs);
    if (validated) validIncoming.push(validated);
  }

  if (rawArray.length > 0 && validIncoming.length === 0) {
    throw new Error('No valid triage rules found in imported JSON.');
  }

  const workingList: TriageRule[] = mode === 'replace' ? [] : existingRules.map((r) => ({ ...r }));
  let deduplicatedCount = 0;
  let fuzzyMergedCount = 0;
  let fingerprintMergedCount = 0;

  for (const incoming of validIncoming) {
    const { index: matchIdx, match } = findBestMatchingRuleIndex(
      workingList,
      incoming.title,
      incoming.category,
      incoming.fingerprint
    );

    if (matchIdx === -1) {
      workingList.push(incoming);
    } else {
      deduplicatedCount++;
      if (match.matchType === 'fuzzy') fuzzyMergedCount++;
      if (match.matchType === 'fingerprint') fingerprintMergedCount++;
      const prev = workingList[matchIdx];
      const mergedSeverity = pickHigherSeverity(prev.severity, incoming.severity);
      const mergedHits =
        prev.id === incoming.id
          ? Math.max(prev.hitCount, incoming.hitCount)
          : prev.hitCount + Math.max(1, incoming.hitCount);
      const mergedPinned =
        prev.pinned || incoming.pinned || shouldAutoPin(mergedSeverity, mergedHits);

      workingList[matchIdx] = {
        ...prev,
        severity: mergedSeverity,
        fixSteps: incoming.fixSteps.length > 0 ? incoming.fixSteps : prev.fixSteps,
        snippet: incoming.snippet ?? prev.snippet ?? null,
        fingerprint: prev.fingerprint ?? incoming.fingerprint ?? null,
        fingerprintLabel: prev.fingerprintLabel ?? incoming.fingerprintLabel ?? null,
        createdAtMs: Math.min(prev.createdAtMs, incoming.createdAtMs),
        lastUsedAtMs: Math.max(prev.lastUsedAtMs, incoming.lastUsedAtMs),
        hitCount: mergedHits,
        pinned: mergedPinned,
      };
    }
  }

  const { kept, evicted } = enforceLibraryCap(workingList, MAX_LIBRARY_RULES, nowMs);

  return {
    rules: kept,
    importedCount: validIncoming.length,
    deduplicatedCount,
    fuzzyMergedCount,
    fingerprintMergedCount,
    evictedCount: evicted.length,
  };
}
