import { execFileSync } from 'node:child_process';
import { existsSync, lstatSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as prettier from 'prettier';

const root = fileURLToPath(new URL('../../', import.meta.url));
const mode = process.argv[2] ?? '--check';
if (!['--check', '--write'].includes(mode) || process.argv.length > 3) {
  console.error('Usage: node tools/style/web-format.mjs [--check|--write]');
  process.exit(2);
}

const extensions = /\.(?:[cm]?[jt]sx?|vue|css|scss|sass|less|html?|jsonc?|ya?ml|xml)$/i;
// Root configuration stays explicit; new source files use approved repository directories.
const additions = [
  'package.json',
  '.prettierrc.json',
  'java-style-pom.xml',
  '.github/workflows/code-style.yml',
  '.vscode/settings.json',
  '.vscode/extensions.json',
  'tools/style/web-format.mjs',
  'tools/style/format.mjs',
];
const sourceDirectories = [
  '.github/workflows/',
  'backend/src/',
  'frontend/',
  'services/',
  'deploy/',
  'tools/',
  'config/style/',
];
const tracked = execFileSync('git', ['ls-files', '-z'], {
  cwd: root,
  encoding: 'utf8',
  maxBuffer: 8 * 1024 * 1024,
}).split('\0');
const newSources = execFileSync('git', ['ls-files', '--others', '--exclude-standard', '-z'], {
  cwd: root,
  encoding: 'utf8',
  maxBuffer: 8 * 1024 * 1024,
})
  .split('\0')
  .filter((file) => sourceDirectories.some((directory) => file.startsWith(directory)));
const files = [...new Set([...tracked, ...additions, ...newSources])]
  .filter((file) => extensions.test(file) && existsSync(join(root, file)) && lstatSync(join(root, file)).isFile())
  .sort();
let checked = 0;
let changed = 0;
let failed = 0;

for (const file of files) {
  const path = join(root, file);
  try {
    const options = {
      ...(await prettier.resolveConfig(path)),
      filepath: path,
      plugins: [fileURLToPath(import.meta.resolve('@prettier/plugin-xml'))],
    };
    const info = await prettier.getFileInfo(path, {
      ignorePath: join(root, '.prettierignore'),
      plugins: options.plugins,
    });
    if (info.ignored || !info.inferredParser) continue;

    const original = readFileSync(path, 'utf8');
    const formatted = await prettier.format(original, options);
    checked += 1;
    if (original === formatted) continue;

    changed += 1;
    if (mode === '--write') writeFileSync(path, formatted, 'utf8');
    console.log(`${mode === '--write' ? 'Formatted' : 'Needs formatting'}: ${file}`);
  } catch (error) {
    failed += 1;
    console.error(`Unable to format ${file}: ${error.message}`);
  }
}

console.log(`Web style: ${checked} files checked, ${changed} ${mode === '--write' ? 'formatted' : 'need formatting'}.`);
if (failed || (mode === '--check' && changed)) process.exitCode = 1;
