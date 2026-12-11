import crypto from 'crypto';

export const TRACESHIELD_LICENSE_PUBLIC_KEY_PEM = `-----BEGIN PUBLIC KEY-----
MCowBQYDK2VwAyEABdDK3Jld0u72lyB9yBngv73Yo8pNNNsSbz0poZCL4vQ=
-----END PUBLIC KEY-----`;

export interface TraceShieldLicensePayload {
  p: 'traceshield-pro';
  t: 'lifetime';
  e: string;
  i: string;
}

export interface VerifiedLicenseState {
  licensed: boolean;
  tier: 'free' | 'pro_lifetime';
  holder?: string;
  issuedAt?: string;
  error?: string;
}

/**
 * Verifies an offline `TS1-<base64url(json)>.<base64url(ed25519_sig)>` license key
 * using the embedded Ed25519 public key (zero network calls).
 */
export function verifyOfflineLicenseKey(rawKey: string): VerifiedLicenseState {
  const trimmed = rawKey.replace(/\s+/g, '');
  if (!trimmed.startsWith('TS1-')) {
    return { licensed: false, tier: 'free', error: 'Key must start with TS1-.' };
  }
  const body = trimmed.slice(4);
  const parts = body.split('.');
  if (parts.length !== 2 || !parts[0] || !parts[1]) {
    return { licensed: false, tier: 'free', error: 'Malformed license key format.' };
  }

  const [payloadB64, sigB64] = parts;
  const b64UrlRe = /^[A-Za-z0-9_-]+$/;
  if (!b64UrlRe.test(payloadB64) || !b64UrlRe.test(sigB64)) {
    return { licensed: false, tier: 'free', error: 'Malformed license key encoding.' };
  }

  try {
    const sigBuf = Buffer.from(sigB64, 'base64url');
    if (sigBuf.length !== 64) {
      return { licensed: false, tier: 'free', error: 'Invalid license signature length.' };
    }
    const ok = crypto.verify(
      null,
      Buffer.from(payloadB64, 'utf8'),
      TRACESHIELD_LICENSE_PUBLIC_KEY_PEM,
      sigBuf,
    );
    if (!ok) {
      return { licensed: false, tier: 'free', error: 'Invalid license signature.' };
    }

    const parsed = JSON.parse(
      Buffer.from(payloadB64, 'base64url').toString('utf8'),
    ) as Partial<TraceShieldLicensePayload>;

    if (
      parsed.p !== 'traceshield-pro' ||
      parsed.t !== 'lifetime' ||
      typeof parsed.e !== 'string' ||
      parsed.e.trim().length === 0
    ) {
      return { licensed: false, tier: 'free', error: 'Unsupported license product or holder.' };
    }

    return {
      licensed: true,
      tier: 'pro_lifetime',
      holder: parsed.e.trim(),
      issuedAt: typeof parsed.i === 'string' ? parsed.i : undefined,
    };
  } catch {
    return { licensed: false, tier: 'free', error: 'Could not decode license payload.' };
  }
}
