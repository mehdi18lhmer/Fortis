import { existsSync } from 'node:fs';
import { loadEnvFile } from 'node:process';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { spawn, execFileSync } from 'node:child_process';

const root = fileURLToPath(new URL('../', import.meta.url));
export function neonEnvironment(env) {
  const parse = (value, name) => {
    if (!value) throw new Error(`Set ${name} with neon deploy or neon env pull.`);
    const url = new URL(value);
    if (!['postgres:', 'postgresql:'].includes(url.protocol) || !url.hostname.endsWith('.neon.tech')) {
      throw new Error(`${name} must be a Neon PostgreSQL URL.`);
    }
    if (!url.username || !url.password || url.pathname === '/') throw new Error(`${name} is missing database credentials.`);
    return url;
  };
  const app = parse(env.DATABASE_URL, 'DATABASE_URL');
  const migration = parse(env.DATABASE_URL_UNPOOLED, 'DATABASE_URL_UNPOOLED');
  if (migration.hostname.includes('-pooler.')) throw new Error('Flyway requires an unpooled connection.');
  const jdbc = url => `jdbc:postgresql://${url.hostname}:${url.port || '5432'}${url.pathname}?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&connectTimeout=15&tcpKeepAlive=true`;
  return {
    ...env,
    FORTIS_NEON_JDBC_URL: jdbc(app),
    FORTIS_NEON_DB_USER: decodeURIComponent(app.username),
    FORTIS_NEON_DB_PASSWORD: decodeURIComponent(app.password),
    FORTIS_NEON_MIGRATION_URL: jdbc(migration),
    FORTIS_NEON_MIGRATION_USER: decodeURIComponent(migration.username),
    FORTIS_NEON_MIGRATION_PASSWORD: decodeURIComponent(migration.password),
  };
}
export async function runBackend(mode = 'build') {
  for (const name of ['.env', '.env.local']) {
    const filename = path.join(root, name);
    if (existsSync(filename)) loadEnvFile(filename);
  }
  let env = { ...process.env };
  // Prefer the installed Java 25 on macOS without changing the user's default JDK.
  if (env.FORTIS_JAVA_HOME) env.JAVA_HOME = env.FORTIS_JAVA_HOME;
  else if (process.platform === 'darwin') {
    env.JAVA_HOME = execFileSync('/usr/libexec/java_home', ['-v', '25'], { encoding: 'utf8' }).trim();
  }
  let args;
  if (mode === 'build') args = ['-B', '-DskipTests', 'clean', 'package'];
  else if (mode === 'neon') {
    env = neonEnvironment(env);
    args = ['-B', 'spring-boot:run', '-Dspring-boot.run.profiles=dev,neon'];
  } else throw new Error('Expected build or neon.');
  const child = spawn(process.platform === 'win32' ? 'mvnw.cmd' : './mvnw', args, {
    cwd: path.join(root, 'backend/core'), env, stdio: 'inherit',
  });
  for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => child.kill(signal));
  return await new Promise((resolve, reject) => {
    child.once('error', reject);
    child.once('exit', code => resolve(code ?? 1));
  });
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { process.exitCode = await runBackend(process.argv[2]); }
  catch (error) { console.error(error.message); process.exitCode = 1; }
}
