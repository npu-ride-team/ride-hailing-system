import assert from 'node:assert/strict';

const cities = [
  { code: 'XIAN', name: '西安', lng: 108.94, lat: 34.26, radius: 45000, enabled: true, archived: false },
  { code: 'CHENGDU', name: '成都', lng: 104.07, lat: 30.66, radius: 45000, enabled: true, archived: false },
];

function supply(area, { idle, removeEast }) {
  const cell = (east, north, waiting, idle, busy) => ({
    east,
    north,
    waiting,
    idle,
    busy,
    lng: area.lng + east / (111.32 * Math.cos((area.lat * Math.PI) / 180)),
    lat: area.lat + north / 111.32,
  });
  const cells = [cell(0, 0, 12, idle, 3), cell(0, 9, 2, 3, 2)];
  if (!removeEast) cells.push(cell(2, 0, 3, 7, 1));
  if (idle !== 1) cells.reverse();
  return { area, cells, asOf: new Date().toISOString(), excludedOrders: 1, excludedDrivers: 2 };
}

function board(area, { batch }) {
  const id = (area.code === 'XIAN' ? 8100 : 9200) + batch;
  const order = (id, status, minutes) => ({
    id,
    status,
    updated_at: new Date(Date.now() - minutes * 60000).toISOString(),
  });
  return {
    summary: { total: 40 + batch, matched: 30, paid: 660, unpaid: 2 },
    feed: [order(id, 'IN_PROGRESS', 1)],
    warnings: [order(id + 100, 'WAITING', 8)],
  };
}

async function mockCityData(page, state, baseMap) {
  await page.route(
    (url) => url.pathname === '/api/pricing/cities',
    (route) => route.fulfill({ json: cities }),
  );
  for (const [path, data, failure] of [
    ['/api/operations/supply', supply, 'failSupply'],
    ['/api/travel/board', board, 'failBoard'],
  ]) {
    await page.route(
      (url) => url.pathname === path,
      async (route) => {
        const city = new URL(route.request().url()).searchParams.get('city');
        const area = cities.find((c) => c.code === city);
        if (!area || route.request().method() !== 'GET') return route.abort();
        const response = state[failure]
          ? { status: 503, json: { message: '暂时无法加载，请重试' } }
          : { json: data(area, state) };
        await state.pending?.(city, path);
        return route.fulfill(response);
      },
    );
  }
  // 先点选区域，再让底图加载失败，验证回落时重绘网格不丢选区。
  await page.route(
    (url) => url.pathname === '/personal-map.js',
    async (route) => {
      await baseMap.promise;
      if (new URL(route.request().url()).searchParams.has('retry')) {
        // 重试时仅提供本页调用的底图接口，保持测试完全离线。
        return route.fulfill({
          contentType: 'application/javascript',
          body: `export async function loadAmap() {
            return {
              Map: class {
                add(tiles) {
                  const host = document.getElementById('baseMap');
                  for (const tile of tiles) host.append(tile.button);
                }
                remove(tiles) { for (const tile of tiles) tile.button.remove(); }
                setFitView() {}
                setZoomAndCenter() {}
                resize() {}
              },
              Polygon: class {
                button = document.createElement('button');
                on(type, action) { this.button.addEventListener(type, action); }
                setOptions(style) { this.button.dataset.stroke = style.strokeWeight; }
              }
            };
          }`,
        });
      }
      return route.fulfill({ status: 503 });
    },
  );
}

async function exercise(page, state, baseMap, shot) {
  const wait = (selector, text) => page.locator(selector).filter({ hasText: text }).waitFor();
  const rows = page.locator('#hotspots button');
  const center = rows.filter({ hasText: '中心区' });
  const east = rows.filter({ hasText: '东2 km' });
  async function selected(row, idle) {
    await row.and(page.locator('.selected[aria-pressed=true]')).waitFor();
    assert.equal(await page.locator('#hotspots button.selected').count(), 1);
    assert.equal(await page.locator('#hotspots button[aria-pressed=true]').count(), 1);
    await wait('#mapLegend', '空闲 ' + idle);
    await wait('#mapLegend', row === center ? '中心区' : '东2 km');
  }
  async function cleared() {
    assert.equal(await page.locator('#hotspots button:is(.selected, [aria-pressed=true])').count(), 0);
    assert.doesNotMatch(await page.textContent('#mapLegend'), /中心区|东2 km/);
  }
  async function ready() {
    await wait('#liveTime', state.failSupply ? '供需更新失败' : '每 10 秒');
    await wait('#boardStatus', state.failBoard ? '订单更新失败' : '订单更新于');
    await page.waitForSelector('#mapReload:enabled');
  }
  async function refresh(changes) {
    Object.assign(state, changes);
    await page.click('#mapReload');
    await ready();
  }
  async function orders(id, total) {
    await wait('#cityMetrics', String(total));
    await wait('#cityFeed', '#' + id);
    await wait('#cityWarnings', '#' + (id + 100));
  }
  async function emptyCity() {
    await cleared();
    assert.equal(await rows.count(), 0);
    assert.equal(await page.locator('#geoGrid button').count(), 0);
    assert.doesNotMatch(await page.textContent('#cityMetrics'), /44|660/);
    assert.doesNotMatch(await page.textContent('#cityFeed'), /#81\d+/);
    assert.doesNotMatch(await page.textContent('#cityWarnings'), /#82\d+/);
    assert.doesNotMatch(await page.textContent('#regionHelp'), /西安/);
    assert.doesNotMatch(await page.textContent('#geoTotals'), /等单 14|空闲 7/);
  }

  await center.click();
  await selected(center, 1);
  baseMap.resolve();
  await wait('#geoNote', '高德底图暂不可用');
  await ready();
  await selected(center, 1);
  assert.equal(await rows.count(), 3);
  assert.equal(await page.locator('#geoGrid button').count(), 3);
  const north = page.locator('#geoGrid button[aria-label*="北9 km"]');
  await north.click();
  assert.ok(
    await north.evaluate((node) => node.clientWidth >= 32 && node.scrollWidth <= node.clientWidth),
    '远处选中的网格必须能完整显示负数',
  );
  await center.click();
  await page.click('#projection');
  await page.waitForSelector('body.projecting #map');
  await selected(center, 1);
  await shot(page, 'supply-projecting');
  await page.click('#projection');
  await page.waitForSelector('body:not(.projecting) #map');
  await selected(center, 1);
  await page.selectOption('#mapLayer', 'idle');
  await wait('#regionHelp', '空闲运力');
  await selected(center, 1);
  assert.match(await rows.first().innerText(), /东2 km/);
  await refresh({ idle: 9, batch: 2 });
  await selected(center, 9);
  assert.match(await rows.first().innerText(), /中心区/);
  await orders(8102, 42);
  await wait('#warningCount', '1 条预警');
  await page.click('#warningCount');
  await page.waitForSelector('#warningTitle:focus');
  assert.equal(await page.getAttribute('#cityWarnings a', 'href'), '/history.html?orderId=8202#detail');
  await page.evaluate(() => window.scrollTo(0, 0));
  await shot(page, 'supply-selected');
  await page.setViewportSize({ width: 390, height: 844 });
  await page.waitForFunction(() => innerWidth === 390 && document.documentElement.scrollWidth <= innerWidth);
  await shot(page, 'supply-selected-mobile');
  await page.setViewportSize({ width: 1280, height: 800 });

  await page.locator('#geoGrid button[aria-label*="东2 km"]').click();
  await selected(east, 7);
  await page.click('#clearRegion');
  await cleared();
  await east.click();
  await selected(east, 7);
  await refresh({ removeEast: true });
  assert.equal(await east.count(), 0);
  await cleared();

  await center.click();
  const ordersPanel = page.locator('#cityMetrics, #cityFeed, #cityWarnings');
  const lastOrders = await ordersPanel.allTextContents();
  await refresh({ idle: 4, batch: 3, failBoard: true });
  await selected(center, 4);
  assert.deepEqual(await ordersPanel.allTextContents(), lastOrders);
  const lastSupply = await rows.allTextContents();
  await refresh({ idle: 6, batch: 4, failBoard: false, failSupply: true });
  await orders(8104, 44);
  await selected(center, 4);
  assert.deepEqual(await rows.allTextContents(), lastSupply);
  await shot(page, 'supply-partial-failure');

  // 两城都有中心区。切换后即使新请求仍挂起或失败，也不能沿用上一城的订单或选区。
  const release = Promise.withResolvers();
  state.pending = () => release.promise;
  state.failBoard = true;
  try {
    await Promise.all([
      page.waitForRequest((request) => new URL(request.url()).searchParams.get('city') === 'CHENGDU'),
      page.selectOption('#mapCity', 'CHENGDU'),
    ]);
    assert.ok(await page.isDisabled('#mapReload'));
    await emptyCity();
  } finally {
    release.resolve();
    delete state.pending;
  }
  await ready();
  await emptyCity();
  await refresh({ idle: 2, removeEast: false, failBoard: false, failSupply: false });
  await wait('#regionHelp', '成都');
  await orders(9204, 44);
  await center.waitFor();
  await cleared();

  // 只挂起供需，订单看板应该在供需返回之前完成更新。
  const slow = Promise.withResolvers();
  state.pending = (_, path) => (path === '/api/operations/supply' ? slow.promise : undefined);
  state.batch = 5;
  state.idle = 5;
  try {
    await page.click('#mapReload');
    await orders(9205, 45);
    assert.ok(await page.isDisabled('#mapReload'));
    assert.match(await center.innerText(), /空闲 2/);
  } finally {
    slow.resolve();
    delete state.pending;
  }
  await ready();
  await center.click();
  await selected(center, 5);

  // 成都两份响应都比西安晚到，旧响应不能回写订单、供需或选区。
  const late = Promise.withResolvers();
  state.pending = (city) => (city === 'CHENGDU' ? late.promise : undefined);
  const oldRequest = (path) =>
    page.waitForRequest((request) => {
      const url = new URL(request.url());
      return url.pathname === path && url.searchParams.get('city') === 'CHENGDU';
    });
  let oldSupply, oldBoard;
  try {
    [oldSupply, oldBoard] = await Promise.all([
      oldRequest('/api/operations/supply'),
      oldRequest('/api/travel/board'),
      page.click('#mapReload'),
    ]);
    assert.ok(await page.isDisabled('#mapReload'));
    state.batch = 6;
    state.idle = 8;
    await page.selectOption('#mapCity', 'XIAN');
    await ready();
    await wait('#regionHelp', '西安');
    await orders(8106, 46);
    await cleared();
    await center.click();
    await selected(center, 8);
  } finally {
    late.resolve();
    delete state.pending;
  }
  for (const request of [oldSupply, oldBoard]) {
    const response = await request.response();
    if (response) await response.finished();
    else assert.match(request.failure()?.errorText || '', /ERR_ABORTED/);
  }
  await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  assert.equal(await page.inputValue('#mapCity'), 'XIAN');
  assert.match(await page.innerText('#regionHelp'), /西安/);
  assert.match(await page.innerText('#cityFeed'), /#8106/);
  assert.match(await page.innerText('#cityWarnings'), /#8206/);
  assert.match(await page.innerText('#mapLegend'), /空闲 8/);
  assert.equal(await center.getAttribute('aria-pressed'), 'true');

  // 不触发手动刷新，等待下一次真实轮询。区域仍有焦点，数值由本轮快照提供。
  await center.focus();
  state.idle = 11;
  await selected(center, 11);
  assert.ok(await center.evaluate((node) => node === document.activeElement));
  await page.click('#switchMap');
  await page.waitForSelector('#baseMap button[data-stroke="3"]');
  await selected(center, 11);
  await page.locator('#baseMap button').nth(1).click();
  await selected(east, 7);
  await page.click('#switchMap');
  await selected(east, 7);
  await page.waitForSelector('#geoGrid button.selected[aria-pressed="true"]');
}

export async function verifySupplyFlow({ page, url, login, adminPassword, shot }) {
  const p = await page(url);
  const baseMap = Promise.withResolvers();
  const state = { idle: 1, batch: 1 };
  try {
    await p.goto(url);
    await p.waitForSelector('#accessForm');
    await login(p, 'admin', adminPassword);
    await p.waitForSelector('#appHeader #logout');
    await mockCityData(p, state, baseMap);
    await p.goto(url + '/operations.html#map', { waitUntil: 'domcontentloaded' });
    await exercise(p, state, baseMap, shot);
    console.log('PASS 供需地图选区保持与清除、底图回落、订单与供需独立刷新及跨城隔离');
  } finally {
    baseMap.resolve();
    await p.close();
  }
}
