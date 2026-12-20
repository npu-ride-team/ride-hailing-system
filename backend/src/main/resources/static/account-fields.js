// 注册与改密使用相同的字符、字节和确认规则，密码始终按原值提交。
const fields = (() => {
  const get = (id) => document.getElementById(id);
  const bytes = (value) => new TextEncoder().encode(value).length;
  function password(value, min = 8) {
    if (!value.trim()) return '请输入密码，不能只输入空格';
    if ([...value].length < min) return '密码至少需要 ' + min + ' 个字符';
    if (bytes(value) > 72) return '密码已超过 72 字节，请缩短后重试';
    return '';
  }
  function nickname(value, optional = false, max = 12) {
    if (!value.trim() && (!optional || value.length)) return '请输入昵称或清除空格';
    if (/[\x00-\x1f\x7f-\x9f]/.test(value)) return '昵称不能包含控制字符';
    return [...value.trim()].length > max ? '昵称不能超过 ' + max + ' 个字符' : '';
  }
  function confirm(value, original) {
    if (!value) return '请再次输入密码';
    return value === original ? '' : '两次输入的密码不一致';
  }
  function note(id, message = '', state = 'error') {
    const label = get(id + 'Status');
    label.textContent = message;
    label.dataset.state = state;
    get(id).setAttribute('aria-invalid', String(Boolean(message) && state === 'error'));
  }
  function validate(checks) {
    let first;
    for (const [id, error] of Object.entries(checks)) {
      note(id, error);
      if (error && !first) first = get(id);
    }
    first?.focus();
    return !first;
  }
  // 不改输入内容，也不把密码放在 URL、浏览器存储或错误文案里。
  for (const input of document.querySelectorAll('input[type=password]')) {
    const wrap = document.createElement('div');
    wrap.className = 'secret';
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'plain';
    const label = input.labels[0].textContent;
    input.before(wrap);
    wrap.append(input, button);
    function render(visible) {
      input.type = visible ? 'text' : 'password';
      button.textContent = visible ? '隐藏' : '显示';
      button.setAttribute('aria-label', button.textContent + label);
    }
    button.onclick = () => render(input.type === 'password');
    input.form.addEventListener('reset', () => render(false));
    render(false);
  }
  return { get, password, nickname, confirm, note, validate };
})();
