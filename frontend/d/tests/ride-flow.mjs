import assert from 'node:assert/strict';

async function verifyTripSummary(page, shot, mobile) {
  await page.click('#historyShare summary');
  const preview = page.locator('#sharePreview');
  const text = await preview.inputValue();
  assert.match(text, /部分退款 ¥3\.00/);
  assert.doesNotMatch(text, /→|#|订单编号|乘客|司机|车牌|https?:/);
  // 隔离系统剪贴板，分别覆盖复制成功与被浏览器拒绝的情况。
  await page.evaluate((deny) => {
    Object.defineProperty(navigator, 'share', {
      configurable: true,
      value: async (data) => {
        window.sharedTrip = data;
      },
    });
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: {
        async writeText(value) {
          if (deny) throw new Error('denied');
          window.copiedTrip = value;
        },
      },
    });
  }, mobile);
  await page.click('#copyTrip');
  await page
    .locator('#shareResult')
    .filter({ hasText: mobile ? '手动复制' : '已复制' })
    .waitFor();
  if (!mobile) assert.equal(await page.evaluate(() => window.copiedTrip), text);
  if (await page.isVisible('#shareTrip')) {
    await page.click('#shareTrip');
    assert.deepEqual(await page.evaluate(() => window.sharedTrip), { text });
  }
  assert.ok(await page.locator('#historyDetail').evaluate((el) => el.scrollWidth <= el.clientWidth + 1));
  await shot(page, mobile ? 'driver-summary' : 'passenger-summary');
  await page.check('#includeStops');
  assert.match(await preview.inputValue(), / → /);
  await page.click('#reloadDetail');
  await page.waitForSelector('#historyShare summary');
  assert.equal(await page.isChecked('#includeStops'), false);
  assert.equal(await preview.inputValue(), text);
}

export async function moneyFlow({
  rider,
  driver,
  admin,
  password,
  adminPassword,
  id,
  card,
  shot,
  expectedQuote,
  actualFare,
}) {
  const fareFen = Math.round(Number(actualFare.slice(1)) * 100);
  assert.ok(fareFen >= 800);
  const money = (fen) => '¥' + (fen / 100).toFixed(2);
  const platformFen = Math.round((fareFen * 20) / 100);
  const driverFen = fareFen - platformFen;
  const refundFen = 300;
  const reversedFen = 60;
  const netFen = driverFen - (refundFen - reversedFen);
  assert.ok(netFen >= 500, '净收入应足以覆盖本次提现');
  const submit = (p, form) => p.click('#' + form + ' [type=submit]');
  const waitText = (p, selector, hasText) => p.locator(selector).filter({ hasText }).first().waitFor();
  const confirm = async (p, form, secret, endpoint) => {
    await p.fill('#' + form + ' [name=password]', secret);
    const [r] = await Promise.all([
      p.waitForResponse((r) => r.request().method() !== 'GET' && r.url().endsWith(endpoint)),
      submit(p, form),
    ]);
    assert.equal(r.ok(), true, form + ' HTTP ' + r.status());
    if (p === admin) await p.waitForSelector('#moneyDialog', { state: 'hidden' });
    return r;
  };
  // 在已下单、未支付时调整同城同车型费率，验证本单仍按原 20% 结算。
  await admin.click('#appHeader a[href="/finance.html"]');
  await admin.click('#moneyNav a[href="#rates"]');
  await admin.selectOption('#rateCity', 'XIAN');
  await waitText(admin, '#asOf', '北京时间');
  const economy = admin.locator('#rateRows [data-tier=ECONOMY]');
  await economy.getByRole('button').click();
  const rate = admin.locator('#rateForm [name=platformRate]');
  assert.equal(Number(await rate.inputValue()), 20);
  await rate.fill('100.01');
  assert.equal(await rate.evaluate((el) => el.validity.rangeOverflow), true);
  await rate.fill('15');
  await waitText(admin, '#rateForm', '司机入账 ¥85.00');
  const change = await confirm(admin, 'rateForm', adminPassword, '/finance/rates');
  const saved = await change.json();
  assert.equal(saved.cityCode, 'XIAN');
  assert.equal(saved.vehicleType, 'ECONOMY');
  assert.equal(saved.platformRate, 15);
  await admin.reload();
  await admin.selectOption('#rateCity', 'XIAN');
  await economy.filter({ hasText: /15(?:\.00)?%/ }).waitFor();
  await shot(admin, 'finance-rates');
  assert.equal(await rider.inputValue('#paymentForm [name=channel]'), 'WECHAT');
  for (const [outcome, state] of [
    ['FAILURE', 'FAILED'],
    ['UNKNOWN', 'UNKNOWN'],
  ]) {
    await rider.selectOption('#paymentForm [name=outcome]', outcome);
    await submit(rider, 'paymentForm');
    await rider.waitForSelector('#paymentStatus[data-state=' + state + ']');
  }
  assert.equal(await rider.isDisabled('#paymentForm [type=submit]'), true);
  await waitText(driver, card, '支付结果待核对');
  assert.equal(await driver.locator(card).getByRole('button', { name: '提醒支付' }).count(), 0);
  await admin.click('#appHeader a[href="/history.html"]');
  await admin.locator('#historyList ' + card).click();
  await admin.click('#historyContinue');
  await waitText(admin, '#orderFunds', '待核对');
  await admin.click('#handlePayment');
  assert.ok(await admin.inputValue('#resolveForm [name=id]'));
  assert.equal(await admin.isEditable('#resolveForm [name=id]'), false);
  await admin.selectOption('#resolveForm [name=approved]', '同意');
  await confirm(admin, 'resolveForm', adminPassword, '/resolve');
  await waitText(admin, '#orderFunds', '可退 ' + actualFare);
  await rider.click('#checkPayment');
  await rider.waitForSelector('#paymentStatus[data-state=SUCCESS]');
  assert.equal(await rider.isDisabled('#paymentForm [type=submit]'), true);
  await admin.click('#startRefund');
  assert.equal(await admin.inputValue('#refundForm [name=orderId]'), id);
  assert.equal(await admin.locator('#refundForm [name=orderId]').evaluate((el) => el.readOnly), true);
  await admin.fill('#refundForm [name=amount]', '3');
  await waitText(admin, '#refundForm', '预计平台退回 ¥0.60，司机扣回 ¥2.40');
  await admin.fill('#refundForm [name=reason]', '行程部分退款测试');
  await confirm(admin, 'refundForm', adminPassword, '/refunds');
  await waitText(admin, '#orderFunds', '可退 ' + money(fareFen - refundFen));
  await waitText(admin, '#orderFunds h3', '平台服务费 20%');
  const distribution = admin.locator('#distribution tbody tr');
  assert.deepEqual(
    (await distribution.nth(0).locator('td').allTextContents()).slice(1),
    [driverFen, refundFen - reversedFen, netFen].map(money),
  );
  assert.deepEqual(
    (await distribution.nth(1).locator('td').allTextContents()).slice(1),
    [platformFen, reversedFen, platformFen - reversedFen].map(money),
  );
  await shot(admin, 'finance-order-refund');
  await admin.click('#allOrders');
  await waitText(admin, '#splitRows', actualFare);
  await shot(admin, 'finance-orders');
  await admin.click('#moneyNav a[href="#overview"]');
  await waitText(admin, '#recentOrders', actualFare);
  await admin.click('#period [data-period=total]');
  for (const [label, value] of [
    ['乘客实付', fareFen],
    ['已退款', refundFen],
    ['平台净收入', platformFen - reversedFen],
    ['司机净收入', netFen],
  ]) {
    assert.equal(await admin.innerText('#balance dt:has-text("' + label + '") + dd'), money(value));
  }
  assert.equal(await admin.locator('#trend .money-bars > div').count(), 7);
  await shot(admin, 'finance-overview');
  await admin.getByRole('button', { name: '按城市', exact: true }).click();
  await waitText(admin, '#trend .city-income', money(platformFen - reversedFen));
  await shot(admin, 'finance-cities');
  await admin.locator('a[href="/operations.html#report"]').click();
  await waitText(admin, '#businessKpis', money(netFen));
  await admin.selectOption('#groupMode', 'tier');
  await waitText(admin, '#businessTable tbody', money(platformFen - reversedFen));
  await shot(admin, 'settled-report');
  await admin.click('#appHeader a[href="/pricing.html"]');
  const pricing = admin.locator('#cities [data-city=XIAN] tr[data-vehicle-type=ECONOMY]');
  await pricing.locator('button.plain').click();
  await admin.fill('#rule [name=baseAmount]', '12');
  await admin.click('#simulateImpact');
  await waitText(admin, '#impactStatus', '共对比 1 笔账单');
  await waitText(admin, '#impactCounts', '涨价 1 单');
  const comparison = admin.locator('#impactTotals tbody tr');
  assert.deepEqual(await comparison.nth(0).locator('td').allTextContents(), [
    '乘客应付',
    actualFare,
    money(fareFen + 200),
    '+¥2.00',
  ]);
  await waitText(admin, '#impactTotals', '+¥0.40');
  await shot(admin, 'historical-fare-impact');
  await admin.fill('#rule [name=baseAmount]', '11');
  assert.ok(await admin.isHidden('#impactResult'));
  console.log('PASS read-only historical simulation with locked split and stale result invalidation');
  await admin.click('#appHeader a[href="/finance.html"]');
  await admin.waitForSelector('#moneyNav');
  await rider.click('#checkPayment');
  await waitText(rider, '#paymentStatus', '¥3.00');
  assert.equal(await rider.isVisible('#paymentForm .fields'), false);
  await waitText(rider, '#netPaid', money(fareFen - refundFen));
  await shot(rider, 'receipt');
  await rider.click('#backToWallet');
  await waitText(rider, '#walletSummary', money(fareFen - refundFen));
  await waitText(rider, '#statementRows', '已部分退款');
  await shot(rider, 'passenger-statement');
  const passengerSize = rider.viewportSize();
  await rider.setViewportSize({ width: 390, height: 844 });
  await shot(rider, 'passenger-wallet-mobile');
  await rider.setViewportSize(passengerSize);
  await rider.selectOption('#statementFilter [name=status]', 'REFUND');
  await rider.fill('#statementFilter [name=orderId]', id);
  await rider.click('#statementFilter button:not([type=reset])');
  await rider.waitForSelector('#statementFilter button:enabled:not([type=reset])');
  assert.equal(await rider.locator('.statement-row').count(), 1);
  await rider.click('#bookNav [aria-controls=ledgerPanel]');
  await rider.waitForSelector('#ledgerTotals strong');
  await rider.click('#bookNav [aria-controls=statement]');
  await rider.click('.statement-row');
  await waitText(rider, '#paymentStatus', '¥3.00');
  console.log('PASS default channel, failed retry, unknown, reconciliation, partial refund');
  let walletReads = 0;
  await driver.route('**/api/finance/wallet', (route) => {
    if (++walletReads === 1) return route.fulfill({ status: 503, body: 'temporarily unavailable' });
    return route.continue();
  });
  await driver.route('**/api/finance/ledger?*', (route) => route.fulfill({ status: 503, body: 'try later' }));
  await driver.click('nav a[href="/finance.html"]');
  const available = '#balance dt:has-text("可提现余额") + dd';
  await waitText(driver, available, money(netFen));
  assert.equal(walletReads, 2);
  await driver.unroute('**/api/finance/wallet');
  await driver.click('#bookNav [aria-controls=ledgerPanel]');
  await waitText(driver, '#ledger', '暂时无法读取记录');
  await driver.unroute('**/api/finance/ledger?*');
  await driver.click('#ledger button');
  await waitText(driver, '#ledgerTotals', money(driverFen));
  await driver.selectOption('#ledgerFilter [name=direction]', 'OUT');
  await driver.fill('#ledgerFilter [name=orderId]', id);
  await driver.click('#ledgerFilter button:not([type=reset])');
  await waitText(driver, '#ledgerTotals', '共 1 笔');
  await waitText(driver, '#ledgerTotals', money(refundFen - reversedFen));
  await driver.click('#ledgerFilter button[type=reset]');
  await waitText(driver, '#ledgerTotals', '共 2 笔');
  await driver.click('#bookNav [aria-controls=driverSplits]');
  for (const fen of [fareFen, platformFen, driverFen, refundFen - reversedFen, netFen]) {
    await waitText(driver, '#driverSplitRows', money(fen));
  }
  await shot(driver, 'finance-driver-split');
  await driver.click('#bookNav [aria-controls=earnings]');
  await driver.waitForSelector('#earnBars button');
  await waitText(driver, '#earnSummary', money(netFen));
  await driver.selectOption('#earnDays', '30');
  await driver.waitForFunction(() => document.querySelectorAll('#earnBars button').length === 30);
  await shot(driver, 'driver-before-payout');
  assert.ok(await driver.isDisabled('#withdrawForm [type=submit]'));
  await driver.fill('#payoutForm [name=accountLabel]', 'TestDriver');
  await confirm(driver, 'payoutForm', password, '/payout-account');
  await driver.click('#cashAll');
  assert.equal(Number(await driver.inputValue('#withdrawForm [name=amount]')), netFen / 100);
  await driver.fill('#withdrawForm [name=amount]', '5');
  await waitText(driver, '#cashHint', money(netFen - 500));
  await shot(driver, 'driver-wallet');
  const driverSize = driver.viewportSize();
  await driver.setViewportSize({ width: 1280, height: 860 });
  await driver.selectOption('#earnDays', '7');
  await driver.waitForFunction(() => document.querySelectorAll('#earnBars button').length === 7);
  await driver.evaluate(() => {
    document.activeElement.blur();
    window.scrollTo(0, 0);
  });
  await shot(driver, 'driver-wallet-desktop');
  await driver.setViewportSize(driverSize);
  // 先取消确认，再让服务端实际受理，故意丢掉成功响应并断开第一次查账。
  let submissions = 0,
    lookups = 0;
  await driver.route('**/api/finance/withdrawals', async (route) => {
    if (route.request().method() !== 'POST') return route.fallback();
    submissions++;
    const response = await route.fetch();
    assert.ok(response.ok());
    await route.abort('failed');
  });
  await driver.route('**/api/finance/withdrawals/lookup', async (route) => {
    if (++lookups === 1) return route.abort('failed');
    return route.continue();
  });
  await driver.fill('#withdrawForm [name=password]', password);
  driver.once('dialog', (dialog) => dialog.dismiss());
  await submit(driver, 'withdrawForm');
  assert.equal(submissions, 0);
  await driver.fill('#withdrawForm [name=password]', password);
  driver.once('dialog', (dialog) => dialog.accept());
  await submit(driver, 'withdrawForm');
  await driver.waitForSelector('#checkWithdrawal:enabled');
  assert.equal(await driver.inputValue('#withdrawForm [name=password]'), '');
  await driver.reload();
  await waitText(driver, '#withdrawRecovery', '已核对上次申请');
  assert.equal(submissions, 1);
  assert.equal(lookups, 2);
  await driver.unroute('**/api/finance/withdrawals');
  await driver.unroute('**/api/finance/withdrawals/lookup');
  console.log('PASS 取消提现、响应丢失、首次核对断网和刷新恢复，仅发起一次提现');
  await waitText(driver, '#withdrawalList', '待审核');
  await waitText(driver, '#balance dt:has-text("提现冻结") + dd', money(500));
  const withdrawal = await driver.locator('#withdrawalList details').first().getAttribute('data-withdrawal');
  await driver.click('#withdrawalList summary');
  await waitText(driver, '#withdrawalList', withdrawal);
  await admin.click('#moneyNav a[href="#withdrawalPanel"]');
  await admin.click('#withdrawalList tbody tr .finance-row-action');
  assert.equal(await admin.inputValue('#reviewForm [name=id]'), withdrawal);
  assert.equal(await admin.isEditable('#reviewForm [name=id]'), false);
  await admin.selectOption('#reviewForm [name=approved]', '同意');
  await confirm(admin, 'reviewForm', adminPassword, '/review');
  await driver.click('#withdrawals');
  await waitText(driver, '#withdrawalList', '已到账');
  await waitText(driver, '#balance dt:has-text("提现冻结") + dd', money(0));
  await waitText(driver, available, money(netFen - 500));
  await shot(driver, 'withdrawal');
  await admin.click('#moneyNav a[href="#reconciliation"]');
  await waitText(admin, '#reconcileRows', '没有待处理项或账务差异');
  await shot(admin, 'finance-reconciliation');
  for (const p of [driver, admin, rider]) {
    await p.click('nav a[href="/history.html"]');
    if (p === driver) await waitText(p, '#historyStats', money(netFen));
    await p.selectOption('#historyStatus', 'PARTIAL_REFUND');
    await Promise.all([
      p.waitForResponse((r) => r.url().includes('/api/order-history?status=PARTIAL_REFUND') && r.ok()),
      p.click('#historySearch'),
    ]);
    await waitText(p, '#historyList', '部分退款 ¥3.00');
    await p.click('#orderTabs [data-filter=CANCELLED]');
    await p.waitForSelector('#historyList[aria-busy=false]', { state: 'attached' });
    assert.equal(await p.inputValue('#historyStatus'), 'CANCELLED');
    assert.equal(await p.locator('#historyList ' + card).count(), 0);
    await p.click('#orderTabs [data-filter=ALL]');
    await waitText(p, '#historyList', '部分退款 ¥3.00');
    assert.ok(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
    await shot(p, p === driver ? 'driver-orders' : p === admin ? 'admin-orders' : 'passenger-orders');
    await p.click('#historyList ' + card);
    await waitText(p, '#historyTimeline', '退款成功');
    const facts = await p.innerText('#historyFacts');
    for (const value of [expectedQuote, actualFare, '¥3.00']) assert.ok(facts.includes(value), value);
    await shot(p, p === driver ? 'driver-history' : p === admin ? 'admin-history' : 'rider-history');
    if (p === admin) {
      assert.equal(await p.isVisible('#historyShare'), false);
      await p.click('#orderTrace summary');
      for (const text of [
        '订单 #' + id,
        '下单至接单',
        '已接单',
        '计量已封存',
        '最终账单 ' + actualFare,
        '支付失败',
        '支付成功',
        '平台 ' + money(platformFen),
        '司机 ' + money(driverFen),
        '退款成功',
        '平台退回 ¥0.60',
        '司机扣回 ¥2.40',
      ]) {
        await waitText(p, '#traceBody', text);
      }
      assert.ok(await p.locator('#historyDetail').evaluate((el) => el.scrollWidth <= el.clientWidth + 1));
      await shot(p, 'admin-order-trace');
      await p.click('#reloadDetail');
      await p.waitForSelector('#orderTrace summary');
      assert.equal(await p.locator('#orderTrace').evaluate((el) => el.open), false);
    } else {
      assert.equal(await p.isVisible('#orderTrace'), false);
      await verifyTripSummary(p, shot, p === driver);
    }
    await p.keyboard.press('Escape');
  }
  console.log('PASS payout binding, withdrawal review, net income and order history');
}
