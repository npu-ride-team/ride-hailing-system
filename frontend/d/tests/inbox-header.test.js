import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

// 挂载静态页面共用的真实导航栏。省略独立加载的助手，所有请求只经过本测试的适配器。
const source = readFileSync(resolve('../../backend/src/main/resources/static/ui.js'), 'utf8').split(
  "import('/tang/start.js')",
)[0];
const badge = () => document.getElementById('messageBadge');
const banner = () => document.getElementById('mailAlert');
const change = () => window.dispatchEvent(new Event('inbox-change'));
const snapshots = [];
const snapshot = (e) => snapshots.push(e.detail);

async function open(path = '/history.html', privacy = Promise.resolve({ banners: true }), options = {}) {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'setTimeout', 'clearTimeout'] });
  history.replaceState(null, '', path);
  const parsed = new URL(path, 'http://localhost');
  const where = {
    origin: parsed.origin,
    pathname: parsed.pathname,
    search: parsed.search,
    hash: parsed.hash || '',
    assign: vi.fn(),
    replace: vi.fn(),
    reload: vi.fn(),
  };
  vi.stubGlobal('location', where);
  document.body.innerHTML = '<header id="appHeader" hidden></header><main id="workspace" hidden></main>';
  sessionStorage.setItem('ride.token', 'test');
  window.addEventListener('inbox-snapshot', snapshot);
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
    },
  );
  const pending = [];
  const writes = [];
  vi.stubGlobal('fetch', async (url, request = {}) => {
    if ((request.method || 'GET') === 'POST') {
      writes.push([url, request.method]);
      const reply = options.read ? options.read(url, writes.length) : { count: 1 };
      if (reply instanceof Error) throw reply;
      if (reply?.then) return reply;
      return Response.json(reply);
    }
    if (url === '/api/ui/manifest') return Response.json({ integrated: true });
    if (url === '/api/personal/privacy') return Response.json(await privacy);
    if (url !== '/api/inbox?unread=true&size=1') throw Error('未预期的接口 ' + url);
    return new Promise((resolve) =>
      pending.push(async (unread, id, topic = '订单') => {
        const items = id ? [{ id, topic, content: '测试消息 ' + id, order_id: 21 }] : [];
        resolve(Response.json({ unread, items }));
        await flushPromises();
      }),
    );
  });
  const ui = new Function(source + '\nreturn ui;')();
  window.rideMailTarget = vi.fn(window.rideMailTarget);
  await ui.identity({ role: 'PASSENGER', username: 'rider', id: 42 }, {});
  await flushPromises();
  pending.where = where;
  pending.writes = writes;
  pending.ui = ui;
  return pending;
}

// Show a new payment reminder banner on a non-inbox page: first poll sets the baseline, second finds a newer message.
async function showBanner(options = {}) {
  const pending = await open('/history.html', Promise.resolve({ banners: true }), options);
  await pending.shift()(2, 30, '订单');
  change();
  await pending.shift()(1, 31, '支付提醒');
  expect(banner()).not.toBeNull();
  expect(banner().getAttribute('href')).toBe('/finance.html?orderId=21');
  expect(pending.writes).toHaveLength(0);
  return pending;
}

afterEach(() => {
  window.dispatchEvent(new Event('pagehide'));
  window.removeEventListener('inbox-snapshot', snapshot);
  snapshots.length = 0;
  delete window.rideMailTarget;
  sessionStorage.clear();
  document.body.replaceChildren();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

test('已读后立即补查，迟到的旧响应不恢复角标，页面切回时同步未读数', async () => {
  let hidden = false;
  vi.spyOn(document, 'hidden', 'get').mockImplementation(() => hidden);
  const pending = await open('/inbox.html');
  await pending.shift()(102, 130);
  expect(badge().textContent).toBe('消息99+');
  expect(badge().getAttribute('aria-label')).toBe('消息，未读 102 条');
  await vi.advanceTimersByTimeAsync(20000);
  expect(pending).toHaveLength(1);
  const late = pending.shift();
  change();
  await pending.shift()(0);
  await late(102, 130);
  expect(badge().textContent).toBe('消息');
  expect(snapshots).toEqual([
    { unread: 102, latestId: 130 },
    { unread: 0, latestId: 0 },
  ]);
  hidden = true;
  document.dispatchEvent(new Event('visibilitychange'));
  await vi.advanceTimersByTimeAsync(10000);
  expect(pending).toHaveLength(0);
  hidden = false;
  document.dispatchEvent(new Event('visibilitychange'));
  await pending.shift()(1, 131, '支付提醒');
  expect(snapshots.at(-1)).toEqual({ unread: 1, latestId: 131 });
  expect(banner()).toBeNull();
});

test('只提示新到消息，旧定时器不移除新横幅，客服统一进入消息中心', async () => {
  const pending = await open();
  await pending.shift()(3, 30);
  expect(banner()).toBeNull();
  change();
  await pending.shift()(2, 29);
  expect(banner()).toBeNull();
  change();
  await pending.shift()(3, 31, '支付提醒');
  expect(banner().getAttribute('href')).toBe('/finance.html?orderId=21');
  expect(window.rideMailTarget).toHaveBeenCalledWith('PASSENGER', expect.objectContaining({ id: 31 }));
  await vi.advanceTimersByTimeAsync(4000);
  change();
  await pending.shift()(4, 32, '客服回复');
  expect(banner().getAttribute('href')).toBe('/inbox.html');
  await vi.advanceTimersByTimeAsync(5000);
  expect(banner().textContent).toContain('测试消息 32');
  await vi.advanceTimersByTimeAsync(4000);
  expect(banner()).toBeNull();
  await pending.shift()(3, 31, '支付提醒');
  expect(banner()).toBeNull();
});

test('偏好读取延迟不阻塞角标，用户已关闭通知时旧偏好不能重启横幅', async () => {
  let release;
  const pending = await open(
    '/history.html',
    new Promise((resolve) => {
      release = resolve;
    }),
  );
  await pending.shift()(1, 51, '支付提醒');
  expect(badge().textContent).toBe('消息1');
  window.dispatchEvent(new CustomEvent('ride-privacy', { detail: { banners: false } }));
  release({ banners: true });
  await flushPromises();
  expect(banner()).toBeNull();
  change();
  await pending.shift()(2, 52);
  expect(banner()).toBeNull();
  window.dispatchEvent(new CustomEvent('ride-privacy', { detail: { banners: true } }));
  change();
  await pending.shift()(3, 53);
  expect(banner()).not.toBeNull();
  window.dispatchEvent(new CustomEvent('ride-privacy', { detail: { banners: false } }));
  expect(banner()).toBeNull();
});

test('展示横幅与点消息入口不写已读，点横幅只对该条 through=false 一次并刷新角标', async () => {
  const pending = await showBanner();
  const before = snapshots.length;
  // 展示横幅和轮询没有写请求，也未导航。
  expect(pending.writes).toHaveLength(0);
  expect(pending.where.assign).not.toHaveBeenCalled();
  // 点顶部消息入口只进入消息中心，不标记任何消息。
  badge().click();
  await flushPromises();
  expect(pending.writes).toHaveLength(0);
  expect(pending.where.assign).not.toHaveBeenCalled();
  expect(snapshots).toHaveLength(before);
  expect(pending).toHaveLength(0);

  const bannerEl = banner();
  expect(bannerEl.textContent).toContain('测试消息 31');
  bannerEl.click();
  await flushPromises();
  expect(pending.writes).toEqual([['/api/inbox/31/read?through=false', 'POST']]);
  expect(pending.where.assign).toHaveBeenCalledOnce();
  expect(pending.where.assign.mock.calls[0][0]).toBe('/finance.html?orderId=21');
  // 成功后派发 inbx-change 促成一次未读补查；补查落定前角标仍是旧值。
  expect(pending).toHaveLength(1);
  expect(badge().textContent).toBe('消息1');
  await pending.shift()(0);
  expect(badge().textContent).toBe('消息');
  expect(badge().getAttribute('aria-label')).toBe('消息');
  expect(snapshots.at(-1)).toEqual({ unread: 0, latestId: 0 });
});

test('横幅写已读在途时重复点击被忽略，成功后同横幅再点只导航不重发', async () => {
  const gate = Promise.withResolvers();
  const pending = await showBanner({ read: () => gate.promise });
  const bannerEl = banner();
  bannerEl.click();
  bannerEl.click();
  await flushPromises();
  expect(pending.writes).toHaveLength(1);
  expect(pending.writes[0]).toEqual(['/api/inbox/31/read?through=false', 'POST']);
  expect(pending.where.assign).not.toHaveBeenCalled();
  gate.resolve(Response.json({ count: 1 }));
  await flushPromises();
  expect(pending.where.assign).toHaveBeenCalledOnce();
  expect(pending.where.assign.mock.calls[0][0]).toBe('/finance.html?orderId=21');
  expect(pending.writes).toHaveLength(1);
  expect(pending).toHaveLength(1);
  // 成功后同一横幅仍在页上时再点：只导航，不再写已读。
  bannerEl.click();
  await flushPromises();
  expect(pending.where.assign).toHaveBeenCalledTimes(2);
  expect(pending.writes).toHaveLength(1);
  await pending.shift()(0);
});

test('横幅写已读失败不派发角标补查也不改角标，但仍按原目标导航', async () => {
  const pending = await showBanner({ read: () => Error('请求超时') });
  const beforeBadge = badge().textContent;
  const beforeLabels = badge().getAttribute('aria-label');
  const beforeSnapshots = snapshots.length;
  banner().click();
  await flushPromises();
  expect(pending.writes).toEqual([['/api/inbox/31/read?through=false', 'POST']]);
  expect(pending).toHaveLength(0);
  expect(badge().textContent).toBe(beforeBadge);
  expect(badge().getAttribute('aria-label')).toBe(beforeLabels);
  expect(snapshots).toHaveLength(beforeSnapshots);
  expect(pending.where.assign).toHaveBeenCalledOnce();
  expect(pending.where.assign.mock.calls[0][0]).toBe('/finance.html?orderId=21');
  expect(banner()).not.toBeNull();
});
