import test from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { createRenderer } from 'vue';
import { createServer } from 'vite';

const flush = () => new Promise((resolve) => setImmediate(resolve));

// 只挂载组合函数并在内存截获 Axios；用可控的 window 定时器验证防抖与中文组合。
test('乘客地点联想防抖、组合输入、回车按钮去重与大学地标预览', async (t) => {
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
  const { useMapTrip, isLandmarkPlace, entranceKeyword, filterEntrances, entranceRadiusMeters, searchDebounceMs } =
    await vite.ssrLoadModule('/src/useMapTrip.ts');
  const { http } = await vite.ssrLoadModule('@rh/api');
  const originalWindow = globalThis.window;
  const originalSession = globalThis.sessionStorage;
  let nextTimer = 1;
  const timers = new Map();
  globalThis.sessionStorage = { getItem: () => 'place-token' };
  globalThis.window = {
    addEventListener() {},
    removeEventListener() {},
    setInterval: () => 1,
    clearInterval() {},
    setTimeout(fn, ms) {
      const id = nextTimer++;
      timers.set(id, { fn, ms, left: ms });
      return id;
    },
    clearTimeout(id) {
      timers.delete(id);
    },
  };
  t.after(() => {
    globalThis.window = originalWindow;
    globalThis.sessionStorage = originalSession;
  });
  const advance = (ms) => {
    for (const [id, timer] of Array.from(timers)) {
      timer.left -= ms;
      if (timer.left <= 0) {
        timers.delete(id);
        timer.fn();
      }
    }
  };
  const delays = () => Array.from(timers.values()).map((timer) => timer.ms);
  const requests = [];
  let handleSearch = () => Promise.reject(Error('本用例不应请求地址搜索'));
  http.defaults.adapter = async (config) => {
    const body = config.data && JSON.parse(config.data);
    requests.push({ url: config.url, method: config.method, params: config.params, body });
    if (config.url === '/api/address/search') return handleSearch(config);
    throw Error('未预期的接口 ' + config.url);
  };
  const reply = (data, config) => ({ data: { code: '0', data }, status: 200, config });
  const searchRequests = () => requests.filter((r) => r.url === '/api/address/search');
  const reset = () => {
    requests.length = 0;
    timers.clear();
    map.resetMap();
  };

  let map;
  const app = createRenderer({ createComment: () => ({}), insert() {}, remove() {} }).createApp({
    setup() {
      map = useMapTrip(() => Promise.resolve({ ok: false, reason: 'denied' }));
      return () => null;
    },
  });
  app.mount({});

  await t.test('输入停止约300ms后才请求一次，连续输入只搜最后的关键词', async () => {
    assert.equal(searchDebounceMs, 300);
    handleSearch = (config) =>
      Promise.resolve(
        reply([{ name: '结果 ' + config.params.keyword, address: '西安', lng: '108.94', lat: '34.26' }], config),
      );
    await map.openSearch(false);
    map.keyword.value = '西';
    assert.deepEqual(delays(), [300], '输入后只排一个300ms防抖任务');
    assert.equal(map.results.value.length, 0);
    await flush();
    assert.equal(searchRequests().length, 0, '刚输入未到300ms不请求');
    advance(299);
    await flush();
    assert.equal(searchRequests().length, 0, '299ms时仍不请求');
    advance(1);
    await flush();
    assert.equal(searchRequests().length, 1);
    assert.equal(searchRequests()[0].method, 'get');
    assert.deepEqual(searchRequests()[0].params, { keyword: '西', cityCode: undefined, limit: 20 });
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      ['结果 西'],
    );
    assert.equal(map.searching.value, false);
    assert.equal(timers.size, 0);

    map.keyword.value = '西安';
    advance(180);
    await flush();
    assert.equal(searchRequests().length, 1, '180ms内没有新请求');
    assert.deepEqual(delays(), [300], '仍在等待新的防抖任务');
    map.keyword.value = '西安钟';
    assert.deepEqual(delays(), [300], '继续输入后重新计时');
    advance(299);
    await flush();
    assert.equal(searchRequests().length, 1);
    advance(1);
    await flush();
    assert.equal(searchRequests().length, 2);
    assert.equal(searchRequests()[1].params.keyword, '西安钟');
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      ['结果 西安钟'],
    );
  });

  await t.test('中文组合期间不排程不请求，组合结束后重新按300ms计时', async () => {
    reset();
    handleSearch = (config) =>
      Promise.resolve(
        reply([{ name: '组合结果 ' + config.params.keyword, address: '', lng: '108.94', lat: '34.26' }], config),
      );
    await map.openSearch(false);
    map.keyword.value = '西北';
    assert.deepEqual(delays(), [300]);
    map.composeStart();
    assert.equal(map.composing.value, true);
    assert.equal(timers.size, 0, '组合开始后取消此前已排的防抖任务');
    advance(1000);
    await flush();
    map.keyword.value = '西北工业';
    assert.equal(timers.size, 0, '组合输入变化不排程');
    advance(1000);
    await flush();
    await map.submitSearch();
    await flush();
    assert.equal(searchRequests().length, 0, '组合期间回车也不发请求');
    map.composeEnd();
    assert.equal(map.composing.value, false);
    assert.deepEqual(delays(), [300], '组合结束后重新计时');
    advance(299);
    await flush();
    assert.equal(searchRequests().length, 0);
    advance(1);
    await flush();
    assert.equal(searchRequests().length, 1);
    assert.equal(searchRequests()[0].params.keyword, '西北工业');
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      ['组合结果 西北工业'],
    );

    // 已经排程但尚未触发的请求，在组合重新开始时必须取消。
    map.keyword.value = '西北工业大学';
    assert.deepEqual(delays(), [300]);
    map.composeStart();
    assert.equal(timers.size, 0);
    advance(1000);
    await flush();
    assert.equal(searchRequests().length, 1, '组合重新开始后不请求');
    map.composeEnd();
    advance(300);
    await flush();
    assert.equal(searchRequests().length, 2);
    assert.equal(searchRequests()[1].params.keyword, '西北工业大学');
  });

  await t.test('回车与按钮共用在途和已完成去重，过期或迟到的回包不能覆盖新结果', async () => {
    reset();
    const deferred = [];
    handleSearch = () => {
      const defer = Promise.withResolvers();
      deferred.push(defer);
      return defer.promise;
    };
    await map.openSearch(false);
    map.keyword.value = '西北工业大学';
    advance(300);
    await flush();
    assert.equal(searchRequests().length, 1);
    assert.equal(map.searching.value, true);
    // 请求仍在途时，回车、按钮和直接搜索都不重复发送。
    await Promise.all([map.submitSearch(), map.submitSearch(), map.search()]);
    await flush();
    assert.equal(searchRequests().length, 1, '在途请求未返回前不重复请求');
    assert.equal(map.searching.value, true);

    // 尚未到防抖时间就按回车：立即发出新关键词请求并取消旧定时器。
    map.keyword.value = '西北工业大学（友谊校区）';
    assert.deepEqual(delays(), [300]);
    const enter = map.submitSearch();
    assert.equal(timers.size, 0, '回车取消待触发的防抖任务');
    await flush();
    assert.equal(searchRequests().length, 2);
    const button = map.submitSearch();
    await flush();
    assert.equal(searchRequests().length, 2, '回车和按钮只产生一次请求');
    assert.equal(searchRequests()[1].params.keyword, '西北工业大学（友谊校区）');

    // 新请求先返回，旧请求后返回：旧回包必须作废。
    const fresh = [{ name: '西北工业大学（友谊校区）', address: '友谊路', lng: '108.912', lat: '34.28' }];
    deferred[1].resolve(reply(fresh));
    await Promise.all([enter, button]);
    await flush();
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      ['西北工业大学（友谊校区）'],
    );
    assert.equal(map.searching.value, false);
    // 已取回相同关键词后再次回车或点按钮也不重复请求。
    await Promise.all([map.submitSearch(), map.submitSearch()]);
    await flush();
    assert.equal(searchRequests().length, 2, '已完成同关键词不重复请求');
    deferred[0].resolve(reply([{ name: '过期回包地点', address: '旧', lng: '108.94', lat: '34.26' }]));
    await flush();
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      ['西北工业大学（友谊校区）'],
      '过期回包不能覆盖新结果',
    );
    assert.equal(map.searching.value, false);

    // 关闭搜索面板同时取消待发任务，不再产生请求。
    map.keyword.value = '西北大';
    assert.deepEqual(delays(), [300]);
    map.sheetVisible.value = false;
    await flush();
    assert.equal(timers.size, 0, '关闭面板取消待发防抖任务');
    advance(500);
    await flush();
    assert.equal(searchRequests().length, 2);
  });

  const campus = { name: '西北工业大学（友谊校区）', address: '陕西省西安市友谊路', lng: '108.912', lat: '34.28' };
  const candidates = [
    { name: '西北工业大学（友谊校区）北门', address: '友谊路北门', lng: '108.9124', lat: '34.2806' },
    { name: '西北工业大学（友谊校区）南门', address: '友谊路南门', lng: '108.912', lat: '34.279' },
    { name: '西北工业大学（友谊校区） 北门', address: '重复上报', lng: '108.9124', lat: '34.2806' },
    { name: '西北工业大学（雁塔校区）北门', address: '其他校区', lng: '108.913', lat: '34.281' },
    { name: '西北工业大学（友谊校区）东门', address: '距离过远', lng: '108.98', lat: '34.28' },
    { name: '西北工业大学（友谊校区）东侧门', address: '坐标非法', lng: 'abc', lat: '34.28' },
    { name: '西北工业大学（友谊校区）西2号门', address: '西门', lng: '108.911', lat: '34.2795' },
    { name: '友谊路便利店', address: '无关店铺', lng: '108.9121', lat: '34.2801' },
    { name: '西北工业大学（友谊校区）北门便利店', address: '门牌同名店铺', lng: '108.9125', lat: '34.2807' },
    { name: '西北工业大学（友谊校区）候车厅', address: '不是出入口', lng: '108.9131', lat: '34.2811' },
    { name: '西北工业大学（友谊校区）东北门', address: '与原址坐标相同', lng: '108.912', lat: '34.28' },
    { name: '西北工业大学（友谊校区）门诊楼', address: '同院区非出入口', lng: '108.9122', lat: '34.2802' },
    { name: '西北工业大学（友谊校区）', address: '原址重复候选', lng: '108.912', lat: '34.28' },
  ];
  const validGateNames = [
    '西北工业大学（友谊校区）北门',
    '西北工业大学（友谊校区）南门',
    '西北工业大学（友谊校区）西2号门',
  ];
  const normalPlace = { name: '西安钟楼', address: '钟楼', lng: '108.94', lat: '34.26' };

  await t.test('大地标识别只对非具体门的院校区医院园区等生效，出入口只保留接口真实候选', async () => {
    assert.equal(entranceRadiusMeters, 3000);
    assert.equal(isLandmarkPlace(campus), true);
    assert.equal(isLandmarkPlace({ ...campus, name: '西北工业大学（友谊校区）北门' }), false, '具体门不再当地标预览');
    assert.equal(isLandmarkPlace({ ...campus, name: '西北工业大学（友谊校区）2号门' }), false);
    assert.equal(isLandmarkPlace({ ...campus, name: '西安火车站' }), true);
    assert.equal(isLandmarkPlace({ ...campus, name: '西安钟楼' }), false);
    assert.equal(isLandmarkPlace({ ...campus, name: '西安大雁塔' }), false);
    assert.equal(isLandmarkPlace(null), false);
    assert.equal(entranceKeyword(campus), '西北工业大学（友谊校区） 门');
    assert.equal(entranceKeyword({ ...campus, name: '  西北工业大学（友谊校区） ' }), '西北工业大学（友谊校区） 门');

    const filtered = filterEntrances(campus, candidates);
    assert.deepEqual(
      filtered.map((p) => p.name),
      validGateNames,
    );
    assert.ok(
      filtered.every((p) => candidates.includes(p)),
      '只能透传接口真实候选，不能合成条目',
    );
    assert.ok(filtered.every((p) => p.name !== campus.name && p.name !== '西北工业大学（友谊校区）门诊楼'));
    assert.ok(
      filtered.every(
        (p) => !p.name.includes('便利店') && !p.name.includes('候车厅') && p.name !== '西北工业大学（友谊校区）东北门',
      ),
    );
    assert.deepEqual(filterEntrances({ ...campus, name: '友谊路便利店' }, candidates), []);
    assert.deepEqual(filterEntrances({ ...campus, lng: 'abc' }, candidates), []);
    assert.deepEqual(filterEntrances(campus, null), []);
  });

  await t.test('选择大学地标先预览，只显示同校区真实门口并始终保留原址可选', async () => {
    reset();
    let previewCalls = 0;
    handleSearch = (config) => {
      const keyword = config.params?.keyword;
      if (keyword === entranceKeyword(campus)) {
        previewCalls++;
        return Promise.resolve(reply(candidates, config));
      }
      if (keyword === campus.name) return Promise.resolve(reply([campus, normalPlace], config));
      throw Error('未预期的关键词 ' + keyword);
    };
    await map.openSearch(false);
    map.keyword.value = campus.name;
    advance(300);
    await flush();
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      [campus.name, normalPlace.name],
    );
    // 普通地点仍然直接选定，不进入出入口预览。
    map.selectPlace(map.results.value[1]);
    assert.equal(map.destination.value.name, normalPlace.name);
    assert.equal(map.sheetVisible.value, false);
    assert.equal(previewCalls, 0);
    map.clearDestination();
    assert.equal(map.destination.value, null);

    // 选择大学地标：先进入预览，不立即把地标当作已选目的地。
    await map.openSearch(false);
    map.keyword.value = campus.name;
    advance(300);
    await flush();
    const landmarkResult = map.results.value[0];
    map.selectPlace(landmarkResult, '西安');
    await flush();
    assert.equal(previewCalls, 1);
    assert.equal(map.sheetVisible.value, true, '预览期间搜索面板仍打开');
    assert.equal(map.destination.value, null, '未确认原址或门口前不能直接选定');
    assert.equal(map.previewPlace.value.name, campus.name);
    assert.equal(map.previewLoading.value, false);
    assert.equal(map.previewHint.value, '');
    assert.deepEqual(
      map.previewEntrances.value.map((p) => p.name),
      validGateNames,
    );
    assert.ok(
      map.previewEntrances.value.every((p) =>
        candidates.some((c) => c.name === p.name && String(c.lng) === String(p.lng) && String(c.lat) === String(p.lat)),
      ),
      '入口条目必须逐项对应接口返回的真实候选',
    );
    for (const excluded of [
      '西北工业大学（雁塔校区）北门',
      '西北工业大学（友谊校区）东门',
      '西北工业大学（友谊校区）门诊楼',
      '友谊路便利店',
      '西北工业大学（友谊校区）北门便利店',
      '西北工业大学（友谊校区）候车厅',
      '西北工业大学（友谊校区）东北门',
      campus.name,
    ])
      assert.ok(!map.previewEntrances.value.some((p) => p.name === excluded), '不能出现 ' + excluded);
    assert.equal(
      map.previewEntrances.value.filter((p) => p.name === '西北工业大学（友谊校区）北门').length,
      1,
      '重复门只保留一条',
    );
    const lastRequest = searchRequests().at(-1);
    assert.equal(lastRequest.params.keyword, entranceKeyword(campus));
    assert.equal(lastRequest.params.cityCode, '西安');
    assert.equal(lastRequest.params.lng, 108.912);
    assert.equal(lastRequest.params.lat, 34.28);
    assert.equal(lastRequest.params.limit, 20);

    // 原址按钮始终可选：pick(预览地标) 选定原址并关闭预览。
    map.pick(map.previewPlace.value);
    await flush();
    assert.equal(map.destination.value.name, campus.name);
    assert.equal(map.destination.value.lng, '108.912');
    assert.equal(map.previewPlace.value, null);
    assert.deepEqual(map.previewEntrances.value, []);
    assert.equal(map.sheetVisible.value, false);

    // 实际门口按钮：只能从过滤后的真实门口中选，选定后关闭预览并清除预览状态。
    await map.openSearch(false);
    map.keyword.value = campus.name;
    advance(300);
    await flush();
    map.selectPlace(map.results.value[0]);
    await flush();
    assert.deepEqual(
      map.previewEntrances.value.map((p) => p.name),
      validGateNames,
    );
    map.pick(map.previewEntrances.value[0]);
    await flush();
    assert.equal(map.destination.value.name, '西北工业大学（友谊校区）北门');
    assert.equal(map.previewPlace.value, null);
    assert.deepEqual(map.previewEntrances.value, []);
    assert.equal(map.sheetVisible.value, false);
    assert.equal(previewCalls, 2);
  });

  await t.test('出入口无结果或服务失败时保留原址且可返回结果列表，迟到回包不能恢复预览', async () => {
    reset();
    let mode = 'empty';
    const slow = Promise.withResolvers();
    handleSearch = (config) => {
      const keyword = config.params?.keyword;
      if (keyword === entranceKeyword(campus)) {
        if (mode === 'slow') return slow.promise;
        if (mode === 'failure') return Promise.reject(Error('出入口服务暂不可用'));
        return Promise.resolve(reply([], config));
      }
      if (keyword === campus.name) return Promise.resolve(reply([campus], config));
      throw Error('未预期的关键词 ' + keyword);
    };
    const openLandmark = async () => {
      await map.openSearch(false);
      map.keyword.value = campus.name;
      advance(300);
      await flush();
      map.selectPlace(map.results.value[0]);
      await flush();
    };

    // 接口没有返回任何可用门口：不合成假门口，保留原址和提示，并允许原址选定。
    mode = 'empty';
    await openLandmark();
    assert.equal(map.previewPlace.value.name, campus.name, '无入口时仍保留原址');
    assert.deepEqual(map.previewEntrances.value, []);
    assert.equal(map.previewLoading.value, false);
    assert.match(map.previewHint.value, /原地址|未找到/);
    assert.equal(map.destination.value, null);
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      [campus.name],
      '搜索回退结果仍保留',
    );
    map.pick(map.previewPlace.value);
    await flush();
    assert.equal(map.destination.value.name, campus.name, '无入口时可直接选定原址');
    assert.equal(map.previewPlace.value, null);
    assert.equal(map.sheetVisible.value, false);
    map.clearDestination();

    // 出入口查询失败：保留原址和返回能力，不阻断选原址。
    mode = 'failure';
    await openLandmark();
    assert.equal(map.previewPlace.value.name, campus.name, '查询失败不能丢掉原址');
    assert.deepEqual(map.previewEntrances.value, []);
    assert.equal(map.previewLoading.value, false);
    assert.match(map.previewHint.value, /失败|原地址/);
    assert.equal(map.destination.value, null);
    map.closePreview();
    assert.equal(map.previewPlace.value, null);
    assert.equal(map.previewHint.value, '');
    assert.equal(map.keyword.value, campus.name, '返回后保留原搜索关键词');
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      [campus.name],
      '返回后保留原搜索结果',
    );
    assert.equal(map.sheetVisible.value, true);
    map.pick(map.results.value[0]);
    await flush();
    assert.equal(map.destination.value.name, campus.name);
    assert.equal(map.sheetVisible.value, false);

    // 关闭预览后，之前未返回的出入口响应不能再恢复预览或写入候选。
    reset();
    mode = 'slow';
    await map.openSearch(false);
    map.keyword.value = campus.name;
    advance(300);
    await flush();
    map.selectPlace(map.results.value[0]);
    await flush();
    assert.equal(map.previewLoading.value, true);
    map.closePreview();
    assert.equal(map.previewPlace.value, null);
    assert.equal(map.previewLoading.value, false);
    slow.resolve(reply(candidates));
    await flush();
    assert.equal(map.previewPlace.value, null, '迟到出入口回包不能恢复已关闭的预览');
    assert.deepEqual(map.previewEntrances.value, [], '迟到出入口回包不能写入候选');
    assert.equal(map.previewLoading.value, false);
    assert.deepEqual(
      map.results.value.map((p) => p.name),
      [campus.name],
    );
  });

  app.unmount();
});
