import { verifyAftercareRecovery } from './aftercare-flow.mjs';
import assert from 'node:assert/strict';

async function verifyGuideFlow(admin, rider, shot) {
  const category = '行程服务';
  const title = '如何联络接单司机';
  const search = rider.locator('#query [name=q]');
  const select = rider.locator('#query [name=category]');
  const headings = rider.locator('#articles summary');
  const article = headings.filter({ hasText: title });
  const retry = rider.locator('#retryGuides');
  const submit = () => rider.click('#query button:not([type=button])');
  const matches = (url, q, selected) => {
    const params = url.searchParams;
    return (
      url.pathname === '/api/guides' &&
      (params.get('q') || '') === q &&
      (params.get('category') || '') === selected &&
      (params.get('page') || '0') === '0'
    );
  };
  async function load(q, selected, action, status = 200) {
    const [response] = await Promise.all([
      rider.waitForResponse((r) => r.request().method() === 'GET' && matches(new URL(r.url()), q, selected)),
      action(),
    ]);
    assert.equal(response.status(), status);
    return response.json();
  }

  // This keyword occurs only in the published guide's category, not in its title or body.
  await search.fill(category);
  const found = await load(category, '', submit);
  const guide = found.items.find((item) => item.title === title);
  assert.ok(guide?.published && guide.category === category);
  await article.waitFor();
  const previous = await headings.allTextContents();
  await rider.route(
    (url) => matches(url, category, '') && url.searchParams.get('faq') === 'true',
    (route) =>
      route.request().method() === 'GET'
        ? route.fulfill({ status: 503, json: { message: '平台指南暂时不可用' } })
        : route.fallback(),
    { times: 1 },
  );
  await load(category, '', submit, 503);
  await retry.waitFor();
  assert.ok(await article.isVisible());
  assert.deepEqual(await headings.allTextContents(), previous);
  const recovered = await load(category, '', () => retry.click());
  assert.ok(recovered.items.some((item) => item.id === guide.id));
  await retry.waitFor({ state: 'hidden' });
  await article.waitFor();

  await search.fill('联络');
  const filtered = await load('联络', category, () => select.selectOption(category));
  assert.ok(filtered.items.some((item) => item.id === guide.id));
  await article.waitFor();
  const viewport = rider.viewportSize();
  try {
    for (const width of [390, 1280]) {
      await rider.setViewportSize({ width, height: 820 });
      await rider.waitForFunction(() => document.documentElement.scrollWidth <= innerWidth);
      assert.ok(await rider.locator('#library').evaluate((el) => el.scrollWidth <= el.clientWidth + 1));
      await shot(rider, 'guide-flow-' + width);
    }
  } finally {
    await rider.setViewportSize(viewport);
  }

  const missing = '本次隔离测试找不到的指南';
  await search.fill(missing);
  const empty = await load(missing, category, submit);
  assert.deepEqual(empty.items, []);
  await rider.locator('#resultNote').filter({ hasText: '没找到相关指南' }).waitFor();
  assert.equal(await article.isVisible(), false);
  await load('', '', () => rider.click('#resetGuide'));
  await article.waitFor();
  assert.equal(await search.inputValue(), '');
  assert.equal(await select.inputValue(), '');
  assert.equal(await rider.inputValue('#query [name=faq]'), 'false');
  await rider.locator('#resetGuide').waitFor({ state: 'hidden' });

  const draft = '司机暂时无法接听时，请稍后再试。';
  await admin.click('#add');
  await admin.fill('#edit [name=title]', '联系司机的注意事项');
  await admin.fill('#edit [name=content]', draft);
  for (const discard of [false, true]) {
    const [dialog] = await Promise.all([
      admin.waitForEvent('dialog').then(async (d) => {
        if (discard) await d.accept();
        else await d.dismiss();
        return d;
      }),
      admin.click('#dismiss'),
    ]);
    assert.equal(dialog.type(), 'confirm');
    if (!discard) {
      assert.ok(await admin.isVisible('#editor'));
      assert.equal(await admin.inputValue('#edit [name=content]'), draft);
    }
  }
  await admin.locator('#editor').waitFor({ state: 'hidden' });
  console.log('PASS 指南分类检索、失败保留与重试、空结果重置、宽窄屏布局和草稿取消确认');
}

// 使用 browser-accounts 的内存库和分离的角色会话，避免将联调资料写入共享数据库。
export async function verifyDesk({ admin, rider, driver, url, shot }) {
  if (process.argv.includes('--guide-tour')) {
    for (const [p, role, count] of [
      [rider, '乘客', 5],
      [driver, '司机', 5],
      [admin, '管理员', 6],
    ]) {
      const origin = p.url();
      await p.goto(url + '/guides.html');
      await p.locator('#handbook h2').filter({ hasText: role }).waitFor();
      assert.equal(await p.locator('#lessons summary').count(), 18);
      assert.equal(await p.locator('.walk-nav button').count(), count);
      await p.locator('#topics button').nth(1).click();
      await p.waitForFunction(() => document.querySelector('#resultNote').textContent === '');
      assert.ok((await p.locator('#lessons summary').count()) < 18);
      await p.click('#resetGuide');
      await p.waitForSelector('#resetGuide', { state: 'hidden' });
      assert.ok(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
      await shot(p, 'guide-' + role);
      await p.click('.walk-detail a');
      for (let i = 1; i <= count; i++) {
        await p
          .locator('#rideTour strong')
          .filter({ hasText: i + ' / ' + count })
          .waitFor();
        await p.locator('.tour-target').waitFor({ timeout: 9000 });
        if (i === 1) await shot(p, 'guide-step-' + role);
        await p.click('#rideTour button:last-child');
      }
      await p.getByText('已看完全部步骤', { exact: true }).waitFor();
      await p.click('.walk-detail a');
      await p.click('#rideTour button:first-child');
      assert.equal(await p.locator('#rideTour,.tour-target').count(), 0);
      await p.goto(origin);
      await p.waitForSelector('#appHeader #logout');
      console.log('PASS ' + role + '指南、分类、逐步引导、完成及退出');
    }
  }
  const wait = (p, selector, hasText) => p.locator(selector).filter({ hasText }).first().waitFor();
  await admin.goto(url + '/operations.html');
  await admin.waitForSelector('#metrics .metric');
  assert.equal(await admin.locator('#trend div').count(), 7);
  await admin.click('#health summary');
  await wait(admin, '#runtime', '慢请求');
  await admin.click('#health summary');
  await admin.locator('#queue a').filter({ hasText: '司机待审核' }).click();
  await admin.waitForSelector('.review .toolbar');
  assert.equal(await admin.inputValue('[aria-label="审核状态"]'), 'PENDING');
  await admin.goto(url + '/operations.html');
  await admin.locator('#metrics a').first().click();
  await admin.waitForSelector('#historyFrom', { state: 'attached' });
  await admin.waitForFunction(() => document.querySelector('#historyFrom').value !== '');
  assert.equal(await admin.inputValue('#historyFrom'), await admin.inputValue('#historyTo'));
  await admin.goto(url + '/operations.html');
  await admin.waitForSelector('#metrics .metric');
  assert.equal(await admin.locator('#metrics .metric').count(), 6);
  await shot(admin, '80-operations');
  await admin.click('.ops-nav a[href="#report"]');
  await admin.waitForSelector('#businessTable tbody');
  assert.equal(await admin.locator('#dailyBars div').count(), 7);
  await admin.click('#reportRanges [data-days="30"]');
  await admin.waitForFunction(() => document.querySelectorAll('#dailyBars div').length === 30);
  await admin.selectOption('#groupMode', 'city');
  const download = admin.waitForEvent('download');
  await admin.click('#exportReport');
  const exportFile = await download;
  assert.match(exportFile.suggestedFilename(), /经营分析.*csv$/);
  const csv = await (await import('node:fs/promises')).readFile(await exportFile.path(), 'utf8');
  assert.ok(csv.includes('平台净收入') && csv.includes('合计'));
  await shot(admin, 'business-report');
  await admin.click('.ops-nav a[href="#map"]');
  await wait(admin, '#liveTime', '每 10 秒');
  await admin.selectOption('#mapLayer', 'idle');
  await wait(admin, '#regionHelp', '空闲运力');
  await shot(admin, 'operations-map');
  console.log('PASS 运营地图、供需图层、经营分析和 CSV 导出');
  await admin.goto(url + '/guides.html');
  await admin.click('#add');
  await admin.fill('#edit [name=category]', '行程服务');
  await admin.fill('#edit [name=title]', '如何联络接单司机');
  await admin.fill('#edit [name=content]', '在当前行程中打开行程联系。');
  await admin.check('#edit [name=faq]');
  await admin.check('#edit [name=published]');
  await admin.click('#edit button:not([type=button])');
  await wait(admin, '#articles summary', '联络接单司机');
  await rider.goto(url + '/guides.html');
  await rider.fill('#query input', '联络');
  await rider.selectOption('#query [name=faq]', 'true');
  await rider.click('#query button');
  await rider.locator('summary').filter({ hasText: '联络接单司机' }).click();
  await wait(rider, '.prose', '打开行程联系');
  assert.equal(await rider.locator('#add:visible').count(), 0);
  await shot(rider, '80-rider-guide');
  if (process.argv.includes('--guide-flow')) await verifyGuideFlow(admin, rider, shot);
  await admin.goto(url + '/pricing.html');
  await admin.click('#newCity');
  const tang = admin.locator('#tang-xiaotian');
  await tang.locator('#orb').click();
  await tang.getByText('这页怎么用？', { exact: true }).click();
  await tang.getByRole('button', { name: '中心经度', exact: true }).click();
  await tang.getByText(/经度在前/).waitFor();
  await tang.locator('#close').click();
  for (const [field, value] of Object.entries({ code: 'CDTEST', name: '成都', lng: '104.06', lat: '30.67' }))
    await admin.fill('#city [name=' + field + ']', value);
  await admin.click('#city button:not([type])');
  const city = admin.locator('#cities .entry').filter({ hasText: 'CDTEST' });
  await city.filter({ hasText: '暂停运营' }).waitFor();
  await city.getByText('管理价格').click();
  await admin.click('#preview');
  await wait(admin, '#prediction', '¥14.00');
  await shot(admin, '80-rule-preview');
  admin.once('dialog', (dialog) => dialog.accept());
  await admin.locator('#rule button').filter({ hasText: '发布新版本' }).click();
  await admin.waitForSelector('#rules table');
  await city.getByText('编辑').click();
  await admin.selectOption('#city [name=enabled]', 'true');
  await admin.click('#city button:not([type])');
  await city.filter({ hasText: '正常运营' }).waitFor();
  await rider.goto(url + '/passenger/');
  await rider.waitForSelector('#fare-city');
  await rider.click('.shortcuts summary');
  await rider.fill('.shortcuts input[type=search]', '成都');
  await rider.getByRole('button', { name: '成都', exact: true }).click();
  await rider.waitForFunction(() => document.getElementById('fare-city').value === 'CDTEST');
  await rider.reload();
  await rider.waitForFunction(() => document.getElementById('fare-city')?.value === 'CDTEST');
  await rider.selectOption('#fare-city', 'XIAN');
  await rider.waitForSelector('#fare-vehicle:enabled');
  await admin.goto(url + '/admin/drivers/review');
  await admin.waitForSelector('#appHeader #logout');
  console.log('PASS 城市发布与持久选择、计价试算、用户指南和运营概览');
}

export async function verifyAftercare({ admin, rider, driver, url, shot, id }) {
  const path = url + '/journey.html?id=' + id;
  if (process.argv.includes('--aftercare-recovery')) {
    await verifyAftercareRecovery({ admin, rider, driver, url, shot, id });
  } else {
    await rider.goto(path);
    await rider.selectOption('#review [name=rating]', '4');
    await rider.fill('#review [name=comment]', '服务不错');
    await rider.click('#review button');
    await rider.getByText('服务不错').waitFor();
    await rider.selectOption('#report [name=category]', 'COMPLAINT');
    await rider.fill('#report [name=note]', '请核对上车点');
    await rider.click('#report button');
    await rider.locator('#cases').filter({ hasText: '待处理' }).waitFor();
    await admin.goto(url + '/operations.html');
    await admin.locator('#issues .entry').filter({ hasText: '请核对上车点' }).locator('a').click();
    await admin.fill('#cases textarea', '已核对行程记录并回复');
    admin.once('dialog', (dialog) => dialog.accept());
    await admin.click('#cases button');
    await admin.locator('#cases').filter({ hasText: '已核对行程记录并回复' }).waitFor();
  }
  await shot(admin, '80-order-audit');
  if (process.argv.includes('--inbox-flow')) {
    // 通过真实行程创建带订单号的客服工单，检查客服消息不再跳转到行程页。
    await rider.locator('#tang-xiaotian #orb').click();
    await rider
      .locator('#tang-xiaotian #scope')
      .filter({ hasText: '#' + id })
      .waitFor();
    await rider.locator('#tang-xiaotian #human').click();
    const desk = (p) => p.locator('#tang-xiaotian #desk');
    await desk(rider).getByText('＋ 新建咨询').click();
    await desk(rider).locator('textarea').fill('请说明本单的费用明细');
    await desk(rider).getByText('确认提交').click();
    await desk(rider).getByText('请说明本单的费用明细').waitFor();
    await admin.goto(url + '/inbox.html');
    await admin.locator('#letters li').filter({ hasText: '客服咨询' }).getByText('查看工单').first().click();
    await desk(admin).getByText('请说明本单的费用明细').waitFor();
    await desk(admin).locator('textarea').fill('可在本单账单中核对明细');
    await desk(admin).getByText('发送消息', { exact: true }).click();
    await desk(admin).getByText('可在本单账单中核对明细').waitFor();
  }
  await rider.goto(url + '/inbox.html');
  await rider.locator('#letters').filter({ hasText: '售后回复' }).waitFor();
  if (process.argv.includes('--inbox-flow')) {
    const ticket = rider.locator('#letters li').filter({ hasText: '客服回复' }).first();
    await ticket.getByText('查看工单').click();
    await rider.locator('#tang-xiaotian #desk').getByText('可在本单账单中核对明细').waitFor();
    await rider.locator('#tang-xiaotian #close').click();
    const feedback = rider.locator('#letters li').filter({ hasText: '售后回复' }).first();
    assert.equal(await feedback.locator('a').getAttribute('href'), '/journey.html?id=' + id + '#casePanel');
    const size = rider.viewportSize();
    for (const width of [1280, 390, 320]) {
      await rider.setViewportSize({ width, height: 820 });
      // 等待媒体查询把助手从浮窗移入移动端导航，再核对整页和列表的实际宽度。
      await rider.waitForFunction(
        (w) => innerWidth === w && document.getElementById('tang-xiaotian')?.hasAttribute('docked') === w <= 740,
        width,
      );
      await rider.waitForFunction(() => document.documentElement.scrollWidth <= innerWidth, undefined, {
        timeout: 3000,
      });
      await shot(rider, 'inbox-' + width);
      assert.ok(await rider.locator('.mailbox').evaluate((box) => box.scrollWidth <= box.clientWidth));
    }
    await rider.setViewportSize(size);
    await rider.click('#mailCategories [data-category=WALLET]');
    await rider.waitForSelector('[data-category=WALLET][aria-pressed=true]');
    await rider.fill('#mailSearch', String(id));
    await rider.press('#mailSearch', 'Enter');
    await rider.locator('#letters mark').first().waitFor();
    assert.equal(await rider.locator('#letters a').first().getAttribute('href'), '/finance.html?orderId=' + id);
    await shot(rider, 'inbox-bill');
    // 从关键词切到完整订单号，服务端和页面都必须保留资金分类。
    const [exact] = await Promise.all([
      rider.waitForResponse((response) => {
        const path = new URL(response.url());
        return path.pathname === '/api/inbox' && path.searchParams.get('orderId') === String(id);
      }),
      rider.click('#exactMail'),
    ]);
    const scope = await exact.json();
    assert.equal(scope.orderId, String(id));
    assert.ok(
      scope.items.length && scope.items.every((m) => String(m.order_id) === String(id) && m.category === 'WALLET'),
    );
    assert.ok(scope.matchedUnread > 0 && scope.unread > scope.matchedUnread);
    await rider
      .locator('#scopeText')
      .filter({ hasText: '订单 #' + id })
      .waitFor();
    const [written] = await Promise.all([
      rider.waitForResponse(
        (response) => new URL(response.url()).pathname === '/api/inbox/' + scope.items[0].id + '/read',
      ),
      rider.click('#readAll'),
    ]);
    const params = new URL(written.url()).searchParams;
    assert.equal(params.get('orderId'), String(id));
    assert.equal(params.get('category'), 'WALLET');
    assert.equal(params.has('q'), false);
    assert.equal((await written.json()).count, scope.matchedUnread);
    console.log('PASS 消息中心真实接口按订单号与资金分类核对已读范围');
    await rider.locator('#mailScope').filter({ hasText: '匹配未读 0 条' }).waitFor();
    await rider.click('#clearMailFilters');
    const openedReply = rider.locator('#letters li').filter({ hasText: '客服回复' }).first();
    await openedReply.waitFor();
    assert.equal(
      await openedReply.evaluate((li) => li.classList.contains('unread')),
      false,
      '点查看工单打开的客服回复应已读',
    );
    const unreadAfterSale = rider.locator('#letters li.unread').filter({ hasText: '售后回复' }).first();
    await unreadAfterSale.waitFor();
    assert.equal(
      await unreadAfterSale.evaluate((li) => li.classList.contains('unread')),
      true,
      '未打开且非资金分类的售后回复仍未读',
    );
    console.log('PASS 带订单号的客服工单双向直达、售后与资金跳转、窄屏显示及按订单筛选已读');
  }
  await rider.getByRole('button', { name: '全部已读' }).click();
  await rider
    .locator('#messageBadge')
    .filter({ hasText: /^消息$/ })
    .waitFor();
  await driver.goto(path);
  await driver.getByText('服务不错').waitFor();
  assert.equal(await driver.locator('#chatPanel:visible').count(), 0);
  await shot(driver, '80-closed-journey');
  console.log('PASS 评价、投诉、管理员处理、操作审计、消息已读和关闭行程联系');
}
