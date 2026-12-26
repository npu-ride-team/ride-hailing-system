import test from 'node:test';
import assert from 'node:assert/strict';
import { buildTripPath, remainingLine } from '../src/services/tripPath.ts';

const start = { lng: 108.9, lat: 34.2 };
const end = { lng: 108.91, lat: 34.23 };
const a = [start.lng, start.lat],
  b = [end.lng, end.lat];

test('路线按累计距离插值，经过转角并精确落在订单起终点', () => {
  const corner = [end.lng, start.lat];
  const path = buildTripPath(start, end, [a, corner, b]);
  assert.equal(path.direct, false);
  assert.deepEqual(path.points, [a, corner, b]);
  assert.deepEqual(path.pointAt(0), start);
  assert.deepEqual(path.pointAt(1), end);
  assert.ok(Math.abs(path.lengthMeters - 4256) < 3);
  assert.equal(path.pointAt(0.5).lng, end.lng);
  assert.ok(Math.abs(path.pointAt(0.5).lat - 34.21086) < 0.00002);
});

test('矫正逆序线路，跳过异常与重复点，补齐端点且不改动原数组', () => {
  const p = [108.901, 34.2],
    q = [108.91, 34.229];
  const route = [q, q, null, [Infinity, 34], [181, 34], [108, -91], ['108', 34], [], p];
  const original = structuredClone(route);
  const path = buildTripPath(start, end, route);
  assert.deepEqual(path.points, [a, p, q, b]);
  assert.deepEqual(route, original);
});

test('无有效路线时沿直线行驶，进度越界时停在端点', () => {
  for (const route of [undefined, null, [], [[NaN, 34]], [a], [b, b], [a, b]]) {
    const path = buildTripPath(start, end, route);
    assert.equal(path.direct, true);
    assert.deepEqual(path.points, [a, b]);
    assert.deepEqual(path.pointAt(-1), start);
    assert.deepEqual(path.pointAt(NaN), start);
    assert.deepEqual(path.pointAt(2), end);
    assert.ok(Math.abs(path.pointAt(0.5).lat - 34.215) < 1e-9);
  }
});

test('重合端点保持静止，拒绝无效订单坐标', () => {
  const path = buildTripPath(start, start, [a, a]);
  assert.equal(path.lengthMeters, 0);
  assert.deepEqual(path.pointAt(0.5), start);
  assert.throws(() => buildTripPath(start, { lng: NaN, lat: 0 }, []), RangeError);
});

test('刷新后从途中位置继续，经过剩余途经点，不回起点重复计费', () => {
  const turn = [end.lng, start.lat],
    line = [a, turn, b];
  const whole = buildTripPath(start, end, line);
  for (const progress of [0.12, 0.27, 0.65, 0.99]) {
    const here = whole.pointAt(progress);
    const rest = buildTripPath(here, end, remainingLine(here, line, progress));
    assert.ok(Math.abs(whole.lengthMeters * (1 - progress) - rest.lengthMeters) < 1);
    assert.deepEqual(rest.pointAt(1), end);
  }
});
