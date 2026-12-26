// Bundle four workspaces at distinct URL roots. Only package the jar after all succeed.
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildHorse } from './assistant/build.mjs';
import { build } from 'esbuild';
import { loadEnv } from 'vite';

import { checkSeparators } from '../tools/quality/check-separators.mjs';

checkSeparators();
const frontend = dirname(fileURLToPath(import.meta.url));
const target = resolve(frontend, '../backend/target');
await buildHorse(true);
const env = loadEnv('production', frontend, 'VITE_AMAP_');
await build({
  entryPoints: [join(frontend, 'packages/map/src/loader.ts')],
  outfile: join(target, 'classes/static/personal-map.js'),
  bundle: true,
  format: 'esm',
  minify: true,
  define: Object.fromEntries(
    ['VITE_AMAP_JS_KEY', 'VITE_AMAP_SECURITY_CODE'].map((k) => ['import.meta.env.' + k, JSON.stringify(env[k] || '')]),
  ),
});
const apps = { passenger: 'passenger', driver: 'driver', admin: 'admin', funds: 'd' };
for (const [name, folder] of Object.entries(apps)) {
  const cwd = join(frontend, folder);
  const vite = join(folder === 'd' ? cwd : frontend, 'node_modules/vite/bin/vite.js');
  if (!existsSync(vite)) throw Error('Missing Vite dependencies in ' + dirname(dirname(dirname(vite))));
  // Vite clears this application's generated files, including obsolete map bundles.
  const out = join(target, 'classes/static', name);
  const args = ['build', '--base', '/' + name + '/', '--outDir', out, '--emptyOutDir', '--configLoader', 'runner'];
  const run = spawnSync(process.execPath, [vite, ...args], { cwd, stdio: 'inherit' });
  if (run.status !== 0) throw run.error || Error('Failed to build ' + name);

  // Keep Vite's hashed assets and preload links. Mount Vue only after authentication.
  const file = join(out, 'index.html');
  const html = readFileSync(file, 'utf8');
  const module = html.match(/<script type="module"[^>]* src="([^"]+)"[^>]*><\/script>/);
  const mount = '<div id="app"></div>';
  if (!module?.[1].startsWith('/' + name + '/') || !html.includes(mount)) {
    throw Error('Missing module or mount in ' + file);
  }
  const shell = [
    '<header id="appHeader" hidden></header>',
    '<div id="notice" role="status"></div>',
    '<div id="workspace" hidden>' + mount + '</div>',
    '<script src="/ui.js"></script>',
    '<script src="/portal.js" data-page="' + name + '" data-entry="' + module[1] + '"></script>',
  ];
  writeFileSync(file, html.replace(module[0], '').replace(mount, shell.join('\n    ')));
}
