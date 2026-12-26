import { createCloud } from './cloud.mjs';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { test } from 'node:test';
import assert from 'node:assert/strict';

const fakeKey = 'mock-credential-for-unit-test';
const sample = {
  question: '订单号 12863547 车费和预估有差异怎么回事？',
  orderId: '12863547',
  previous: 'rule',
  consent: true,
};
const credentials = { authorization: 'Bearer isolated-session', 'content-type': 'application/json' };
const result = { intent: 'gap', reply: '规划路线与实际计费里程可能不同，请对照账单。' };
function completion(content) {
  return Response.json({ choices: [{ finish_reason: 'stop', message: { content } }] });
}
async function fixture(t, { configured = true, remote = () => completion(JSON.stringify(result)) } = {}) {
  const calls = [];
  async function request(url, opts) {
    if (url.startsWith('http://127.0.0.1:31311/api/')) {
      if (opts.headers.authorization !== credentials.authorization) return new Response('', { status: 401 });
      if (url.endsWith('auth/me'))
        return Response.json({ id: 92, role: 'PASSENGER', username: 'passenger-secret-name' });
      if (url.endsWith('order-history/12863547'))
        return Response.json({
          order: {
            id: sample.orderId,
            status: 'PAID',
            origin: 'secret-address',
            driver: 'secret-driver',
            billAmount: 13.95,
            quoteAmount: 18.27,
            actualKm: 3,
            distanceKm: 7,
            billId: 'hidden',
          },
        });
      return new Response('', { status: 404 });
    }
    calls.push({ url, opts });
    return remote();
  }
  const server = createServer(
    createCloud({ backendPort: 31311, readKey: async () => (configured ? fakeKey : ''), request }),
  );
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => {
    server.closeAllConnections();
    server.close();
  });
  const send = async (data, headers = credentials) => {
    const r = await fetch('http://127.0.0.1:' + server.address().port, {
      method: data ? 'POST' : 'GET',
      headers,
      body: JSON.stringify(data),
    });
    const text = await r.text();
    assert.ok(!text.includes(fakeKey));
    return { code: r.status, ...JSON.parse(text) };
  };
  return { send, calls };
}

test('智谱 GLM 请求仅含受控摘要和去除单号的问题，站内身份与密钥隔离', async (t) => {
  const { send, calls } = await fixture(t);
  assert.equal((await send()).configured, true);
  assert.equal((await send(sample)).reply, result.reply);
  assert.equal(calls.length, 1);
  const { url, opts } = calls[0];
  assert.equal(url, 'https://open.bigmodel.cn/api/paas/v4/chat/completions');
  assert.equal(opts.headers.authorization, 'Bearer ' + fakeKey);
  assert.doesNotMatch(opts.body, /isolated-session|secret-|12863547|13\.95|18\.27|hidden/);
  const request = JSON.parse(opts.body);
  assert.equal(request.model, 'glm-4.7-flash');
  assert.equal(JSON.parse(request.messages[1].content).facts.billVsQuote, '低');
});
test('未授权、越权订单、隐私问题、未同意时禁止外发', async (t) => {
  const { send, calls } = await fixture(t);
  assert.equal((await send(sample, {})).code, 401);
  assert.equal((await send({ ...sample, orderId: '42' })).code, 404);
  assert.equal((await send({ ...sample, consent: false })).mode, 'local');
  for (const question of ['请联系 13800001111', '验证码 3456', '从长安校区到友谊校区', 'sk-examplesecrettext']) {
    assert.equal((await send({ ...sample, question })).reason, 'private');
  }
  assert.equal(calls.length, 0);
});
test('未配密钥时不调用模型', async (t) => {
  const { send, calls } = await fixture(t, { configured: false });
  assert.equal((await send()).configured, false);
  assert.equal((await send(sample)).reason, 'missing');
  assert.equal(calls.length, 0);
});
test('平台失败、超时、捏造金额、空回复回退，不向前端透传错误内容', async (t) => {
  for (const [remote, reason] of [
    [() => new Response(fakeKey, { status: 401 }), 'key'],
    [() => new Response('', { status: 402 }), 'balance'],
    [() => new Response('', { status: 429 }), 'limit'],
    [
      () => {
        throw Error(fakeKey);
      },
      'offline',
    ],
    [() => Response.json({ error: { code: '1302' } }, { status: 429 }), 'rate'],
    [() => Response.json({ error: { code: 1305 } }, { status: 429 }), 'modelBusy'],
    [() => Response.json({ error: { code: '1308' } }, { status: 429 }), 'quota'],
    [
      () => {
        throw new DOMException('timeout', 'TimeoutError');
      },
      'timeout',
    ],
    [() => completion(' '), 'offline'],
    [() => completion(JSON.stringify({ ...result, reply: '已退款 999 元' })), 'invalid'],
  ]) {
    const { send } = await fixture(t, { remote });
    assert.equal((await send(sample)).reason, reason);
  }
});
test('限制同一账号的连续请求，允许普通路线询问', async (t) => {
  const { send, calls } = await fixture(t);
  for (let i = 0; i < 10; i++) assert.equal((await send({ ...sample, question: '司机绕路了吗' })).mode, 'cloud');
  assert.equal((await send(sample)).reason, 'limit');
  assert.equal(calls.length, 10);
});
