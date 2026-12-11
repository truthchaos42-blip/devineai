/**
 * Deterministic crash & compiler diagnostic fingerprinting.
 * Hashes (PrimaryDiagnosticType + TopAppOwnedFrameOrFile) without brittle line numbers
 * so recurring crashes match in O(1) even when surrounding code shifts lines.
 */

export interface CrashFingerprint {
  hash: string;
  signature: string;
  exceptionType: string;
  primaryLocation: string;
}

const EXCEPTION_CLASS_RE =
  /\b((?:[a-zA-Z_$][\w$]*\.)*[A-Z][\w$]*(?:Exception|Error))\b/;

const KOTLIN_COMPILER_ERROR_RE =
  /(?:^|[\s/\\])([^/\\:\s*?"<>|]+\.kts?):\d+(?::\d+)?:\s*error:/im;

const KOTLIN_COMPILER_PREFIX_RE =
  /^e:\s+(?:file:\/\/\/?)?(?:[^\r\n]*?[/\\])?([^/\\:\s*?"<>|]+\.kts?):\d+(?::\d+)?/im;

const R8_MISSING_CLASS_RE = /\bMissing class\s+([\w.$]+)/;
const ANDROID_LINT_ERROR_RE = /:\d+:\s*Error:[^\r\n]*\[([A-Z][A-Za-z0-9_]+)\]/;
const ANR_PACKAGE_RE = /\bANR in\s+([\w.]+)/i;
const APP_CHECK_WARN_RE =
  /\b(?:FirebaseAppCheck|Debug token was rejected|Error getting App Check token|App attestation failed)\b/i;
const FIRESTORE_DENIED_WARN_RE = /\bPERMISSION_DENIED\b/;
const PROVIDER_INSTALLER_WARN_RE = /\bProviderInstaller:\s*Failed to load\b/i;

const STACK_FRAME_LINE_RE =
  /\bat\s+([\w.$]+)\.([\w$<>]+)\(([^():]+)(?::\d+)?\)/g;

const FRAMEWORK_PACKAGE_RE =
  /^(?:android\.|androidx\.|java\.|javax\.|kotlin\.|kotlinx\.|dalvik\.|com\.android\.internal\.|sun\.|org\.jetbrains\.kotlin\.gradle\.)/;

function fnv1aHex(input: string): string {
  let hash = 0x811c9dc5;
  for (let i = 0; i < input.length; i++) {
    hash ^= input.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return (hash >>> 0).toString(16).padStart(8, '0');
}

function shortenClassName(fqcn: string): string {
  const parts = fqcn.split('.');
  return parts[parts.length - 1] || fqcn;
}

export function extractCrashFingerprint(logText: string): CrashFingerprint | null {
  if (!logText || !logText.trim()) return null;

  // 1. Check Kotlin compiler file diagnostic first (supports Unix, Windows \, and file:/// URIs)
  const ktMatch =
    KOTLIN_COMPILER_ERROR_RE.exec(logText) ?? KOTLIN_COMPILER_PREFIX_RE.exec(logText);
  if (ktMatch) {
    const shortFile = ktMatch[1];
    const canonical = `kotlin_compile_error@${shortFile.toLowerCase()}`;
    return {
      hash: `fp-${fnv1aHex(canonical)}`,
      signature: `KotlinCompileError @ ${shortFile}`,
      exceptionType: 'KotlinCompileError',
      primaryLocation: shortFile,
    };
  }

  // 2. Collect stack frames and prefer first non-framework (app-owned) frame
  const frames: Array<{ className: string; methodName: string }> = [];
  let frameMatch: RegExpExecArray | null;
  STACK_FRAME_LINE_RE.lastIndex = 0;
  while ((frameMatch = STACK_FRAME_LINE_RE.exec(logText)) !== null) {
    frames.push({
      className: frameMatch[1],
      methodName: frameMatch[2],
    });
  }

  // Prefer deepest Caused by exception if present, else primary exception
  let exceptionFqcn: string | null = null;
  const lines = logText.split('\n');
  for (let i = lines.length - 1; i >= 0; i--) {
    if (lines[i].includes('Caused by:')) {
      const m = EXCEPTION_CLASS_RE.exec(lines[i]);
      if (m) {
        exceptionFqcn = m[1];
        break;
      }
    }
  }
  if (!exceptionFqcn) {
    const m = EXCEPTION_CLASS_RE.exec(logText);
    if (m) exceptionFqcn = m[1];
  }

  if (!exceptionFqcn) {
    const r8Missing = R8_MISSING_CLASS_RE.exec(logText);
    if (r8Missing) {
      const missingTarget = r8Missing[1];
      const canonical = `r8_missing_class@${missingTarget.toLowerCase()}`;
      return {
        hash: `fp-${fnv1aHex(canonical)}`,
        signature: `R8MissingClass @ ${shortenClassName(missingTarget)}`,
        exceptionType: 'R8MissingClass',
        primaryLocation: missingTarget,
      };
    }
  }

  if (!exceptionFqcn && frames.length === 0) {
    const lintMatch = ANDROID_LINT_ERROR_RE.exec(logText);
    if (lintMatch) {
      const ruleId = lintMatch[1];
      const canonical = `androidlinterror@${ruleId.toLowerCase()}`;
      return {
        hash: `fp-${fnv1aHex(canonical)}`,
        signature: `AndroidLintError @ ${ruleId}`,
        exceptionType: 'AndroidLintError',
        primaryLocation: ruleId,
      };
    }

    const anrMatch = ANR_PACKAGE_RE.exec(logText);
    if (anrMatch) {
      const pkg = anrMatch[1];
      const canonical = `anr@${pkg.toLowerCase()}`;
      return {
        hash: `fp-${fnv1aHex(canonical)}`,
        signature: `ANR @ ${shortenClassName(pkg)}`,
        exceptionType: 'ANR',
        primaryLocation: pkg,
      };
    }

    if (APP_CHECK_WARN_RE.test(logText)) {
      const canonical = 'firebaseappcheck@debugtoken';
      return {
        hash: `fp-${fnv1aHex(canonical)}`,
        signature: 'FirebaseAppCheck @ DebugToken',
        exceptionType: 'FirebaseAppCheck',
        primaryLocation: 'DebugToken',
      };
    }

    if (FIRESTORE_DENIED_WARN_RE.test(logText)) {
      const canonical = 'firestorepermissiondenied@firestore';
      return {
        hash: `fp-${fnv1aHex(canonical)}`,
        signature: 'FirestorePermissionDenied @ Firestore',
        exceptionType: 'FirestorePermissionDenied',
        primaryLocation: 'Firestore',
      };
    }

    if (PROVIDER_INSTALLER_WARN_RE.test(logText)) {
      const canonical = 'providerinstaller@dynamite';
      return {
        hash: `fp-${fnv1aHex(canonical)}`,
        signature: 'ProviderInstaller @ DynamiteModule',
        exceptionType: 'ProviderInstaller',
        primaryLocation: 'DynamiteModule',
      };
    }

    return null;
  }

  const appFrame =
    frames.find((f) => !FRAMEWORK_PACKAGE_RE.test(f.className)) ?? frames[0] ?? null;

  const shortExc = exceptionFqcn ? shortenClassName(exceptionFqcn) : 'RuntimeFailure';
  const locationKey = appFrame
    ? `${appFrame.className}.${appFrame.methodName}`
    : 'global';
  const shortLocation = appFrame
    ? `${shortenClassName(appFrame.className)}.${appFrame.methodName}`
    : 'TopLevel';

  // Require either an app/stack frame or a specific exception + frame to avoid over-broad hashes
  if (!appFrame && !exceptionFqcn) return null;

  const canonical = `${shortExc.toLowerCase()}@${locationKey.toLowerCase()}`;
  return {
    hash: `fp-${fnv1aHex(canonical)}`,
    signature: `${shortExc} @ ${shortLocation}`,
    exceptionType: shortExc,
    primaryLocation: shortLocation,
  };
}
