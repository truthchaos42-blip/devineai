import { useRef } from 'react';
import { Upload } from 'lucide-react';
import { SAMPLE_R8_MAPPING_TEXT, type ParsedR8Mapping } from '../../lib/r8Retrace';
import type { InferenceConfig } from '../../types/triage';

interface R8MappingDrawerProps {
  r8MappingText: string;
  parsedR8Mapping: ParsedR8Mapping;
  onChangeR8MappingText: (value: string) => void;
}

export function R8MappingDrawer({
  r8MappingText,
  parsedR8Mapping,
  onChangeR8MappingText,
}: R8MappingDrawerProps) {
  const mappingFileInputRef = useRef<HTMLInputElement | null>(null);

  const handleMappingFileUpload = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    try {
      const content = await file.text();
      onChangeR8MappingText(content.slice(0, 4_000_000));
    } finally {
      e.target.value = '';
    }
  };

  return (
    <div className="mt-4 pt-4 border-t border-slate-200 dark:border-slate-800 space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h2 className="text-xs font-semibold text-slate-800 dark:text-slate-200">
            Client-Side R8 / ProGuard <code className="font-mono">mapping.txt</code> Deobfuscator
          </h2>
          <p className="text-[11px] text-slate-500 dark:text-slate-400 tabular-nums">
            {parsedR8Mapping.classCount > 0
              ? `Active: ${parsedR8Mapping.classCount} mapped classes · ${parsedR8Mapping.methodCount} method ranges${parsedR8Mapping.wasTruncated ? ' (truncated at 500k lines)' : ''} (runs locally)`
              : 'Drop app/build/outputs/mapping/release/mapping.txt to deobfuscate frames before LLM triage.'}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          <input
            ref={mappingFileInputRef}
            type="file"
            accept=".txt,text/plain"
            onChange={handleMappingFileUpload}
            className="hidden"
          />
          <button
            type="button"
            onClick={() => mappingFileInputRef.current?.click()}
            className="inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium text-slate-800 dark:text-slate-200 bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 rounded-lg whitespace-nowrap shrink-0"
          >
            <Upload className="w-3.5 h-3.5" aria-hidden="true" />
            <span>Upload mapping.txt</span>
          </button>

          <button
            type="button"
            onClick={() => onChangeR8MappingText(SAMPLE_R8_MAPPING_TEXT)}
            className="px-2.5 py-1.5 text-xs font-medium text-sky-700 dark:text-sky-300 bg-sky-50 dark:bg-sky-950/60 hover:bg-sky-100 dark:hover:bg-sky-900/60 rounded-lg whitespace-nowrap shrink-0"
          >
            Load Sample Mapping
          </button>

          {r8MappingText.trim().length > 0 && (
            <button
              type="button"
              onClick={() => onChangeR8MappingText('')}
              className="px-2.5 py-1.5 text-xs font-medium text-slate-500 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-200 whitespace-nowrap shrink-0"
            >
              Clear
            </button>
          )}
        </div>
      </div>

      <textarea
        aria-label="R8 mapping.txt rules"
        rows={5}
        value={r8MappingText}
        onChange={(e) => onChangeR8MappingText(e.target.value)}
        placeholder="dev.pixel11.triagecompanion.data.LibrarySyncRepository -> a.b.e:&#10;    10:26:java.util.List importJson(java.lang.String):52:68 -> a"
        className="w-full p-2.5 text-xs font-mono bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500"
      />
    </div>
  );
}

interface EndpointSettingsDrawerProps {
  config: InferenceConfig;
  onUpdateConfig: (patch: Partial<InferenceConfig>) => void;
}

export function EndpointSettingsDrawer({
  config,
  onUpdateConfig,
}: EndpointSettingsDrawerProps) {
  return (
    <div className="mt-4 pt-4 border-t border-slate-200 dark:border-slate-800 space-y-3">
      <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
        <div>
          <label
            htmlFor="local-model-input"
            className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
          >
            Local Model Tag
          </label>
          <input
            id="local-model-input"
            type="text"
            value={config.localModel}
            onChange={(e) => onUpdateConfig({ localModel: e.target.value })}
            className="w-full px-3 py-2 text-xs font-mono bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500"
          />
        </div>

        <div>
          <label
            htmlFor="ollama-url-input"
            className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
          >
            Ollama OpenAI Endpoint
          </label>
          <input
            id="ollama-url-input"
            type="url"
            value={config.ollamaUrl}
            onChange={(e) => onUpdateConfig({ ollamaUrl: e.target.value })}
            className="w-full px-3 py-2 text-xs font-mono bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500"
          />
        </div>

        <div>
          <label
            htmlFor="lmstudio-url-input"
            className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1"
          >
            LM Studio OpenAI Endpoint
          </label>
          <input
            id="lmstudio-url-input"
            type="url"
            value={config.lmStudioUrl}
            onChange={(e) => onUpdateConfig({ lmStudioUrl: e.target.value })}
            className="w-full px-3 py-2 text-xs font-mono bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 rounded-lg text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500"
          />
        </div>
      </div>

      <label className="inline-flex items-center gap-2 text-xs text-slate-700 dark:text-slate-300 cursor-pointer select-none">
        <input
          type="checkbox"
          checked={config.useStrictJsonSchema}
          onChange={(e) => onUpdateConfig({ useStrictJsonSchema: e.target.checked })}
          className="w-4 h-4 rounded border-slate-300 dark:border-slate-700 text-sky-600 focus:ring-sky-500"
        />
        <span>
          Enforce strict GBNF <code className="font-mono">json_schema</code> grammar on Ollama / LM Studio (auto-falls back to <code className="font-mono">json_object</code> on older servers)
        </span>
      </label>
    </div>
  );
}
