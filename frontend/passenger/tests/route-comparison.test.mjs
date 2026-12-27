import test from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const flush = () => new Promise((resolve) => setImmediate(resolve));

// 对比只做参考性请求，不接触主路线、主报价和真实网络。所有 Axios 请求都在内存适配器截获。
test('路线对比独立请求与切换清理', async (t) => {
  const vite = await createServer({
    root: fileURLToPath(new URL('../', import.meta.url)),
    configFile: false,
    envFile: false,
    resolve: { alias: { '@rh/api': fileURLToPath(new URL('../../packages/api/src/index.ts', import.meta.url)) } },
    server: { middlewareMode: true, hmr: false, ws: false, watch: null },
    optimizeDeps: { noDiscovery: true },
    logLevel: 'error',
  });
  t.after(() => vite.close());
  const comparison = await vite.ssrLoadModule('/src/routeComparison.ts');
  const { http } = await vite.ssrLoadModule('@rh/api');
  const { useRouteComparison, routeModeOptions, normalizeRouteMode, routeComparisonKey } = comparison;
  const originalStorage = globalThis.sessionStorage;
  globalThis.sessionStorage = { getItem: (key) => (key === 'ride.token' ? 'compare-token' : null) };
  t.after(() => {
    globalThis.sessionStorage = originalStorage;
  });

  const now = Date.parse('2027-01-01T00:00:00Z');
  const origin = { name: '起点', address: '', lng: '108.91', lat: '34.28' };
  const destination = { name: '终点', address: '', lng: '108.93', lat: '34.29' };
  const planFor = (routeId, distanceMeters, durationSeconds) => ({
    provider: 'AMAP',
    routeId,
    distanceMeters,
    durationSeconds,
    polyline: [
      [108.91, 34.28],
      [108.93, 34.29],
    ],
  });
  const mainRoute = planFor('main-route', 3520, 520);
  const mainQuote = {
    id: 'main-quote',
    amount: 12,
    routeId: 'main-route',
    carType: 'ECONOMY',
    expires_at: '2099-01-01T00:00:00Z',
  };
  const targetFor = (changes = {}) => ({
    mode: '0',
    disabled: false,
    origin,
    destination,
    via: [],
    city: 'XIAN',
    vehicle: 'ECONOMY',
    route: mainRoute,
    quote: mainQuote,
    ...changes,
  });

  await t.test('默认传输按模式规划并取参考价，主路线和主报价保持不变', async () => {
    assert.deepEqual(
      routeModeOptions.map((o) => o.mode),
      ['0', '13', '12'],
    );
    const requests = [];
    http.defaults.adapter = async (config) => {
      const body = config.data && JSON.parse(config.data);
      requests.push({
        url: config.url,
        method: config.method,
        params: config.params,
        body,
        key: config.headers.get('Idempotency-Key'),
        auth: config.headers.Authorization,
        cacheControl: config.headers.get('Cache-Control'),
      });
      const reply = (data) => ({ data, status: 200, config });
      if (config.url === '/api/route') {
        const strategy = config.params?.strategy;
        if (strategy === '0' || strategy == null) throw Error('默认模式不应为已选路线重复规划');
        return reply({
          code: '0',
          data: planFor('route-' + strategy, 3000 + Number(strategy), 300 + Number(strategy)),
        });
      }
      if (config.url === '/api/order/quote') {
        if (body.routeId === 'route-13')
          return reply({
            code: '0',
            data: {
              quoteId: 'quote-13',
              routeId: 'route-13',
              carType: 'ECONOMY',
              amountFen: 1810,
              expiresAt: '2099-01-01T00:00:00Z',
            },
          });
        if (body.routeId === 'route-12')
          return reply({
            code: '0',
            data: {
              quoteId: 'quote-12',
              routeId: 'route-12',
              carType: 'ECONOMY',
              amountFen: 1720,
              expiresAt: '2099-01-01T00:00:00Z',
            },
          });
      }
      throw Error('未预期的接口 ' + config.url);
    };
    const mainRouteRef = { value: mainRoute };
    const mainQuoteRef = { value: mainQuote };
    const target = targetFor({ route: mainRouteRef.value, quote: mainQuoteRef.value });
    const controller = useRouteComparison({ target: () => target, now: () => now });
    assert.equal(controller.rows.value.length, 0);
    await controller.compare();
    assert.equal(controller.comparing.value, false);
    assert.equal(controller.issue.value, '');
    assert.deepEqual(
      controller.rows.value.map((r) => r.mode),
      ['0', '13', '12'],
    );
    assert.deepEqual(
      controller.rows.value.map((r) => [r.label, r.routeId, r.distanceMeters, r.durationSeconds, r.amount]),
      [
        ['默认路线', 'main-route', 3520, 520, 12],
        ['尽量不走高速', 'route-13', 3013, 313, 18.1],
        ['躲避拥堵', 'route-12', 3012, 312, 17.2],
      ],
    );
    assert.ok(
      controller.rows.value.every((r) => !r.routeIssue && !r.priceIssue && r.expiresAt === '2099-01-01T00:00:00Z'),
    );
    const routeCalls = requests.filter((r) => r.url === '/api/route');
    assert.deepEqual(
      routeCalls.map((r) => r.params),
      [
        { originLng: 108.91, originLat: 34.28, destLng: 108.93, destLat: 34.29, strategy: '13' },
        { originLng: 108.91, originLat: 34.28, destLng: 108.93, destLat: 34.29, strategy: '12' },
      ],
    );
    assert.ok(routeCalls.every((r) => r.method === 'get'));
    const quoteCalls = requests.filter((r) => r.url === '/api/order/quote');
    assert.deepEqual(
      quoteCalls.map((r) => r.body),
      [
        { routeId: 'route-13', cityCode: 'XIAN', carType: 'ECONOMY' },
        { routeId: 'route-12', cityCode: 'XIAN', carType: 'ECONOMY' },
      ],
    );
    assert.ok(
      quoteCalls.every(
        (r) => r.method === 'post' && r.auth === 'Bearer compare-token' && r.cacheControl === 'no-store',
      ),
    );
    assert.equal(requests.length, 4);
    assert.equal(mainRouteRef.value, mainRoute, '对比读取主路线但不替换它');
    assert.equal(mainQuoteRef.value, mainQuote, '对比读取主报价但不替换它');
    assert.deepEqual(mainRouteRef.value, planFor('main-route', 3520, 520));
    assert.deepEqual(mainQuoteRef.value, { ...mainQuote });
  });

  await t.test('对比中重复触发复用任务，切车型清理旧回包并不再为旧选项发报价', async () => {
    const calls = [];
    const pending = [];
    const fake = {
      token: () => 'compare-token',
      planRoute: (request) => {
        calls.push({
          kind: 'plan',
          strategy: request.strategy,
          origin: request.origin.name,
          destination: request.destination.name,
        });
        const defer = Promise.withResolvers();
        pending.push({ kind: 'plan', strategy: request.strategy, defer });
        return defer.promise;
      },
      viaRoute: () => {
        throw Error('无途经点时不应拼接路线');
      },
      getQuote: (request) => {
        calls.push({
          kind: 'quote',
          routeId: request.routeId,
          carType: request.carType,
          cityCode: request.cityCode,
          token: request.token,
        });
        const defer = Promise.withResolvers();
        pending.push({ kind: 'quote', routeId: request.routeId, carType: request.carType, defer });
        return defer.promise;
      },
    };
    let target = targetFor();
    const controller = useRouteComparison({ target: () => target, transport: fake, now: () => now });
    const first = controller.compare();
    assert.equal(controller.comparing.value, true);
    assert.deepEqual(
      calls.map((c) => c.kind + ':' + c.strategy),
      ['plan:13', 'plan:12'],
    );
    assert.equal(calls[0].origin, '起点');
    assert.equal(calls[0].destination, '终点');
    const duplicate = controller.compare();
    assert.equal(duplicate, first, '进行中的对比只保留一个任务');
    assert.equal(calls.length, 2, '重复触发不新增请求');
    assert.equal(controller.rows.value.length, 0);

    // 用户切车型：组件 watcher 调 invalidate，旧行立即清空。
    target = targetFor({ vehicle: 'PREMIUM' });
    controller.invalidate();
    assert.equal(controller.comparing.value, false);
    assert.deepEqual(controller.rows.value, []);
    assert.equal(controller.issue.value, '');
    // 旧路线的回包迟到了，不能显示，也不能继续用新车型去套旧对比的报价。
    for (const item of pending.slice()) item.defer.resolve(planFor('stale-' + item.strategy, 4100, 410));
    pending.length = 0;
    await first;
    await flush();
    assert.deepEqual(controller.rows.value, [], '过期回包不能覆盖已经清空的对比');
    assert.equal(controller.comparing.value, false);
    assert.equal(calls.length, 2, '被废止的对比不再续发参考价请求');

    // 新车型重新发起对比：旧响应不能污染新结果。
    const current = controller.compare();
    assert.equal(controller.comparing.value, true);
    assert.deepEqual(
      calls.slice(2).map((c) => c.kind + ':' + (c.strategy || c.carType) + ':' + (c.routeId || '')),
      ['quote:PREMIUM:main-route', 'plan:13:', 'plan:12:'],
    );
    assert.equal(pending.length, 3);
    for (const item of pending.slice()) {
      if (item.kind === 'plan')
        item.defer.resolve(
          planFor('route-' + item.strategy, 3200 + Number(item.strategy), 320 + Number(item.strategy)),
        );
    }
    await flush();
    const quoteRequests = pending.filter((p) => p.kind === 'quote' && p.routeId !== 'main-route');
    assert.deepEqual(
      quoteRequests.map((p) => p.routeId + ':' + p.carType),
      ['route-13:PREMIUM', 'route-12:PREMIUM'],
    );
    for (const item of pending.filter((p) => p.kind === 'quote')) {
      const amountFen = { 'main-route': 2510, 'route-13': 2630, 'route-12': 2390 }[item.routeId];
      item.defer.resolve({
        quoteId: 'quote-' + item.routeId,
        routeId: item.routeId,
        carType: 'PREMIUM',
        amountFen,
        expiresAt: '2099-01-01T00:00:00Z',
      });
    }
    await current;
    await flush();
    assert.equal(controller.comparing.value, false);
    assert.deepEqual(
      controller.rows.value.map((r) => [r.mode, r.routeId, r.amount]),
      [
        ['0', 'main-route', 25.1],
        ['13', 'route-13', 26.3],
        ['12', 'route-12', 23.9],
      ],
    );
    assert.ok(
      controller.rows.value.every((r) => r.amount !== 41 && r.amount !== 18.1 && r.amount !== 17.2),
      '旧选项的金额没有留下',
    );
  });

  await t.test('切换模式立即清空旧行，新选中路线直接复用主快照并为其他模式独立询价', async () => {
    const calls = [];
    const fake = {
      token: () => 'compare-token',
      planRoute: (request) => {
        calls.push({ kind: 'plan', strategy: request.strategy });
        if (request.strategy === '0') return Promise.reject(Error('默认路线暂不可用'));
        return Promise.resolve(
          planFor('other-' + request.strategy, 3300 + Number(request.strategy), 330 + Number(request.strategy)),
        );
      },
      viaRoute: () => Promise.reject(Error('无途经点')),
      getQuote: ({ routeId, carType, cityCode, token }) => {
        calls.push({ kind: 'quote', routeId, carType, cityCode, token });
        if (routeId === 'other-12')
          return Promise.resolve({
            quoteId: 'cached-12',
            routeId,
            carType,
            amountFen: 1990,
            expiresAt: '2099-01-01T00:00:00Z',
          });
        if (routeId === 'other-13')
          return Promise.resolve({
            quoteId: 'cached-13',
            routeId,
            carType,
            amountFen: 2110,
            expiresAt: '2099-01-01T00:00:00Z',
          });
        throw Error('未预期的报价 ' + routeId);
      },
    };
    let target = targetFor();
    const controller = useRouteComparison({ target: () => target, transport: fake, now: () => now });
    await controller.compare();
    assert.equal(controller.rows.value[0].amount, 12, '第一次对比有主快照参考价');
    // 切换模式：父层同时换上该模式的主路线与主报价。
    target = targetFor({
      mode: '12',
      route: planFor('selected-12', 2900, 290),
      quote: {
        id: 'selected-quote',
        amount: 14.5,
        routeId: 'selected-12',
        carType: 'ECONOMY',
        expires_at: '2099-01-01T00:00:00Z',
      },
    });
    controller.invalidate();
    assert.deepEqual(controller.rows.value, [], '切换模式立即清除旧对比行');
    assert.equal(controller.comparing.value, false);
    calls.length = 0;
    await controller.compare();
    assert.deepEqual(
      controller.rows.value.map((r) => [r.mode, r.routeId, r.amount, r.routeIssue]),
      [
        ['0', '', null, '默认路线暂不可用'],
        ['13', 'other-13', 21.1, ''],
        ['12', 'selected-12', 14.5, ''],
      ],
    );
    assert.match(controller.rows.value[0].routeIssue, /暂不可用/);
    assert.equal(controller.rows.value[0].priceIssue, '', '路线失败时不进入报价环节');
    assert.equal(controller.rows.value[0].durationSeconds, null);
    // 选中模式直接复用主路线与仍有效的主报价，另外两个模式独立规划并只对成功路线询价。
    assert.deepEqual(
      calls.map((c) => c.kind + ':' + (c.strategy || c.routeId)),
      ['plan:0', 'plan:13', 'quote:other-13'],
    );
    assert.equal(calls.find((c) => c.kind === 'quote').token, 'compare-token');
    assert.equal(calls.find((c) => c.kind === 'quote').cityCode, 'XIAN');
  });

  await t.test('对比键只含影响规划与报价归属的选项，参考价过期后清金额保留时长', async () => {
    const base = targetFor();
    assert.equal(
      routeComparisonKey(base),
      routeComparisonKey({ ...base, disabled: true, quote: { ...mainQuote, amount: 99 } }),
    );
    assert.equal(routeComparisonKey(base), routeComparisonKey({ ...base, mode: 'unknown-mode' }));
    assert.notEqual(routeComparisonKey(base), routeComparisonKey({ ...base, mode: '13' }));
    assert.notEqual(routeComparisonKey(base), routeComparisonKey({ ...base, vehicle: 'PREMIUM' }));
    assert.notEqual(
      routeComparisonKey(base),
      routeComparisonKey({ ...base, destination: { ...destination, lng: '108.94' } }),
    );
    assert.notEqual(routeComparisonKey(base), routeComparisonKey({ ...base, via: [origin] }));
    assert.notEqual(
      routeComparisonKey(base),
      routeComparisonKey({ ...base, route: planFor('next-main-route', 3520, 520) }),
    );
    assert.equal(normalizeRouteMode('12'), '12');
    assert.equal(normalizeRouteMode('13'), '13');
    assert.equal(normalizeRouteMode(''), '0');

    // 主快照的报价已过期或与当前路线不符时，不能拿它当参考价，必须独立询价。
    const calls = [];
    const staleTargets = [
      targetFor({ quote: { ...mainQuote, expires_at: '2000-01-01T00:00:00Z' } }),
      targetFor({ quote: { ...mainQuote, routeId: 'other-route' } }),
      targetFor({ quote: { ...mainQuote, carType: 'PREMIUM' } }),
      targetFor({ quote: { ...mainQuote, amount: NaN } }),
    ];
    let currentTarget = staleTargets[0];
    const staleFake = {
      token: () => 'compare-token',
      planRoute: (request) => Promise.resolve(planFor('route-' + request.strategy, 3100, 310)),
      viaRoute: () => Promise.reject(Error('无途经点')),
      getQuote: (request) => {
        calls.push({ routeId: request.routeId, carType: request.carType });
        return Promise.resolve({
          quoteId: 'new-' + request.routeId,
          routeId: request.routeId,
          carType: request.carType,
          amountFen: 1650,
          expiresAt: '2099-01-01T00:00:00Z',
        });
      },
    };
    const staleController = useRouteComparison({ target: () => currentTarget, transport: staleFake, now: () => now });
    for (const candidate of staleTargets) {
      currentTarget = candidate;
      calls.length = 0;
      await staleController.compare();
      assert.deepEqual(
        staleController.rows.value.map((r) => r.amount),
        [16.5, 16.5, 16.5],
        '不得沿用失效主报价金额',
      );
      assert.equal(
        calls.filter((c) => c.routeId === 'main-route' && c.carType === 'ECONOMY').length,
        1,
        '当前模式重新独立取参考价',
      );
    }

    let clock = now;
    const fake = {
      token: () => 'compare-token',
      planRoute: (request) => {
        if (request.strategy === '13') return Promise.resolve(planFor('route-13', 3100, 310));
        return Promise.resolve(planFor('route-12', 3200, 320));
      },
      viaRoute: () => Promise.reject(Error('无途经点')),
      getQuote: ({ routeId, carType }) => {
        if (routeId === 'route-13')
          return Promise.resolve({
            quoteId: 'c13',
            routeId,
            carType,
            amountFen: 1880,
            expiresAt: '2027-01-01T00:00:10Z',
          });
        return Promise.resolve({
          quoteId: 'c12',
          routeId,
          carType,
          amountFen: 1930,
          expiresAt: '2027-01-01T00:00:30Z',
        });
      },
    };
    const controller = useRouteComparison({ target: () => targetFor(), transport: fake, now: () => clock });
    await controller.compare();
    assert.deepEqual(
      controller.rows.value.map((r) => r.amount),
      [12, 18.8, 19.3],
    );
    clock = Date.parse('2027-01-01T00:00:20Z');
    controller.expire();
    assert.deepEqual(
      controller.rows.value.map((r) => [r.mode, r.durationSeconds, r.amount, r.expiresAt, !!r.priceIssue]),
      [
        ['0', 520, 12, '2099-01-01T00:00:00Z', false],
        ['13', 310, null, null, true],
        ['12', 320, 19.3, '2027-01-01T00:00:30Z', false],
      ],
    );
    assert.match(controller.rows.value[1].priceIssue, /过期/);
  });
});
