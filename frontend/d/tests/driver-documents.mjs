import assert from 'node:assert/strict';

// 仅在隔离库生成带测试标识的色块图片，验证表单、六个上传槽及服务端审核。
export async function submitDocuments(driver, plate, type = 'ECONOMY') {
  const previous = driver.url();
  await driver.goto(new URL('/drivers-docs.html', previous).href);
  await driver
    .locator('#reviewState')
    .filter({ hasText: /待提交|已驳回/ })
    .waitFor();
  const values = {
    realName: '联调司机',
    identityNumber: '000000000000000000',
    licenceNumber: 'TEST-DRIVER',
    registrationNumber: 'TEST-CAR',
    licenceExpiry: '2099-12-31',
    identityExpiry: '2099-12-31',
    registrationExpiry: '2099-12-31',
    plateNo: plate,
    brand: '联调',
    model: '课程车辆',
    color: '白色',
  };
  for (const [name, value] of Object.entries(values)) await driver.fill('[name=' + name + ']', value);
  await driver.selectOption('[name=cityCode]', 'XIAN');
  await driver.selectOption('[name=vehicleType]', type);
  const files = driver.locator('#documentPhotos input');
  assert.equal(await files.count(), 6);
  for (let i = 0; i < 6; i++) {
    const png = await driver.evaluate((index) => {
      const canvas = document.createElement('canvas');
      canvas.width = 160;
      canvas.height = 90;
      const ctx = canvas.getContext('2d');
      ctx.fillStyle = '#ddd';
      ctx.fillRect(0, 0, 160, 90);
      ctx.fillStyle = '#111';
      ctx.fillText('TEST PAGE ' + (index + 1), 24, 42);
      return canvas.toDataURL().split(',')[1];
    }, i);
    await files.nth(i).setInputFiles({ name: 'test.png', mimeType: 'image/png', buffer: Buffer.from(png, 'base64') });
  }
  const uploaded = driver.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/driver/documents'),
  );
  await driver.click('#submitApplication');
  assert.equal((await uploaded).status(), 200, '证件上传失败');
  await driver.locator('#reviewState').filter({ hasText: '审核中' }).waitFor();
  await driver.goto(previous);
  await driver.waitForSelector('#appHeader #logout');
}
