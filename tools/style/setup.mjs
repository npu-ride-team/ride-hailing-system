import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const python = process.env.PYTHON || (process.platform === 'win32' ? 'python.exe' : 'python3');

function run(command, args) {
  const result = spawnSync(command, args, { cwd: root, stdio: 'inherit' });
  if (result.error || result.status !== 0) {
    console.error(result.error?.message || `${command} failed with exit code ${result.status}.`);
    process.exit(result.status || 1);
  }
}

run(python, [
  '-m',
  'pip',
  'install',
  '--target',
  '.style-tools/python',
  '--cache-dir',
  '.style-tools/cache/pip',
  '--requirement',
  'tools/style/requirements.txt',
  '--upgrade',
]);

const candidates = process.platform === 'win32' ? ['pwsh.exe', 'powershell.exe'] : ['pwsh'];
const powershell = candidates.find(
  (candidate) =>
    spawnSync(
      candidate,
      ['-NoLogo', '-NoProfile', '-NonInteractive', '-Command', '$PSVersionTable.PSVersion.ToString()'],
      { encoding: 'utf8' },
    ).status === 0,
);
if (!powershell) {
  console.error('PowerShell is required. Install PowerShell, then rerun npm run style:setup.');
  process.exit(1);
}

run(python, ['tools/style/setup-powershell.py']);

run(powershell, [
  '-NoLogo',
  '-NoProfile',
  '-NonInteractive',
  '-Command',
  "$ErrorActionPreference = 'Stop'; " +
    "Import-Module -Name './.style-tools/powershell/PSScriptAnalyzer/1.24.0/PSScriptAnalyzer.psd1' -Force; " +
    "if ((Get-Module PSScriptAnalyzer).Version.ToString() -ne '1.24.0') { throw 'Unexpected PSScriptAnalyzer version' }",
]);

console.log('Style tools are installed in .style-tools. Run npm run format:check to verify the repository.');
