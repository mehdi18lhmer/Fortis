import { test } from 'node:test';
import assert from 'node:assert/strict';
import { neonEnvironment } from './backend.mjs';
const env = {
  DATABASE_URL: 'postgresql://fixture:local%2Bpass@ep-test-pooler.aws.neon.tech/neondb?sslmode=require',
  DATABASE_URL_UNPOOLED: 'postgresql://fixture:local%2Bpass@ep-test.aws.neon.tech/neondb?sslmode=require',
};
test('uses pooled JDBC and direct Flyway with verified TLS and separate credentials', () => {
  const actual = neonEnvironment(env);
  assert.match(actual.FORTIS_NEON_JDBC_URL, /ep-test-pooler/);
  assert.match(actual.FORTIS_NEON_MIGRATION_URL, /ep-test\.aws/);
  assert.match(actual.FORTIS_NEON_JDBC_URL, /sslmode=verify-full/);
  assert.match(actual.FORTIS_NEON_JDBC_URL, /DefaultJavaSSLFactory/);
  assert.equal(actual.FORTIS_NEON_DB_PASSWORD, 'local+pass');
  assert.ok(!actual.FORTIS_NEON_JDBC_URL.includes('local'));
  assert.ok(!actual.FORTIS_NEON_MIGRATION_URL.includes('fixture:'));
});
test('rejects missing configuration and pooled migration sessions', () => {
  assert.throws(() => neonEnvironment({}), /Set DATABASE_URL/);
  assert.throws(() => neonEnvironment({ ...env, DATABASE_URL_UNPOOLED: env.DATABASE_URL }), /unpooled/);
  assert.throws(() => neonEnvironment({ ...env, DATABASE_URL: 'postgresql://fixture:local@localhost/db' }), /Neon PostgreSQL/);
});
