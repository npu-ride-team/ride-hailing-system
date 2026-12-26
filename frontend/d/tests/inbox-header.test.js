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

async function open(path = '/history.html', privacy = Promise.resolve({ banners: true })) {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'setTimeout', 'clearTimeout'] });
  history.replaceState(null, '', path);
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
  vi.stubGlobal('fetch', async (url) => {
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
