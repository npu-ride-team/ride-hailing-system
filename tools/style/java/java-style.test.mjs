import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const tool = fileURLToPath(new URL('./JavaStyle.java', import.meta.url));
const java = process.env.JAVA_HOME
  ? path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  : 'java';

function run(args) {
  return spawnSync(java, args, { encoding: 'utf8' });
}

function succeed(args) {
  const result = run(args);
  assert.equal(result.status, 0, `${result.stdout}\n${result.stderr}`);
  return result.stdout;
}

test('AST brace repair preserves dangling else, loops, comments, strings and text blocks', () => {
  const scratch = mkdtempSync(path.join(tmpdir(), 'ride-java-style-test-'));
  const directory = path.join(scratch, 'backend', 'src');
  const fixture = path.join(directory, 'Fixture.java');
  const manifest = path.join(scratch, 'literals.bin');
  mkdirSync(directory, { recursive: true });
  const source = `public class Fixture {
    public static void main(String[] args) {
        String query = """
                SELECT 'if (x) noBrace();', 'while (x) call();'
                FROM example WHERE text = '} else {'
                """;
        String text = "for (;;) noBrace();";
        int count = 0;
        if (args.length == 0)
            if (query.contains("SELECT")) count++;
            else count--;
        else count += 10;
        for (int i = 0; i < 2; i++) count++; // Keep the trailing comment.
        for (int item : new int[]{1, 2}) count += item;
        while (count < 8) count++;
        do count--; while (count > 6);
        outer: for (int i = 0; i < 1; i++) if (i == 0) break outer;
        for (int i = 0; i < 0; i++);
        System.out.print(query + text + count);
    }
}
`;
  try {
    writeFileSync(fixture, source);
    const before = succeed([fixture]);
    succeed([tool, 'snapshot', scratch, manifest]);
    const repair = succeed([tool, 'braces', scratch]);
    assert.match(repair, /1 of 1 Java files/);
    succeed([tool, 'verify', scratch, manifest]);
    assert.equal(succeed([fixture]), before);
    const repaired = readFileSync(fixture, 'utf8');
    assert.ok(repaired.includes('// Keep the trailing comment.'));
    assert.ok(repaired.includes("SELECT 'if (x) noBrace();', 'while (x) call();'"));
    assert.match(succeed([tool, 'braces', scratch]), /0 of 1 Java files/);
    assert.equal(readFileSync(fixture, 'utf8'), repaired);
    writeFileSync(fixture, repaired.replace('SELECT', 'UPDATE'));
    const changed = run([tool, 'verify', scratch, manifest]);
    assert.notEqual(changed.status, 0);
    assert.match(changed.stderr, /Java literal values changed/);
  } finally {
    assert.equal(path.dirname(path.resolve(scratch)), path.resolve(tmpdir()));
    rmSync(scratch, { recursive: true, force: true });
  }
});
