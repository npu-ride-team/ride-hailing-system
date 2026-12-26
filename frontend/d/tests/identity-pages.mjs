import assert from 'node:assert/strict';

const button = (page, name) => page.getByRole('button', { name, exact: true });
const open = (page, path) => page.goto(new URL(path, page.url()).href);

export async function exerciseIdentityPages({ admin, rider, password, plate }) {
  await rider.click('#switchPhone');
  await rider.fill('#phone', '10000000001');
  await rider.click('#sendCode');
  await rider.locator('#smsStatus').filter({ hasText: '尚未配置' }).waitFor();
  await rider.click('#switchAccount');
  await rider.click('#register');
  await rider.fill('#username', 'identity_rider');
  await rider.fill('#nickname', '联调乘客');
  await rider.fill('#password', password);
  await rider.fill('#confirmPassword', password);
  await rider.click('#login');
  await rider.waitForURL('**/passenger/');
  await rider.click('#appHeader [href="/account.html"]');
  await rider.waitForSelector('#profileForm');
  const photo = await rider.evaluate(() => {
    const c = document.createElement('canvas');
    c.width = 350;
    c.height = 180;
    const ctx = c.getContext('2d');
    ctx.fillStyle = '#bd4332';
    ctx.fillRect(0, 0, 320, 180);
    return c.toDataURL().split(',')[1];
  });
  await rider.setInputFiles('#avatarFile', {
    name: 'crop.png',
    mimeType: 'image/png',
    buffer: Buffer.from(photo, 'base64'),
  });
  await rider.fill('#zoom', '1.5');
  await rider.click('#upload');
  await rider.waitForSelector('#avatar');
  const avatarReady = () =>
    document.querySelector('#navAvatar')?.naturalWidth === 384 &&
    document.querySelector('#navAvatar').src === document.querySelector('#avatar').src;
  await rider.waitForFunction(avatarReady);
  await rider.click('#identity');
  await rider.waitForSelector('#profilePanel:popover-open');
  const originalSize = rider.viewportSize();
  for (const width of [1280, 390]) {
    await rider.setViewportSize({ width, height: 840 });
    await rider.waitForFunction(() => {
      const panel = document.querySelector('#profilePanel').getBoundingClientRect();
      return (
        panel.left >= 0 && panel.right <= innerWidth && document.querySelector('#appHeader').scrollWidth <= innerWidth
      );
    });
    if (process.env.RIDE_NAV_SCREENSHOTS) {
      await rider.screenshot({
        path: process.env.RIDE_NAV_SCREENSHOTS + '/profile-' + width + '.png',
        animations: 'disabled',
        clip: { x: 0, y: 0, width, height: 350 },
      });
    }
  }
  await rider.setViewportSize(originalSize);
  await rider.keyboard.press('Escape');
  await rider.waitForSelector('#profilePanel', { state: 'hidden' });
  await rider.reload();
  await rider.waitForFunction(avatarReady);
  console.log('PASS 顶栏与个人中心头像上传同步、刷新恢复及账号菜单开关');
  await rider.waitForFunction(() => document.querySelector('#avatar')?.naturalWidth === 384);
  await rider.click('#messageBadge');
  await rider.waitForFunction(() => document.querySelector('#navAvatar')?.naturalWidth === 384);
  await rider.locator('#unreadMail').click();
  await rider.waitForSelector('#unreadMail[aria-pressed=true]');
  const message = rider.locator('#letters li').filter({ hasText: '头像已更新' }).first();
  await message.waitFor();
  assert.equal(await message.locator('a').getAttribute('href'), '/account.html');
  for (const width of [1280, 390]) {
    await rider.setViewportSize({ width, height: 800 });
    assert.ok(await rider.locator('.mailbox').evaluate((node) => node.scrollWidth <= node.clientWidth));
    if (process.env.RIDE_NAV_SCREENSHOTS) {
      await rider.screenshot({
        path: process.env.RIDE_NAV_SCREENSHOTS + '/inbox-' + width + '.png',
        animations: 'disabled',
      });
    }
  }
  await rider.setViewportSize(originalSize);
  await button(message, '标为已读').click();
  await message.waitFor({ state: 'hidden' });
  await rider.click('#allMail');
  await message.waitFor();
  assert.equal(await message.locator('button').count(), 0);
  await button(rider, '刷新').click();
  await rider.waitForSelector('#letters[aria-busy=false]');
  assert.equal(await message.locator('button').count(), 0);
  console.log('PASS 消息筛选、单条已读、刷新保持及桌面和手机布局');
  await open(admin, '/passengers.html');
  const row = admin.locator('#records tr').filter({ hasText: 'identity_rider' });
  await button(row, '详情').click();
  await admin.waitForSelector('#passengerAvatar');
  assert.match(await admin.innerText('#personDialog'), /联调乘客/);
  assert.match(await admin.getAttribute('#trips', 'href'), /participant=\d+/);
  await button(admin, '关闭').click();
  admin.once('dialog', (dialog) => dialog.accept());
  await button(row, '停用').click();
  await button(row, '恢复').waitFor();
  await rider.reload();
  await rider.waitForSelector('#accessForm');
  admin.once('dialog', (dialog) => dialog.accept());
  await button(row, '恢复').click();
  await button(row, '停用').waitFor();
  await open(admin, '/vehicles.html');
  const assigned = admin.locator('#records tr').filter({ hasText: plate });
  await assigned.waitFor();
  admin.once('dialog', (dialog) => dialog.accept());
  await button(assigned, '删除').click();
  await admin.locator('#notice').filter({ hasText: '解除司机绑定' }).waitFor();
  await admin.click('#addCar');
  for (const [key, value] of Object.entries({ plateNo: '陕A57125', brand: '测试', model: '车型乙', color: '黑色' })) {
    await admin.fill('#car [name=' + key + ']', value);
  }
  await admin.selectOption('#car [name=cityCode]', 'XIAN');
  await admin.selectOption('#car [name=vehicleType]', 'ECONOMY');
  await button(admin, '保存车辆').click();
  const car = admin.locator('#records tr').filter({ hasText: '陕A57125' });
  await button(car, '修改').click();
  await admin.fill('#car [name=color]', '蓝色');
  await button(admin, '保存车辆').click();
  await car.filter({ hasText: '蓝色' }).waitFor();
  await button(car, '变更记录').click();
  await admin.locator('#changes').filter({ hasText: '黑色 →' }).waitFor();
  await button(admin, '关闭').click();
  admin.once('dialog', (dialog) => dialog.accept());
  await button(car, '删除').click();
  await car.waitFor({ state: 'detached' });
  await open(admin, '/account.html');
  await admin.fill('#realName', '测试管理员');
  await admin.fill('#email', 'admin@example.test');
  await button(admin, '保存联系方式').click();
  await admin.locator('#notice').filter({ hasText: '已更新' }).waitFor();
  console.log('PASS 短信未配置提示、头像裁剪、乘客资料和停用、车辆变更和删除保护、管理员联系方式');
}
