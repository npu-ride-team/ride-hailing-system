import assert from 'node:assert/strict';
import { copyFile } from 'node:fs/promises';
import { join } from 'node:path';
import { setTestDevice } from './unified-amap.mjs';

export async function writeDemoReport(output) {
  await copyFile(new URL('./ride-demo.html', import.meta.url), join(output, 'index.html'));
}

export function isArrivalRequest(request) {
  return (
    new URL(request.url()).pathname === '/api/order' &&
    request.method() === 'PUT' &&
    request.postDataJSON()?.action === 'ARRIVE_DEST'
  );
}

// Native window.confirm dialogs: wait for the dialog before the triggering click, then accept or dismiss it.
export function answerDialog(page, pattern, accept = true) {
  return page.waitForEvent('dialog').then(async (dialog) => {
    assert.equal(dialog.type(), 'confirm');
    assert.match(dialog.message(), pattern);
    if (accept) await dialog.accept();
    else await dialog.dismiss();
  });
}

// 只在 browser-accounts 创建的隔离浏览器中运行。所有位置都经司机端采集、转换、上传。
export async function driveTestRoute(driver, origin, destination, shot) {
  await driver.bringToFront();
  const arrived = driver.getByRole('button', { name: '到达目的地', exact: true });
  const arrivals = [];
  const recordArrival = (request) => {
    if (isArrivalRequest(request)) arrivals.push(request);
  };
  driver.on('request', recordArrival);
  try {
    const arrivalDialog = /^确认已到达目的地？订单 #\d+。/;
    // 拒绝到达确认不得提交 ARRIVE_DEST，按钮保持可用。
    await Promise.all([answerDialog(driver, arrivalDialog, false), arrived.click()]);
    await driver.waitForSelector('#driver-primary:enabled');
    assert.equal(arrivals.length, 0, '拒绝到达确认不得提交 ARRIVE_DEST');
    assert.ok(await arrived.isEnabled(), '拒绝确认后到达按钮仍可用');
    const [early] = await Promise.all([
      driver.waitForResponse((response) => isArrivalRequest(response.request())),
      answerDialog(driver, arrivalDialog, true),
      arrived.click(),
    ]);
    assert.equal(early.status(), 422);
    assert.equal(arrivals.length, 1, '一次确认只提交一次 ARRIVE_DEST');
  } finally {
    driver.off('request', recordArrival);
  }
  const warning = driver.getByText(/距离目的地还有.*请进入 200 米范围/);
  await warning.first().waitFor();
  console.log('PASS 提前送达被拒绝', await warning.first().innerText());
  await shot(driver, 'demo-too-far');

  for (const fraction of [0.25, 0.5, 0.75]) {
    const at = (axis) => Number(origin[axis]) + fraction * (destination[axis] - origin[axis]);
    await setTestDevice(driver.context(), { lng: at('lng'), lat: at('lat') });
    const [uploaded] = await Promise.all([
      driver.waitForResponse(
        (r) =>
          new URL(r.url()).pathname === '/api/point/upload' &&
          Math.abs(r.request().postDataJSON().lat - at('lat')) < 0.00001,
      ),
      driver.click('#use-gps'),
    ]);
    assert.equal((await uploaded.json()).data.accepted, true);
    console.log('PASS 已上报模拟行程 ' + fraction * 100 + '% 的位置');
  }
}

export async function driveManualTrip(driver, shot) {
  await driver.bringToFront();
  // 进入已有的行程，没有设备位置缓存时，也必须能从订单轨迹开始。
  await driver.reload();
  const primary = driver.locator('#driver-primary');
  await driver.waitForSelector('#start-simulation');
  await shot(driver, 'manual-trip-ready');
  await driver.click('#start-simulation');
  await driver.click('#simulation-fast');
  await driver.waitForSelector('#pause-simulation');
  assert.ok(await primary.isDisabled(), '模拟行驶途中不能确认送达');
  await driver.waitForFunction(() => document.querySelector('.sim progress')?.value > 0.24);
  await shot(driver, 'manual-trip-running');
  await driver.click('#pause-simulation');
  await driver.waitForSelector('#resume-simulation');
  assert.ok(await primary.isDisabled(), '暂停时仍不能确认送达');
  await driver.reload();
  await driver.waitForSelector('#resume-simulation');
  assert.ok(Number(await driver.locator('.sim progress').getAttribute('value')) > 0.24, '刷新后保留进度');
  assert.ok(await primary.isDisabled(), '刷新后等待手动恢复');
  await driver.click('#simulation-fast');
  await driver.click('#resume-simulation');
  await driver.waitForSelector('#simulation-arrived', { timeout: 60000 });
  await driver.waitForSelector('#driver-primary:enabled');
  assert.equal(new URL(driver.url()).pathname, '/driver/trip/onboard', '模拟到达后应等待司机手动确认');
  await driver.reload();
  await driver.waitForSelector('#simulation-arrived');
  await driver.waitForSelector('#driver-primary:enabled');
  await driver.locator('.meter').filter({ hasText: '已行驶 5.' }).waitFor();
  assert.equal(await driver.locator('#use-gps').count(), 0, '确认前仍使用模拟终点');
  await shot(driver, 'manual-trip-arrived');
  console.log('PASS 已上车的订单手动开始模拟、4 倍速、暂停、刷新后继续、终点刷新后等待手动确认');
}

export async function payTestFare({ rider, driver, admin, id, actualFare, shot }) {
  await rider.bringToFront();
  await rider.selectOption('#paymentForm [name=outcome]', 'SUCCESS');
  await rider.click('#paymentForm [type=submit]');
  await rider.waitForSelector('#paymentStatus[data-state=SUCCESS]');
  await shot(rider, 'demo-paid');
  for (const [role, page] of Object.entries({ driver, admin, rider })) {
    await page.bringToFront();
    await page.click('#appHeader a[href="/history.html"]');
    await page.click('#historyList [data-order-id="' + id + '"]');
    await page.locator('#historyTimeline').filter({ hasText: '支付成功' }).waitFor();
    assert.equal(await page.innerText('#detailStatus'), '已支付');
    const facts = await page.innerText('#historyFacts');
    assert.ok(facts.includes(actualFare));
    await shot(page, 'demo-history-' + role);
  }
  console.log('PASS 订单 #' + id + '，三端均为已支付，模拟支付金额 ' + actualFare);
}
