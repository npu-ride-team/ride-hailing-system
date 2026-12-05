/**
 * 契约替身（A/B/D）—— 仅用于 C 侧独立联调，**不是交付物**。
 *
 * 为什么需要它：C 的派单要调用 A 的接单、B 的资格、D 的开城，而这三方在 D7 前不一定可用。
 * 替身必须与 service-catalog 的字段/错误码完全一致，否则"Mock 跑通、真服务对不上"。
 *
 * 运行：npm install && npm start   （默认 :18080）
 * 重置：curl -X POST localhost:18080/__mock__/reset
 * 造单：curl -X POST localhost:18080/__mock__/order -H 'content-type: application/json' -d '{}'
 */

import express from 'express';

const PORT = Number(process.env.PORT || 18080);
const DISPATCH_URL = process.env.DISPATCH_URL || 'http://localhost:8093';
const INTERNAL_TOKEN = process.env.RH_INTERNAL_TOKEN || 'rh-dev-internal-token-change-me';

const app = express();
app.use(express.json({ limit: '256kb' }));

// ---------------------------------------------------------------- 状态

const STATUS = {
  1: { name: '待接单', code: 'CREATED' },
  2: { name: '司机接单', code: 'ACCEPTED' },
  3: { name: '去接乘客', code: 'PICKING_UP' },
  4: { name: '到达起点', code: 'ARRIVED_PICKUP' },
  5: { name: '行程中', code: 'IN_TRIP' },
  6: { name: '到达终点', code: 'ARRIVED_DEST' },
  7: { name: '发起收款', code: 'PAY_REQUESTED' },
  8: { name: '支付完成', code: 'PAID' },
  9: { name: '已取消', code: 'CANCELLED' },
};

const DRIVER_SEED = {
  D001: { status: 'APPROVED', disabled: false, carId: 'car_001', plateNo: '京A12345', carType: 'ECONOMY', cities: ['110100', '310100', '610100'], version: 3 },
  D002: { status: 'UNSUBMITTED', disabled: false, carId: null, plateNo: null, carType: null, cities: [], version: 1 },
  D003: { status: 'PENDING', disabled: false, carId: null, plateNo: null, carType: 'ECONOMY', cities: ['110100'], version: 1 },
  D004: { status: 'APPROVED', disabled: true, carId: 'car_004', plateNo: '京A67890', carType: 'ECONOMY', cities: ['110100'], version: 2 },
  D005: { status: 'APPROVED', disabled: false, carId: null, plateNo: null, carType: 'ECONOMY', cities: ['110100'], version: 2 },
  D006: { status: 'APPROVED', disabled: false, carId: 'car_006', plateNo: '京A54321', carType: 'ECONOMY', cities: ['110100', '610100'], version: 1 },
};

const CITY_SEED = [
  { cityCode: '110100', name: '北京市', opened: true, ruleVersion: 'r-2026-11', carTypes: ['ECONOMY', 'PREMIUM'], centerLng: 116.397428, centerLat: 39.90923 },
  { cityCode: '310100', name: '上海市', opened: true, ruleVersion: 'r-2026-11', carTypes: ['ECONOMY'], centerLng: 121.473701, centerLat: 31.230416 },
  { cityCode: '330100', name: '杭州市', opened: true, ruleVersion: 'r-2026-11', carTypes: ['PREMIUM'], centerLng: 120.15507, centerLat: 30.274084 },
  { cityCode: '440300', name: '深圳市', opened: false, ruleVersion: null, carTypes: [], centerLng: 114.057868, centerLat: 22.543099 },
  { cityCode: '610100', name: '西安市', opened: true, ruleVersion: 'r-2026-11', carTypes: ['ECONOMY', 'PREMIUM'], centerLng: 108.940174, centerLat: 34.341568 },
];

const state = {
  drivers: structuredClone(DRIVER_SEED),
  cities: structuredClone(CITY_SEED),
  orders: new Map(),
  scenario: {},
  stats: { D001: { acceptedCount: 6, cancelledCount: 1, completedCount: 5, incomeFen: 18600, refundedFen: 0 } },
  seq: 1000,
};

function ok(res, data, extra = {}) {
  res.json({ code: '0', message: 'ok', data, traceId: 'mock', requestId: `mock_${Date.now()}`, timestamp: new Date().toISOString(), ...extra });
}

function fail(res, httpStatus, code, message, data = null) {
  res.status(httpStatus).json({ code, message, data });
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function nowIso() {
  return new Date(Date.now() + 8 * 3600_000).toISOString().replace('Z', '+08:00');
}

/** 球面距离（米）—— 造单时按真实坐标算里程，避免"1 公里的两点报价 5.3 公里"。 */
function haversineMeters(lng1, lat1, lng2, lat2) {
  const R = 6371000;
  const toRad = (d) => (d * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLng = toRad(lng2 - lng1);
  const a = Math.sin(dLat / 2) ** 2
    + Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLng / 2) ** 2;
  return Math.round(2 * R * Math.asin(Math.sqrt(a)));
}

/** 场景开关：?scenario=xx 或 POST /__mock__/scenario {name,value} */
function scenarioOf(req, name) {
  return req.query.scenario || state.scenario[name] || state.scenario['*'] || null;
}

async function applyScenario(req, res, name) {
  const scenario = scenarioOf(req, name);
  if (!scenario) return false;
  if (scenario === 'slow') {
    await delay(6000);
    fail(res, 504, 'UPSTREAM_TIMEOUT', '依赖服务（order-service）响应超时，请稍后重试');
    return true;
  }
  if (scenario === 'timeout') {
    await delay(35_000);
    fail(res, 504, 'UPSTREAM_TIMEOUT', '依赖服务响应超时');
    return true;
  }
  if (scenario === '503') {
    fail(res, 503, 'UPSTREAM_UNAVAILABLE', '依赖服务暂时不可用，请稍后重试');
    return true;
  }
  return false;
}

// ---------------------------------------------------------------- 健康与工具

app.get('/health', (req, res) => res.json({ status: 'UP', service: 'contract-mock' }));

app.post('/__mock__/reset', (req, res) => {
  state.drivers = structuredClone(DRIVER_SEED);
  state.cities = structuredClone(CITY_SEED);
  state.orders.clear();
  state.scenario = {};
  state.seq = 1000;
  res.json({ ok: true });
});

app.post('/__mock__/scenario', (req, res) => {
  const { name = '*', value = null } = req.body || {};
  if (value) state.scenario[name] = value;
  else delete state.scenario[name];
  res.json({ ok: true, scenario: state.scenario });
});

app.get('/__mock__/state', (req, res) => {
  res.json({
    orders: [...state.orders.values()],
    scenario: state.scenario,
    drivers: state.drivers,
  });
});

// ---------------------------------------------------------------- B：资格

app.get('/internal/v1/drivers/:driverId/qualification', async (req, res) => {
  if (await applyScenario(req, res, 'user')) return;
  const driver = state.drivers[req.params.driverId];
  if (!driver) {
    return fail(res, 404, 'RESOURCE_NOT_FOUND', '未找到司机资质');
  }
  ok(res, {
    driverId: req.params.driverId,
    status: driver.status,
    qualificationStatus: driver.status,
    disabled: driver.disabled,
    carId: driver.carId,
    plateNo: driver.plateNo,
    carType: driver.carType,
    operableCityCodes: driver.cities,
    version: driver.version,
  });
});

app.post('/internal/v1/drivers/qualifications:batch', async (req, res) => {
  if (await applyScenario(req, res, 'user')) return;
  const ids = (req.body && req.body.driverIds) || [];
  ok(res, ids.map((id) => {
    const d = state.drivers[id];
    return {
      driverId: id,
      status: d ? d.status : 'UNSUBMITTED',
      disabled: d ? d.disabled : false,
      carId: d ? d.carId : null,
      carType: d ? d.carType : null,
      operableCityCodes: d ? d.cities : [],
      version: d ? d.version : 0,
    };
  }));
});

// ---------------------------------------------------------------- D：开城与价格

app.get('/internal/v1/cities/:cityCode/availability', async (req, res) => {
  if (await applyScenario(req, res, 'pricing')) return;
  const city = state.cities.find((c) => c.cityCode === req.params.cityCode);
  if (!city) {
    return fail(res, 404, 'RESOURCE_NOT_FOUND', '未找到该城市');
  }
  ok(res, city);
});

app.get('/api/cities', async (req, res) => {
  if (await applyScenario(req, res, 'pricing')) return;
  ok(res, state.cities.filter((c) => c.opened));
});

app.get('/api/forecast-price', async (req, res) => {
  if (await applyScenario(req, res, 'pricing')) return;
  const distanceMeters = Number(req.query.distanceMeters || 5320);
  const estimatedAmountFen = 1200 + Math.round(distanceMeters / 1000) * 220;
  ok(res, {
    quoteId: `q_${Date.now()}`,
    routeId: req.query.routeId || `rt_${Date.now()}`,
    distanceMeters,
    durationSeconds: Math.round(distanceMeters / 4.2),
    estimatedAmountFen,
    ruleVersion: 'r-2026-11',
    expiresAt: nowIso(),
  });
});

app.get('/internal/v1/stats/driver-today', async (req, res) => {
  if (await applyScenario(req, res, 'pricing')) return;
  const driverId = req.query.driverId;
  const stat = state.stats[driverId] || { acceptedCount: 0, cancelledCount: 0, completedCount: 0, incomeFen: 0, refundedFen: 0 };
  ok(res, stat);
});

// ---------------------------------------------------------------- A：订单

function toBrief(order) {
  const meta = STATUS[order.status] || { name: '未知', code: 'UNKNOWN' };
  return { ...order, statusCode: meta.code, statusName: meta.name };
}

app.get('/api/order/current', async (req, res) => {
  if (await applyScenario(req, res, 'order')) return;
  const driverId = req.header('X-Dev-User-Id') || req.header('X-Auth-User-Id');
  const order = [...state.orders.values()].find(
    (o) => o.driverId === driverId && o.status >= 2 && o.status <= 7,
  );
  ok(res, order ? toBrief(order) : null);
});

app.get('/api/order/:orderId', async (req, res) => {
  if (await applyScenario(req, res, 'order')) return;
  const order = state.orders.get(req.params.orderId);
  if (!order) return fail(res, 404, 'ORDER_NOT_FOUND', '订单不存在');
  ok(res, toBrief(order));
});

app.get('/api/order/:orderId/actions', async (req, res) => {
  const order = state.orders.get(req.params.orderId);
  if (!order) return fail(res, 404, 'ORDER_NOT_FOUND', '订单不存在');
  const table = {
    1: ['ACCEPT', 'CANCEL'],
    2: ['DEPART_PICKUP', 'CANCEL'],
    3: ['ARRIVE_PICKUP', 'CANCEL'],
    4: ['BOARD', 'CANCEL'],
    5: ['ARRIVE_DEST'],
    6: ['REQUEST_PAY'],
    7: ['PAY_SUCCESS'],
    8: [],
    9: [],
  };
  ok(res, (table[order.status] || []).map((action) => ({ action, allowed: true, reason: null })));
});

app.put('/api/order', async (req, res) => {
  if (await applyScenario(req, res, 'order')) return;

  const { orderId, action, expectedVersion } = req.body || {};
  const driverId = req.header('X-Dev-User-Id') || req.header('X-Auth-User-Id');
  const order = state.orders.get(orderId);
  if (!order) return fail(res, 404, 'ORDER_NOT_FOUND', '订单不存在');

  // 版本冲突
  if (expectedVersion !== undefined && expectedVersion !== null && Number(expectedVersion) !== order.version) {
    return fail(res, 409, 'VERSION_CONFLICT', '订单已被更新，请刷新后重试', {
      currentStatus: order.status,
      currentVersion: order.version,
    });
  }

  const transitions = {
    ACCEPT: { from: [1], to: 2 },
    DEPART_PICKUP: { from: [2], to: 3 },
    ARRIVE_PICKUP: { from: [3], to: 4 },
    BOARD: { from: [4], to: 5 },
    ARRIVE_DEST: { from: [5], to: 6 },
    REQUEST_PAY: { from: [6], to: 7 },
    PAY_SUCCESS: { from: [6, 7], to: 8 },
    CANCEL: { from: [1, 2, 3, 4], to: 9 },
  };
  const rule = transitions[action];
  if (!rule) return fail(res, 400, 'INVALID_PARAM', '不支持的动作 ' + action);

  if (action === 'ACCEPT') {
    if (order.driverId && order.driverId !== driverId) {
      return fail(res, 409, 'ORDER_ALREADY_ACCEPTED', '该订单已被其他司机接单', {
        currentStatus: order.status,
        currentVersion: order.version,
        driverId: order.driverId,
      });
    }
  }

  if (!rule.from.includes(order.status)) {
    return fail(res, 409, 'ORDER_STATE_CONFLICT', '订单当前状态不支持该操作', {
      currentStatus: order.status,
      currentVersion: order.version,
    });
  }

  order.status = rule.to;
  order.version += 1;
  if (action === 'ACCEPT') order.driverId = driverId;
  if (rule.to === 8) order.paidAt = nowIso();

  ok(res, toBrief(order));

  // 关键联动：接单成功 / 取消 / 支付完成都要通知 C 停派或释放司机（G1）
  const reason = { ACCEPT: 'ACCEPTED', CANCEL: 'CANCELLED', PAY_SUCCESS: 'COMPLETED' }[action];
  if (reason) {
    void notifyDispatchStopped(orderId, reason);
  }
});

async function notifyDispatchStopped(orderId, reason) {
  try {
    const url = `${DISPATCH_URL}/internal/v1/dispatch/tasks/${encodeURIComponent(orderId)}?reason=${reason}`;
    const response = await fetch(url, {
      method: 'DELETE',
      headers: { 'X-Internal-Token': INTERNAL_TOKEN },
    });
    if (!response.ok) {
      console.warn(`[mock] 通知 C 停派失败 ${response.status} orderId=${orderId} reason=${reason}`);
    } else {
      console.log(`[mock] 已通知 C 停派 orderId=${orderId} reason=${reason}`);
    }
  } catch (error) {
    console.warn('[mock] 通知 C 停派异常', error.message);
  }
}

// ---------------------------------------------------------------- 造单：触发 C 的派单

app.post('/__mock__/order', async (req, res) => {
  const body = req.body || {};
  const orderId = body.orderId || `o_${++state.seq}`;
  const cityCode = body.cityCode || '110100';

  const originLng = Number(body.originLng ?? 116.461235);
  const originLat = Number(body.originLat ?? 39.908692);
  // 未指定终点时，在上车点东南方向约 1.3km 处生成目的地（跟随城市，不会落到别的城市）
  const destLng = Number(body.destLng ?? originLng + 0.0087);
  const destLat = Number(body.destLat ?? originLat + 0.0095);

  const distanceMeters = body.distanceMeters || haversineMeters(originLng, originLat, destLng, destLat);
  const durationSeconds = body.durationSeconds || Math.max(300, Math.round(distanceMeters / 4.2));
  const estimatedAmountFen = body.estimatedAmountFen
    || 1200 + Math.round(distanceMeters / 1000) * 220;

  const order = {
    orderId,
    orderNo: `NO${Date.now()}`,
    status: 1,
    version: 1,
    passengerId: body.passengerId || 'P001',
    driverId: null,
    cityCode,
    originAddress: body.originAddress || '司机当前位置附近',
    destAddress: body.destAddress || '模拟目的地',
    originLng,
    originLat,
    destLng,
    destLat,
    distanceMeters,
    durationSeconds,
    estimatedAmountFen,
    createdAt: nowIso(),
  };
  state.orders.set(orderId, order);

  let dispatch = { attempted: false };
  if (body.dispatch !== false) {
    dispatch = await triggerDispatch(order);
  }

  ok(res, { order: toBrief(order), dispatch });
});

async function triggerDispatch(order) {
  try {
    const response = await fetch(`${DISPATCH_URL}/internal/v1/dispatch/tasks`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', 'X-Internal-Token': INTERNAL_TOKEN },
      body: JSON.stringify({
        orderId: order.orderId,
        bizVersion: order.version,
        cityCode: order.cityCode,
        passengerId: order.passengerId,
        pickupLng: Number(order.originLng),
        pickupLat: Number(order.originLat),
        pickupAddress: order.originAddress,
        destLng: Number(order.destLng),
        destLat: Number(order.destLat),
        destAddress: order.destAddress,
        distanceMeters: order.distanceMeters,
        durationSeconds: order.durationSeconds,
        estimatedAmountFen: order.estimatedAmountFen,
      }),
    });
    const payload = await response.json().catch(() => ({}));
    return { attempted: true, status: response.status, body: payload };
  } catch (error) {
    return { attempted: true, error: error.message };
  }
}

// ---------------------------------------------------------------- 启动

app.listen(PORT, () => {
  console.log(`[contract-mock] listening on http://localhost:${PORT}`);
  console.log(`[contract-mock] dispatch = ${DISPATCH_URL}`);
  console.log('[contract-mock] 造单：curl -X POST localhost:18080/__mock__/order -H "content-type: application/json" -d "{}"');
});
