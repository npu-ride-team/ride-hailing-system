import assert from 'node:assert/strict';

const comment = '服务不错';
const complaint = '请核对上车点';
const reply = '已核对行程记录并回复';

async function screenshots(p, shot, name) {
  const original = p.viewportSize();
  try {
    for (const width of [1280, 390, 320]) {
      await p.setViewportSize({ width, height: 844 });
      await p.waitForFunction(
        (w) => {
          const assistant = document.getElementById('tang-xiaotian');
          const docked = w <= 740 || !!document.querySelector('[data-assistant-dock]');
          if (innerWidth !== w || assistant?.hasAttribute('docked') !== docked) return false;
          const panels = document.querySelectorAll(
            '.j-panels, #reviewPanel, #reportPanel, #casePanel, #cases form, #aftercareCheck',
          );
          return (
            document.documentElement.scrollWidth <= innerWidth &&
            [...panels].every((panel) => panel.scrollWidth <= panel.clientWidth + 1)
          );
        },
        width,
        { timeout: 5000 },
      );
      await shot(p, 'aftercare-' + name + '-' + width);
    }
  } finally {
    await p.setViewportSize(original);
  }
}

// 只在本次提交和核对期间拦截同一行程。页面上的消息角标等独立请求照常进行。
async function recover(p, base, shot, { selector, suffix, fields, receipt, confirm = false }) {
  const form = p.locator(selector);
  const submit = form.locator('button[type=submit]');
  const check = p.locator('#aftercareCheck');
  const requests = [];
  const dialogs = [];
  const onDialog = async (dialog) => {
    dialogs.push(dialog.type());
    if (dialog.type() === 'confirm') await dialog.accept();
    else await dialog.dismiss();
  };
  const matches = (u) => u.href === base || u.href.startsWith(base + '/') || u.href.startsWith(base + '?');
  let saved;
  const intercept = async (route) => {
    const request = route.request();
    requests.push([request.method(), request.url()]);
    if (request.method() === 'GET') return route.fallback();
    if (requests.length !== 1 || request.method() !== 'POST' || request.url() !== base + suffix)
      return route.fulfill({ status: 409, json: { message: '不允许重复写入或操作其他工单' } });
    // 由隔离服务完成真实写入，只有浏览器收到的回包被替换为 503。
    const response = await route.fetch({ maxRedirects: 0, timeout: 10000 }).catch(() => null);
    if (!response) return route.fulfill({ status: 502, json: { message: '隔离行程服务未响应' } });
    if (!response.ok()) return route.fulfill({ response });
    saved = await response.json();
    return route.fulfill({ status: 503, json: { message: '暂时无法确认提交结果' } });
  };
  await p.route(matches, intercept);
  p.on('dialog', onDialog);
  try {
    const [failed] = await Promise.all([
      p.waitForResponse((r) => r.url() === base + suffix && r.request().method() === 'POST'),
      submit.click(),
    ]);
    assert.equal(failed.status(), 503);
    assert.equal(saved?.[receipt], true, '隔离服务应先确认写入成功');
    await check.waitFor();
    assert.ok(await submit.isDisabled(), '结果待核对时应禁止再次提交');
    const submitted = failed.request().postDataJSON();
    for (const [name, value] of Object.entries(fields)) {
      assert.equal(submitted[name], value);
      assert.equal(await form.locator('[name=' + name + ']').inputValue(), String(value));
    }
    await form.evaluate((node) => node.requestSubmit());
    await screenshots(p, shot, receipt);
    assert.deepEqual(dialogs, confirm ? ['confirm'] : []);
    assert.deepEqual(requests, [['POST', base + suffix]]);
    const [checked] = await Promise.all([
      p.waitForResponse((r) => r.url() === base && r.request().method() === 'GET'),
      check.click(),
    ]);
    assert.equal(checked.status(), 200);
    const data = await checked.json();
    await check.waitFor({ state: 'hidden' });
    assert.deepEqual(
      requests,
      [
        ['POST', base + suffix],
        ['GET', base],
      ],
      '核对只允许重新读取一次行程详情',
    );
    assert.equal(data.order.status, 'PAID');
    return data;
  } finally {
    p.off('dialog', onDialog);
    await p.unroute(matches, intercept);
  }
}

export async function verifyAftercareRecovery({ admin, rider, driver, url, shot, id }) {
  const base = url + '/api/journeys/' + id;
  await rider.goto(url + '/journey.html?id=' + id);
  const category = rider.locator('#report [name=category]');
  const note = rider.locator('#report [name=note]');
  await category.selectOption('COMPLAINT');
  await note.fill(complaint);
  await rider.selectOption('#review [name=rating]', '4');
  await rider.fill('#review [name=comment]', comment);
  const reviewed = await recover(rider, base, shot, {
    selector: '#review',
    suffix: '/review',
    fields: { rating: 4, comment },
    receipt: 'reviewed',
  });
  assert.deepEqual(
    reviewed.reviews.map((r) => [r.rating, r.comment_text]),
    [[4, comment]],
  );
  assert.equal(reviewed.cases.length, 0);
  await rider.locator('#rating', { hasText: comment }).waitFor();
  assert.equal(await category.inputValue(), 'COMPLAINT');
  assert.equal(await note.inputValue(), complaint, '核对评价不得清除尚未提交的投诉草稿');

  const reported = await recover(rider, base, shot, {
    selector: '#report',
    suffix: '/cases',
    fields: { category: 'COMPLAINT', note: complaint },
    receipt: 'submitted',
  });
  assert.equal(reported.cases.length, 1);
  const [issue] = reported.cases;
  assert.equal(issue.category, 'COMPLAINT');
  assert.equal(issue.note, complaint);
  assert.equal(issue.state, 'OPEN');
  await rider.locator('#cases', { hasText: '待处理' }).waitFor();
  await admin.goto(url + '/operations.html');
  await admin.locator('#issues .entry').filter({ hasText: complaint }).locator('a').click();
  await admin.fill('#cases form [name=note]', reply);
  const resolved = await recover(admin, base, shot, {
    selector: '#cases form',
    suffix: '/cases/' + issue.id,
    fields: { result: 'CLOSED', note: reply },
    receipt: 'resolved',
    confirm: true,
  });
  assert.equal(resolved.cases.length, 1);
  assert.equal(resolved.cases[0].id, issue.id);
  assert.equal(resolved.cases[0].state, 'CLOSED');
  assert.equal(resolved.cases[0].resolution, reply);
  for (const action of ['review', 'case-open', 'case-close'])
    assert.equal(resolved.events.filter((event) => event.action === action).length, 1, action);
  await admin.locator('#cases', { hasText: reply }).waitFor();
  assert.equal(await admin.locator('#cases form:visible').count(), 0);
  console.log('PASS 行程评价、投诉、管理员回复回包失联后的只读核对，保留投诉草稿及单次审计记录');
}
