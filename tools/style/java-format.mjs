import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const requestedMode = process.argv[2] ?? 'check';
const mode = { '--write': 'apply', '--check': 'check' }[requestedMode] ?? requestedMode;
if (!['apply', 'check'].includes(mode) || process.argv.length > 3) {
  throw new Error('Usage: node tools/style/java-format.mjs [apply|check]');
}

const windows = process.platform === 'win32';
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', windows ? 'java.exe' : 'java') : 'java';
const requestedMaven = process.env.MVN_CMD ?? (windows ? 'mvn.cmd' : 'mvn');
const maven = resolveMaven(requestedMaven);

function resolveMaven(command) {
  if (!windows) return command;
  const locator = path.join(process.env.SystemRoot ?? 'C:\\Windows', 'System32', 'where.exe');
  const result = spawnSync(locator, [command], { cwd: root, encoding: 'utf8' });
  if (result.error) throw result.error;
  const located = result.stdout.split(/\r?\n/u).find((line) => line.trim());
  if (result.status !== 0 || !located) {
    throw new Error(`Cannot find Maven executable: ${command}. Set MVN_CMD or add Maven to PATH.`);
  }
  // An absolute batch path keeps Maven's %~dp0 anchored to its installation directory.
  return path.resolve(root, located.trim());
}

function run(command, args, batch = false) {
  let executable = command;
  let parameters = args;
  if (batch) {
    const values = [command, ...args];
    if (values.some((value) => /[\r\n"%!]/u.test(value))) {
      throw new Error('Maven command arguments contain unsupported shell characters.');
    }
    executable = process.env.ComSpec ?? 'cmd.exe';
    parameters = ['/d', '/v:off', '/s', '/c', `"${values.map((value) => `"${value}"`).join(' ')}"`];
  }
  const result = spawnSync(executable, parameters, {
    cwd: root,
    stdio: 'inherit',
    windowsVerbatimArguments: batch,
  });
  if (result.error) {
    throw result.error;
  }
  if (result.status !== 0) {
    throw new Error(`${command} failed with exit code ${result.status ?? 'unknown'}`);
  }
}

const scratch = mkdtempSync(path.join(tmpdir(), 'ride-java-style-'));
const manifest = path.join(scratch, 'literals.bin');
try {
  if (mode === 'apply') {
    run(java, ['tools/style/java/JavaStyle.java', 'snapshot', '.', manifest]);
    run(java, ['tools/style/java/JavaStyle.java', 'braces', '.']);
    run(maven, ['-B', '-f', 'java-style-pom.xml', 'spotless:apply'], windows);
    run(java, ['tools/style/java/JavaStyle.java', 'verify', '.', manifest]);
  }
  run(maven, ['-B', '-f', 'java-style-pom.xml', 'verify'], windows);
} finally {
  if (path.dirname(path.resolve(scratch)) !== path.resolve(tmpdir())) {
    throw new Error('Refusing to remove a directory outside the temporary workspace.');
  }
  rmSync(scratch, { recursive: true, force: true });
}
