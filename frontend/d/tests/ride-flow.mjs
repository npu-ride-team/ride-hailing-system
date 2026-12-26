import assert from 'node:assert/strict'

async function verifyTripSummary(page, shot, mobile) {
  await page.click('#historyShare summary')
  const preview = page.locator('#sharePreview')
  const text = await preview.inputValue()
  assert.match(text, /部分退款 ¥3\.00/)
  assert.doesNotMatch(text, /→|#|订单编号|乘客|司机|车牌|https?:/)
  // 隔离系统剪贴板，分别覆盖复制成功与被浏览器拒绝的情况。
  await page.evaluate((deny) => {
    Object.defineProperty(navigator, 'share', { configurable: true, value: async data => {
      window.sharedTrip = data
    } })
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: {
      async writeText(value) {
        if (deny) throw new Error('denied')
        window.copiedTrip = value
      },
    } })
  }, mobile)
  await page.click('#copyTrip')
  await page.locator('#shareResult').filter({ hasText: mobile ? '手动复制' : '已复制' }).waitFor()
  if (!mobile) assert.equal(await page.evaluate(() => window.copiedTrip), text)
  if (await page.isVisible('#shareTrip')) {
    await page.click('#shareTrip')
    assert.deepEqual(await page.evaluate(() => window.sharedTrip), { text })
  }
  assert.ok(await page.locator('#historyDetail').evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await shot(page, mobile ? 'driver-summary' : 'passenger-summary')
  await page.check('#includeStops')
  assert.match(await preview.inputValue(), / → /)
  await page.click('#reloadDetail')
  await page.waitForSelector('#historyShare summary')
  assert.equal(await page.isChecked('#includeStops'), false)
  assert.equal(await preview.inputValue(), text)
}

export async function moneyFlow({ rider, driver, admin, password, adminPassword, id, card, shot, expectedQuote, actualFare }) {
  const fareFen = Math.round(Number(actualFare.slice(1)) * 100)
  assert.ok(fareFen >= 800)
  const money = fen => '¥' + (fen / 100).toFixed(2)
  const platformFen = Math.round(fareFen * 20 / 100)
  const driverFen = fareFen - platformFen
  const refundFen = 300
  const reversedFen = 60
  const netFen = driverFen - (refundFen - reversedFen)
  assert.ok(netFen >= 500, '净收入应足以覆盖本次提现')
  const submit = (p, form) => p.click('#' + form + ' [type=submit]')
  const waitText = (p, selector, hasText) =>
    p.locator(selector).filter({ hasText }).first().waitFor()
  const confirm = async (p, form, secret, endpoint) => {
    await p.fill('#' + form + ' [name=password]', secret)
    const [r] = await Promise.all([
      p.waitForResponse((r) => r.request().method() !== 'GET' && r.url().endsWith(endpoint)),
      submit(p, form),
    ])
    assert.equal(r.ok(), true, form + ' HTTP ' + r.status())
    if (p === admin) await p.waitForSelector('#moneyDialog', { state: 'hidden' })
    return r
  }
  // 在已下单、未支付时调整同城同车型费率，验证本单仍按原 20% 结算。
  await admin.click('#appHeader a[href="/finance.html"]')
  await admin.click('#moneyNav a[href="#rates"]')
  await admin.selectOption('#rateCity', 'XIAN')
  await waitText(admin, '#asOf', '北京时间')
  const economy = admin.locator('#rateRows [data-tier=ECONOMY]')
  await economy.getByRole('button').click()
  const rate = admin.locator('#rateForm [name=platformRate]')
  assert.equal(Number(await rate.inputValue()), 20)
  await rate.fill('100.01')
  assert.equal(await rate.evaluate(el => el.validity.rangeOverflow), true)
  await rate.fill('15')
  await waitText(admin, '#rateForm', '司机入账 ¥85.00')
  const change = await confirm(admin, 'rateForm', adminPassword, '/finance/rates')
  const saved = await change.json()
  assert.equal(saved.cityCode, 'XIAN')
  assert.equal(saved.vehicleType, 'ECONOMY')
  assert.equal(saved.platformRate, 15)
  await admin.reload()
  await admin.selectOption('#rateCity', 'XIAN')
  await economy.filter({ hasText: /15(?:\.00)?%/ }).waitFor()
  await shot(admin, 'finance-rates')
  assert.equal(await rider.inputValue('#paymentForm [name=channel]'), 'WECHAT')
  for (const [outcome, state] of [
    ['FAILURE', 'FAILED'],
    ['UNKNOWN', 'UNKNOWN'],
  ]) {
    await rider.selectOption('#paymentForm [name=outcome]', outcome)
    await submit(rider, 'paymentForm')
    await rider.waitForSelector('#paymentStatus[data-state=' + state + ']')
  }
  assert.equal(await rider.isDisabled('#paymentForm [type=submit]'), true)
  await waitText(driver, card, '支付结果待核对')
  assert.equal(await driver.locator(card).getByRole('button', { name: '提醒支付' }).count(), 0)
  await admin.click('#appHeader a[href="/history.html"]')
  await admin.locator('#historyList ' + card).click()
  await admin.click('#historyContinue')
  await waitText(admin, '#orderFunds', '待核对')
  await admin.click('#handlePayment')
  assert.ok(await admin.inputValue('#resolveForm [name=id]'))
  assert.equal(await admin.isEditable('#resolveForm [name=id]'), false)
  await admin.selectOption('#resolveForm [name=approved]', '同意')
  await confirm(admin, 'resolveForm', adminPassword, '/resolve')
  await waitText(admin, '#orderFunds', '可退 ' + actualFare)
  await rider.click('#checkPayment')
  await rider.waitForSelector('#paymentStatus[data-state=SUCCESS]')
  assert.equal(await rider.isDisabled('#paymentForm [type=submit]'), true)
  await admin.click('#startRefund')
  assert.equal(await admin.inputValue('#refundForm [name=orderId]'), id)
  assert.equal(await admin.locator('#refundForm [name=orderId]').evaluate(el => el.readOnly), true)
  await admin.fill('#refundForm [name=amount]', '3')
  await waitText(admin, '#refundForm', '预计平台退回 ¥0.60，司机扣回 ¥2.40')
  await admin.fill('#refundForm [name=reason]', '行程部分退款测试')
  await confirm(admin, 'refundForm', adminPassword, '/refunds')
  await waitText(admin, '#orderFunds', '可退 ' + money(fareFen - refundFen))
  await waitText(admin, '#orderFunds h3', '平台服务费 20%')
  const distribution = admin.locator('#distribution tbody tr')
  assert.deepEqual((await distribution.nth(0).locator('td').allTextContents()).slice(1),
    [driverFen, refundFen - reversedFen, netFen].map(money))
  assert.deepEqual((await distribution.nth(1).locator('td').allTextContents()).slice(1),
    [platformFen, reversedFen, platformFen - reversedFen].map(money))
  await shot(admin, 'finance-order-refund')
  await admin.click('#allOrders')
  await waitText(admin, '#splitRows', actualFare)
  await shot(admin, 'finance-orders')
  await admin.click('#moneyNav a[href="#overview"]')
  await waitText(admin, '#recentOrders', actualFare)
  await admin.click('#period [data-period=total]')
  for (const [label, value] of [
    ['乘客实付', fareFen], ['已退款', refundFen],
    ['平台净收入', platformFen - reversedFen], ['司机净收入', netFen],
  ]) {
    assert.equal(await admin.innerText('#balance dt:has-text("' + label + '") + dd'), money(value))
  }
  assert.equal(await admin.locator('#trend .money-bars > div').count(), 7)
  await shot(admin, 'finance-overview')
  await admin.getByRole('button', { name: '按城市', exact: true }).click()
  await waitText(admin, '#trend .city-income', money(platformFen - reversedFen))
  await shot(admin, 'finance-cities')
  await rider.click('#checkPayment')
  await waitText(rider, '#paymentStatus', '¥3.00')
  await shot(rider, 'receipt')
  console.log('PASS default channel, failed retry, unknown, reconciliation, partial refund')
  await driver.click('nav a[href="/finance.html"]')
  const available = '#balance dt:has-text("可提现余额") + dd'
  await waitText(driver, available, money(netFen))
  for (const fen of [fareFen, platformFen, driverFen, refundFen - reversedFen, netFen]) {
    await waitText(driver, '#driverSplitRows', money(fen))
  }
  await shot(driver, 'finance-driver-split')
  assert.ok(await driver.isDisabled('#withdrawForm [type=submit]'))
  await driver.fill('#payoutForm [name=accountLabel]', 'TestDriver')
  await confirm(driver, 'payoutForm', password, '/payout-account')
  await driver.fill('#withdrawForm [name=amount]', '5')
  await confirm(driver, 'withdrawForm', password, '/withdrawals')
  await waitText(driver, '#withdrawalList', '待审核')
  const withdrawal = await driver.locator('#withdrawalList tbody tr td').nth(3).innerText()
  await admin.click('#moneyNav a[href="#withdrawalPanel"]')
  await admin.click('#withdrawalList tbody tr .finance-row-action')
  assert.equal(await admin.inputValue('#reviewForm [name=id]'), withdrawal)
  assert.equal(await admin.isEditable('#reviewForm [name=id]'), false)
  await admin.selectOption('#reviewForm [name=approved]', '同意')
  await confirm(admin, 'reviewForm', adminPassword, '/review')
  await driver.click('#withdrawals')
  await waitText(driver, '#withdrawalList', '已到账')
  await waitText(driver, available, money(netFen - 500))
  await shot(driver, 'withdrawal')
  await admin.click('#moneyNav a[href="#reconciliation"]')
  await waitText(admin, '#reconcileRows', '没有待处理项或账务差异')
  await shot(admin, 'finance-reconciliation')
  for (const p of [driver, admin, rider]) {
    await p.click('nav a[href="/history.html"]')
    if (p === driver) await waitText(p, '#historyStats', money(netFen))
    await p.selectOption('#historyStatus', 'PARTIAL_REFUND')
    await Promise.all([
      p.waitForResponse(r => r.url().includes('/api/order-history?status=PARTIAL_REFUND') && r.ok()),
      p.click('#historySearch'),
    ])
    await waitText(p, '#historyList', '部分退款 ¥3.00')
    await p.click('#orderTabs [data-filter=CANCELLED]')
    await p.waitForSelector('#historyList[aria-busy=false]', { state:'attached' })
    assert.equal(await p.inputValue('#historyStatus'), 'CANCELLED')
    assert.equal(await p.locator('#historyList ' + card).count(), 0)
    await p.click('#orderTabs [data-filter=ALL]')
    await waitText(p, '#historyList', '部分退款 ¥3.00')
    assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1))
    await shot(p, p === driver ? 'driver-orders' : p === admin ? 'admin-orders' : 'passenger-orders')
    await p.click('#historyList ' + card)
    await waitText(p, '#historyTimeline', '退款成功')
    const facts = await p.innerText('#historyFacts')
    for (const value of [expectedQuote, actualFare, '¥3.00']) assert.ok(facts.includes(value), value)
    await shot(p, p === driver ? 'driver-history' : p === admin ? 'admin-history' : 'rider-history')
    if (p === admin) assert.equal(await p.isVisible('#historyShare'), false)
    else await verifyTripSummary(p, shot, p === driver)
    await p.keyboard.press('Escape')
  }
  console.log('PASS payout binding, withdrawal review, net income and order history')
}
