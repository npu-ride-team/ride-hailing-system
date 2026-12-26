const photoLabels = {
  identityFront: '身份证人像面',
  identityBack: '身份证国徽面',
  licenceMain: '驾驶证正页',
  licenceCopy: '驾驶证副页',
  registrationMain: '行驶证正页',
  registrationCopy: '行驶证副页',
};
const states = {
  DRAFT: '待提交',
  PENDING: '审核中',
  REJECTED: '已驳回',
  APPROVED: '已通过',
  LEGACY: '历史资料已审核',
  EXPIRED: '证件已过期',
};
function readFile(file) {
  return new Promise((resolve, reject) => {
    if (!file || !['image/jpeg', 'image/png'].includes(file.type) || file.size > 2 * 1024 * 1024)
      return reject(Error('请提供 2 MB 以内的 JPG 或 PNG 照片'));
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result);
    reader.onerror = () => reject(Error('图片读取失败'));
    reader.readAsDataURL(file);
  });
}
// 手机原图通常有数 MB，先缩小到 2000px 内再上传，减少请求体积与等待时间。
async function shrink(file) {
  const original = await readFile(file);
  if (file.size <= 600 * 1024) return original;
  const image = await new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = () => resolve(img);
    img.onerror = () => reject(Error('图片读取失败'));
    img.src = original;
  });
  const scale = Math.min(1, 2000 / Math.max(image.naturalWidth, image.naturalHeight));
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(image.naturalWidth * scale));
  canvas.height = Math.max(1, Math.round(image.naturalHeight * scale));
  const context = canvas.getContext('2d');
  context.fillStyle = '#fff';
  context.fillRect(0, 0, canvas.width, canvas.height);
  context.drawImage(image, 0, 0, canvas.width, canvas.height);
  return canvas.toDataURL('image/jpeg', 0.85);
}
openDirectory('DRIVER', async () => {
  const form = el('application');
  const [profile, driver] = await Promise.all([
    ui.api('/driver/documents'),
    ui.api('/driver/eligibility'),
    vehicleOptions(form),
  ]);
  const state = driver.reviewState;
  el('reviewState').textContent = states[state];
  el('reviewNote').textContent =
    profile.feedback ||
    (state === 'PENDING'
      ? '资料已提交，请等待管理员审核。'
      : driver.eligible
        ? '请在工作台选择车辆运营城市。'
        : driver.approved
          ? '请联系管理员绑定车辆。'
          : '请核对证件信息和有效期。');
  for (const [key, value] of Object.entries({ ...profile, ...profile.vehicle })) {
    const field = form.elements.namedItem(key);
    if (field && typeof value === 'string') field.value = value;
  }
  for (const review of profile.reviews || []) {
    el('pastReviews').hidden = false;
    el('reviews').append(
      node('p', ui.date(review.created_at) + '　' + states[review.state] + '　' + (review.feedback || '无附加意见')),
    );
  }
  const inputs = {};
  for (const [key, title] of Object.entries(photoLabels)) {
    const field = node('label', title);
    const input = node('input');
    inputs[key] = input;
    Object.assign(input, { type: 'file', name: key, accept: 'image/jpeg,image/png', required: true });
    const link = node('a');
    const preview = node('img');
    preview.alt = title;
    preview.hidden = true;
    link.target = '_blank';
    link.rel = 'noopener';
    link.append(preview);
    function display(url) {
      if (preview.src) URL.revokeObjectURL(preview.src);
      preview.hidden = false;
      preview.src = link.href = url;
    }
    if (profile.photos?.[key]) {
      picture('documents/' + profile.photos[key])
        .then((url) => {
          if (!input.files.length) display(url);
        })
        .catch((e) => ui.notice(e.message, true));
    }
    input.onchange = () => {
      const file = input.files[0];
      if (!file) return;
      if (file.size > 2 * 1024 * 1024 || !['image/jpeg', 'image/png'].includes(file.type)) {
        input.value = '';
        el('submitStatus').textContent = title + ' 须为 2 MB 以内的 JPG 或 PNG';
        return;
      }
      el('submitStatus').textContent = '';
      display(URL.createObjectURL(file));
    };
    field.append(link, input);
    el('documentPhotos').append(field);
  }
  function edit(enabled) {
    el('documentFields').disabled = !enabled;
    el('submitApplication').hidden = !enabled;
    el('revise').hidden = enabled || state === 'PENDING';
    for (const input of Object.values(inputs)) input.hidden = input.disabled = !enabled;
  }
  edit(state === 'DRAFT' || state === 'REJECTED' || state === 'EXPIRED');
  el('revise').onclick = () => {
    if (confirm('重新提交后将暂停接单，需重新上传六张照片。继续修改？')) edit(true);
  };
  form.onsubmit = async (event) => {
    event.preventDefault();
    const button = el('submitApplication');
    if (button.disabled) return;
    button.disabled = true;
    try {
      el('submitStatus').textContent = '正在处理证件照片…';
      const data = Object.fromEntries(new FormData(form));
      const vehicle = {};
      for (const key of ['plateNo', 'brand', 'model', 'color', 'cityCode', 'vehicleType']) {
        vehicle[key] = data[key];
        delete data[key];
      }
      const photos = {};
      for (const key of Object.keys(inputs)) {
        photos[key] = await shrink(data[key]);
        delete data[key];
      }
      el('submitStatus').textContent = '正在提交审核…';
      await ui.api('/driver/documents', 'POST', { ...data, vehicle, photos }, { timeout: 60000 });
      location.reload();
    } catch (e) {
      el('submitStatus').textContent = e.message;
      button.disabled = false;
    }
  };
});
