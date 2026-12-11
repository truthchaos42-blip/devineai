/**
 * Client-side R8 / ProGuard mapping.txt parser and stack-trace deobfuscator.
 * Translates obfuscated release classes, methods, and mapped line ranges back
 * to original Kotlin / Java symbols before prepareLogInput windowing.
 */

export interface R8MethodMapping {
  obfuscatedName: string;
  originalName: string;
  obfStart?: number;
  obfEnd?: number;
  origStart?: number;
  origEnd?: number;
}

export interface R8ClassMapping {
  originalClass: string;
  obfuscatedClass: string;
  simpleFileName: string;
  methodsByObfName: Map<string, R8MethodMapping[]>;
}

export interface ParsedR8Mapping {
  byObfuscatedClass: Map<string, R8ClassMapping>;
  classCount: number;
  methodCount: number;
  wasTruncated: boolean;
}

export interface RetraceResult {
  deobfuscatedText: string;
  framesRemapped: number;
  classesRemapped: number;
}

const MAX_MAPPING_LINES = 500_000;

// Matches: com.example.OriginalClass -> a.b.c:
const CLASS_HEADER_RE = /^\s*([\w.$]+)\s*->\s*([\w.$]+):\s*$/;

// Matches R8/ProGuard method lines:
//   14:28:void renderList(java.util.List):84:98 -> a
//   14:28:void renderList(java.util.List) -> a
//   void renderList(java.util.List) -> a
const METHOD_LINE_RE =
  /^\s*(?:(\d+):(\d+):)?[\w.$[\]<>?]+\s+([\w$<>]+)\([^)]*\)(?::(\d+)(?::(\d+))?)?\s*->\s*([\w$<>]+)\s*$/;

function deriveSourceFileName(originalClass: string): string {
  const topLevel = originalClass.split('$')[0];
  const segments = topLevel.split('.');
  const simple = segments[segments.length - 1] || 'SourceFile';
  if (simple.endsWith('Kt')) {
    return `${simple.slice(0, -2)}.kt`;
  }
  return `${simple}.kt`;
}

export function parseR8Mapping(mappingText: string): ParsedR8Mapping {
  const byObfuscatedClass = new Map<string, R8ClassMapping>();
  if (!mappingText || !mappingText.trim()) {
    return { byObfuscatedClass, classCount: 0, methodCount: 0, wasTruncated: false };
  }

  const lines = mappingText.replace(/\r\n/g, '\n').split('\n');
  const wasTruncated = lines.length > MAX_MAPPING_LINES;
  const limit = Math.min(lines.length, MAX_MAPPING_LINES);

  let currentClass: R8ClassMapping | null = null;
  let methodCount = 0;

  for (let i = 0; i < limit; i++) {
    const line = lines[i];
    if (!line || line.trimStart().startsWith('#')) continue;

    const classMatch = CLASS_HEADER_RE.exec(line);
    if (classMatch) {
      const originalClass = classMatch[1];
      const obfuscatedClass = classMatch[2];
      currentClass = {
        originalClass,
        obfuscatedClass,
        simpleFileName: deriveSourceFileName(originalClass),
        methodsByObfName: new Map(),
      };
      byObfuscatedClass.set(obfuscatedClass, currentClass);
      continue;
    }

    if (!currentClass) continue;

    const methodMatch = METHOD_LINE_RE.exec(line);
    if (methodMatch) {
      const obfStart = methodMatch[1] ? Number(methodMatch[1]) : undefined;
      const obfEnd = methodMatch[2] ? Number(methodMatch[2]) : undefined;
      const originalName = methodMatch[3];
      const origStart = methodMatch[4] ? Number(methodMatch[4]) : undefined;
      const origEnd = methodMatch[5] ? Number(methodMatch[5]) : undefined;
      const obfuscatedName = methodMatch[6];

      const entry: R8MethodMapping = {
        obfuscatedName,
        originalName,
        obfStart,
        obfEnd,
        origStart,
        origEnd,
      };

      const bucket = currentClass.methodsByObfName.get(obfuscatedName);
      if (bucket) {
        bucket.push(entry);
      } else {
        currentClass.methodsByObfName.set(obfuscatedName, [entry]);
      }
      methodCount++;
    }
  }

  return {
    byObfuscatedClass,
    classCount: byObfuscatedClass.size,
    methodCount,
    wasTruncated,
  };
}

function resolveMethodAndLine(
  classMap: R8ClassMapping,
  obfMethod: string,
  obfLine: number | null
): { methodName: string; resolvedLine: number | null } {
  const candidates = classMap.methodsByObfName.get(obfMethod);
  if (!candidates || candidates.length === 0) {
    return { methodName: obfMethod, resolvedLine: obfLine };
  }

  if (obfLine !== null) {
    for (const c of candidates) {
      if (
        c.obfStart !== undefined &&
        c.obfEnd !== undefined &&
        obfLine >= c.obfStart &&
        obfLine <= c.obfEnd
      ) {
        if (c.origStart !== undefined) {
          const offset =
            c.origEnd !== undefined && c.origEnd === c.origStart
              ? 0
              : obfLine - c.obfStart;
          return {
            methodName: c.originalName,
            resolvedLine: c.origStart + offset,
          };
        }
        return { methodName: c.originalName, resolvedLine: obfLine };
      }
    }
  }

  return {
    methodName: candidates[0].originalName,
    resolvedLine: candidates[0].origStart ?? obfLine,
  };
}

// Matches Java/Kotlin stack trace frames: at a.b.c.a(SourceFile:18) or at a.b.c.a(Unknown Source)
const STACK_FRAME_RE = /\bat\s+([\w.$]+)\.([\w$<>]+)\(([^():]+)(?::(\d+))?\)/g;

// Matches standalone quoted or exception class tokens: 'a.b.d' or a.b.d:
const INLINE_TOKEN_RE = /(['"`]|\b)([a-zA-Z_$][\w$]*(?:\.[a-zA-Z_$][\w$]*)+)(['"`]|:|\b)/g;

export function deobfuscateLogWithMapping(
  rawLog: string,
  parsedMapping: ParsedR8Mapping | null
): RetraceResult {
  if (!rawLog || !parsedMapping || parsedMapping.classCount === 0) {
    return {
      deobfuscatedText: rawLog,
      framesRemapped: 0,
      classesRemapped: 0,
    };
  }

  let framesRemapped = 0;
  let classesRemapped = 0;

  const afterFrames = rawLog.replace(
    STACK_FRAME_RE,
    (full, obfClass: string, obfMethod: string, origFile: string, lineStr?: string) => {
      const classMap = parsedMapping.byObfuscatedClass.get(obfClass);
      if (!classMap) return full;

      framesRemapped++;
      const obfLine = lineStr ? Number(lineStr) : null;
      const { methodName, resolvedLine } = resolveMethodAndLine(
        classMap,
        obfMethod,
        obfLine
      );
      const fileLabel =
        origFile === 'SourceFile' || origFile === 'Unknown Source' || origFile.length <= 6
          ? classMap.simpleFileName
          : origFile;

      const location = resolvedLine !== null ? `${fileLabel}:${resolvedLine}` : fileLabel;
      return `at ${classMap.originalClass}.${methodName}(${location})`;
    }
  );

  const afterClasses = afterFrames.replace(
    INLINE_TOKEN_RE,
    (full, prefix: string, token: string, suffix: string) => {
      const classMap = parsedMapping.byObfuscatedClass.get(token);
      if (!classMap) return full;
      classesRemapped++;
      return `${prefix}${classMap.originalClass}${suffix}`;
    }
  );

  return {
    deobfuscatedText: afterClasses,
    framesRemapped,
    classesRemapped,
  };
}

export const SAMPLE_R8_MAPPING_TEXT = `# compiler: R8
# compiler_version: 8.7.18
# min_api: 35
dev.pixel11.triagecompanion.data.TriageRuleDto -> a.b.d:
    java.lang.String id -> a
    java.lang.String title -> b
dev.pixel11.triagecompanion.data.LibrarySyncRepository -> a.b.e:
    10:26:java.util.List importJson(java.lang.String):52:68 -> a
dev.pixel11.triagecompanion.ui.RuleListScreenKt -> c.d.f:
    12:30:void RuleListContent(java.util.List,androidx.compose.runtime.Composer,int):74:92 -> b
`;
