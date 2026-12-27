import assert from 'node:assert/strict';
import { submitDocuments } from './driver-documents.mjs';
import { configureServices, optIntoEconomy, compareFares } from './service-types.mjs';
import { verifyDesk, verifyAftercare } from './workspace-pages.mjs';

import { planRoute, setTestDevice } from './unified-amap.mjs';
import { moneyFlow } from './ride-flow.mjs';
import { driveTestRoute, driveManualTrip, payTestFare, isArrivalRequest, answerDialog } from './ride-demo.mjs';

// 同一浏览器的三个独立标签页。所有业务操作均经过统一入口和实际页面，不注入会话或派单数据。
export async function unifiedRide({
  rider,
  driver,
  admin,
  password,
  adminPassword,
  url,
  shot,
  checkMap,
  checkServices,
  afterAcceptance,
  afterBoarding,
  demo = false,
  manualTrip = false,
}) {
  const at = (p, path) => p.waitForURL(new URL(path, url).href);
  const button = (root, name) => root.getByRole('button', { name, exact: true });
  async function goOffline() {
    driver.once('dialog', async (dialog) => {
      assert.match(dialog.message(), /确认收车/);
      await dialog.accept();
    });
    await button(driver, '收车').click();
  }
  const waitText = (p, selector, hasText) => p.locator(selector).filter({ hasText }).waitFor();
  async function enter(p, name, path, nickname) {
    await p.goto(url);
    await p.waitForSelector('#accessForm');
    if (nickname) {
      await p.click('#register');
      if (p === driver) await p.check('input[value=DRIVER]');
      await p.fill('#nickname', nickname);
      await p.fill('#confirmPassword', password);
    }
    await p.fill('#username', name);
    await p.fill('#password', nickname ? password : adminPassword);
    await p.click('#login');
    await at(p, path);
    await p.waitForSelector('#appHeader #logout');
    assert.equal(await p.locator('#accessForm').count(), 0);
  }

  await enter(rider, 'rider_xian', '/passenger/', '小安');
  await enter(driver, 'driver_xian', '/driver/workbench', '西安司机');
  await enter(admin, 'admin', '/admin/drivers/review');
  for (const [p, expected] of [
    [rider, ['地图叫车', '我的订单', '我的钱包', '个人中心']],
    [driver, ['司机工作台', '行程记录', '我的钱包', '个人中心']],
    [admin, ['概览', '乘客', '车辆', '司机审核', '派单监控', '订单管理', '城市计价', '资金管理', '指南', '个人中心']],
  ]) {
    assert.deepEqual(await p.locator('#appHeader nav a').allTextContents(), expected);
    assert.equal(await p.locator('#appHeader nav [aria-current]').count(), 1);
  }
  if (!demo) await verifyDesk({ admin, rider, driver, url, shot });
  await rider.click('#appHeader a[href="/finance.html"]');
  await rider.waitForSelector('#balance dt');
  assert.equal(await rider.locator('#checkout:visible, #queryForm').count(), 0);
  await rider.check('#preferenceForm [value=WECHAT]');
  await rider.click('#preferenceForm button[type=submit]');
  await waitText(rider, '#balance', '微信');
  await rider.click('#privacyToggle');
  assert.equal(await rider.getAttribute('#balance', 'aria-hidden'), 'true');
  await rider.click('#privacyToggle');
  assert.equal(await rider.getAttribute('#balance', 'aria-hidden'), 'false');
  await shot(rider, 'unified-wallet');
  await submitDocuments(driver, '陕A62988', checkServices ? 'PREMIUM' : 'ECONOMY');
  await admin.reload();
  const review = admin.locator('tr[data-driver-id]').filter({ hasText: 'driver_xian' });
  await button(review, '审核证件').click();
  if (checkServices) {
    await waitText(admin, 'dialog .service-status', '西安暂未开通舒适型');
    await shot(admin, 'service-bind-warning');
  }
  await button(admin, '确认通过').click();
  await review.filter({ hasText: '陕A62988' }).waitFor();
  await shot(admin, 'unified-admin-review');
  await admin.click('#appHeader a[href="/admin/dispatch/monitor"]');
  await at(admin, '/admin/dispatch/monitor');
  await waitText(admin, '.monitor h2 span', '次派单');
  await shot(admin, 'unified-admin-dispatch');
  await rider.goto(url + '/admin/dispatch/monitor');
  await at(rider, '/passenger/');
  await rider.waitForSelector('#map-origin');
  assert.equal(await rider.locator('.monitor').count(), 0);

  if (demo) await driver.bringToFront();
  await driver.click('.summary .city');
  await at(driver, '/driver/cities');
  const xian = driver.locator('.city-list__item button').filter({ hasText: 'XIAN' });
  if (checkServices) await optIntoEconomy(driver, xian, shot);
  if ((await xian.getAttribute('aria-pressed')) !== 'true') await xian.click();
  await button(driver, '保存').click();
  await at(driver, '/driver/workbench');
  await waitText(driver, '.summary .vehicle', '陕A62988');
  await button(driver, '出车接单').click();
  await driver.click('#use-gps');
  await driver
    .getByText(/精度需在 200 米内/)
    .first()
    .waitFor();
  await shot(driver, 'driver-invalid-location');
  assert.equal(await driver.locator('#demo-location, #local-pickup, .simulation').count(), 0);
  assert.equal(await rider.locator('#mode-sample, #local-pickup-hint').count(), 0);
  console.log('PASS unified navigation, driver approval, vehicle, city, online and inaccurate GPS rejection');
  if (!checkMap) {
    await goOffline();
    await button(driver, '出车接单').waitFor();
    console.log('SKIP external map and ride flow (use --amap)');
    return;
  }

  if (checkServices) {
    await configureServices(admin, url, shot);
    await rider.reload();
    await rider.waitForSelector('#fare-vehicle:enabled');
  }
  assert.equal(await rider.inputValue('#fare-city'), 'XIAN');
  assert.equal(await rider.inputValue('#fare-vehicle'), 'ECONOMY');
  if (demo) await rider.bringToFront();
  const { origin, destination, expectedQuote, quote } = await planRoute(rider, shot);
  if (checkServices) await compareFares(rider, shot, quote);
  // 离线演示从上车点正北约 13.3 公里出车，接驾距离不计入乘客里程。
  if (demo) await driver.bringToFront();
  await setTestDevice(driver.context(), demo ? { lng: origin.lng, lat: Number(origin.lat) + 0.12 } : origin);
  await driver.click('#use-gps');
  await waitText(driver, '.location [role=status]', '已上报设备位置');
  await shot(driver, 'unified-driver-ready');
  if (!demo) {
    await admin.goto(url + '/operations.html#map');
    await waitText(admin, '#geoTotals', '空闲 1');
    await admin.locator('#hotspots button').first().click();
    await waitText(admin, '#mapLegend', '空闲 1');
    await shot(admin, 'active-supply');
  }
  // 在钱包页也必须收到提醒，回工作台仍可接这笔订单。
  await driver.click('#appHeader a[href="/finance.html"]');
  await driver.waitForSelector('#balance dt');
  if (demo) await rider.bringToFront();
  const [sent] = await Promise.all([
    rider.waitForRequest((req) => new URL(req.url()).pathname === '/api/order/add'),
    rider.click('#book-trip'),
  ]);
  assert.equal(sent.postDataJSON().quoteId, quote.quoteId);
  assert.equal(sent.postDataJSON().carType, 'ECONOMY');
  if (demo) await driver.bringToFront();
  await driver.waitForSelector('#driverOffer');
  await shot(driver, 'driver-wallet-offer');
  await driver.click('#driverOffer');
  if (demo) {
    await waitText(driver, '.push-head__eyebrow', '第 1 轮');
    await shot(driver, 'demo-offer');
    console.log('PASS 距上车点约 13.3 公里的司机在首轮收到邀请');
  }
  if (checkServices)
    await driver
      .getByText(/按经济型计费/)
      .first()
      .waitFor();
  await button(driver, '立即接单').click();
  await button(driver, '出发接乘客').waitFor();
  await rider.click('#track-trip');
  await rider.waitForSelector('#track-status');
  const path = new URL(rider.url());
  assert.equal(path.origin, new URL(url).origin);
  assert.match(path.pathname, /^\/passenger\/track\/[1-9]\d*$/);
  const id = path.pathname.split('/').at(-1);
  await waitText(driver, '.dock__order', '订单 #' + id);
  if (demo) {
    await shot(driver, 'demo-accepted');
    await setTestDevice(driver.context(), origin);
  }
  await afterAcceptance?.({ driver, rider, id });
  await driver.click('a[href="/driver/trip/pickup"]');
  await at(driver, '/driver/trip/pickup');
  await button(driver, '出发接乘客').click();
  await button(driver, '到达上车点').waitFor();
  // 刷新嵌套路由后，司机身份与订单阶段仍应从服务端恢复。
  await driver.reload();
  await button(driver, '到达上车点').click();
  await button(driver, '接到乘客').click();
  await at(driver, '/driver/trip/onboard');
  await waitText(driver, '.meter', '累计 ¥');
  await afterBoarding?.({ driver, id, origin });
  if (manualTrip) {
    // 测试设备留在上车点，行程中和送达时均由司机端的模拟功能上报位置。
    await driveManualTrip(driver, shot);
  } else {
    if (demo) await driveTestRoute(driver, origin, destination, shot);
    await setTestDevice(driver.context(), destination);
    await driver.click('#use-gps');
  }
  await waitText(rider, '#track-status', '行程中');
  if (!manualTrip) await waitText(driver, '.near-target', '目的地附近');
  if (demo && !manualTrip) {
    await driver.bringToFront();
    // 钟楼至大雁塔的测试轨迹约 5.04 公里，等待页面轮询到终点读数。
    await waitText(driver, '.meter', '已行驶 5.04 公里');
  }
  assert.equal(await driver.locator('.route-error').count(), 0);
  await shot(rider, 'unified-passenger-track');
  await shot(driver, 'unified-driver-navigation');
  // 到达目的地先弹原生确认：拒绝不得写入 ARRIVE_DEST，确认后才进入待结算。
  const settlementReply = driver.waitForResponse((r) => new URL(r.url()).pathname === '/api/orders/' + id && r.ok());
  const arrivalDialog = /^确认已到达目的地？订单 #\d+。/;
  const arrivals = [];
  const recordArrival = (request) => {
    if (isArrivalRequest(request)) arrivals.push(request);
  };
  driver.on('request', recordArrival);
  try {
    const arrivalButton = manualTrip ? driver.locator('#driver-primary') : button(driver, '到达目的地');
    const arrivalRoute = new URL(driver.url()).pathname;
    if (manualTrip) assert.ok(arrivalRoute.endsWith('/trip/onboard'), '手动模拟应在已上车行程页确认到达');
    await Promise.all([answerDialog(driver, arrivalDialog, false), arrivalButton.click()]);
    await driver.waitForSelector('#driver-primary:enabled');
    assert.equal(arrivals.length, 0, '拒绝到达确认不得提交 ARRIVE_DEST');
    assert.ok(await arrivalButton.isEnabled(), '拒绝确认后到达按钮仍可用');
    assert.equal(new URL(driver.url()).pathname, arrivalRoute, '拒绝确认后仍停留在原行程页');
    const [arrivalResponse] = await Promise.all([
      driver.waitForResponse((response) => isArrivalRequest(response.request()) && response.ok()),
      answerDialog(driver, arrivalDialog, true),
      arrivalButton.click(),
    ]);
    assert.equal(arrivalResponse.status(), 200);
    assert.equal(arrivals.length, 1, '一次确认只提交一次 ARRIVE_DEST');
  } finally {
    driver.off('request', recordArrival);
  }
  await at(driver, '/driver/workbench');
  const order = driver.locator('.background-list [data-order-id="' + id + '"]');
  await order.waitFor();
  const settlement = await settlementReply;
  await order.locator('[data-actual-fare]').waitFor();
  assert.equal(await order.locator('[name=distanceKm], [name=durationMinutes]').count(), 0);
  const actualFare = await order.locator('[data-actual-fare]').innerText();
  assert.match(actualFare, /^¥\d+\.\d{2}$/);
  if (demo) {
    if (manualTrip) {
      const { actual_km } = await settlement.json();
      assert.ok(actual_km >= 5 && actual_km <= 6, '只计钟楼至大雁塔的乘车里程，排除接驾距离');
      assert.equal(actualFare, '¥' + (10 + (actual_km - 3) * 2).toFixed(2));
    } else assert.equal(actualFare, '¥14.08', '只计上车后的 5.04 公里');
    await shot(driver, 'demo-settlement');
  }
  if (checkServices) {
    const bill = await settlement.json();
    assert.equal(bill.vehicle_type, 'ECONOMY');
    assert.equal(bill.quote_id, quote.quoteId);
    // 隔离库经济型 10 元含 3 公里，超出部分每公里 2 元，时长费为零。
    const fen = 1000 + Math.round(Math.max(0, bill.actual_km - 3) * 200);
    assert.equal(actualFare, '¥' + (fen / 100).toFixed(2));
    console.log('PASS 舒适型车辆按乘客选择的经济型价格及实际里程结算');
  }
  await order.filter({ hasText: '待乘客支付' }).waitFor();
  assert.equal(await order.locator('a[href="/journey.html?id=' + id + '"]').count(), 1);
  assert.equal(await button(order, '确认并发起收款').count(), 0);
  // 进入待支付环节后，乘客端从行程进度页自动跳到账单支付页。
  await rider.waitForURL((url) => {
    const target = new URL(url);
    return target.pathname === '/finance.html' && target.searchParams.get('orderId') === id;
  });
  await waitText(rider, '#billAmount', actualFare);
  assert.equal(await rider.inputValue('#paymentForm [name=orderId]'), id);
  if (demo) {
    await payTestFare({ rider, driver, admin, id, actualFare, shot });
    if (manualTrip && process.argv.includes('--tang')) {
      const { checkTang } = await import('./tang-assistant.mjs');
      await checkTang({ rider, driver, admin, id, actualFare, shot });
    }
    return;
  }
  await moneyFlow({
    rider,
    driver,
    admin,
    password,
    adminPassword,
    shot,
    id,
    card: '[data-order-id="' + id + '"]',
    expectedQuote,
    actualFare,
  });
  console.log('PASS unified dispatch, driver navigation, reload, tracking, settlement and payment');
  await rider.click('#historyList [data-order-id="' + id + '"]');
  await rider.click('#historyReport[href="/funds/?orderId=' + id + '"]');
  await at(rider, '/funds/?orderId=' + id);
  await waitText(rider, '.statement .state', '已支付');
  for (const point of [origin, destination]) await waitText(rider, '.statement h1', point.name);
  await button(rider, '查看支付凭证').click();
  await button(rider, '下载支付凭证 CSV').waitFor();
  await shot(rider, 'unified-order-funds');
  await rider.click('a[href="/history.html?orderId=' + id + '#detail"]');
  await at(rider, '/history.html?orderId=' + id + '#detail');
  await rider.waitForSelector('#historyList [data-order-id="' + id + '"]');
  assert.equal(await rider.inputValue('#historyOrderId'), id);
  await waitText(rider, '#historyTimeline', '支付成功');
  const facts = await rider.innerText('#historyFacts');
  if (checkServices) {
    await waitText(rider, '#historyFacts dt:has-text("下单车型") + dd', '经济型');
    await waitText(rider, '#historyFacts dt:has-text("接单车辆") + dd', '舒适型');
  }
  for (const amount of [expectedQuote, actualFare]) assert.ok(facts.includes(amount), amount);
  await shot(rider, 'unified-passenger-history');
  await rider.keyboard.press('Escape');
  await verifyAftercare({ admin, rider, driver, url, shot, id });
  for (const p of [driver, admin]) {
    await p.click('#appHeader a[href="/finance.html"]');
    await p.click(p === driver ? '#walletAction' : '#moneyReport');
    await p.getByText('导出 Excel').first().waitFor();
    await shot(p, p === driver ? 'driver-report' : 'admin-report');
  }
  await driver.click('#appHeader a[href="/driver/workbench"]');
  await goOffline();
  await button(driver, '出车接单').waitFor();
  // 司机未出车时下单，随后完成定位，验证等待中的真实订单能补派并取消。
  await rider.click('#appHeader a[href="/passenger/"]');
  const waiting = await planRoute(rider, shot);
  const [created] = await Promise.all([
    rider.waitForResponse((r) => new URL(r.url()).pathname === '/api/order/add' && r.ok()),
    rider.click('#book-trip'),
  ]);
  const waitingId = String((await created.json()).data.orderId);
  assert.match(waitingId, /^[1-9]\d*$/);
  await rider.waitForSelector('#cancel-trip:enabled');
  // 管理员停留在待接单详情，司机随后接单。旧窗口的异常取消不能覆盖新状态。
  await admin.goto(url + '/history.html?orderId=' + waitingId + '#detail');
  await waitText(admin, '#detailStatus', '等待接单');
  await admin.click('#historyCancel summary');
  await admin.fill('#historyReason', '临时封路 & 改期');
  await setTestDevice(driver.context(), waiting.origin);
  await button(driver, '出车接单').click();
  // 仍在有效期内的司机位置可在出车时直接触发补派，收到邀请后定位按钮会被隐藏。
  const accept = button(driver, '立即接单');
  // 出车请求收尾前定位按钮已显示但仍被禁用，此时点击无法上报位置。
  await driver.locator('#use-gps:enabled').or(accept).first().waitFor();
  if (!(await accept.isVisible())) {
    await driver.evaluate(() => document.querySelector('#use-gps')?.click());
  }
  await accept.click();
  await button(driver, '出发接乘客').waitFor();
  await waitText(driver, '.dock__order', '订单 #' + waitingId);
  await waitText(rider, '#active-order', '已接单');
  const historyDialog = /^确认取消订单 #\d+？取消后无法恢复。$/;
  const waitingCancel = (source) => new URL(source.url()).pathname === '/api/orders/' + waitingId + '/cancel';
  const adminCancels = [];
  const recordAdminCancel = (request) => {
    if (waitingCancel(request)) adminCancels.push(request);
  };
  admin.on('request', recordAdminCancel);
  try {
    // 取消订单先弹确认：拒绝不得提交，保留原因和再次提交入口。
    await Promise.all([answerDialog(admin, historyDialog, false), admin.click('#confirmHistoryCancel')]);
    assert.equal(adminCancels.length, 0, '拒绝取消确认不得提交撤销请求');
    await admin.waitForSelector('#confirmHistoryCancel:enabled');
    assert.equal(await admin.inputValue('#historyReason'), '临时封路 & 改期');
    const [stale] = await Promise.all([
      admin.waitForResponse(waitingCancel),
      answerDialog(admin, historyDialog, true),
      admin.click('#confirmHistoryCancel'),
    ]);
    assert.equal(adminCancels.length, 1, '一次确认只提交一次撤销请求');
    assert.equal(stale.status(), 409);
    assert.equal(new URL(stale.url()).search, '');
    assert.equal(stale.request().postDataJSON().reason, '临时封路 & 改期');
  } finally {
    admin.off('request', recordAdminCancel);
  }
  await waitText(admin, '#historyCancelError', '刷新');
  assert.ok(await admin.isDisabled('#confirmHistoryCancel'));
  await shot(admin, 'stale-cancellation');
  await admin.click('#reloadDetail');
  await waitText(admin, '#detailStatus', '已接单');
  await admin.keyboard.press('Escape');
  console.log('PASS 司机接单后管理员旧版本撤单被拒绝，取消原因仅在请求体中传输');
  const riderCancels = [];
  const recordRiderCancel = (request) => {
    if (waitingCancel(request)) riderCancels.push(request);
  };
  rider.on('request', recordRiderCancel);
  try {
    // 首页取消同样先确认：拒绝后订单保留，按钮恢复可用；确认后才提交一次。
    await Promise.all([answerDialog(rider, historyDialog, false), rider.click('#cancel-trip')]);
    assert.equal(riderCancels.length, 0, '拒绝取消确认不得提交撤销请求');
    await rider.waitForSelector('#cancel-trip:enabled');
    const [cancelled] = await Promise.all([
      rider.waitForResponse((response) => waitingCancel(response) && response.ok()),
      answerDialog(rider, historyDialog, true),
      rider.click('#cancel-trip'),
    ]);
    assert.equal(cancelled.status(), 200);
    assert.equal(riderCancels.length, 1, '一次确认只提交一次撤销请求');
  } finally {
    rider.off('request', recordRiderCancel);
  }
  await rider.waitForSelector('#cancel-trip', { state: 'hidden' });
  await rider.goto(url + '/history.html?orderId=' + waitingId + '#detail');
  await waitText(rider, '#historyFacts', '取消方');
  await waitText(rider, '#historyFacts', '未收费');
  await waitText(rider, '#historyFacts', '经济型');
  if (checkServices) await waitText(rider, '#historyFacts', '舒适型');
  await waitText(rider, '#historyList', '未收费');
  await rider.click('#historyShare summary');
  const summary = await rider.inputValue('#sharePreview');
  assert.match(summary, /已取消/);
  assert.match(summary, /未收费/);
  assert.doesNotMatch(summary, /→|退款|¥|取消原因/);
  await shot(rider, 'cancelled-order');
  await rider.keyboard.press('Escape');
  await goOffline();
  await button(driver, '出车接单').waitFor();
  console.log('PASS late driver dispatch, acceptance and cancellation');
  for (const p of [rider, driver, admin]) {
    await p.click('#appHeader #logout');
    await p.waitForSelector('#accessForm');
    assert.equal(await p.evaluate(() => sessionStorage.getItem('ride.token')), null);
  }
  console.log('PASS unified receipt, history, driver offline and logout across all roles');
}
