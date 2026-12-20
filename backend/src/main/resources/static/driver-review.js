function describeDriver(driver) {
  if (!driver) return '正在查询资格';
  if (driver.disabled)
    return '已禁止运营' + (driver.disabledReason ? ' · ' + driver.disabledReason : '');
  if (!driver.approved) return '等待管理员审核';
  if (!driver.plateNo) return '已审核 · 请联系管理员绑定车辆';
  const types = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型' };
  return '已审核 · ' + driver.plateNo + ' · ' + (types[driver.vehicleType] || driver.vehicleType);
}

function reviewRow(driver, reload) {
  const row = document.createElement('div');
  row.className = 'order';
  const text = document.createElement('span');
  text.textContent =
    driver.username +
    ' #' +
    driver.id +
    ' · ' +
    describeDriver(driver) +
    (driver.online ? ' · 在线' : '');
  const actions = document.createElement('div');
  actions.className = 'buttons';
  row.append(text, actions);
  function add(label, action) {
    const button = document.createElement('button');
    button.textContent = label;
    button.className = 'secondary';
    button.onclick = () => openReview(driver, label, action, reload);
    actions.append(button);
  }
  if (!driver.approved) add('审核通过', 'approve');
  else {
    add(driver.plateNo ? '换绑车辆' : '绑定车辆', 'bind');
    if (driver.plateNo) add('解绑', 'unbind');
    add(driver.disabled ? '恢复运营' : '禁止运营', driver.disabled ? 'enable' : 'disable');
  }
  return row;
}

function openReview(driver, title, action, reload) {
  const byId = (id) => document.getElementById(id);
  const dialog = byId('review');
  const form = byId('reviewForm');
  const fields = form.elements;
  const submit = byId('confirmReview');
  const cancel = byId('closeReview');
  const vehicle = action === 'bind' || action === 'approve';
  form.reset();
  byId('reviewError').textContent = '';
  byId('reviewTitle').textContent = title;
  byId('reviewTarget').textContent = driver.username + ' · ' + describeDriver(driver);
  byId('vehicleFields').hidden = !vehicle;
  fields.plateNo.required = action === 'bind';
  fields.plateNo.value = driver.plateNo || '';
  fields.vehicleType.value = driver.vehicleType || 'ECONOMY';
  byId('disableReason').hidden = action !== 'disable';
  byId('reviewHint').textContent = {
    approve: '填写测试车牌可同时绑定。留空只通过审核，司机还不能上线。',
    bind: '请使用未被其他司机占用的测试车牌。更换车辆前请先收车。',
    unbind: '解绑后司机需要重新绑定车辆才能上线。',
    disable: '司机将无法上线或接单。请先结束当前行程并收车。',
    enable: '恢复运营后仍需通过审核并绑定车辆才能上线。',
  }[action];
  cancel.onclick = () => dialog.close();
  dialog.oncancel = (event) => {
    if (submit.disabled) event.preventDefault();
  };
  form.onsubmit = async (event) => {
    event.preventDefault();
    if (submit.disabled) return;
    submit.disabled = cancel.disabled = true;
    const path = '/admin/drivers/' + driver.id;
    const plateNo = fields.plateNo.value.trim().toUpperCase();
    const body = { plateNo, vehicleType: fields.vehicleType.value };
    try {
      if (action === 'approve') await ui.api(path + '/approve', 'POST', plateNo ? body : undefined);
      else if (action === 'bind') await ui.api(path + '/vehicle', 'PUT', body);
      else if (action === 'unbind') await ui.api(path + '/vehicle', 'DELETE');
      else
        await ui.api(path + '/disabled', 'PUT', {
          disabled: action === 'disable',
          reason: fields.reason.value.trim(),
        });
      dialog.close();
      ui.notice(driver.username + ' · ' + title + '成功');
      await reload();
    } catch (error) {
      if (dialog.open) byId('reviewError').textContent = error.message;
      else ui.notice(error.message, true);
    } finally {
      submit.disabled = cancel.disabled = false;
    }
  };
  dialog.showModal();
}

// 统一版兼容旧订单书签。仅未安装各端前端的后端保留独立的司机审核页。
async function startReview() {
  const [user, integrated] = await Promise.all([ui.api('/auth/me'), ui.mode]);
  const params = new URLSearchParams(location.search);
  const id = params.get('orderId');
  if (integrated || user.role !== 'ADMIN' || params.has('orderId')) {
    const target = new URL('/history.html', location.origin);
    if (/^[1-9]\d{0,18}$/.test(id)) {
      target.searchParams.set('orderId', id);
      target.hash = 'detail';
    }
    if (params.has('status')) target.searchParams.set('status', params.get('status'));
    return location.replace(target.href);
  }
  await ui.identity(user);
  const refresh = document.getElementById('refresh');
  const list = document.getElementById('drivers');
  document.getElementById('adminPanel').hidden = false;
  async function load() {
    if (refresh.disabled || document.getElementById('review').open) return;
    refresh.disabled = true;
    try {
      const drivers = await ui.api('/admin/drivers');
      list.replaceChildren(...drivers.map((driver) => reviewRow(driver, load)));
      if (!drivers.length) list.textContent = '暂无司机账号';
    } catch (error) {
      if (error.name !== 'AbortError') ui.notice(error.message, true);
    } finally {
      refresh.disabled = false;
    }
  }
  refresh.onclick = load;
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) load();
  });
  await load();
}
if (ui.token) startReview().catch((error) => {
  if (error.name !== 'AbortError') ui.notice(error.message, true);
});
