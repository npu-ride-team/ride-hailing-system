import assert from 'node:assert/strict';

// Test only the disposable three-account scenario, never a user's session.
export async function checkTang({ rider, admin, driver, shot, actualFare, id }) {
  const tang = (p) => p.locator('#tang-xiaotian');
  async function open(p) {
    await p.bringToFront();
    const root = tang(p);
    await root.locator('#orb').click({ timeout: 8000 });
    await root.locator('#scope').waitFor({ timeout: 8000 });
    return root;
  }
  const ask = async (root, q, answer) => {
    await root.locator('#chat textarea').fill(q);
    await root.locator('#send').click();
    await root.locator('#log .msg:not(.me)').last().filter({ hasText: answer }).waitFor({ timeout: 8000 });
  };
  const r = await open(rider);
  assert.match(await r.locator('#scope').innerText(), new RegExp('#' + id));
  await rider.waitForTimeout(400);
  await shot(rider, 'tang-home');
  await ask(r, '这单为什么比预估贵？', actualFare);
  assert.match(await r.locator('#log').innerText(), /里程费/);
  await rider.waitForTimeout(400);
  await shot(rider, 'tang-bill');
  await ask(r, '起步价是多少？', '每分钟');
  await ask(r, '这单支付成功了吗？', '支付成功');
  await ask(r, '司机绕路了吗？', '规划里程');
  await r.locator('#human').click();
  await r.locator('#desk .primary').click();
  await r.locator('#desk textarea').fill('请帮我复核车费');
  await r.locator('#desk .primary').click();
  await r.locator('#desk .msg').filter({ hasText: '请帮我复核车费' }).waitFor({ timeout: 8000 });
  const d = await open(driver);
  await d.locator('#human').click();
  await d.locator('#desk').filter({ hasText: '暂无咨询记录' }).waitFor({ timeout: 8000 });
  const a = await open(admin);
  await a.locator('#human').click();
  await a.locator('.ticket').first().click();
  await a.locator('#desk textarea').fill('收到，我来核对这笔费用。');
  await a.locator('#desk .primary').click();
  await a.locator('#desk .msg.me').waitFor({ timeout: 8000 });
  await shot(admin, 'tang-desk');
  await rider.bringToFront();
  await r.locator('#desk .msg').filter({ hasText: '我来核对' }).waitFor({ timeout: 9000 });
  await admin.bringToFront();
  await a.locator('#desk textarea').fill('已说明计费明细，谢谢反馈。');
  admin.once('dialog', (dialog) => dialog.accept());
  await a.getByText('回复并结单', { exact: true }).click();
  await rider.bringToFront();
  await r.getByText('5 星', { exact: true }).click({ timeout: 9000 });
  await r.getByText('服务评价 5 星', { exact: true }).waitFor({ timeout: 8000 });
  await r.locator('#close').click();
  await rider.setViewportSize({ width: 390, height: 844 });
  await open(rider);
  await r.locator('#reset').click();
  await rider.waitForTimeout(400);
  await shot(rider, 'tang-mobile');
  console.log('PASS 唐小天　历史订单弹窗、计价规则、费用、支付、路线、人工工单隔离与双向对话');
}
