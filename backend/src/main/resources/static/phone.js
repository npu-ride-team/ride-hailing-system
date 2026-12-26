function setupPhone(binding) {
  const get = (id) => document.getElementById(id);
  const form = get('phoneForm');
  const phone = get('phone');
  const code = get('code');
  const role = get('phoneRole');
  const send = get('sendCode');
  const submit = form.querySelector('[type=submit]');
  const status = get('smsStatus');
  const label = submit.textContent;
  if (binding) {
    const accountRole = get('appHeader').dataset.role;
    if (accountRole === 'DRIVER') get('bindHint').textContent += '司机将同时收车。';
    if (accountRole === 'ADMIN') get('bindHint').textContent += '管理员仍需使用账号密码登录。';
  }
  // 仅在当前页面按号码记录发码进度，不保存验证码。
  const deliveries = new Map();
  let number = phone.value;
  let codeRevision = 0;
  let timer;
  let verifying = false;

  function feedback(message = '', state = '') {
    status.textContent = message;
    status.dataset.state = state;
    status.classList.toggle('error', state === 'error');
  }
  function field(input, message = '') {
    input.setAttribute('aria-invalid', String(!!message));
    get(input.id + 'Status').textContent = message;
    return !message;
  }
  function checkPhone() {
    return field(phone, /^1[0-9]{10}$/.test(phone.value) ? '' : '请输入以 1 开头的 11 位手机号');
  }
  function checkCode() {
    return field(code, /^[0-9]{6}$/.test(code.value) ? '' : '请输入 6 位数字验证码');
  }
  function render() {
    clearTimeout(timer);
    const delivery = deliveries.get(number);
    const now = Date.now();
    const seconds = delivery?.retryAt ? Math.ceil((delivery.retryAt - now) / 1000) : 0;
    const sending = delivery?.pending;
    submit.disabled = !!sending || verifying;
    send.disabled = submit.disabled || seconds > 0;
    send.textContent = sending ? '发送中…' : seconds > 0 ? seconds + ' 秒后重发' : delivery ? '重新获取' : '获取验证码';
    if (!delivery || sending) return;
    if (delivery.expiresAt <= now) {
      deliveries.delete(number);
      if (status.dataset.state === 'sent') feedback('验证码已过期，请重新获取。', 'error');
      return;
    }
    timer = setTimeout(render, seconds > 0 ? Math.min(1000, delivery.retryAt - now) : delivery.expiresAt - now);
  }
  function showDelivery() {
    const delivery = deliveries.get(number);
    if (delivery?.pending) feedback('正在向尾号 ' + number.slice(-4) + ' 发送验证码…');
    else if (delivery?.consumed) feedback('此验证码已失效，请重新获取。', 'error');
    else if (delivery && delivery.expiresAt > Date.now())
      feedback('验证码已发至尾号 ' + number.slice(-4) + '，' + delivery.lifetime + ' 内有效。', 'sent');
    else feedback();
    render();
  }
  function changeNumber() {
    if (number === phone.value) return;
    number = phone.value;
    for (const [key, item] of deliveries) if (item.expiresAt <= Date.now()) deliveries.delete(key);
    code.value = '';
    field(code);
    field(phone);
    if (number.length === 11) checkPhone();
    showDelivery();
  }
  phone.oninput = phone.onchange = changeNumber;
  phone.onblur = () => {
    if (phone.value) checkPhone();
  };
  code.oninput = () => {
    codeRevision++;
    field(code);
    if (code.value.length === 6) checkCode();
    if (status.dataset.state === 'error') showDelivery();
  };
  code.onblur = () => {
    if (code.value) checkCode();
  };
  get('switchAccount')?.addEventListener('click', () => {
    code.value = '';
    field(code);
    showDelivery();
  });
  window.addEventListener('pageshow', render);

  send.onclick = async () => {
    changeNumber();
    if (send.disabled) return;
    if (!checkPhone()) return phone.focus();
    const target = number;
    const previous = deliveries.get(target);
    const started = Date.now();
    const revision = codeRevision;
    deliveries.set(target, { pending: true });
    showDelivery();
    try {
      const response = await ui.api(binding ? '/identity/phone/send' : '/auth/sms/send', 'POST', { phone: target });
      const retry = response?.retrySeconds;
      const ttl = response?.expiresIn ?? 300;
      if (!Number.isInteger(retry) || retry <= 0 || !Number.isInteger(ttl) || ttl < retry || ttl > 3600)
        throw Error('无法确认发送结果，请检查短信后再试。');
      deliveries.set(target, {
        retryAt: started + retry * 1000,
        expiresAt: started + ttl * 1000,
        lifetime: ttl % 60 ? ttl + ' 秒' : ttl / 60 + ' 分钟',
      });
      if (target !== number) return;
      if (codeRevision === revision) code.value = '';
      field(code);
      showDelivery();
      if (!form.closest('[hidden]') && [phone, send, document.body].includes(document.activeElement)) code.focus();
    } catch (error) {
      if (previous && previous.expiresAt > Date.now()) deliveries.set(target, previous);
      else deliveries.delete(target);
      if (target !== number) return;
      render();
      if (error.name !== 'AbortError') feedback(error.message, 'error');
    }
  };

  form.onsubmit = async (event) => {
    event.preventDefault();
    changeNumber();
    if (verifying || submit.disabled) return;
    if (!checkPhone()) return phone.focus();
    if (!checkCode()) return code.focus();
    const body = { phone: number, code: code.value };
    if (binding && !window.confirm('确认绑定尾号 ' + number.slice(-4) + ' 的手机号？绑定后所有设备都需要重新登录。'))
      return;
    verifying = true;
    const controls = form.querySelectorAll('input, select, button');
    for (const control of controls) control.disabled = true;
    submit.textContent = '验证中…';
    feedback();
    try {
      if (binding) {
        const result = await ui.api('/identity/phone', 'PUT', body);
        if (result?.changed !== true) throw Error('暂时无法确认绑定结果，请先核对当前手机号。');
        ui.endSession('phone');
      } else {
        const result = await ui.api('/auth/sms/login', 'POST', { ...body, role: role.value });
        if (typeof result?.token !== 'string' || !result.token.trim()) throw Error('登录响应异常，请重新登录。');
        sessionStorage.setItem('ride.token', result.token);
        ui.enter();
      }
      code.value = '';
      clearTimeout(timer);
    } catch (error) {
      verifying = false;
      for (const control of controls) control.disabled = false;
      submit.textContent = label;
      const delivery = deliveries.get(number);
      if (delivery && [403, 409, 429].includes(error.status)) delivery.consumed = true;
      if (!binding && error.status === 403) {
        code.value = '';
        feedback(error.message + '。请核对身份后重新获取验证码。', 'error');
      } else feedback(error.message, 'error');
      render();
    }
  };
  render();
}
