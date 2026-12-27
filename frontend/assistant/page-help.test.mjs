import assert from 'node:assert/strict';
import test from 'node:test';
import { pageHelp } from '../../backend/src/main/resources/static/tang/page-help.js';
const paths = {
  ADMIN: [
    'pricing.html',
    'operations.html',
    'operations.html#report',
    'operations.html#health',
    'operations.html#map',
    'vehicles.html',
    'passengers.html',
    'orders.html',
    'admin/drivers/review',
    'admin/dispatch/monitor',
    'finance.html',
    'funds/#report',
    'lab.html',
  ],
  PASSENGER: [
    'passenger/',
    'passenger/track/12',
    'finance.html',
    'funds/#report',
    'funds/',
    'journey.html',
    'history.html',
    'guides.html',
    'account.html',
    'inbox.html',
  ],
  DRIVER: [
    'drivers-docs.html',
    'driver/workbench',
    'driver/cities',
    'driver/realtime',
    'driver/trip/pickup',
    'driver/trip/onboard',
    'finance.html',
    'funds/#report',
  ],
  GUEST: ['login.html'],
};
for (const [role, list] of Object.entries(paths))
  for (const path of list)
    test(role + ' ' + path, () => {
      const result = pageHelp('这页怎么用？', role, '/' + path);
      assert.ok(result.fields.length);
      for (const field of result.fields) {
        const answer = pageHelp(field + '是什么意思', role, '/' + path);
        assert.ok(answer?.text && !answer.fields, field);
      }
    });
test('管理员字段、运营统计和实时问题分流', () => {
  const ask = (q) => pageHelp(q, 'ADMIN', '/pricing.html');
  assert.match(ask('中心纬度怎么填').text, /高德/);
  assert.match(ask('半径是啥').text, /200/);
  assert.match(ask('城市运营状态是什么意思').text, /暂停运营/);
  assert.match(ask('怎么新增城市').text, /发布价格/);
  assert.match(ask('完单率怎么算').text, /下单量/);
  assert.equal(ask('今天成交额是多少'), undefined);
  assert.equal(pageHelp('新增城市怎么填', 'PASSENGER', '/passenger/'), undefined);
});
test('问候本地回答，保留订单和故障诊断', () => {
  assert.match(pageHelp('你好！', 'DRIVER', '/driver/cities').text, /运营城市/);
  for (const q of [
    '为什么我收不到订单',
    '这单差额怎么算',
    '订单号 123',
    '退款还没到账',
    '每公里多少钱',
    '为什么实际比预估价贵',
  ])
    assert.equal(pageHelp(q, 'DRIVER', '/driver/workbench'), undefined);
});
