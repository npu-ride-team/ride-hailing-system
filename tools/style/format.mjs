import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const mode = process.argv[2];
if (!['--check', '--write'].includes(mode) || process.argv.length !== 3) {
  console.error('Usage: node tools/style/format.mjs --check|--write');
  process.exit(2);
}

const python = process.env.PYTHON || (process.platform === 'win32' ? 'python.exe' : 'python3');
const stages = [
  ['Java', process.execPath, ['tools/style/java-format.mjs', mode]],
  ['Python, PowerShell and SQL', python, ['tools/style/scripts-format.py', mode]],
  ['Web and configuration', process.execPath, ['tools/style/web-format.mjs', mode]],
  ['User-facing separators', process.execPath, ['tools/quality/check-separators.mjs']],
];

for (const [name, command, args] of stages) {
  console.log(`\n${name}`);
  const result = spawnSync(command, args, { cwd: root, stdio: 'inherit' });
  if (result.error) {
    console.error(`Failed to start ${name}: ${result.error.message}`);
    process.exit(1);
  }
  if (result.status !== 0) {
    process.exit(result.status || 1);
  }
}

console.log('\nRepository style checks passed.');
