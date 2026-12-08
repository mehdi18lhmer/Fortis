import { loadEnvFile } from 'node:process';
import { existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import assert from 'node:assert/strict';
import path from 'node:path';
const root = fileURLToPath(new URL('../', import.meta.url));
for (const file of ['.env', '.env.local']) if (existsSync(path.join(root, file))) loadEnvFile(path.join(root, file));
const base = process.argv[2] || 'http://127.0.0.1:8086';
if (!['127.0.0.1', 'localhost'].includes(new URL(base).hostname)) throw new Error('This development verification only targets localhost.');
const user = '00000000-0000-4000-8000-00000000d0e5';
if (!process.env.FORTIS_DEV_PASSWORD) throw new Error('Set FORTIS_DEV_PASSWORD locally.');
const authorization = 'Basic ' + Buffer.from(`${user}:${process.env.FORTIS_DEV_PASSWORD}`).toString('base64');
const sql = query => {
  const u = new URL(process.env.DATABASE_URL_UNPOOLED);
  const result = spawnSync('psql', ['-X', '-t', '-A', '-v', 'ON_ERROR_STOP=1', '-c', query], {
    env: { ...process.env, PGHOST: u.hostname, PGPORT: u.port || '5432', PGDATABASE: decodeURIComponent(u.pathname.slice(1)),
      PGUSER: decodeURIComponent(u.username), PGPASSWORD: decodeURIComponent(u.password), PGSSLMODE: 'verify-full', PGSSLROOTCERT: 'system' }, encoding: 'utf8',
  });
  if (result.status) throw new Error('Neon SQL verification failed; no credentials logged.');
  return result.stdout.trim();
};
const request = async (route, options = {}) => {
  const r = await fetch(base + route, { ...options, headers: { authorization, 'Content-Type': 'application/json', ...options.headers } });
  const body = await r.text(); return { status: r.status, body: body ? JSON.parse(body) : null };
};
const uuid = value => { assert.match(value, /^[a-f0-9-]{36}$/i); return value; };
let receiptId, consentId;
try {
  let ready = false;
  for (let i = 0; i < 90; i++) {
    try { const r = await fetch(base + '/actuator/health'); if (r.ok && (await r.json()).status === 'UP') { ready = true; break; } } catch {}
    await new Promise(resolve => setTimeout(resolve, 1000));
  }
  assert.ok(ready, 'Backend did not become healthy.'); console.log('Health: HTTP 200 UP');
  assert.equal((await fetch(base + '/v1/subscriptions')).status, 401); console.log('Unauthenticated subscriptions: HTTP 401');
  assert.equal((await request('/v1/subscriptions')).status, 200); console.log('Authenticated subscriptions: HTTP 200');
  const consents = await request('/v1/consents'); assert.equal(consents.status, 200);
  const existing = consents.body.consents.find(c => c.sourceType === 'DOCUMENT_UPLOAD' && c.purpose === 'DISCOVERY' && !c.revokedAt);
  if (!existing) {
    const grant = await request('/v1/consents', { method: 'POST', body: JSON.stringify({ sourceType: 'DOCUMENT_UPLOAD', purpose: 'DISCOVERY', scope: {}, policyVersion: consents.body.policyVersion }) });
    assert.equal(grant.status, 201); consentId = uuid(grant.body.id);
  }
  const payload = { idempotencyKey: 'neon-verification-' + randomUUID(), text: 'Synthetic Neon connectivity verification. No personal data or actual subscription.' };
  const created = await request('/v1/evidence/receipts', { method: 'POST', body: JSON.stringify(payload) });
  assert.equal(created.status, 201); receiptId = uuid(created.body.receiptId); console.log('Receipt write through backend: HTTP 201');
  const retry = await request('/v1/evidence/receipts', { method: 'POST', body: JSON.stringify(payload) });
  assert.equal(retry.status, 200); assert.equal(retry.body.receiptId, receiptId); console.log('Receipt idempotent retry: HTTP 200, same ID');
  assert.equal((await request('/v1/evidence/receipts/' + receiptId)).status, 200); console.log('Receipt read through backend: HTTP 200');
  assert.equal(sql(`SELECT count(*) FROM evidence WHERE id='${receiptId}' AND user_id='${user}';`), '1');
  const migrations = sql('SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL;');
  console.log(`Direct Neon verification: 1 stored receipt; ${migrations} successful Flyway migrations`);
} finally {
  if (consentId) await request('/v1/consents/' + consentId, { method: 'DELETE' });
  // Only remove the exact synthetic receipt/workflow and consent created by this invocation.
  if (receiptId) {
    sql(`BEGIN; DELETE FROM workflow_runs WHERE user_id='${user}' AND subject_id='${receiptId}'; DELETE FROM outbox_events WHERE payload->>'userId'='${user}' AND payload->>'evidenceId'='${receiptId}'; DELETE FROM evidence WHERE user_id='${user}' AND id='${receiptId}'; COMMIT;`);
    assert.equal(sql(`SELECT count(*) FROM evidence WHERE user_id='${user}' AND id='${receiptId}';`), '0');
    console.log('Synthetic receipt/workflow cleanup: verified 0 remaining receipts');
  }
  if (consentId) sql(`DELETE FROM consents WHERE user_id='${user}' AND id='${consentId}' AND revoked_at IS NOT NULL;`);
}
console.log('Neon end-to-end verification PASSED.');
