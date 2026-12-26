import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { format } from 'sql-formatter';

const root = new URL('../../', import.meta.url);
const config = JSON.parse(readFileSync(new URL('config/style/sql.json', root), 'utf8'));
const metadata = JSON.parse(readFileSync(new URL('node_modules/sql-formatter/package.json', root), 'utf8'));
if (metadata.version !== config.formatterVersion) {
  throw new Error(`Expected sql-formatter ${config.formatterVersion}; found ${metadata.version}`);
}

const source = readFileSync(0, 'utf8');
const formatted = `${format(source, config.formatOptions).trimEnd()}\n`;
if (formatted !== `${format(formatted, config.formatOptions).trimEnd()}\n`) {
  throw new Error(`SQL formatter is not idempotent: ${fileURLToPath(root)}`);
}
process.stdout.write(formatted);
