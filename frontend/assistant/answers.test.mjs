import assert from 'node:assert/strict';
import test from 'node:test';
import { answer, intent, recommend } from '../../backend/src/main/resources/static/tang/answers.js';

test('本地分类、口语和关联追问', () => {
  for (const [q, expected] of Object.entries({
    这趟花了几块: 'fare',
    师傅是不是走错路了: 'route',
    钱退到哪了: 'refund',
    一公里多少钱: 'rule',
    实付跟预估差多少: 'gap',
    这单付了没: 'pay',
    注册司机: 'verify',
    怎么撤回这单: 'cancel',
    如何找人工客服: 'human',
    天气怎么样: undefined,
  }))
    assert.equal(intent(q), expected, q);
  assert.equal(intent('那为什么？', 'gap'), 'gap');
});
test('推荐随业务阶段、操作和角色调整', () => {
  const top = (state, events = []) => recommend('/history.html', 'PASSENGER', { status: state }, events, 0);
  assert.equal(new Set(top('PAID')).size, 4);
  assert.notDeepEqual(top('PAID'), top('WAITING'));
  assert.notDeepEqual(top('PAID'), top('PAID', ['route']));
  assert.ok(recommend('/driver/workbench', 'DRIVER', null, [], 0).some((q) => q.includes('运营城市')));
});
test('旧订单只使用锁定版本，申诉改价与原规则计算分开列示', async () => {
  const calls = [];
  const api = async (p) => {
    calls.push(p);
    if (p === '/order-history/8')
      return {
        order: { status: 'PAID', actualKm: 5, actualMinutes: 15, quoteAmount: 18, billId: 'a', billAmount: 13 },
      };
    if (p === '/journeys/8')
      return {
        rule: { vehicle_type: 'ECONOMY', version: 3 },
        calculation: { base: 10, includedKm: 3, mileage: 4, time: 0, total: 14 },
      };
    throw Error('不应取现行价格');
  };
  const result = await answer({ query: '怎么扣了这么多', id: '8', role: 'PASSENGER', api });
  assert.ok(result.source.includes('v3'));
  assert.deepEqual(result.rows.slice(-2), [
    ['按原规则计算', '¥14.00'],
    ['最终账单', '¥13.00'],
  ]);
  assert.deepEqual(calls, ['/order-history/8', '/journeys/8']);
});
test('访客和无权订单不继续取账单', async () => {
  const api = async (p) => {
    assert.equal(p, '/order-history/17');
    throw Error('权限不足');
  };
  assert.match((await answer({ query: '车费', role: 'GUEST', api })).text, /登录/);
  await assert.rejects(answer({ query: '车费', role: 'PASSENGER', id: '17', api }), /权限不足/);
});

test('城市运营状态兼容旧名称，与订单状态分开解释', async () => {
  for (const query of ['城市总开关是什么意思', '城市运营状态怎么选']) {
    const result = await answer({ query, role: 'ADMIN', id: '10' });
    assert.match(result.text, /正常运营/);
    assert.match(result.text, /暂停运营/);
    assert.equal(result.links[0][1], '/pricing.html');
  }
});
