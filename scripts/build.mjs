import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { runBackend } from './backend.mjs';
const root = fileURLToPath(new URL('../', import.meta.url));
const run = args => new Promise((resolve, reject) => {
  const child = spawn(process.platform === 'win32' ? 'pnpm.cmd' : 'pnpm', args, { cwd: root, stdio: 'inherit' });
  child.once('error', reject);
  child.once('exit', code => resolve(code ?? 1));
});
// Shared packages are source-only; verify their contracts before exporting the native clients.
for (const args of [['--filter', '@fortis/contracts', 'typecheck'], ['--filter', '@fortis/i18n', 'typecheck'], ['--dir', 'mobile', 'typecheck']]) {
  const code = await run(args); if (code) process.exit(code);
}
const backend = await runBackend('build'); if (backend) process.exit(backend);
for (const platform of ['ios', 'android']) {
  const code = await run(['--dir', 'mobile', 'exec', 'expo', 'export', '--platform', platform, '--max-workers', '2', '--output-dir', `dist/${platform}`]);
  if (code) process.exit(code);
}
console.log('Fortis build passed: shared contracts, Java backend, iOS and Android bundles.');
