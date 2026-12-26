function setupPhone(binding) {
  const get = (id) => document.getElementById(id);
  const form = get('phoneForm');
  const phone = get('phone');
  const send = get('sendCode');
  const status = (message, error = false) => {
    get('smsStatus').textContent = message;
    get('smsStatus').classList.toggle('error', error);
  };
  send.onclick = async () => {
    if (!phone.reportValidity() || send.disabled) return;
    send.disabled = true;
    try {
      const { retrySeconds } = await ui.api(binding ? '/identity/phone/send' : '/auth/sms/send', 'POST', {
        phone: phone.value,
      });
      status('验证码已发送，5 分钟内有效。');
      get('code').focus();
      const until = Date.now() + retrySeconds * 1000;
      const update = () => {
        const left = Math.ceil((until - Date.now()) / 1000);
        send.textContent = left > 0 ? left + ' 秒后重发' : '重新获取';
        if (left > 0) setTimeout(update, 1000);
        else send.disabled = false;
      };
      update();
    } catch (e) {
      send.disabled = false;
      status(e.message, true);
    }
  };
  form.onsubmit = async (e) => {
    e.preventDefault();
    const button = form.querySelector('[type=submit]');
    if (button.disabled) return;
    button.disabled = true;
    const body = { phone: phone.value, code: get('code').value };
    try {
      if (binding) {
        await ui.api('/identity/phone', 'PUT', body);
        sessionStorage.removeItem('ride.token');
        location.replace('/login.html?reason=phone');
      } else {
        const result = await ui.api('/auth/sms/login', 'POST', { ...body, role: get('phoneRole').value });
        sessionStorage.setItem('ride.token', result.token);
        ui.enter();
      }
    } catch (error) {
      status(error.message, true);
    } finally {
      button.disabled = false;
    }
  };
}
