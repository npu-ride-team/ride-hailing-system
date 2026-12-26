const { get, note } = fields;
const form = get('accessForm');
const username = get('username');
const password = get('password');
const confirmInput = get('confirmPassword');
const nickname = get('nickname');
let registering = false;
let checkVersion = 0;
let unavailableName = '';
let timer;

function feedback(message = '', error = false) {
  get('feedback').textContent = message;
  get('feedback').classList.toggle('error', error);
}

function setMode(create) {
  registering = create;
  unavailableName = '';
  checkVersion++;
  clearTimeout(timer);
  const name = username.value;
  form.reset();
  username.value = name;
  feedback();
  for (const id of ['username', 'password', 'confirmPassword', 'nickname']) note(id);
  for (const id of ['role', 'nicknameField', 'confirmField', 'usernameHint', 'passwordHint']) get(id).hidden = !create;
  for (const input of [get('role'), nickname, confirmInput]) input.disabled = !create;
  get('driverHint').hidden = true;
  password.autocomplete = create ? 'new-password' : 'current-password';
  password.placeholder = create ? '设置登录密码' : '请输入密码';
  get('title').textContent = create ? '注册账号' : '账号登录';
  document.title = get('title').textContent + ' - 行间';
  get('login').textContent = create ? '注册并登录' : '登录';
  get('modeHint').textContent = create ? '已有账号？' : '还没有账号？';
  get('register').textContent = create ? '返回登录' : '注册账号';
  get('accessCaption').textContent = create
    ? '本地测试请使用虚构资料。管理员账号由系统预先创建。'
    : '乘客、司机和管理员共用此入口，登录后自动识别身份。';
  username.focus();
  if (create && name) scheduleCheck();
}

function nameError(name) {
  if (!name) return '请输入用户名';
  if (registering && !/^[A-Za-z0-9_]{3,40}$/.test(name)) return '请用 3–40 位英文字母、数字或下划线';
  return name.length > 40 ? '用户名不能超过 40 个字符' : '';
}

const taken = '用户名已存在，请换一个或返回登录';
function scheduleCheck() {
  const version = ++checkVersion;
  unavailableName = '';
  clearTimeout(timer);
  const name = username.value.trim();
  if (!registering || !name) return;
  timer = setTimeout(async () => {
    const problem = nameError(name);
    if (problem) return note('username', problem);
    try {
      const result = await ui.api('/auth/username-available?username=' + encodeURIComponent(name));
      if (version !== checkVersion || name !== username.value.trim()) return;
      if (result.available) note('username', '用户名可用', 'ok');
      else {
        unavailableName = name;
        note('username', taken);
      }
    } catch {
      if (version === checkVersion) note('username', '暂时无法预查，将在提交时检查', 'pending');
    }
  }, 350);
}

get('register').onclick = () => setMode(!registering);
get('switchPhone').onclick = () => {
  setMode(false);
  form.hidden = true;
  get('phoneForm').hidden = false;
  document.title = '验证码登录 - 行间';
  get('accessCaption').textContent = '管理员请使用账号密码登录。';
  get('phone').focus();
};
get('switchAccount').onclick = () => {
  form.hidden = false;
  get('phoneForm').hidden = true;
  setMode(false);
};
setupPhone(false);
get('role').onchange = () => {
  get('driverHint').hidden = form.elements.role.value !== 'DRIVER';
};
form.oninput = (event) => {
  feedback();
  const input = event.target;
  if (input.id) note(input.id);
  if (input === username) scheduleCheck();
  if (!registering) return;
  if (input === password) note('password', fields.password(password.value));
  if (input === nickname) note('nickname', fields.nickname(nickname.value, true));
  if (input === confirmInput || (input === password && confirmInput.value))
    note('confirmPassword', fields.confirm(confirmInput.value, password.value));
};

form.onsubmit = async (event) => {
  event.preventDefault();
  if (get('login').disabled) return;
  feedback();
  const name = username.value.trim();
  const secret = password.value;
  const checks = { username: nameError(name) };
  if (registering) {
    if (name && unavailableName === name) checks.username = taken;
    checks.nickname = fields.nickname(nickname.value, true);
    checks.password = fields.password(secret);
    checks.confirmPassword = fields.confirm(confirmInput.value, secret);
  } else {
    checks.password = secret.trim() ? '' : '请输入密码';
  }
  if (!fields.validate(checks)) return;
  clearTimeout(timer);
  checkVersion++;
  const controls = [...form.querySelectorAll('input, button')].filter((c) => !c.disabled && !c.closest('[hidden]'));
  const credentials = { username: name, password: secret };
  const role = form.elements.role.value;
  controls.forEach((control) => (control.disabled = true));
  let created = false;
  let focus;
  try {
    if (registering) {
      await ui.api('/auth/register', 'POST', {
        ...credentials,
        role,
        nickname: nickname.value.trim(),
        confirmPassword: confirmInput.value,
      });
      created = true;
    }
    const result = await ui.api('/auth/login', 'POST', credentials);
    if (!result?.token) throw Error('登录响应异常，请重试');
    sessionStorage.setItem('ride.token', result.token);
    form.reset();
    ui.enter();
  } catch (error) {
    if (created) {
      setMode(false);
      feedback('账号已创建，自动登录失败。请用刚设置的密码登录。', true);
      focus = password;
    } else if (registering && error.status === 409) {
      unavailableName = name;
      note('username', taken);
      focus = username;
    } else if (['username', 'password', 'confirmPassword', 'nickname'].includes(error.field)) {
      note(error.field, error.message);
      focus = get(error.field);
    } else {
      feedback(error.message, true);
      if (error.status === 401) focus = password;
    }
  } finally {
    controls.forEach((control) => (control.disabled = false));
    if (!registering) nickname.disabled = confirmInput.disabled = true;
    focus?.focus();
  }
};

const reason = new URLSearchParams(location.search).get('reason');
if (ui.token) ui.enter();
else if (reason === 'changed') feedback('密码已修改，请用新密码登录');
else if (reason === 'phone') feedback('手机号已更新，请重新登录。使用短信登录时，请重新获取登录验证码。');
else if (reason === 'expired') feedback('登录已失效，请重新登录', true);
else if (reason === 'offline') feedback('已清除本地登录信息，未能确认服务器退出状态', true);
else if (reason === 'logout') feedback('已退出登录');
