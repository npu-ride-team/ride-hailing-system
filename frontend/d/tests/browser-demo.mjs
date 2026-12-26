// Usage: node tests/browser-demo.mjs <private session.json> <screenshot directory>
import { chromium } from 'playwright-core';
import { readFile, mkdir } from 'node:fs/promises';
import { join } from 'node:path';
import assert from 'node:assert/strict';

const [sessionFile, output] = process.argv.slice(2);
if (!sessionFile || !output) throw new Error('Provide a local session file and screenshot directory');
const { url, tokens, password } = JSON.parse(await readFile(sessionFile, 'utf8'));
if (new URL(url).hostname !== '127.0.0.1') throw new Error('Browser fixture must run on loopback');
const browser = await chromium.launch({
  headless: true,
  ...(process.env.D_BROWSER_EXE ? { executablePath: process.env.D_BROWSER_EXE } : { channel: 'msedge' }),
});
const views = {};
const orderId = process.env.D_TEST_ORDER_ID || '1';
const appErrors = [];
try {
  await mkdir(output, { recursive: true });
  for (const role of ['PASSENGER', 'ADMIN', 'DRIVER']) {
    const page = await browser.newPage({
      viewport: { width: 1280, height: 800 },
      locale: 'zh-CN',
    });
    page.on('pageerror', (error) => appErrors.push(error.message));
    // Invoke the same session check as a returning user; no secrets in the URL or screenshots.
    await page.addInitScript((token) => sessionStorage.setItem('ride.d.session', token), tokens[role]);
    await page.goto(url);
    console.log('Browser opened', role);
    await page.getByRole('button', { name: '退出', exact: true }).waitFor();
    views[role] = page;
  }
  const shot = async (page, name) => {
    await page.evaluate(() => document.fonts.ready);
    assert.equal(await page.locator('svg path:not([d])').count(), 0, name + ' should render all icons');
    assert.equal(
      await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
      true,
      name + ' must fit the viewport',
    );
    await page.screenshot({
      path: join(output, name + '.png'),
      mask: [page.locator('input[type=password]')],
      maskColor: '#ebe9e5',
      animations: 'disabled',
      fullPage: true,
    });
  };
  async function phone(page, name) {
    const desktop = page.viewportSize();
    for (const viewport of [
      { width: 320, height: 690 },
      { width: 390, height: 844 },
    ]) {
      await page.setViewportSize(viewport);
      assert.equal(
        await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
        true,
        name + ' must fit a ' + viewport.width + 'px screen immediately after resizing',
      );
      // Confirm that the chart itself reflows before capture, even if its container clips overflow.
      await page.waitForFunction(() => {
        const chart = document.querySelector('[aria-label^="收入、退款和净收入趋势"]');
        if (!chart) return true;
        const svg = chart.querySelector('svg');
        return svg && chart.clientWidth > 0 && Math.abs(svg.getBoundingClientRect().width - chart.clientWidth) <= 1;
      });
    }
    await shot(page, name + '-mobile');
    await page.setViewportSize(desktop);
  }
  const passenger = views.PASSENGER;
  const admin = views.ADMIN;
  const driver = views.DRIVER;
  await passenger.getByLabel('服务城市').selectOption('XIAN');
  await passenger.getByLabel('路线编号').fill('demo-route');
  const [quoteResponse] = await Promise.all([
    passenger.waitForResponse((response) => new URL(response.url()).pathname === '/pricing/api/pricing/quotes'),
    passenger.getByRole('button', { name: '获取报价' }).click(),
  ]);
  assert.equal(quoteResponse.status(), 200, (await quoteResponse.json()).message);
  await passenger.getByText('¥15.00', { exact: true }).waitFor();
  await passenger
    .getByRole('timer', { name: /报价剩余 \d+ 秒/ })
    .filter({ hasText: /\d+:\d{2}/ })
    .waitFor();
  await shot(passenger, '01-quote');
  await phone(passenger, '01-quote');
  await passenger.getByRole('button', { name: '支付设置' }).click();
  await passenger.getByRole('radio', { name: /模拟微信/ }).waitFor();
  await shot(passenger, '01-settings');
  await passenger.getByRole('button', { name: '车费试算' }).click();
  await passenger.getByRole('timer').waitFor();
  await passenger.getByLabel('路线编号').fill('changed-route');
  await passenger.getByRole('timer').waitFor({ state: 'detached' });
  await passenger.getByLabel('路线编号').fill('demo-route');
  assert.equal(await passenger.getByText('¥15.00', { exact: true }).count(), 0);
  // The demo gateway has just created an unpaid order. Closing its city must fail.
  await admin.getByRole('button', { name: '西安 XIAN 开通' }).click();
  await shot(admin, '01-city');
  await phone(admin, '01-city');
  const cities = admin.locator('section').filter({ has: admin.getByRole('heading', { name: '服务城市' }) });
  const status = cities.getByLabel('状态');
  await status.selectOption('false');
  admin.once('dialog', (dialog) => dialog.accept());
  await cities.getByRole('button', { name: '保存城市' }).click();
  await admin.getByText('城市仍有订单、司机或车辆占用').waitFor();
  assert.equal(await status.inputValue(), 'true');
  await admin.getByLabel('已完成行程的订单编号').fill(orderId);
  await admin.getByRole('button', { name: '按实际行程出账' }).click();
  await admin.getByText('¥20.00', { exact: true }).waitFor();
  // Exercise publication and comparison without changing STANDARD prices used by this order.
  const rates = admin.locator('section').filter({ has: admin.getByRole('heading', { name: '价格规则', exact: true }) });
  await rates.getByLabel('车型').fill('DEMO_DIFF');
  for (const base of ['1000', '1200']) {
    await rates.getByLabel('起步价（分）').fill(base);
    await rates.getByRole('button', { name: '发布新版本' }).click();
    await rates.getByText('版本 ' + (base === '1000' ? 1 : 2) + ' 已发布', { exact: true }).waitFor();
  }
  await rates.getByRole('listitem').filter({ hasText: '版本 1 ' }).getByRole('button', { name: '设为基准' }).click();
  await rates.getByRole('button', { name: '对比版本 2' }).click();
  const versions = rates.getByRole('table', { name: '价格版本对比' });
  assert.match(await versions.getByRole('row', { name: /起步价/ }).innerText(), /\+¥2\.00/);
  await versions.screenshot({ path: join(output, 'price-versions.png') });
  await rates.getByLabel('车型').fill('STANDARD');
  await versions.waitFor({ state: 'detached' });
  console.log('PASS: route change invalidates quote and version comparison shows 200 fen difference');
  await passenger.getByRole('button', { name: '行程账单' }).click();
  await passenger.getByLabel('订单编号').fill(orderId);
  await passenger.getByRole('button', { name: '查询账单' }).click();
  await passenger.getByText('¥20.00', { exact: true }).waitFor();
  await passenger.getByRole('heading', { name: '实际车费比预估多 ¥5.00' }).waitFor();
  const comparison = passenger.getByRole('table', { name: '订单报价与实际账单对照' });
  await passenger.getByText('账单助手', { exact: true }).click();
  await passenger.getByRole('button', { name: '解释费用' }).click();
  await passenger.getByText(/总额增加5\.00元/).waitFor();
  await passenger.getByText('账单助手', { exact: true }).click();
  assert.match(await comparison.getByRole('row', { name: /超里程费/ }).innerText(), /\+¥4\.00/);
  assert.match(await comparison.getByRole('row', { name: /时长费/ }).innerText(), /\+¥1\.00/);
  await passenger.locator('.comparison').screenshot({ path: join(output, 'fare-comparison.png') });
  await shot(passenger, '02-bill');
  await phone(passenger, '02-bill');
  const repeatedBill = passenger.waitForResponse((response) => response.url().endsWith('/fare-explanation'));
  await passenger.getByLabel('订单编号').press('Enter');
  assert.ok((await repeatedBill).ok());
  await comparison.waitFor();
  const paymentURL = '**/orders/' + orderId + '/payments';
  let committed;
  let paymentPosts = 0;
  await passenger.route(paymentURL, async (route) => {
    if (route.request().method() !== 'POST') return route.continue();
    paymentPosts++;
    committed = await (await route.fetch()).json();
    await shot(passenger, '03-payment-response-lost');
    await route.abort('failed');
  });
  const pay = passenger.getByRole('button', { name: '确认支付' });
  const [recovery] = await Promise.all([
    passenger.waitForResponse((response) => response.url().includes('/payment-attempts?requestKey=')),
    pay.click(),
  ]);
  assert.equal(committed.status, 'SUCCESS');
  assert.equal(new URL(recovery.url()).searchParams.get('requestKey'), committed.requestKey);
  assert.equal((await recovery.json()).find((r) => r.originalAttempt)?.id, committed.id);
  await passenger.getByText('支付单 ' + committed.id).waitFor();
  assert.equal(await pay.isDisabled(), true);
  await passenger.getByRole('button', { name: '查询支付记录' }).click();
  await passenger.getByText('支付单 ' + committed.id).waitFor();
  assert.equal(await passenger.getByText(/成功\s+¥20\.00/).count(), 1);
  assert.equal(paymentPosts, 1);
  await passenger.getByRole('button', { name: '查看支付凭证' }).click();
  const receipt = (await download(passenger, '下载支付凭证 CSV')).toString();
  assert.ok(receipt.includes(committed.id) && receipt.includes(committed.billId));
  assert.match(receipt, /"实付金额（元）","20\.00"/);
  await shot(passenger, '04-payment-recovered');

  await admin.getByRole('button', { name: '资金审核', exact: true }).click();
  const quota = (name) => admin.locator('[aria-label="退款额度"] > div').filter({ hasText: name }).locator('strong');
  await quota('实付').filter({ hasText: '¥20.00' }).waitFor();
  await admin.getByLabel('退款金额（元）').fill('3');
  await admin.getByLabel('退款原因').fill('演示部分退款');
  await admin.getByLabel('二次验证密码', { exact: true }).fill(password);
  const [refundResponse] = await Promise.all([
    admin.waitForResponse((response) => response.request().method() === 'POST' && response.url().endsWith('/refunds')),
    admin.getByRole('button', { name: '提交退款申请' }).click(),
  ]);
  assert.ok(refundResponse.ok(), 'refund HTTP ' + refundResponse.status());
  await admin.getByRole('button', { name: '确认模拟渠道成功' }).waitFor();
  await quota('处理中').filter({ hasText: '¥3.00' }).waitFor();
  assert.equal(await quota('剩余可退').innerText(), '¥17.00');
  await shot(admin, '05-refund-pending');
  await driver.getByRole('button', { name: '刷新钱包' }).click();
  const stat = (name) => driver.locator('.stats > div').filter({ hasText: name }).locator('strong');
  await stat('冻结金额').filter({ hasText: '¥3.00' }).waitFor();
  assert.equal(await stat('可提现余额').innerText(), '¥17.00');
  assert.equal(await stat('钱包总额').innerText(), '¥20.00');
  await admin.getByLabel('二次验证密码', { exact: true }).fill(password);
  await admin.getByRole('button', { name: '确认模拟渠道成功' }).click();
  await admin.getByText(/¥3\.00\s+成功/).waitFor();
  await quota('已退款').filter({ hasText: '¥3.00' }).waitFor();
  assert.equal(await quota('处理中').innerText(), '¥0.00');
  assert.equal(await quota('剩余可退').innerText(), '¥17.00');
  await driver.getByRole('button', { name: '刷新钱包' }).click();
  await stat('钱包总额').filter({ hasText: '¥17.00' }).waitFor();
  assert.equal(await stat('冻结金额').innerText(), '¥0.00');
  const ledger = driver.locator('section').filter({ hasText: '资金流水' });
  await ledger.locator('li').filter({ hasText: '退款冻结' }).waitFor();
  await driver.getByLabel('流水类型').selectOption('INCOME');
  await ledger.locator('li').filter({ hasText: '退款冻结' }).waitFor({ state: 'detached' });
  await ledger.locator('li').filter({ hasText: '¥20.00 行程收入' }).waitFor();
  assert.equal(await ledger.locator('p b').innerText(), '¥17.00');
  await driver.getByLabel('流水类型').selectOption('');
  await ledger.locator('li').filter({ hasText: '退款冻结' }).waitFor();
  await shot(driver, '06-wallet');
  await phone(driver, '06-wallet');
  await driver.getByRole('button', { name: '隐藏余额' }).click();
  assert.equal(await stat('钱包总额').innerText(), '••••');
  await driver.getByRole('button', { name: '显示余额' }).click();
  await admin.getByRole('button', { name: '核对余额与流水' }).click();
  await admin.getByText('本次核对无差额').waitFor();
  await admin.getByRole('button', { name: '资金核查', exact: true }).click();
  await admin.getByText('资金异常分析', { exact: true }).click();
  await admin.getByRole('button', { name: '分析最近记录' }).click();
  await admin.getByText('本次样本未发现异常信号').waitFor();
  await admin.getByRole('button', { name: '核对单据与账本' }).click();
  await admin.getByText('逐笔核对无差异').waitFor();
  await admin.getByLabel('业务单号').fill(committed.id);
  await admin.getByRole('button', { name: '查询记录' }).click();
  await admin.getByText('借方 清算账户 贷方 可用余额').waitFor();
  await admin.getByText('新建 → 成功').waitFor();
  await shot(admin, '07-review');
  async function download(page, name) {
    const [file] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name, exact: true }).click(),
    ]);
    return readFile(await file.path());
  }
  const pdf = await download(passenger, '下载电子行程单 PDF');
  const { PDFDocument } = await import('pdf-lib');
  assert.equal((await PDFDocument.load(pdf)).getPageCount(), 1);
  assert.match((await download(passenger, '下载账单 CSV')).toString(), /"合计",15,20,5/);
  await admin.getByRole('button', { name: '财务报表' }).click();
  await admin.locator('[aria-label^="收入、退款和净收入趋势"] svg').first().waitFor();
  await admin.getByText('15.00%', { exact: true }).first().waitFor();
  assert.match((await download(admin, '导出 CSV')).toString(), /,1,1,20,3,17,"15.00%"/);
  const workbook = await download(admin, '导出 Excel');
  assert.equal(workbook.readUInt32LE(0), 0x04034b50);
  assert.ok(workbook.includes('xl/worksheets/sheet1.xml'));
  await shot(admin, '08-finance');
  await phone(admin, '08-finance');
  await admin.getByRole('button', { name: '异常处理' }).click();
  await admin.getByText('未发现对应单据差异').waitFor();
  await driver.getByRole('button', { name: /收款账户/ }).click();
  const account = driver.locator('section').filter({ hasText: '绑定演示收款账户' });
  await account.getByLabel('账户标识').fill('demo-driver');
  await account.getByLabel('二次验证密码').fill(password);
  await account.getByRole('button', { name: '保存账户' }).click();
  await driver.getByText('收款账户已绑定', { exact: true }).waitFor({ timeout: 15000 });
  await driver.getByRole('button', { name: '提现', exact: true }).click();
  const apply = driver.locator('section').filter({ hasText: '提交提现' });
  await apply.getByLabel('金额（元）').fill('1');
  await apply.getByLabel('二次验证密码').fill(password);
  await apply.getByRole('button', { name: '提交提现' }).click();
  await driver.getByText('提现申请已受理，请查看审核状态').waitFor();
  await admin.getByRole('button', { name: '资金审核', exact: true }).click();
  await admin.getByRole('button', { name: '查询申请' }).click();
  await admin.getByLabel('资金操作二次验证密码').fill(password);
  await admin.getByRole('button', { name: '驳回', exact: true }).click();
  await admin.getByText(/¥1\.00\s+已驳回/).waitFor();
  await admin.getByLabel('提现状态').selectOption('REJECTED');
  await admin.locator('li').filter({ hasText: '¥1.00 已驳回' }).waitFor();
  assert.equal(await admin.getByRole('button', { name: '驳回', exact: true }).count(), 0);
  await driver.getByRole('button', { name: '刷新钱包' }).click();
  await driver.getByText(/¥1\.00\s+已驳回/).waitFor();
  await driver.getByRole('button', { name: '查看提现进度' }).click();
  await driver.getByText('财务审核 已驳回').waitFor();
  assert.equal(await stat('钱包总额').innerText(), '¥17.00');
  console.log('PASS: dashboard, XLSX, report CSV, fare CSV, PDF, incident query and driver withdrawal timeline');
  assert.deepEqual(appErrors, []);
  console.log(
    'PASS: quote 1500 fen, bill 2000 fen, auto-recovered payment after one POST, CSV receipt, refund 300 fen, 1700 fen remaining and wallet, reconciliation clean',
  );
} finally {
  await browser.close();
}
