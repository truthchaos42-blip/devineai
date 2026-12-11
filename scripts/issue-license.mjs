import crypto from 'crypto';
import fs from 'fs';
import path from 'path';

const DEFAULT_PRIVATE_KEY = path.join(
  process.env.USERPROFILE || process.env.HOME || '.',
  '.devineai',
  'traceshield-license-private.pem',
);

const holder = (process.argv[2] || '').trim();
if (!holder) {
  console.error('Usage: node scripts/issue-license.mjs "buyer@example.com"');
  process.exit(1);
}

const privPath = process.env.TRACESHIELD_LICENSE_PRIVATE_KEY || DEFAULT_PRIVATE_KEY;
if (!fs.existsSync(privPath)) {
  console.error(`Private key not found at ${privPath}`);
  process.exit(1);
}

const privateKey = fs.readFileSync(privPath, 'utf8');
const payload = {
  p: 'traceshield-pro',
  t: 'lifetime',
  e: holder,
  i: new Date().toISOString().slice(0, 10),
};
const payloadB64 = Buffer.from(JSON.stringify(payload), 'utf8').toString('base64url');
const sigB64 = crypto.sign(null, Buffer.from(payloadB64, 'utf8'), privateKey).toString('base64url');

console.log(`TS1-${payloadB64}.${sigB64}`);
