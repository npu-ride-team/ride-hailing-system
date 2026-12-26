import assert from 'node:assert/strict';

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
  await wait(admin, '#runtime', '慢请求');
  assert.equal(await admin.locator('#metrics .metric').count(), 6);
  await shot(admin, '80-operations');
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
  await admin.goto(url + '/pricing.html');
  await admin.click('#newCity');
  for (const [field, value] of Object.entries({ code: 'CDTEST', name: '成都', lng: '104.06', lat: '30.67' }))
    await admin.fill('#city [name=' + field + ']', value);
  await admin.click('#city button:not([type])');
  const city = admin.locator('#cities .entry').filter({ hasText: 'CDTEST' });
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
  await city.filter({ hasText: '已开通' }).waitFor();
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
  await shot(admin, '80-order-audit');
  await rider.goto(url + '/inbox.html');
  await rider.locator('#letters').filter({ hasText: '售后回复' }).waitFor();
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
