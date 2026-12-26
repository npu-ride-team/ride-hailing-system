function describeDriver(driver) {
  if (!driver) return '正在查询资格';
  if (driver.disabled) return '已禁止运营' + (driver.disabledReason ? '　' + driver.disabledReason : '');
  if (driver.reviewState === 'DRAFT') return '尚未提交证件';
  if (driver.reviewState === 'REJECTED') return '已驳回，' + driver.feedback;
  if (driver.reviewState === 'EXPIRED') return '证件已过期';
  if (!driver.approved) return '等待管理员审核';
  if (!driver.plateNo) return '已审核，请联系管理员绑定车辆';
  const types = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型' };
  return '已审核　' + driver.plateNo + '　' + (types[driver.vehicleType] || driver.vehicleType);
}

function reviewRow(driver, reload) {
  const row = document.createElement('div');
  row.className = 'order';
  const text = document.createElement('span');
  text.textContent =
    driver.username + ' #' + driver.id + '　' + describeDriver(driver) + (driver.online ? '　在线' : '');
  const actions = document.createElement('div');
  actions.className = 'buttons';
  row.append(text, actions);
  function add(label, action) {
    const button = document.createElement('button');
    button.textContent = label;
    button.className = 'secondary';
    button.onclick = async () => {
      button.disabled = true;
      try {
        await openReview(driver, label, action, reload);
      } catch (error) {
        ui.notice(error.message, true);
      } finally {
        button.disabled = false;
      }
    };
    actions.append(button);
  }
  if (driver.reviewState === 'PENDING') add('审核证件', 'approve');
  if (driver.approved) {
    add(driver.plateNo ? '换绑车辆' : '绑定车辆', 'bind');
    if (driver.plateNo) add('解绑', 'unbind');
    add(driver.disabled ? '恢复运营' : '禁止运营', driver.disabled ? 'enable' : 'disable');
  }
  return row;
}

async function openReview(driver, title, action, reload) {
  const byId = (id) => document.getElementById(id);
  const dialog = byId('review');
  const form = byId('reviewForm');
  const fields = form.elements;
  const submit = byId('confirmReview');
  const cancel = byId('closeReview');
  if (dialog.open) return;
  const path = '/admin/drivers/' + driver.id;
  const review = action === 'approve';
  form.reset();
  byId('reviewError').textContent = '';
  byId('reviewTitle').textContent = title;
  byId('reviewTarget').textContent = driver.username + '　' + describeDriver(driver);
  byId('vehicleFields').hidden = action !== 'bind';
  fields.plateNo.required = action === 'bind';
  byId('feedbackField').hidden = byId('rejectReview').hidden = !review;
  byId('disableReason').hidden = action !== 'disable';
  const submitted = byId('submitted');
  submitted.replaceChildren();
  let vehicle, applicationId;
  const urls = [];
  dialog.onclose = () => {
    urls.forEach((url) => URL.revokeObjectURL(url));
    submitted.replaceChildren();
  };
  if (review) {
    const data = await ui.api(path + '/documents');
    if (data.state !== 'PENDING' || !data.applicationId) throw Error('申请状态已更新，请刷新后重新查看资料。');
    applicationId = data.applicationId;
    vehicle = data.vehicle;
    submitted.append(
      node('p', data.realName + '　' + data.identityNumber + '　' + data.identityExpiry),
      node('p', '驾驶证 ' + data.licenceNumber + '　' + data.licenceExpiry),
      node('p', '行驶证 ' + data.registrationNumber + '　' + data.registrationExpiry),
      node(
        'p',
        [vehicle.plateNo, vehicle.cityCode, vehicle.brand, vehicle.model, vehicle.color, vehicle.vehicleType].join(
          '　',
        ),
      ),
    );
    const titles = {
      identityFront: '身份证人像面',
      identityBack: '身份证国徽面',
      licenceMain: '驾驶证正页',
      licenceCopy: '驾驶证副页',
      registrationMain: '行驶证正页',
      registrationCopy: '行驶证副页',
    };
    for (const [key, title] of Object.entries(titles)) {
      const link = node('a');
      link.href = await picture('documents/' + data.photos[key]);
      urls.push(link.href);
      link.target = '_blank';
      link.rel = 'noopener';
      const image = node('img');
      Object.assign(image, { src: link.href, width: 108, alt: title, title });
      link.append(image);
      submitted.append(link);
    }
  } else if (action === 'bind') {
    fields.plateNo.replaceChildren(new Option('选择车辆', ''));
    const result = await ui.api('/admin/vehicles?binding=FREE&size=100');
    for (const { vehicle: car } of result.items) {
      const option = new Option([car.plateNo, car.brand, car.model, car.cityCode].join('　'), car.plateNo);
      option.dataset.type = car.vehicleType;
      fields.plateNo.add(option);
    }
  }
  byId('reviewHint').textContent = {
    approve: '核对全部六张照片和有效期后，点击确认通过并绑定车辆。驳回时须填写意见。',
    bind: '请先在车辆档案中新增车辆。更换车辆前请先收车。',
    unbind: '解绑后司机需要重新绑定车辆才能上线。',
    disable: '司机将无法上线或接单。已有行程可继续完成。',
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
    const body = { plateNo: fields.plateNo.value, vehicleType: fields.plateNo.selectedOptions[0]?.dataset.type };
    const feedback = fields.feedback.value.trim();
    try {
      if (event.submitter === byId('rejectReview')) await ui.api(path + '/reject', 'POST', { applicationId, feedback });
      else if (review)
        await ui.api(path + '/approve', 'POST', {
          applicationId,
          plateNo: vehicle.plateNo,
          vehicleType: vehicle.vehicleType,
          feedback,
        });
      else if (action === 'bind') await ui.api(path + '/vehicle', 'PUT', body);
      else if (action === 'unbind') await ui.api(path + '/vehicle', 'DELETE');
      else
        await ui.api(path + '/disabled', 'PUT', {
          disabled: action === 'disable',
          reason: fields.reason.value.trim(),
        });
      dialog.close();
      ui.notice(driver.username + '　' + title + '成功');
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
if (ui.token)
  startReview().catch((error) => {
    if (error.name !== 'AbortError') ui.notice(error.message, true);
  });
