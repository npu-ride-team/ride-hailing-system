const { get, note, validate } = fields;

async function setup() {
  const [user, profile] = await Promise.all([ui.api('/auth/me'), ui.api('/identity')]);
  ui.identity(user);
  get('currentPhone').textContent = profile.phone || '未绑定';
  if (profile.phone) get('phoneTitle').textContent = '更换手机号';
  setupPhone(true);
  setupAvatar(profile.avatarId);
  get('driverDocuments').hidden = user.role !== 'DRIVER';
  if (user.role === 'ADMIN') {
    get('contacts').hidden = false;
    get('realName').value = profile.name || '';
    get('email').value = profile.email || '';
    get('contactForm').onsubmit = (e) => submit(e, async () => {
      await ui.api('/identity/admin-contact', 'PUT', { name: get('realName').value.trim(), email: get('email').value.trim() });
      ui.notice('联系方式已更新');
    });
  }
  get('username').textContent = user.username;
  get('identifier').textContent = '#' + user.id;
  get('roleName').textContent =
    ui.roles[user.role] +
    (user.role === 'DRIVER' ? (user.approved ? ' · 已审核' : ' · 未通过审核') : '');
  const nickname = get('nickname');
  nickname.value = user.nickname || '';
  const nicknameLimit = user.role === 'ADMIN' ? 20 : 12;
  nickname.placeholder = '1–' + nicknameLimit + ' 个字符，默认显示用户名';
  const nicknameError = () => fields.nickname(nickname.value, false, nicknameLimit);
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
        (user.role === 'ADMIN' && (next.value.length > 20 || !/[a-zA-Z]/.test(next.value) ||
          !/\d/.test(next.value) || !/[^a-zA-Z0-9\s]/.test(next.value)) ? get('passwordHint').textContent : '') ||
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
  get('profileForm').onsubmit = (e) =>
    submit(e, async () => {
      if (!validate({ nickname: nicknameError() })) return;
      const updated = await ui.api('/auth/profile', 'PUT', { nickname: nickname.value.trim() });
      ui.identity(updated);
      nickname.value = updated.nickname;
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
