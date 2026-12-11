import {
  LIBRARY_ACTIONS,
  TRIAGE_CATEGORIES,
  TRIAGE_SEVERITIES,
  type LibraryAction,
  type TriageCategory,
  type TriageResponse,
  type TriageSeverity,
} from '../types/triage.ts';

export interface RescueTriageResult {
  data: TriageResponse;
  rescuedFromFences: boolean;
  extractedBraces: boolean;
  hadParseError: boolean;
  normalizedFields: string[];
  rawExtracted: string;
}

function stripMarkdownFences(raw: string): { cleaned: string; stripped: boolean } {
  const trimmed = raw.trim();
  const fenceRegex = /^```(?:json|JSON|js|ts)?\s*\n?([\s\S]*?)\n?```$/;
  const exactMatch = trimmed.match(fenceRegex);
  if (exactMatch) {
    return { cleaned: exactMatch[1].trim(), stripped: true };
  }

  if (trimmed.includes('```')) {
    // 1. Prefer the last explicitly tagged ```json block (models often put ```kotlin before ```json)
    const jsonBlocks = Array.from(trimmed.matchAll(/```(?:json|JSON)\s*\n?([\s\S]*?)\n?```/g));
    if (jsonBlocks.length > 0) {
      return { cleaned: jsonBlocks[jsonBlocks.length - 1][1].trim(), stripped: true };
    }

    // 2. Otherwise inspect all fenced blocks and pick the last one that looks like a JSON object
    const anyBlocks = Array.from(trimmed.matchAll(/```[a-zA-Z0-9_-]*\s*\n?([\s\S]*?)\n?```/g));
    for (let i = anyBlocks.length - 1; i >= 0; i--) {
      const candidate = anyBlocks[i][1].trim();
      if (candidate.startsWith('{') && candidate.includes('}')) {
        return { cleaned: candidate, stripped: true };
      }
    }
    if (anyBlocks.length > 0) {
      return { cleaned: anyBlocks[0][1].trim(), stripped: true };
    }

    return { cleaned: trimmed.replace(/```(?:json|JSON)?/g, '').trim(), stripped: true };
  }

  return { cleaned: trimmed, stripped: false };
}

function extractOutermostJsonObject(text: string): { jsonCandidate: string; extracted: boolean } {
  const firstBrace = text.indexOf('{');
  if (firstBrace === -1) {
    return { jsonCandidate: text, extracted: false };
  }

  let depth = 0;
  let inString = false;
  let escapeNext = false;
  let endIndex = -1;

  for (let i = firstBrace; i < text.length; i++) {
    const ch = text[i];

    if (escapeNext) {
      escapeNext = false;
      continue;
    }

    if (ch === '\\' && inString) {
      escapeNext = true;
      continue;
    }

    if (ch === '"') {
      inString = !inString;
      continue;
    }

    if (!inString) {
      if (ch === '{') {
        depth++;
      } else if (ch === '}') {
        depth--;
        if (depth === 0) {
          endIndex = i;
          break;
        }
      }
    }
  }

  if (endIndex !== -1) {
    const slice = text.slice(firstBrace, endIndex + 1);
    const extracted = firstBrace > 0 || endIndex < text.length - 1;
    return { jsonCandidate: slice, extracted };
  }

  const lastBrace = text.lastIndexOf('}');
  if (lastBrace > firstBrace) {
    return {
      jsonCandidate: text.slice(firstBrace, lastBrace + 1),
      extracted: true,
    };
  }

  return { jsonCandidate: text.slice(firstBrace), extracted: true };
}

function tryParseJsonObject(candidate: string): Record<string, unknown> | null {
  try {
    const parsed = JSON.parse(candidate);
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
  } catch {
    // Repair common local LLM JSON quirks such as trailing commas before } or ]
    const repaired = candidate
      .replace(/,\s*([}\]])/g, '$1')
      .replace(/[\u0000-\u0019]+/g, ' ');
    try {
      const parsedRepaired = JSON.parse(repaired);
      if (
        parsedRepaired &&
        typeof parsedRepaired === 'object' &&
        !Array.isArray(parsedRepaired)
      ) {
        return parsedRepaired as Record<string, unknown>;
      }
    } catch {
      return null;
    }
  }
  return null;
}

function normalizeEnum<T extends string>(
  value: unknown,
  allowed: readonly T[],
  fallback: T,
  fieldName: string,
  normalizedFields: string[]
): T {
  if (typeof value === 'string') {
    const cleaned = value.trim().toLowerCase().replace(/[\s-]+/g, '_');
    const match = allowed.find((item) => item === cleaned);
    if (match) {
      if (match !== value) normalizedFields.push(fieldName);
      return match;
    }
  }
  normalizedFields.push(fieldName);
  return fallback;
}

export function extractAndSanitizeTriageJson(rawOutput: string): RescueTriageResult {
  const normalizedFields: string[] = [];
  const { cleaned, stripped } = stripMarkdownFences(rawOutput ?? '');
  const { jsonCandidate, extracted } = extractOutermostJsonObject(cleaned);
  const parsed = tryParseJsonObject(jsonCandidate);

  if (!parsed) {
    return {
      data: {
        summary:
          'Model returned malformed JSON output. Inspect raw response or re-run with local Gemma 4 E2B / Gemini fallback.',
        severity: 'low',
        category: 'runtime_crash',
        fixSteps: [],
        libraryAction: 'none',
        libraryRuleTitle: null,
        libraryRuleSnippet: null,
        staleRuleIdsToPrune: [],
      },
      rescuedFromFences: stripped,
      extractedBraces: extracted,
      hadParseError: true,
      normalizedFields: [
        'summary',
        'severity',
        'category',
        'fixSteps',
        'libraryAction',
        'libraryRuleTitle',
        'libraryRuleSnippet',
        'staleRuleIdsToPrune',
      ],
      rawExtracted: jsonCandidate,
    };
  }

  let summary = '';
  if (typeof parsed.summary === 'string' && parsed.summary.trim().length > 0) {
    summary = parsed.summary.trim();
  } else {
    summary = 'Triage completed with missing summary field.';
    normalizedFields.push('summary');
  }

  const severity = normalizeEnum<TriageSeverity>(
    parsed.severity,
    TRIAGE_SEVERITIES,
    'medium',
    'severity',
    normalizedFields
  );

  const category = normalizeEnum<TriageCategory>(
    parsed.category,
    TRIAGE_CATEGORIES,
    'runtime_crash',
    'category',
    normalizedFields
  );

  let fixSteps: string[] = [];
  if (Array.isArray(parsed.fixSteps)) {
    fixSteps = parsed.fixSteps
      .filter((item): item is string => typeof item === 'string')
      .map((item) => item.trim())
      .filter((item) => item.length > 0)
      .slice(0, 8);
    if (fixSteps.length !== parsed.fixSteps.length) {
      normalizedFields.push('fixSteps');
    }
  } else if (typeof parsed.fixSteps === 'string' && parsed.fixSteps.trim().length > 0) {
    fixSteps = parsed.fixSteps
      .split(/\n+/)
      .map((line) => line.replace(/^[-*\d.)\s]+/, '').trim())
      .filter(Boolean);
    normalizedFields.push('fixSteps');
  } else {
    normalizedFields.push('fixSteps');
  }

  const libraryAction = normalizeEnum<LibraryAction>(
    parsed.libraryAction,
    LIBRARY_ACTIONS,
    'none',
    'libraryAction',
    normalizedFields
  );

  let libraryRuleTitle: string | null = null;
  if (parsed.libraryRuleTitle === null) {
    libraryRuleTitle = null;
  } else if (
    typeof parsed.libraryRuleTitle === 'string' &&
    parsed.libraryRuleTitle.trim().length > 0 &&
    parsed.libraryRuleTitle.trim().toLowerCase() !== 'null'
  ) {
    libraryRuleTitle = parsed.libraryRuleTitle.trim();
  } else {
    if (parsed.libraryRuleTitle !== undefined) {
      normalizedFields.push('libraryRuleTitle');
    } else {
      normalizedFields.push('libraryRuleTitle');
    }
    libraryRuleTitle = null;
  }

  let libraryRuleSnippet: string | null = null;
  if (parsed.libraryRuleSnippet === null) {
    libraryRuleSnippet = null;
  } else if (
    typeof parsed.libraryRuleSnippet === 'string' &&
    parsed.libraryRuleSnippet.trim().length > 0 &&
    parsed.libraryRuleSnippet.trim().toLowerCase() !== 'null'
  ) {
    libraryRuleSnippet = parsed.libraryRuleSnippet.trim();
  } else {
    normalizedFields.push('libraryRuleSnippet');
    libraryRuleSnippet = null;
  }

  let staleRuleIdsToPrune: string[] = [];
  if (Array.isArray(parsed.staleRuleIdsToPrune)) {
    staleRuleIdsToPrune = parsed.staleRuleIdsToPrune
      .filter((id): id is string => typeof id === 'string')
      .map((id) => id.trim())
      .filter((id) => id.length > 0);
  } else {
    normalizedFields.push('staleRuleIdsToPrune');
  }

  return {
    data: {
      summary,
      severity,
      category,
      fixSteps,
      libraryAction,
      libraryRuleTitle,
      libraryRuleSnippet,
      staleRuleIdsToPrune,
    },
    rescuedFromFences: stripped,
    extractedBraces: extracted,
    hadParseError: false,
    normalizedFields: Array.from(new Set(normalizedFields)),
    rawExtracted: jsonCandidate,
  };
}
