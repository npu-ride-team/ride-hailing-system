// Usage: node tests/browser-demo.mjs <private session.json> <screenshot directory>
import { chromium } from 'playwright-core'
import { readFile, mkdir } from 'node:fs/promises'
import { join } from 'node:path'
import assert from 'node:assert/strict'

const [sessionFile, output] = process.argv.slice(2)
if (!sessionFile || !output)
  throw new Error('Provide a local session file and screenshot directory')
const { url, tokens, password } = JSON.parse(
  await readFile(sessionFile, 'utf8'),
)
if (new URL(url).hostname !== '127.0.0.1')
  throw new Error('Browser fixture must run on loopback')
const browser = await chromium.launch({
  headless: true,
  ...(process.env.D_BROWSER_EXE
    ? { executablePath: process.env.D_BROWSER_EXE }
    : { channel: 'msedge' }),
})
const views = {}
const orderId = process.env.D_TEST_ORDER_ID || '1'
const appErrors = []
try {
  await mkdir(output, { recursive: true })
  for (const role of ['PASSENGER', 'ADMIN', 'DRIVER']) {
    const page = await browser.newPage({
      viewport: { width: 1050, height: 820 },
      locale: 'zh-CN',
    })
    page.on('pageerror', (error) => appErrors.push(error.message))
    // Invoke the same session check as a returning user; no secrets in the URL or screenshots.
    await page.addInitScript(
      (token) => sessionStorage.setItem('ride.d.session', token),
      tokens[role],
    )
    await page.goto(url)
    console.log('Browser opened', role)
    await page.getByRole('button', { name: '退出', exact: true }).waitFor()
    views[role] = page
  }
  const shot = (page, name) =>
    page.screenshot({
      path: join(output, name + '.png'),
      mask: [page.locator('input[type=password]')],
    })
  const passenger = views.PASSENGER
  const admin = views.ADMIN
  const driver = views.DRIVER
  await passenger.getByLabel('服务城市').selectOption('XIAN')
  await passenger.getByLabel('路线编号').fill('demo-route')
  const [quoteResponse] = await Promise.all([
    passenger.waitForResponse(response => new URL(response.url()).pathname === '/pricing/api/pricing/quotes'),
    passenger.getByRole('button', { name: '获取报价' }).click(),
  ])
  assert.equal(quoteResponse.status(), 200, (await quoteResponse.json()).message)
  await passenger.getByText('¥15.00', { exact: true }).waitFor()
  await shot(passenger, '01-quote')
  // The demo gateway has just created an unpaid order. Closing its city must fail.
  await admin.getByRole('button', { name: '西安 · XIAN · 开通' }).click()
  const cities = admin.locator('section').filter({ has: admin.getByRole('heading', { name: '服务城市' }) })
  const status = cities.getByLabel('状态')
  await status.selectOption('false')
  admin.once('dialog', dialog => dialog.accept())
  await cities.getByRole('button', { name: '保存城市' }).click()
  await admin.getByText('城市仍有订单、司机或车辆占用').waitFor()
  assert.equal(await status.inputValue(), 'true')
  await admin.getByLabel('已完成行程的订单编号').fill(orderId)
  await admin.getByRole('button', { name: '按实际行程出账' }).click()
  await admin.getByText('¥20.00', { exact: true }).waitFor()
  await passenger.getByLabel('订单编号').fill(orderId)
  await passenger.getByRole('button', { name: '查询账单' }).click()
  await passenger.getByText('¥20.00', { exact: true }).waitFor()
  await passenger.getByRole('heading', { name: '实际车费比预估多 ¥5.00' }).waitFor()
  const comparison = passenger.getByRole('table', { name: '订单报价与实际账单对照' })
  await passenger.getByText('账单助手', { exact: true }).click()
  await passenger.getByRole('button', { name: '解释费用' }).click()
  await passenger.getByText(/总额增加5\.00元/).waitFor()
  await passenger.getByText('账单助手', { exact: true }).click()
  assert.match(await comparison.getByRole('row', { name: /超里程费/ }).innerText(), /\+¥4\.00/)
  assert.match(await comparison.getByRole('row', { name: /时长费/ }).innerText(), /\+¥1\.00/)
  await passenger.locator('.comparison').screenshot({ path: join(output, 'fare-comparison.png') })
  await shot(passenger, '02-bill')
  const paymentURL = '**/orders/' + orderId + '/payments'
  let committed
  await passenger.route(
    paymentURL,
    async (route) => {
      committed = await (await route.fetch()).json()
      await route.abort('failed')
    },
    { times: 1 },
  )
  await passenger.getByRole('button', { name: '确认支付' }).click()
  await passenger.getByText(/网络连接中断/).waitFor()
  assert.equal(committed.status, 'SUCCESS')
  await shot(passenger, '03-payment-response-lost')
  await passenger.getByRole('button', { name: '确认支付' }).click()
  await passenger.getByText('支付单 ' + committed.id).waitFor()
  await passenger.getByRole('button', { name: '查询支付记录' }).click()
  await passenger.getByText('支付单 ' + committed.id).waitFor()
  assert.equal(await passenger.getByText(/成功 · ¥20\.00/).count(), 1)
  await shot(passenger, '04-payment-recovered')

  await admin.getByRole('button', { name: '资金审核', exact: true }).click()
  await admin.getByLabel('退款金额（元）').fill('3')
  await admin.getByLabel('退款原因').fill('演示部分退款')
  await admin.getByLabel('二次验证密码', { exact: true }).fill(password)
  await admin.getByRole('button', { name: '提交退款申请' }).click()
  await admin.getByRole('button', { name: '确认模拟渠道成功' }).waitFor()
  await shot(admin, '05-refund-pending')
  await driver.getByRole('button', { name: '刷新钱包' }).click()
  const stat = (name) => driver.locator('.stats > div').filter({ hasText: name }).locator('strong')
  await stat('冻结金额').filter({ hasText: '¥3.00' }).waitFor()
  assert.equal(await stat('可提现余额').innerText(), '¥17.00')
  assert.equal(await stat('钱包总额').innerText(), '¥20.00')
  await admin.getByLabel('二次验证密码', { exact: true }).fill(password)
  await admin.getByRole('button', { name: '确认模拟渠道成功' }).click()
  await admin.getByText(/¥3\.00 · 成功/).waitFor()
  await driver.getByRole('button', { name: '刷新钱包' }).click()
  await stat('钱包总额').filter({ hasText: '¥17.00' }).waitFor()
  assert.equal(await stat('冻结金额').innerText(), '¥0.00')
  await shot(driver, '06-wallet')
  await admin.getByRole('button', { name: '核对余额与流水' }).click()
  await admin.getByText('本次核对无差额').waitFor()
  await admin.getByRole('button', { name: '资金核查', exact: true }).click()
  await admin.getByText('资金异常分析', { exact: true }).click()
  await admin.getByRole('button', { name: '分析最近记录' }).click()
  await admin.getByText('本次样本未发现异常信号').waitFor()
  await admin.getByRole('button', { name: '核对单据与账本' }).click()
  await admin.getByText('逐笔核对无差异').waitFor()
  await admin.getByLabel('业务单号').fill(committed.id)
  await admin.getByRole('button', { name: '查询记录' }).click()
  await admin.getByText('借方 清算账户 · 贷方 可用余额').waitFor()
  await admin.getByText('新建 → 成功').waitFor()
  await shot(admin, '07-review')
  async function download(page, name) {
    const [file] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name, exact: true }).click(),
    ])
    return readFile(await file.path())
  }
  const pdf = await download(passenger, '下载电子行程单 PDF')
  const { PDFDocument } = await import('pdf-lib')
  assert.equal((await PDFDocument.load(pdf)).getPageCount(), 1)
  assert.match((await download(passenger, '下载账单 CSV')).toString(), /"合计",15,20,5/)
  await admin.getByRole('button', { name: '财务报表' }).click()
  await admin.locator('[aria-label^="收入、退款和净收入趋势"] svg').first().waitFor()
  await admin.getByText('15.00%', { exact: true }).first().waitFor()
  assert.match((await download(admin, '导出 CSV')).toString(), /,1,1,20,3,17,"15.00%"/)
  const workbook = await download(admin, '导出 Excel')
  assert.equal(workbook.readUInt32LE(0), 0x04034b50)
  assert.ok(workbook.includes('xl/worksheets/sheet1.xml'))
  await shot(admin, '08-finance')
  await admin.getByRole('button', { name: '异常处理' }).click()
  await admin.getByText('未发现对应单据差异').waitFor()
  const account = driver.locator('section').filter({ hasText: '绑定演示收款账户' })
  await account.getByLabel('账户标识').fill('demo-driver')
  await account.getByLabel('二次验证密码').fill(password)
  await account.getByRole('button', { name: '保存账户' }).click()
  await driver.getByText('收款账户已绑定', { exact: true }).waitFor({ timeout: 15000 })
  const apply = driver.locator('section').filter({ hasText: '提交提现' })
  await apply.getByLabel('金额（元）').fill('1')
  await apply.getByLabel('二次验证密码').fill(password)
  await apply.getByRole('button', { name: '提交提现' }).click()
  await driver.getByText('提现申请已受理，请查看审核状态').waitFor()
  await admin.getByRole('button', { name: '资金审核', exact: true }).click()
  await admin.getByRole('button', { name: '查询申请' }).click()
  await admin.getByLabel('资金操作二次验证密码').fill(password)
  await admin.getByRole('button', { name: '驳回', exact: true }).click()
  await admin.getByText(/¥1\.00 · 已驳回/).waitFor()
  await driver.getByRole('button', { name: '刷新钱包' }).click()
  await driver.getByText(/¥1\.00 · 已驳回/).waitFor()
  await driver.getByRole('button', { name: '查看提现进度' }).click()
  await driver.getByText('财务审核 · 已驳回').waitFor()
  assert.equal(await stat('钱包总额').innerText(), '¥17.00')
  console.log('PASS: dashboard, XLSX, report CSV, fare CSV, PDF, incident query and driver withdrawal timeline')
  assert.deepEqual(appErrors, [])
  console.log(
    'PASS: quote 1500 fen, bill 2000 fen, response-loss retry preserved payment ID, single income, refund 300 fen, wallet 1700 fen, reconciliation clean',
  )
} finally {
  await browser.close()
}
