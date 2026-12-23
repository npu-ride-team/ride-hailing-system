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

export async function moneyFlow({ rider, driver, admin, password, adminPassword, card, shot, expectedQuote, actualFare }) {
  const fareFen = Math.round(Number(actualFare.slice(1)) * 100)
  assert.ok(fareFen >= 800)
  const balance = (debitFen) => '¥' + ((fareFen - debitFen) / 100).toFixed(2)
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
  }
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
  assert.ok(await admin.inputValue('#resolveForm [name=id]'))
  await confirm(admin, 'resolveForm', adminPassword, '/resolve')
  await waitText(admin, '#orderFunds', '可退 ' + actualFare)
  await rider.click('#checkPayment')
  await rider.waitForSelector('#paymentStatus[data-state=SUCCESS]')
  assert.equal(await rider.isDisabled('#paymentForm [type=submit]'), true)
  await admin.fill('#refundForm [name=amount]', '3')
  await admin.fill('#refundForm [name=reason]', '行程部分退款测试')
  await confirm(admin, 'refundForm', adminPassword, '/refunds')
  await waitText(admin, '#orderFunds', '可退 ' + balance(300))
  await rider.click('#checkPayment')
  await waitText(rider, '#paymentStatus', '¥3.00')
  await shot(rider, 'receipt')
  console.log('PASS default channel, failed retry, unknown, reconciliation, partial refund')
  await driver.click('nav a[href="/finance.html"]')
  await waitText(driver, '#balance dd', balance(300))
  assert.ok(await driver.isDisabled('#withdrawForm [type=submit]'))
  await driver.fill('#payoutForm [name=accountLabel]', 'TestDriver')
  await confirm(driver, 'payoutForm', password, '/payout-account')
  await driver.fill('#withdrawForm [name=amount]', '5')
  await confirm(driver, 'withdrawForm', password, '/withdrawals')
  await waitText(driver, '#withdrawalList', '待审核')
  const withdrawal = await driver.locator('#withdrawalList tbody tr td').nth(3).innerText()
  await admin.fill('#reviewForm [name=id]', withdrawal)
  await confirm(admin, 'reviewForm', adminPassword, '/review')
  await driver.click('#withdrawals')
  await waitText(driver, '#withdrawalList', '已到账')
  await waitText(driver, '#balance dd', balance(800))
  await shot(driver, 'withdrawal')
  for (const p of [driver, admin, rider]) {
    await p.click('nav a[href="/history.html"]')
    if (p === driver) await waitText(p, '#historyStats', balance(300))
    await p.selectOption('#historyStatus', 'PARTIAL_REFUND')
    await Promise.all([
      p.waitForResponse(r => r.url().includes('/api/order-history?status=PARTIAL_REFUND') && r.ok()),
      p.click('#historySearch'),
    ])
    await waitText(p, '#historyList', '部分退款 ¥3.00')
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
