const photoLabels = {
  identityFront: '身份证人像面',
  identityBack: '身份证国徽面',
  licenceMain: '驾驶证正页',
  licenceCopy: '驾驶证副页',
  registrationMain: '行驶证正页',
  registrationCopy: '行驶证副页',
};
const states = {
  LOADING: '正在加载资料…',
  ERROR: '资料加载失败',
  DRAFT: '待提交',
  PENDING: '审核中',
  REJECTED: '已驳回',
  APPROVED: '已通过',
  LEGACY: '历史资料已审核',
  EXPIRED: '证件已过期',
};

async function validateFile(file) {
  if (!['image/jpeg', 'image/png'].includes(file.type) || file.size > 2 * 1024 * 1024)
    throw Error('请选择 2 MB 以内的 JPG 或 PNG 照片。');
  const signature = file.type === 'image/png' ? [137, 80, 78, 71, 13, 10, 26, 10] : [255, 216, 255];
  const bytes = new Uint8Array(await file.slice(0, signature.length).arrayBuffer());
  if (!signature.every((byte, i) => byte === bytes[i])) throw Error('图片格式不符或文件已损坏，请重新选择。');
}

function preparePhoto(file, image) {
  const { naturalWidth: width, naturalHeight: height } = image;
  const longest = Math.max(width, height);
  const shortest = Math.min(width, height);
  if (shortest < 64 || longest > 6000 || width * height > 14000000)
    throw Error('照片宽高须在 64 至 6000 像素之间，总像素不超过 1400 万。');

  const scale = 2000 / longest;
  if (file.size > 600 * 1024 && scale < 1 && shortest * scale >= 64) {
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(width * scale);
    canvas.height = Math.round(height * scale);
    const context = canvas.getContext('2d');
    context.fillStyle = '#fff';
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.drawImage(image, 0, 0, canvas.width, canvas.height);
    const jpeg = canvas.toDataURL('image/jpeg', 0.85);
    if (jpeg.startsWith('data:image/jpeg;') && jpeg.length <= (2 * 1024 * 1024 * 4) / 3) return jpeg;
  }
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result);
    reader.onerror = () => reject(Error('图片读取失败，请重新选择。'));
    reader.readAsDataURL(file);
  });
}

function documentPhoto(key, title, previous, update) {
  const box = node('div');
  box.className = 'document-photo';
  const label = node('label', title);
  const input = node('input');
  Object.assign(input, { type: 'file', name: key, id: key, accept: 'image/jpeg,image/png', required: true });
  label.htmlFor = key;
  const link = node('a');
  link.target = '_blank';
  link.rel = 'noopener';
  const preview = node('img');
  preview.alt = title;
  link.append(preview);
  const note = node('span');
  note.className = 'photo-status';
  note.id = key + 'Status';
  note.setAttribute('role', 'status');
  input.setAttribute('aria-describedby', note.id);
  const retry = node('button', '重试加载');
  retry.className = 'retry-photo secondary';
  const clear = node('button', '清除选择');
  clear.className = 'clear-photo secondary';
  retry.type = clear.type = 'button';
  box.append(label, link, input, note, retry, clear);
  el('documentPhotos').append(box);

  let active;
  const slot = { key, title, input, dispose, data: null };
  function dispose() {
    if (active) {
      clearTimeout(active.timer);
      active.controller.abort();
      if (active.url) URL.revokeObjectURL(active.url);
      active = null;
    }
    slot.data = null;
    link.hidden = preview.hidden = retry.hidden = clear.hidden = true;
    link.removeAttribute('href');
    preview.removeAttribute('src');
  }
  function status(state, text) {
    box.dataset.state = state;
    note.textContent = text;
    update();
  }
  function reset() {
    dispose();
    input.value = '';
    status('empty', '尚未选择');
  }
  async function read(file) {
    dispose();
    const task = { controller: new AbortController() };
    active = task;
    const current = () => active === task && ui.token === sessionStorage.getItem('ride.token');
    const fail = (message) => {
      if (task !== active) return;
      dispose();
      input.value = '';
      retry.hidden = !!file;
      status('error', message);
    };
    clear.hidden = !file;
    status(file ? 'checking' : 'loading', file ? '正在检查照片…' : '正在加载上次提交的照片…');
    task.timer = setTimeout(() => fail(file ? '读取超时，请重新选择。' : '上次提交的照片加载超时。'), 12000);
    try {
      let source = file;
      if (file) await validateFile(file);
      else {
        const response = await fetch('/api/identity/documents/' + encodeURIComponent(previous), {
          headers: { Authorization: 'Bearer ' + ui.token },
          cache: 'no-store',
          signal: task.controller.signal,
        });
        if (!response.ok) throw Error();
        source = await response.blob();
      }
      if (!current()) return;
      task.url = URL.createObjectURL(source);
      const image = new Image();
      image.src = task.url;
      await image.decode();
      if (!current()) return;
      const data = file ? await preparePhoto(file, image) : null;
      if (!current()) return;
      slot.data = data;
      preview.src = link.href = task.url;
      link.hidden = preview.hidden = false;
      status(file ? 'ready' : 'previous', file ? '本次已选' : '上次提交');
    } catch (error) {
      const reason = error.name === 'Error' && error.message ? error.message : '照片无法读取，请重新选择。';
      fail(file ? reason : '上次提交的照片暂时无法加载。');
    } finally {
      clearTimeout(task.timer);
      if (active === task && !current()) dispose();
    }
  }
  retry.onclick = () => read();
  clear.onclick = () => {
    reset();
    input.focus();
  };
  input.onchange = () => {
    const [file] = input.files;
    if (file) void read(file);
    else reset();
  };
  if (previous) void read();
  else reset();
  return slot;
}

openDirectory('DRIVER', async () => {
  const form = el('application');
  const submit = el('submitApplication');
  const find = el('findPhoto');
  const feedback = el('submitStatus');
  const check = el('checkApplication');
  const retry = el('retryDocuments');
  const revise = el('revise');
  let slots = [];
  let editing = false,
    busy = false,
    uncertain = false,
    applicationId;

  function review(state, text) {
    el('reviewState').parentElement.dataset.state = state;
    el('reviewState').textContent = states[state];
    el('reviewNote').textContent = text;
  }

  function update() {
    const missing = slots.filter((slot) => !slot.data);
    el('photoProgress').hidden = !editing;
    el('photoProgress').textContent = '本次已选 ' + (slots.length - missing.length) + ' / 6 张';
    el('missingPhotos').hidden = !editing || !missing.length;
    el('missingPhotos').textContent = '请补齐' + missing.map((slot) => slot.title).join('、');
    find.hidden = !editing || !missing.length || uncertain;
    find.disabled = busy;
    find.textContent = missing.length ? '前往补充' + missing[0].title : '';
    submit.hidden = !editing;
    submit.disabled = busy || uncertain || missing.length > 0 || slots.length !== 6;
    check.hidden = !uncertain;
    check.disabled = busy;
    form.setAttribute('aria-busy', String(busy));
    el('documentFields').disabled = !editing || busy;
    for (const field of el('documentFields').elements) field.disabled = !editing || busy;
    for (const { input } of slots) {
      input.disabled = busy || !editing;
      input.hidden = !editing;
    }
    for (const button of el('documentPhotos').querySelectorAll('button')) button.disabled = busy;
  }

  function show(profile, driver) {
    const state = driver.reviewState;
    applicationId = profile.applicationId;
    editing = ['DRAFT', 'REJECTED', 'EXPIRED'].includes(state);
    revise.hidden = editing || state === 'PENDING';
    const hint =
      state === 'PENDING'
        ? '资料已提交，请等待管理员审核。'
        : driver.eligible
          ? '请在工作台选择车辆运营城市。'
          : driver.approved && !editing
            ? '请联系管理员绑定车辆。'
            : '请核对证件信息和有效期。';
    review(state, (profile.feedback || hint) + (editing && profile.photos ? ' 本次需重新选择六张照片。' : ''));
    for (const [name, value] of Object.entries({ ...profile, ...profile.vehicle })) {
      const field = form.elements.namedItem(name);
      if (field && typeof value === 'string') field.value = value;
    }
    const reviews = profile.reviews || [];
    el('pastReviews').hidden = !reviews.length;
    el('reviews').replaceChildren(
      ...reviews.map((entry) =>
        node('p', ui.date(entry.created_at) + '　' + states[entry.state] + '　' + (entry.feedback || '无附加意见')),
      ),
    );
    for (const slot of slots) slot.dispose();
    el('documentPhotos').replaceChildren();
    slots = Object.entries(photoLabels).map(([key, title]) => documentPhoto(key, title, profile.photos?.[key], update));
    form.hidden = false;
    update();
  }
  window.addEventListener('pagehide', (event) => {
    if (!event.persisted) for (const slot of slots) slot.dispose();
  });

  async function load() {
    retry.hidden = true;
    review('LOADING', '');
    try {
      const [profile, driver, options] = await Promise.all([
        ui.api('/driver/documents'),
        ui.api('/driver/eligibility'),
        ui.api('/identity/options'),
      ]);
      if (!profile || !states[driver?.reviewState] || !Array.isArray(options?.cities) || !options.types)
        throw Error('司机资料或车辆选项不完整，请重试。');
      const { cityCode, vehicleType } = form.elements;
      cityCode.replaceChildren(...options.cities.map(({ code, name }) => new Option(name, code)));
      vehicleType.replaceChildren(...Object.entries(options.types).map(([code, name]) => new Option(name, code)));
      show(profile, driver);
    } catch (error) {
      if (error.name === 'AbortError') return;
      review('ERROR', error.message);
      retry.hidden = false;
    }
  }
  retry.onclick = load;
  find.onclick = () => {
    const input = slots.find((slot) => !slot.data)?.input;
    if (!input) return;
    input.scrollIntoView({ block: 'center' });
    input.focus({ preventScroll: true });
  };
  revise.onclick = () => {
    if (!confirm('重新提交后将暂停接单，需重新上传六张照片。继续修改？')) return;
    editing = true;
    revise.hidden = true;
    update();
  };
  for (const input of form.querySelectorAll('input[type=date]'))
    input.min = new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });

  check.onclick = async () => {
    if (busy || !uncertain) return;
    busy = true;
    update();
    feedback.textContent = '正在核对提交结果…';
    try {
      const latest = await ui.api('/driver/documents');
      if (!latest?.state || !states[latest.state]) throw Error('暂时无法核对申请状态。');
      if (latest.state === 'PENDING' || (latest.applicationId && latest.applicationId !== applicationId)) {
        show(latest, { reviewState: latest.state, approved: latest.state === 'APPROVED' });
        feedback.textContent = '已获取最新申请。';
      } else feedback.textContent = '暂未查到新申请，已保留填写内容，请确认后再提交。';
      uncertain = false;
    } catch (error) {
      if (error.name !== 'AbortError') feedback.textContent = '核对失败，已保留填写内容。' + error.message;
    } finally {
      busy = false;
      update();
    }
  };

  form.onsubmit = async (event) => {
    event.preventDefault();
    if (!editing || busy || submit.disabled || !form.reportValidity()) return;
    const data = Object.fromEntries(new FormData(form));
    const vehicle = {},
      photos = {};
    for (const key of ['plateNo', 'brand', 'model', 'color', 'cityCode', 'vehicleType']) {
      vehicle[key] = data[key];
      delete data[key];
    }
    for (const slot of slots) {
      photos[slot.key] = slot.data;
      delete data[slot.key];
    }
    busy = true;
    update();
    feedback.textContent = '正在提交审核…';
    try {
      const result = await ui.api('/driver/documents', 'POST', { ...data, vehicle, photos }, { timeout: 60000 });
      if (result?.state !== 'PENDING') throw Error('未收到审核状态。');
      editing = false;
      for (const slot of slots) {
        slot.data = null;
        slot.input.value = '';
        slot.input.parentElement.querySelector('.clear-photo').hidden = true;
        el(slot.key + 'Status').textContent = '已提交';
      }
      review('PENDING', '资料已提交，请等待管理员审核。');
      feedback.textContent = '';
    } catch (error) {
      if (error.name === 'AbortError') return;
      uncertain = !error.status || error.status >= 500 || error.status === 408 || error.status < 400;
      feedback.textContent = uncertain ? '提交结果尚未确认，填写内容已保留。请先核对提交结果。' : error.message;
    } finally {
      busy = false;
      update();
    }
  };
  await load();
});
