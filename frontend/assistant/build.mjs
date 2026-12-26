import { build } from 'esbuild';
import { fileURLToPath } from 'node:url';

export async function buildHorse(write = false) {
  const result = await build({
    entryPoints: [fileURLToPath(new URL('./horse.js', import.meta.url))],
    outfile: fileURLToPath(new URL('../../backend/target/classes/static/tang/horse.js', import.meta.url)),
    bundle: true,
    format: 'esm',
    target: 'es2020',
    write,
    minify: true,
    legalComments: 'inline',
  });
  if (!write) return result.outputFiles[0].contents;
}

if (process.argv[1] === import.meta.filename) await buildHorse(true);
