import assert from 'node:assert/strict';

// 仅限隔离的 Playwright 上下文。让测试浏览器的 WGS-84 读数对应高德搜索得到的 GCJ-02 地点。
// 产品不提供改写位置的入口，实际定位转换、精度校验和服务端派单都由应用完成。
export async function setTestDevice(context, point) {
  const { wgs84ToGcj02 } = await import('../../packages/map/src/coord.ts');
  let longitude = Number(point.lng);
  let latitude = Number(point.lat);
  for (let i = 0; i < 4; i++) {
    const gcj = wgs84ToGcj02(longitude, latitude);
    longitude += Number(point.lng) - gcj.lng;
    latitude += Number(point.lat) - gcj.lat;
  }
  await context.setGeolocation({ longitude, latitude, accuracy: 20 });
}

// 仅在显式 --amap 时请求高德服务，使用公共地标。
export async function planRoute(visitor, shot) {
  const response = (path) => visitor.waitForResponse((r) => new URL(r.url()).pathname === path);
  async function choose(selector, keyword) {
    await visitor.click(selector);
    const input = visitor.getByRole('searchbox', { name: '搜索地点' });
    await input.fill(keyword);
    const [found] = await Promise.all([response('/api/address/search'), input.press('Enter')]);
    const { data, message, code } = await found.json();
    if (!data?.length) throw Error('搜索没有返回地点 ' + (message || code));
    await visitor.locator('button.result').first().click();
    return data[0];
  }
  const origin = await choose('#map-origin', '西安钟楼');
  const [route, destination] = await Promise.all([response('/api/route'), choose('#map-destination', '西安大雁塔')]);
  const routeBody = await route.json();
  assert.equal(routeBody.data?.provider, 'AMAP', routeBody.message);
  await visitor.waitForSelector('#quote-trip:enabled');
  const [responseQuote] = await Promise.all([
    visitor.waitForResponse(
      (r) => new URL(r.url()).pathname === '/api/order/quote' && r.request().postDataJSON()?.carType === 'ECONOMY',
    ),
    visitor.click('#quote-trip'),
  ]);
  const quote = (await responseQuote.json()).data;
  assert.ok(quote?.amountFen > 0);
  await visitor.locator('.breakdown').filter({ hasText: '起步' }).waitFor();
  assert.equal(Math.round(quote.details.total * 100), quote.amountFen);
  const expectedQuote = '¥' + (quote.amountFen / 100).toFixed(2);
  await visitor.locator('#book-trip:enabled').filter({ hasText: expectedQuote }).waitFor();
  if (process.argv.includes('--map-contract')) {
    console.log('PASS 隔离地图契约下的搜点、路线和报价，未验证外部高德服务');
    await shot(visitor, 'contract-quote');
  } else {
    await visitor.waitForFunction(() => document.querySelector('.amap-container canvas, .amap-layers img') !== null);
    assert.ok(await visitor.evaluate(() => Boolean(window.AMap?.Map)));
    await shot(visitor, 'unified-amap');
    console.log('PASS AMap JS, address search, driving route and quote');
  }
  return { origin, destination, expectedQuote, quote };
}
