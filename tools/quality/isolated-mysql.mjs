// 只运行脚本自己新建的本机 MySQL。无连接外部数据库或复用现有数据目录的选项。
import { spawn, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { join, dirname, basename } from 'node:path';
import { tmpdir } from 'node:os';
import { createServer } from 'node:net';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { setTimeout as delay } from 'node:timers/promises';
import assert from 'node:assert/strict';

async function portForTest() {
  const s = createServer();
  s.listen(0, '127.0.0.1');
  await once(s, 'listening');
  const port = s.address().port;
  await new Promise((resolve) => s.close(resolve));
  return port;
}

export async function isolatedMysql(test) {
  const env = {};
  for (const key of [
    'PATH',
    'JAVA_HOME',
    'SystemRoot',
    'TEMP',
    'TMP',
    'TMPDIR',
    'LANG',
    'USERPROFILE',
    'HOME',
    'WINDIR',
  ]) {
    if (process.env[key]) env[key] = process.env[key];
  }
  const executable = (name) => (process.platform === 'win32' ? name + '.exe' : name);
  const port = await portForTest();
  const parent = realpathSync(tmpdir());
  const dir = mkdtempSync(join(parent, 'ride-mysql-'));
  const data = join(dir, 'mysql-data');
  const random = () => randomBytes(24).toString('hex');
  const password = random();
  const stopKey = random();
  const base = [
    '--no-defaults',
    '--datadir=' + data,
    '--secure-file-priv=NULL',
    '--skip-log-bin',
    '--innodb-buffer-pool-size=96M',
  ];
  let server;
  function sql(statement) {
    const r = spawnSync(
      executable('mysql'),
      [
        '--no-defaults',
        '--protocol=TCP',
        '-h127.0.0.1',
        '-P' + port,
        '-uquality',
        '-N',
        '-B',
        '--default-character-set=utf8mb4',
        '--connect-timeout=2',
        'ride_quality',
      ],
      {
        cwd: dir,
        input: statement,
        env: { ...env, MYSQL_PWD: password },
        encoding: 'utf8',
        windowsHide: true,
        timeout: 45000,
      },
    );
    if (r.status !== 0) throw Error('mysql: ' + (r.error?.code || r.stderr?.slice(0, 300)));
    return r.stdout.trim();
  }
  try {
    mkdirSync(data);
    const init = spawnSync(executable('mysqld'), [...base, '--initialize'], {
      cwd: dir,
      env,
      windowsHide: true,
      timeout: 60000,
      stdio: 'ignore',
    });
    if (init.status !== 0) throw Error('mysqld --initialize failed: ' + (init.error?.code || init.status));
    const setup = join(dir, 'init.sql');
    writeFileSync(
      setup,
      [
        'CREATE DATABASE ride_quality CHARACTER SET utf8mb4;',
        "CREATE USER 'quality'@'127.0.0.1' IDENTIFIED BY '" + password + "';",
        "GRANT ALL ON ride_quality.* TO 'quality'@'127.0.0.1';",
        "CREATE USER 'stopper'@'127.0.0.1' IDENTIFIED BY '" + stopKey + "';",
        "GRANT SHUTDOWN ON *.* TO 'stopper'@'127.0.0.1';",
      ].join('\n') + '\n',
      { mode: 0o600 },
    );
    server = spawn(
      executable('mysqld'),
      [
        ...base,
        '--init-file=' + setup,
        '--port=' + port,
        '--mysqlx=OFF',
        '--bind-address=127.0.0.1',
        '--skip-name-resolve',
        '--log-error=' + join(dir, 'server.log'),
        '--max-connections=48',
        '--performance-schema=ON',
      ],
      { cwd: dir, env, windowsHide: true, stdio: 'ignore' },
    );
    for (let i = 0; i < 80; i++) {
      if (server.exitCode !== null) throw Error('isolated MySQL stopped during startup');
      try {
        if (sql('SELECT 1;') === '1') break;
      } catch {}
      await delay(300);
    }
    assert.equal(realpathSync(sql('SELECT REPLACE(@@datadir,CHAR(92),"/");')), realpathSync(data));
    const version = sql('SELECT VERSION();');
    console.log('MySQL ' + version + ', private datadir, loopback, new schema');
    await test({
      sql,
      dir,
      version,
      env: {
        ...env,
        DB_USER: 'quality',
        DB_PASSWORD: password,
        DB_URL:
          'jdbc:mysql://127.0.0.1:' +
          port +
          '/ride_quality?connectionTimeZone=LOCAL&connectTimeout=3000&socketTimeout=15000',
      },
    });
  } finally {
    if (server && server.exitCode === null) {
      spawnSync(
        executable('mysqladmin'),
        ['--no-defaults', '--protocol=TCP', '-h127.0.0.1', '-P' + port, '-ustopper', '--connect-timeout=2', 'shutdown'],
        { cwd: dir, env: { ...env, MYSQL_PWD: stopKey }, windowsHide: true, timeout: 15000 },
      );
      if (server.exitCode === null) {
        const deadline = setTimeout(() => server.kill(), 12000);
        try {
          await once(server, 'exit');
        } finally {
          clearTimeout(deadline);
        }
      }
    }
    // 仅清理本次创建的临时目录。禁止跟随路径重定向。
    const verified = realpathSync(dir);
    assert.equal(dirname(verified), parent);
    assert.ok(basename(verified).startsWith('ride-mysql-') && verified === dir);
    rmSync(verified, { recursive: true, maxRetries: 3, retryDelay: 300 });
  }
}
