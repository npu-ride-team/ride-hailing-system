import assert from 'node:assert/strict';
import { randomBytes, X509Certificate } from 'node:crypto';
import { once } from 'node:events';
import http from 'node:http';
import https from 'node:https';
import test from 'node:test';
import { createIdentity, selectNetwork, startShare } from './share.mjs';
import { connect } from './connect.mjs';

test('只选一个内网接口，默认同网段，Tailscale 需显式指定', () => {
  const entry = (address) => ({ family: 'IPv4', address, cidr: address + '/24', internal: false });
  const interfaces = { wifi: [entry('192.168.9.6')], vpn: [entry('100.98.3.7')] };
  const network = selectNetwork('', interfaces);
  assert.equal(network.host, '192.168.9.6');
  assert.ok(network.allowed('192.168.9.12'));
  assert.ok(!network.allowed('192.168.7.12'));
  assert.ok(!network.allowed('100.98.3.7'));
  assert.ok(selectNetwork('100.98.3.7', interfaces).allowed('100.112.9.8'));
  assert.throws(() => selectNetwork('0.0.0.0', interfaces));
  assert.throws(() => selectNetwork('203.0.113.3', { external: [entry('203.0.113.3')] }));
  assert.throws(() => selectNetwork('', { ...interfaces, ethernet: [entry('10.0.0.2')] }));
});

test('共享 HTTPS 入口验证联调码、隔离内部接口并转发实时推送', { timeout: 30000 }, async (t) => {
  const host = '127.0.0.1';
  const passcode = randomBytes(10).toString('hex');
  const identity = await createIdentity(host);
  const ca = new X509Certificate(identity.certificate).toString();
  const requests = [];
  let disconnected;
  const backend = http.createServer((req, res) => {
    requests.push(req);
    if (req.url.startsWith('/api/connect?')) {
      disconnected = once(res, 'close');
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      res.write('data: ready\n\n'); // 故意不结束，验证首条推送无需等待响应完成
    } else {
      res.end('backend');
    }
  });
  backend.listen(0, host);
  await once(backend, 'listening');
  t.after(() => {
    backend.close();
    backend.closeAllConnections();
  });
  const { origin, close } = await startShare({
    host,
    port: 0,
    backendPort: backend.address().port,
    passcode,
    ...identity,
  });
  t.after(close);
  await assert.rejects(connect(origin, Array(32).fill('00').join(':')), /证书/);
  const client = await connect(origin, new X509Certificate(identity.certificate).fingerprint256);
  t.after(client.close);
  assert.equal((await fetch(client.origin, { headers: { Origin: 'https://example.invalid' } })).status, 403);
  assert.equal((await fetch(client.origin)).status, 200);

  // 保留原始 path，避免 URL 构造器先行消除点路径。只信任本次签发的证书。
  function open(path, headers, body) {
    return new Promise((resolve, reject) => {
      const request = https.request(origin, { ca, path, headers, method: body ? 'POST' : 'GET' }, resolve);
      request.on('error', reject);
      request.end(body);
    });
  }
  async function read(...args) {
    const res = await open(...args);
    let text = '';
    for await (const chunk of res) text += chunk;
    return { status: res.statusCode, headers: res.headers, text };
  }
  const join = (code) =>
    read('/_team/join', { Origin: origin, 'Content-Type': 'application/x-www-form-urlencoded' }, 'code=' + code);
  const page = await read('/');
  assert.equal(page.status, 200);
  assert.match(page.text, /_team\/join/);
  assert.equal((await read('/api/health')).status, 401);
  assert.equal((await join('wrong')).status, 403);
  const joined = await join(passcode);
  assert.equal(joined.status, 303);
  assert.equal(joined.headers.location, '/');
  const [session] = joined.headers['set-cookie'];
  for (const flag of ['Secure', 'HttpOnly', 'SameSite=Strict', 'Path=/']) assert.ok(session.includes(flag));
  const cookie = session.split(';')[0];
  assert.equal((await read('/', { cookie, Origin: 'https://example.invalid' })).status, 403);
  for (const path of [
    '/internal/orders',
    '/api/push',
    '/actuator/env',
    '/h2-console/',
    '/./internal/orders',
    '/api/./push',
    '/a/../internal/orders',
    '/%69nternal/orders',
    '//internal/orders',
    '/api/push;x=1',
  ]) {
    const { status } = await read(path, { cookie });
    assert.ok(status >= 400 && status < 500, path);
  }
  assert.equal(requests.length, 0);
  assert.equal((await read('/', { cookie })).text, 'backend');
  const path = '/api/orders?city=%E8%A5%BF%E5%AE%89&limit=1';
  await read(
    path,
    {
      cookie,
      Authorization: 'Bearer test',
      'Idempotency-Key': 'order-1',
      'X-Internal-Token': 'untrusted',
      'X-Dev-User-Id': '123',
    },
    '{}',
  );
  const forwarded = requests.at(-1);
  assert.equal(forwarded.url, path);
  assert.equal(forwarded.headers.authorization, 'Bearer test');
  assert.equal(forwarded.headers['idempotency-key'], 'order-1');
  for (const name of ['cookie', 'x-internal-token', 'x-dev-user-id']) assert.equal(forwarded.headers[name], undefined);

  const events = await open('/api/connect?ticket=one%2Btwo', { cookie });
  assert.equal(events.headers['content-type'], 'text/event-stream');
  assert.equal(requests.at(-1).url, '/api/connect?ticket=one%2Btwo');
  const [first] = await once(events, 'data');
  assert.equal(first.toString(), 'data: ready\n\n');
  events.destroy();
  await disconnected;
});
