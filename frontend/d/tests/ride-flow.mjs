import assert from 'node:assert/strict'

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
    await p.click('#historyList ' + card)
    await waitText(p, '#historyTimeline', '退款成功')
    const facts = await p.innerText('#historyFacts')
    for (const value of [expectedQuote, actualFare, '¥3.00']) assert.ok(facts.includes(value), value)
    await shot(p, p === driver ? 'driver-history' : p === admin ? 'admin-history' : 'rider-history')
    await p.keyboard.press('Escape')
  }
  console.log('PASS payout binding, withdrawal review, net income and order history')
}
