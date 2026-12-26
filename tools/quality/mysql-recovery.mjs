// 在一次性 MySQL 8 上比较索引前后的真实查询计划，强制重启独立 JVM 后核对业务结果。
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { setTimeout as delay } from 'node:timers/promises';
import { randomBytes } from 'node:crypto';
import { resolve } from 'node:path';
import { existsSync } from 'node:fs';
import assert from 'node:assert/strict';
import { isolatedMysql } from './isolated-mysql.mjs';

const jar = resolve(process.argv[2] || 'backend/target/ride-combined-local.jar');
if (!existsSync(jar)) throw Error('请先打包统一后端');
const adminPassword = randomBytes(20).toString('hex');
const password = 'Q!' + randomBytes(8).toString('hex') + '3';
const sqlQueries = {
  operatingDay:
    "SELECT COUNT(*),SUM(status='CANCELLED') FROM ride_orders WHERE created_at>=CURDATE() AND created_at<=NOW()",
  staleOrders:
    "SELECT id,status,origin_name,destination_name,updated_at FROM ride_orders WHERE (status='WAITING' AND created_at<=NOW()-INTERVAL 5 MINUTE) OR (status IN ('PAYMENT_REQUESTED','FINISHED') AND updated_at<=NOW()-INTERVAL 30 MINUTE) ORDER BY updated_at,id LIMIT 16",
  income:
    "SELECT SUM(CASE WHEN kind='INCOME' THEN delta ELSE 0 END),SUM(CASE WHEN kind='REFUND_DEBIT' THEN -delta ELSE 0 END) FROM money_ledger WHERE owner_id=100 AND created_at>=CURDATE() AND created_at<=NOW()",
  month:
    "SELECT kind,SUM(delta) FROM money_ledger WHERE kind IN ('INCOME','REFUND_DEBIT') AND created_at>=CURDATE()-INTERVAL 30 DAY AND created_at<CURDATE()+INTERVAL 1 DAY GROUP BY kind",
};

function plans(sql) {
  sql('ANALYZE TABLE ride_orders,money_ledger;');
  const timings = {};
  for (const [name, query] of Object.entries(sqlQueries)) {
    // MySQL 的服务端计时，剔除首次预热，不把 mysql.exe 启动时间计入查询时间。
    const analysis = sql('EXPLAIN ANALYZE ' + query + ';');
    const explain = sql('EXPLAIN ' + query + ';');
    const metrics = sql(
      'SET SESSION long_query_time=0.010;' +
        (query + ';\n').repeat(12) +
        'SHOW PROFILES; SHOW SESSION STATUS LIKE "Slow_queries";',
    );
    const raw = sql('SET profiling=1; SET profiling_history_size=20;' + (query + ';\n').repeat(12) + 'SHOW PROFILES;');
    const times = raw
      .split('\n')
      .filter((l) => /^\d+\t[0-9.]+\tSELECT /.test(l))
      .map((l) => Number(l.split('\t')[1]) * 1000)
      .slice(1)
      .sort((a, b) => a - b);
    assert.equal(times.length, 11);
    const ms = +times[5].toFixed(3);
    const plan = explain.split('\n').map((line) => {
      const c = line.split('\t');
      return { access: c[4], key: c[6], estimate: c[9] };
    });
    const rows = [...analysis.matchAll(/actual time=[\d.]+\.\.[\d.]+ rows=([\d.e+]+)/g)].map((m) => Number(m[1]));
    assert.ok(rows.length);
    timings[name] = {
      medianMs: ms,
      maxMs: +times.at(-1).toFixed(3),
      slowOver10ms: Number(metrics.split('\t').at(-1)),
      peakRows: Math.max(...rows),
      plan,
    };
    console.log(name, JSON.stringify(timings[name]));
  }
  return timings;
}

function seed(sql, rider, driver) {
  sql(`
    INSERT INTO ride_orders (id, passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,status)
    VALUES (1,${rider},${driver},'西安','起点','终点',4,18,'PAYMENT_REQUESTED'),(2,${rider},${driver},'西安','起点','终点',4,18,'PAYMENT_REQUESTED');
    SET @rule=(SELECT MIN(id) FROM fare_rules);
    INSERT INTO fare_quotes(id,owner_id,rule_id,route_id,distance_km,duration_minutes,amount,expires_at)
      VALUES ('q1',${rider},@rule,'r1',4,10,18,CURRENT_TIMESTAMP),('q2',${rider},@rule,'r2',4,10,18,CURRENT_TIMESTAMP);
    INSERT INTO fare_order_quotes(order_id,quote_id) VALUES (1,'q1'),(2,'q2');
    INSERT INTO fare_bills(id,order_id,quote_id,rule_id,distance_km,duration_minutes,amount)
      VALUES ('bill1',1,'q1',@rule,4,10,18),('bill2',2,'q2',@rule,4,10,18);
    SET SESSION cte_max_recursion_depth=100001;
    CREATE TEMPORARY TABLE seq AS WITH RECURSIVE series(n) AS (
      SELECT 1 UNION ALL SELECT n+1 FROM series WHERE n<100000
    ) SELECT * FROM series;
    INSERT INTO ride_users(id,username,password_hash,role) SELECT 99+n,CONCAT('bench_',n),'disabled','DRIVER' FROM seq WHERE n<=100;
    INSERT INTO ride_orders(passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,status,created_at,updated_at)
      SELECT ${rider},100+MOD(n,100),'西安','起点','终点',4,18,
        CASE WHEN MOD(n,5000)=0 THEN 'WAITING' WHEN MOD(n,4001)=0 THEN 'FINISHED' ELSE 'CANCELLED' END,
        NOW()-INTERVAL MOD(n,365) DAY,NOW()-INTERVAL MOD(n,365) DAY FROM seq;
    INSERT INTO money_ledger(owner_id,delta,kind,reference_id,created_at)
      SELECT 100+MOD(n,100),18,'INCOME',CONCAT('bench_',n),NOW()-INTERVAL MOD(n,365) DAY FROM seq;
  `);
}

await isolatedMysql(async ({ sql, dir, env }) => {
  let child,
    url,
    log = '';
  const documentKey = randomBytes(32).toString('base64');
  async function boot(indexes) {
    log = '';
    const args = [
      '-XX:TieredStopAtLevel=1',
      '-jar',
      jar,
      '--server.port=0',
      '--server.address=127.0.0.1',
      '--ride.quality.indexes=' + indexes,
      '--ride.finance.recovery-ms=' + (indexes ? 1500 : 600000),
      '--spring.data.redis.connect-timeout=100ms',
      '--rh.dispatch.presence-scan-ms=600000',
    ];
    child = spawn('java', args, {
      cwd: dir,
      windowsHide: true,
      env: {
        ...env,
        RIDE_ADMIN_USERNAME: 'quality_admin',
        RIDE_ADMIN_PASSWORD: adminPassword,
        RIDE_DOCUMENT_KEY: documentKey,
        RH_REDIS_HOST: '127.0.0.1',
        RH_REDIS_PORT: '1',
      },
    });
    for (const stream of [child.stdout, child.stderr])
      stream.on('data', (b) => {
        log = (log + b.toString()).slice(-65536);
      });
    for (let i = 0; i < 200; i++) {
      if (child.exitCode !== null) throw Error('isolated backend startup failed');
      const port = log.match(/Tomcat started on port (\d+)/)?.[1];
      if (port && log.includes('Started RideApplication')) {
        url = 'http://127.0.0.1:' + port + '/api';
        const probe = await fetch(url + '/health', { signal: AbortSignal.timeout(10000) });
        const health = await probe.json();
        if (probe.status === 503 && health.status === 'NOT_READY') {
          await delay(300);
          continue;
        }
        assert.equal(health.status, 'UP');
        const count = Number(
          sql(
            "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND LEFT(index_name,3)='ix_';",
          ),
        );
        assert.equal(count, indexes ? 11 : 0, 'index migration must be complete before profiling');
        return;
      }
      await delay(400);
    }
    throw Error('backend start timeout');
  }
  async function stop() {
    if (!child || child.exitCode !== null || child.signalCode) return;
    const exit = once(child, 'exit');
    child.kill('SIGKILL');
    await exit;
  }
  async function api(path, token, body, expected = 200, method = body ? 'POST' : 'GET') {
    const headers = { 'Content-Type': 'application/json' };
    if (token) headers.Authorization = 'Bearer ' + token;
    const res = await fetch(url + path, {
      method,
      headers,
      body: body ? JSON.stringify(body) : undefined,
      signal: AbortSignal.timeout(15000),
    });
    const data = await res.json();
    if (Array.isArray(expected)) {
      assert.ok(expected.includes(res.status), path + ' returned ' + res.status);
      return res.status;
    }
    assert.equal(res.status, expected, path + ' returned ' + res.status + ' ' + (data.code || ''));
    return data.data ?? data;
  }
  const login = (username, pwd = password) => api('/auth/login', null, { username, password: pwd });
  const pay = { channel: 'ALIPAY', requestKey: 'restart-payment', outcome: 'UNKNOWN' };
  try {
    await boot(false);
    const rider = await api('/auth/register', null, { username: 'test_rider', role: 'PASSENGER', password });
    const driver = await api('/auth/register', null, { username: 'test_driver', role: 'DRIVER', password });
    assert.ok(Number.isSafeInteger(rider.id) && Number.isSafeInteger(driver.id));
    const session = await login(rider.username);
    seed(sql, rider.id, driver.id);
    const unknown = await api('/finance/orders/1/payments', session.token, pay);
    assert.equal(unknown.status, 'UNKNOWN');
    const results = await Promise.all(
      Array.from({ length: 8 }, () => api('/finance/orders/2/payments', session.token, { ...pay, outcome: 'SUCCESS' })),
    );
    assert.ok(results.every((p) => p.status === 'SUCCESS' && p.id === results[0].id));
    await stop();
    // 仅在已停止的隔离库注入一次“流水已到账，订单尚未同步”故障。
    sql("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=2;");
    console.log('Before index migration');
    plans(sql);
    await boot(true);
    await api('/auth/me', session.token, null, 401);
    const admin = await login('quality_admin', adminPassword);
    const who = await login(rider.username);
    await api('/operations', who.token, null, 403);
    await api('/operations', admin.token);
    await api('/order-history', who.token);
    const begin = performance.now();
    const days = await api('/finance/reports/daily?days=31', admin.token);
    const elapsed = performance.now() - begin;
    assert.equal(days.length, 31);
    const income = days.reduce((s, r) => s + r.incomeFen, 0);
    const expected = Number(
      sql("SELECT SUM(delta)*100 FROM money_ledger WHERE kind='INCOME' AND created_at>=CURDATE()-INTERVAL 30 DAY;"),
    );
    assert.equal(income, expected);
    console.log('31-day report in ' + elapsed.toFixed(1) + ' ms via HTTP, verified sum');
    for (let i = 0; i < 30; i++) {
      if (sql('SELECT status FROM ride_orders WHERE id=2;') === 'PAID') break;
      await delay(400);
    }
    assert.equal(sql('SELECT status FROM ride_orders WHERE id=2;'), 'PAID');
    assert.equal(sql('SELECT status FROM money_payments WHERE order_id=1;'), 'UNKNOWN');
    const receipt = await api('/finance/orders/1/payments', who.token, pay);
    assert.equal(receipt.id, unknown.id);
    assert.equal(sql('SELECT COUNT(*) FROM money_payments;'), '2');
    assert.equal(sql('SELECT COUNT(*) FROM money_ledger WHERE owner_id=' + driver.id + ';'), '1');
    assert.equal(sql('SELECT balance FROM money_wallets WHERE owner_id=' + driver.id + ';'), '18.00');
    assert.equal(sql("SELECT COUNT(*) FROM ride_events WHERE action='PAYMENT_CONFIRMED' AND order_id=2;"), '1');
    console.log(
      'PASS forced restart, revoked session, role checks, payment recovery, unconfirmed payment held, one credit',
    );
    await stop();
    console.log('After index migration');
    const after = plans(sql);
    for (const k of ['operatingDay', 'staleOrders', 'income', 'month'])
      assert.ok(after[k].peakRows < 10000, k + ' rows examined');
    await boot(true);
    assert.equal(sql('SELECT COUNT(*) FROM money_ledger WHERE owner_id=' + driver.id + ';'), '1');
    console.log('PASS idempotent migration and second restart');
    const operator = await login('quality_admin', adminPassword);
    const worker = await login(driver.username);
    const accountLabel = 'quality-account';
    await api('/finance/payout-account', worker.token, { password, accountLabel }, 200, 'PUT');
    const refunds = await Promise.all(
      Array.from({ length: 8 }, () =>
        api('/finance/orders/2/refunds', operator.token, {
          amount: 3,
          requestKey: 'quality-refund',
          reason: '一致性核对',
          password: adminPassword,
        }),
      ),
    );
    assert.ok(refunds.every((r) => r.status === 'SUCCESS' && r.id === refunds[0].id));
    const attempts = await Promise.all(
      Array.from({ length: 8 }, (_, i) =>
        api(
          '/finance/withdrawals',
          worker.token,
          { amount: 15, password, accountLabel, requestKey: 'quality-withdraw-' + i },
          [200, 409],
        ),
      ),
    );
    assert.equal(attempts.filter((x) => x === 200).length, 1);
    assert.equal(sql("SELECT COUNT(*) FROM money_refunds WHERE status='SUCCESS';"), '1');
    assert.equal(sql("SELECT COUNT(*) FROM money_withdrawals WHERE amount=15 AND status='PENDING';"), '1');
    assert.equal(sql('SELECT balance FROM money_wallets WHERE owner_id=' + driver.id + ';'), '0.00');
    assert.equal(sql('SELECT SUM(delta) FROM money_ledger WHERE owner_id=' + driver.id + ';'), '0.00');
    console.log(
      'PASS MySQL 8 parallel requests per operation: 1 payment, 1 refund, 1 withdrawal, 7 expected conflicts',
    );
  } catch (e) {
    // 只给出异常分类，避免转储凭据、请求体或执行 SQL。
    console.error(
      log
        .split('\n')
        .filter((l) => l.includes('Caused by:'))
        .map((l) => l.split(':')[1])
        .slice(-6),
    );
    throw e;
  } finally {
    await stop();
  }
});
