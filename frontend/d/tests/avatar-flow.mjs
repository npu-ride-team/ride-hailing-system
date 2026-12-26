import assert from 'node:assert/strict';

const upload = (request) => request.method() === 'PUT' && new URL(request.url()).pathname === '/api/identity/avatar';
const picture = (url) => url.pathname.startsWith('/api/identity/avatars/');
const saved = (page) => page.waitForResponse((r) => upload(r.request()));
const downloaded = (page) => page.waitForResponse((r) => r.request().method() === 'GET' && picture(new URL(r.url())));

async function fixture(page) {
  // 横向的测试图在不同位置有不同的图案，左右平移后画布应发生变化。
  const png = await page.evaluate(() => {
    const canvas = document.createElement('canvas');
    canvas.width = 560;
    canvas.height = 320;
    const ctx = canvas.getContext('2d');
    const sky = ctx.createLinearGradient(0, 0, 0, 240);
    sky.addColorStop(0, '#81c9d5');
    sky.addColorStop(1, '#ffe2a8');
    ctx.fillStyle = sky;
    ctx.fillRect(0, 0, 560, 320);
    ctx.fillStyle = '#ff8458';
    ctx.beginPath();
    ctx.arc(367, 138, 43, 0, 2 * Math.PI);
    ctx.fill();
    ctx.fillStyle = '#448679';
    ctx.fill(new Path2D('M0 128 Q130 60 300 184 T560 120 V320 H0 Z'));
    ctx.fillStyle = '#145c61';
    ctx.fill(new Path2D('M0 210 Q110 292 300 220 T560 190 V320 H0 Z'));
    return canvas.toDataURL('image/png').split(',')[1];
  });
  return { name: 'sunset.png', mimeType: 'image/png', buffer: Buffer.from(png, 'base64') };
}

async function screenshots(page, shot, name) {
  const original = page.viewportSize();
  for (const width of [1280, 390]) {
    await page.setViewportSize({ width, height: 844 });
    await page.waitForFunction((width) => {
      if (innerWidth !== width || document.documentElement.scrollWidth > width) return false;
      const dialog = document.querySelector('#cropper[open]');
      // 缩放到手机宽度时，等待助手停靠到顶栏并应用样式。
      if (!dialog) {
        const orb = document.querySelector('#tang-xiaotian')?.shadowRoot?.querySelector('#orb');
        return width > 740 || !orb || orb.getBoundingClientRect().width <= 40;
      }
      const bounds = dialog.getBoundingClientRect();
      return bounds.left >= 0 && bounds.right <= width && dialog.scrollWidth <= dialog.clientWidth;
    }, width);
    assert.equal(await page.isVisible('#cropper #tang-xiaotian'), false, '助手不能遮挡头像裁剪控件');
    await shot(page, name + '-' + width);
  }
  await page.setViewportSize(original);
}

async function synced(page, previous = '') {
  await page.waitForFunction((previous) => {
    const avatar = document.querySelector('#avatar');
    const nav = document.querySelector('#navAvatar');
    return (
      [avatar, nav].every((img) => img && !img.hidden && img.naturalWidth === 384 && img.naturalHeight === 384) &&
      avatar.src === nav.src &&
      avatar.src !== previous
    );
  }, previous);
  return page.getAttribute('#avatar', 'src');
}

async function customPhoto(page, shot) {
  const file = await fixture(page);
  for (const invalid of [
    { name: 'wrong.gif', mimeType: 'image/gif', buffer: file.buffer },
    { ...file, buffer: Buffer.alloc(2 * 1024 * 1024 + 1) },
  ]) {
    await page.setInputFiles('#avatarFile', invalid);
    await page.getByText('请选择 2 MB 以内的 JPG 或 PNG 照片', { exact: true }).waitFor();
    assert.equal(await page.isVisible('#cropper'), false);
    await page.click('#notice button');
  }
  await page.setInputFiles('#avatarFile', { ...file, buffer: Buffer.from('broken') });
  await page.getByText('图片无法读取，请重新选择。', { exact: true }).waitFor();
  await page.click('#notice button');
  await page.setInputFiles('#avatarFile', file);
  await page.waitForSelector('#cropper[open]');
  const preview = () => page.locator('#preview').evaluate((canvas) => canvas.toDataURL());
  const original = await preview();
  await page.fill('#zoom', '1.5');
  const zoomed = await preview();
  assert.ok(zoomed !== original, '缩放未改变裁剪预览');
  const bounds = await page.locator('#preview').boundingBox();
  const x = bounds.x + bounds.width / 2;
  const y = bounds.y + bounds.height / 2;
  const beforeDrag = await page.inputValue('#horizontal');
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x + bounds.width / 6, y, { steps: 6 });
  await page.mouse.up();
  assert.notEqual(await page.inputValue('#horizontal'), beforeDrag, '拖动画布未更新横向位置');
  assert.ok((await preview()) !== zoomed, '拖动画布未改变裁剪预览');
  await page.keyboard.press('Escape');
  await page.waitForSelector('#cropper', { state: 'hidden' });
  await page.setInputFiles('#avatarFile', file);
  await page.waitForSelector('#cropper[open]');
  assert.ok((await preview()) === original, '取消后重新打开应恢复初始裁剪');
  await page.fill('#zoom', '1.5');
  await page.fill('#horizontal', '0.5');
  const adjusted = await preview();
  assert.ok(adjusted !== zoomed, '平移未改变裁剪预览');
  await page.click('#resetCrop');
  assert.ok((await preview()) === original, '重置应恢复选图时的裁剪范围');
  await page.fill('#zoom', '1.5');
  await page.fill('#horizontal', '0.5');
  await screenshots(page, shot, 'avatar-crop');

  const release = Promise.withResolvers();
  await page.route(
    '**/api/identity/avatar',
    async (route) => {
      if (!upload(route.request())) return route.fallback();
      await release.promise;
      await route.fulfill({ status: 503, json: { message: '头像暂时无法保存，请稍后重试' } });
    },
    { times: 1 },
  );
  const [request] = await Promise.all([page.waitForRequest(upload), page.click('#upload')]);
  try {
    for (const selector of ['#chooseAvatar', '#customPhoto', '#upload', '#closeCrop']) {
      assert.ok(await page.isDisabled(selector), selector + ' 在保存期间仍可操作');
    }
    assert.equal(await page.locator('#portraits button:enabled').count(), 0, '保存期间仍可改选头像');
    await page.keyboard.press('Escape');
    assert.ok(await page.isVisible('#cropper[open]'), '保存期间按 Esc 不应退出');
  } finally {
    release.resolve();
  }
  const failed = await request.response();
  assert.equal(failed.status(), 503);
  await page.waitForSelector('#cropper[open] #upload:enabled');
  await page.waitForSelector('#cropStatus:not(:empty)');
  assert.equal(await page.inputValue('#zoom'), '1.5');
  assert.equal(await page.inputValue('#horizontal'), '0.5');
  assert.ok((await preview()) === adjusted, '保存失败后裁剪范围改变');
  await screenshots(page, shot, 'avatar-upload-failed');

  const [retried, image] = await Promise.all([saved(page), downloaded(page), page.click('#upload')]);
  assert.equal(retried.status(), 200);
  assert.ok(retried.request().postDataJSON().image === failed.request().postDataJSON().image, '重试上传的图片已改变');
  assert.equal(image.status(), 200);
  const { avatarId } = await retried.json();
  assert.equal(new URL(image.url()).pathname, '/api/identity/avatars/' + avatarId);
  await page.waitForSelector('#cropper', { state: 'hidden' });
  const src = await synced(page);
  await screenshots(page, shot, 'avatar-upload-recovered');
  return src;
}

async function presetPhoto(page, shot, previous) {
  // 保存走隔离后端，仅拦截图片读取；刷新必须重新获取已保存的同一张图片。
  await page.route(picture, (route) =>
    route.request().method() === 'GET' ? route.fulfill({ status: 503 }) : route.fallback(),
  );
  let confirmed = false;
  page.once('dialog', (dialog) => {
    confirmed = dialog.type() === 'confirm';
    return dialog.accept();
  });
  const [updated, failed] = await Promise.all([
    saved(page),
    downloaded(page),
    page.click('#portraits button:nth-child(2)'),
  ]);
  assert.ok(confirmed);
  assert.equal(updated.status(), 200);
  assert.equal(failed.status(), 503);
  const path = '/api/identity/avatars/' + (await updated.json()).avatarId;
  assert.equal(new URL(failed.url()).pathname, path);
  await page.waitForSelector('#avatarRetry:enabled');
  assert.equal(await synced(page), previous, '读取失败后应保留原头像');
  assert.ok(!(await page.textContent('#notice')).includes('头像已更新'), '不应残留上一次的成功提示');
  await screenshots(page, shot, 'avatar-refresh-failed');
  await page.unroute(picture);
  const documentStart = await page.evaluate(() => performance.timeOrigin);
  await page.route(
    picture,
    (route) => route.fulfill({ status: 200, contentType: 'image/jpeg', body: Buffer.from([0xff, 0xd8, 0xff, 0xd9]) }),
    { times: 1 },
  );
  const [broken] = await Promise.all([downloaded(page), page.click('#avatarRetry')]);
  assert.equal(broken.status(), 200);
  assert.equal(new URL(broken.url()).pathname, path);
  await broken.finished();
  await page.waitForSelector('#avatarRetry:enabled');
  assert.equal(await synced(page), previous, '损坏的图片不应替换原头像');
  const [recovered] = await Promise.all([downloaded(page), page.click('#avatarRetry')]);
  assert.equal(recovered.status(), 200);
  assert.equal(new URL(recovered.url()).pathname, path);
  await page.waitForSelector('#avatarRetry', { state: 'hidden' });
  await synced(page, previous);
  assert.equal(await page.evaluate(() => performance.timeOrigin), documentStart, '重试加载头像不应刷新整个页面');
  await screenshots(page, shot, 'avatar-refresh-recovered');
}

async function driverProfile({ page, url, register, anonymous, shot }) {
  const p = await page(url);
  try {
    await p.goto(url);
    await anonymous(p);
    await register(p, 'avatar_driver', true);
    await p.waitForSelector('#appHeader #logout');
    await p.goto(url + '/account.html#driverDocs');
    await p.click('.preview-card summary');
    await p.waitForSelector('#driverPreview strong');
    await p.setInputFiles('#avatarFile', await fixture(p));
    await p.click('#upload');
    const src = await synced(p);
    const preview = '#driverPreview img';
    await p.waitForSelector(preview);
    assert.equal(await p.getAttribute(preview, 'src'), src);
    await shot(p, 'avatar-driver-preview');
    await p.click('.settings-nav a[href="#privacy"]');
    for (const visible of [false, true]) {
      await p.setChecked('#visibleAvatar', visible);
      const [response] = await Promise.all([
        p.waitForResponse((r) => r.url().endsWith('/api/personal/privacy') && r.request().method() === 'PUT'),
        p.click('#privacyForm button'),
      ]);
      assert.equal(response.status(), 200);
      await p.waitForSelector(preview, { state: visible ? 'attached' : 'detached' });
      assert.equal(await p.getAttribute('#avatar', 'src'), src, '隐私设置不应隐藏自己的头像');
    }
    await p.click('.settings-nav a[href="#driverDocs"]');
    await p.waitForSelector('.preview-card[open] #driverPreview img');
    assert.equal(await p.getAttribute(preview, 'src'), src);
    console.log('PASS 司机乘客视角预览跟随新头像与隐私开关');
  } finally {
    await p.close();
  }
}

export async function verifyAvatarFlow({ page, url, register, anonymous, shot }) {
  const p = await page(url);
  try {
    await p.goto(url);
    await anonymous(p);
    await register(p, 'avatar_flow');
    await p.waitForSelector('#appHeader #logout');
    await p.goto(url + '/account.html#profileForm');
    await p.waitForSelector('#portraits button');
    let uploads = 0;
    p.on('request', (request) => {
      if (upload(request)) uploads++;
    });
    const previous = await customPhoto(p, shot);
    assert.equal(uploads, 2, '裁剪保存失败后应只手动重试一次');
    await presetPhoto(p, shot, previous);
    assert.equal(uploads, 3, '预设头像重试加载时不应重复保存');
    console.log('PASS 头像缩放平移、裁剪重置、保存失败保留、头像库刷新重试及顶栏同步');
  } finally {
    await p.close();
  }
  await driverProfile({ page, url, register, anonymous, shot });
}
