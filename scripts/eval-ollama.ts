import { GOLDEN_EVAL_CASES } from '../src/lib/goldenEval.ts';
import { buildTriageUserPrompt, prepareLogInput } from '../src/lib/guardrails.ts';
import { buildLocalOpenAiPayload } from '../src/lib/inferenceClient.ts';
import { extractAndSanitizeTriageJson } from '../src/lib/jsonRescue.ts';
import { createInitialSeedRules } from '../src/lib/presets.ts';
import { DEFAULT_LOCAL_MODEL, DEFAULT_OLLAMA_URL } from '../src/types/triage.ts';

async function main() {
  const model = process.env.EVAL_MODEL || DEFAULT_LOCAL_MODEL;
  const endpoint = process.env.EVAL_OLLAMA_URL || DEFAULT_OLLAMA_URL;
  const seedRules = createInitialSeedRules();

  console.log(`Running Devinehelp Golden Eval (${GOLDEN_EVAL_CASES.length} cases) against ${model}...`);
  let passed = 0;

  for (const tc of GOLDEN_EVAL_CASES) {
    const started = Date.now();
    const prepared = prepareLogInput(tc.rawLog);
    const userPrompt = buildTriageUserPrompt(
      prepared.sanitizedText,
      seedRules,
      false,
      Date.now(),
      prepared.crashFingerprint
    );

    const payload = buildLocalOpenAiPayload(model, userPrompt, true);
    const res = await fetch(endpoint, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(60_000),
    });

    if (!res.ok) {
      throw new Error(`HTTP ${res.status} on ${tc.id}`);
    }

    const json = (await res.json()) as {
      choices?: Array<{ message?: { content?: string } }>;
    };
    const rawContent = json.choices?.[0]?.message?.content ?? '';
    const rescued = extractAndSanitizeTriageJson(rawContent);
    const elapsedMs = Date.now() - started;

    const combinedText = `${rescued.data.summary} ${rescued.data.fixSteps.join(' ')}`.toLowerCase();
    const jsonOk = !rescued.hadParseError;
    const catOk = tc.expectedCategories.includes(rescued.data.category);
    const stepsOk = rescued.data.fixSteps.length >= 2;
    const keywordOk = tc.mustMentionAny.some((kw) => combinedText.includes(kw));
    const ok = jsonOk && catOk && stepsOk && keywordOk;
    if (ok) passed++;

    console.log(
      `${ok ? 'PASS' : 'WARN'} | ${tc.id.padEnd(34)} | ${String(elapsedMs).padStart(5)} ms | cat=${rescued.data.category.padEnd(13)} | sev=${rescued.data.severity.padEnd(8)} | steps=${rescued.data.fixSteps.length} | json=${jsonOk} | kw=${keywordOk}`
    );
  }

  console.log(`\nScore: ${passed}/${GOLDEN_EVAL_CASES.length} passed.`);
}

main().catch((err) => {
  console.error('Eval failed:', err);
  process.exit(1);
});
