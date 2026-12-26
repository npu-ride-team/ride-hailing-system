import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = new URL('../../', import.meta.url);
const skip = new Set(['.git', '.idea', 'node_modules', 'tmp', 'dist', 'target', 'coverage', '.vite', 'build', 'logs']);
const textFile =
  /\.(?:[cm]?[jt]sx?|vue|html?|css|s[ac]ss|less|svg|java|kt|xml|properties|json[cl]?|ya?ml|sql|mdx?|txt|py|sh|cmd|bat|ps1|go|ftl|jsp)$/i;
const forbidden =
  /[\u00b7\u2027\u22c5\u30fb]|(?<!\u2022)\u2022(?!\u2022)|&(?:middot|centerdot|bull|bullet|sdot);|&#(?:0*183|x0*b7);?|\\(?:u(?:00b7|\{0*b7\})|xb7|0{0,4}b7\b)|%c2%b7|fromCharCode\(\s*(?:183|0xb7)\s*\)/i;

export function violates(file, line) {
  // Only permit the exact name character class and the read-only legacy stop parser.
  if (/^backend\/src\/main\/java\/cn\/npu\/ride\/(?:IdentityProfileService|DriverDocuments)\.java$/.test(file))
    line = line.replace("[\\\\p{L}\u00b7 .'-]{2,40}", '');
  if (['frontend/packages/tokens/src/index.ts', 'backend/src/main/resources/static/ui.js'].includes(file))
    line = line.replace('/ \\u00b7 /g', '');
  return forbidden.test(line);
}

export function checkSeparators() {
  let count = 0;
  const errors = [];
  function walk(dir) {
    for (const entry of readdirSync(new URL(dir, root), { withFileTypes: true })) {
      const file = dir + entry.name;
      if (entry.isDirectory() && !skip.has(entry.name)) walk(file + '/');
      if (
        file === 'tools/quality/check-separators.mjs' ||
        !entry.isFile() ||
        !textFile.test(file) ||
        entry.name.startsWith('.env')
      )
        continue;
      const content = readFileSync(new URL(file, root), 'utf8');
      count++;
      if (!forbidden.test(content)) continue;
      content.split(/\r?\n/).forEach((line, i) => {
        if (violates(file, line)) errors.push(file + ':' + (i + 1));
      });
    }
  }
  walk('');
  if (errors.length) throw Error('请将点号分隔符改为自然语句、留白或分行\n' + errors.join('\n'));
  console.log('分隔符检查通过，已检查 ' + count + ' 个文件');
}

if (process.argv[1] === fileURLToPath(import.meta.url)) checkSeparators();
