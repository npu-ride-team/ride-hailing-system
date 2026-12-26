const { get, note, validate } = fields;

async function setup() {
  const [user, profile] = await Promise.all([ui.api('/auth/me'), ui.api('/identity')]);
  await ui.identity(user, profile);
  get('currentPhone').textContent = profile.phone?.replace(/^(\d{3})\d{4}/, '$1****') || '未绑定';
  if (profile.phone) get('phoneTitle').textContent = '更换手机号';
  setupPhone(true);
  setupAvatar();
  if (user.role === 'DRIVER') await setupDriverDocs();
  if (user.role === 'ADMIN') {
    get('contacts').hidden = false;
    get('contactJump').hidden = false;
    get('realName').value = profile.name || '';
    get('email').value = profile.email || '';
    for (const id of ['realName', 'email']) get(id).defaultValue = get(id).value;
    get('contactForm').onsubmit = (e) =>
      submit(e, async () => {
        const name = get('realName').value.trim(),
          email = get('email').value.trim();
        if (!name) throw Error('请填写管理员姓名');
        await ui.api('/identity/admin-contact', 'PUT', { name, email });
        for (const [id, value] of [
          ['realName', name],
          ['email', email],
        ]) {
          get(id).value = value;
          get(id).defaultValue = value;
        }
        ui.notice('联系方式已更新');
      });
  }
  get('username').textContent = user.nickname || user.username;
  setupPersonal(user, profile);
  get('initial').textContent = Array.from(user.username)[0].toUpperCase();
  const sections = [...document.querySelectorAll('.settings-nav a')];
  const menu = get('menuSelect');
  for (const label of ['个人与出行', '账号与安全']) {
    const group = document.createElement('optgroup');
    group.label = label;
    menu.append(group);
    for (const a of sections.filter((a) => !a.hidden)) {
      const security = !!a.previousElementSibling && a.matches('.subnav-label ~ a');
      if (security === (label === '账号与安全')) group.append(new Option(a.textContent, a.hash));
    }
  }
  menu.onchange = () => (location.hash = menu.value);
  const highlight = () => {
    const visible = sections.filter((a) => !a.hidden);
    const active = visible.find((a) => a.hash === location.hash) || visible[0];
    menu.value = active.hash;
    if (active.hash === '#medals') get('medalJump').textContent = '我的勋章';
    for (const a of sections) {
      const panel = get(a.hash.slice(1)).closest('article');
      panel.hidden = a !== active;
      if (a === active) a.setAttribute('aria-current', 'location');
      else a.removeAttribute('aria-current');
    }
    if (location.hash && matchMedia('(max-width:850px)').matches)
      document.querySelector('.mobile-menu').scrollIntoView({ block: 'start' });
  };
  window.addEventListener('hashchange', () => {
    ui.notice('');
    highlight();
  });
  requestAnimationFrame(highlight);
  get('identifier').textContent = '#' + user.id;
  get('roleName').textContent = ui.roles[user.role];
  const nickname = get('nickname');
  nickname.value = user.nickname || '';
  const nicknameLimit = user.role === 'ADMIN' ? 20 : 12;
  nickname.placeholder = '1–' + nicknameLimit + ' 个字符，默认显示用户名';
  const nicknameError = () => fields.nickname(nickname.value, user.role !== 'ADMIN' && !user.nickname, nicknameLimit);
  const min = user.role === 'ADMIN' ? 12 : 8;
  get('passwordHint').textContent = min + '–72 个字符，不能全为空格，最多 72 字节';
  const current = get('currentPassword');
  if (user.role === 'ADMIN') get('passwordHint').textContent = '12–20 位，需包含字母、数字和特殊字符';
  if (!profile.hasPassword) {
    get('passwordTitle').textContent = '设置登录和资金验证密码';
    current.closest('.field').hidden = true;
    current.disabled = true;
  }
  const next = get('newPassword');
  const confirmInput = get('confirmPassword');

  function passwordChecks() {
    return {
      currentPassword: !profile.hasPassword || current.value.trim() ? '' : '请输入原密码',
      newPassword:
        fields.password(next.value, min) ||
        (user.role === 'ADMIN' &&
        (next.value.length > 20 ||
          !/[a-zA-Z]/.test(next.value) ||
          !/\d/.test(next.value) ||
          !/[^a-zA-Z0-9\s]/.test(next.value))
          ? get('passwordHint').textContent
          : '') ||
        (current.value === next.value ? '新密码不能与原密码相同' : ''),
      confirmPassword: fields.confirm(confirmInput.value, next.value),
    };
  }
  nickname.oninput = () => note('nickname', nicknameError());
  get('passwordForm').oninput = (event) => {
    const checks = passwordChecks();
    for (const [id, error] of Object.entries(checks)) {
      if (get(id).value || id === event.target.id) note(id, error);
    }
  };
  if (user.role !== 'ADMIN') {
    get('profileForm').querySelector('button').remove();
    get('personalForm').prepend(nickname.closest('.field'));
    get('profileForm').classList.add('combined');
  }
  get('profileForm').onsubmit = (e) =>
    submit(e, async () => {
      if (!validate({ nickname: nicknameError() })) return;
      const updated = await ui.api('/auth/profile', 'PUT', { nickname: nickname.value.trim() });
      ui.identity(updated);
      nickname.value = updated.nickname;
      get('username').textContent = updated.nickname || user.username;
      note('nickname', '昵称已保存', 'ok');
    });
  get('passwordForm').onsubmit = (e) =>
    submit(e, async () => {
      if (!validate(passwordChecks())) return;
      await ui.api('/auth/password', 'PUT', {
        currentPassword: current.value,
        newPassword: next.value,
        confirmPassword: confirmInput.value,
      });
      get('passwordForm').reset();
      ui.endSession('changed');
    });
}

async function setupDriverDocs() {
  get('driverDocs').hidden = false;
  get('docsJump').hidden = false;
  const info = await ui.api('/driver/eligibility').catch(() => null);
  if (!info) return;
  const labels = {
    DRAFT: '待提交',
    PENDING: '待审核',
    APPROVED: '已通过',
    REJECTED: '已驳回',
    LEGACY: '历史已审核',
    EXPIRED: '已过期',
  };
  const state = info.reviewState || (info.approved ? 'APPROVED' : 'DRAFT');
  const badge = get('driverReviewState');
  badge.textContent = info.disabled ? '已暂停运营' : labels[state] || state;
  badge.dataset.state = info.disabled ? 'DISABLED' : state;
  const hint = get('driverDocsHint');
  const vehicle = get('driverVehicle');
  const link = get('driverDocumentsLink');
  if (info.disabled) {
    hint.textContent = '运营已暂停' + (info.disabledReason ? '：' + info.disabledReason : '。') + ' 请联系管理员处理。';
  } else if (state === 'DRAFT') {
    hint.textContent = '尚未提交证件资料。请填写身份与车辆信息，并上传身份证、驾驶证、行驶证共六张照片。';
  } else if (state === 'PENDING') {
    hint.textContent = '资料已提交，正在等待管理员审核，请留意审核结果。';
  } else if (state === 'REJECTED') {
    hint.textContent = '审核未通过' + (info.feedback ? '：' + info.feedback : '。') + ' 请修改后重新提交。';
  } else if (state === 'EXPIRED') {
    hint.textContent = '证件已过期，请更新证件信息并重新提交审核。';
  } else if (state === 'APPROVED' || state === 'LEGACY') {
    hint.textContent = info.eligible
      ? '资质审核已通过，可在司机工作台选择运营城市并出车。'
      : '资质审核已通过，请联系管理员绑定车辆后再出车。';
  }
  const types = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型' };
  if (info.plateNo) {
    vehicle.hidden = false;
    vehicle.textContent =
      '当前车辆：' + info.plateNo + (info.vehicleType ? '　' + (types[info.vehicleType] || info.vehicleType) : '');
  }
  link.textContent =
    state === 'PENDING'
      ? '查看审核进度 →'
      : state === 'APPROVED' || state === 'LEGACY'
        ? '查看证件信息 →'
        : '去提交证件资料 →';
}

async function submit(event, save) {
  event.preventDefault();
  const button = event.target.querySelector('[type=submit]');
  if (button.disabled) return;
  button.disabled = true;
  ui.notice('');
  try {
    await save();
  } catch (error) {
    if (error.field === 'nickname' && event.target.id === 'profileForm') {
      note('nickname', error.message);
      get('nickname').focus();
    } else if (error.status === 403 && event.target.id === 'passwordForm') {
      note('currentPassword', error.message);
      get('currentPassword').focus();
    } else if (error.name !== 'AbortError') ui.notice(error.message, true);
  } finally {
    button.disabled = false;
  }
}
if (ui.token) setup().catch((e) => ui.notice(e.message, true));
