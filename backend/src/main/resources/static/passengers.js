openDirectory('ADMIN', async () => {
  const dialog = el('personDialog');
  const avatar = el('passengerAvatar');
  const status = el('avatarStatus');
  const retry = el('retryAvatar');
  let request, avatarUrl;

  function clearAvatar() {
    if (request) {
      clearTimeout(request.timer);
      request.controller.abort();
      request = null;
    }
    avatar.hidden = true;
    avatar.removeAttribute('src');
    if (avatarUrl) URL.revokeObjectURL(avatarUrl);
    avatarUrl = null;
    status.textContent = '';
    retry.hidden = retry.disabled = true;
  }

  async function loadAvatar(id) {
    clearAvatar();
    if (!id) {
      status.textContent = '未设置头像';
      return;
    }
    const task = { controller: new AbortController() };
    request = task;
    const current = () => request === task && dialog.open && ui.token === sessionStorage.getItem('ride.token');
    const fail = (message) => {
      if (request !== task) return;
      const visible = current();
      clearAvatar();
      if (!visible) return;
      status.textContent = message;
      retry.hidden = retry.disabled = false;
    };
    status.textContent = '正在加载头像…';
    task.timer = setTimeout(() => fail('头像加载超时，请重试。'), 10000);
    try {
      const url = await picture('avatars/' + encodeURIComponent(id), task.controller.signal);
      if (!current()) {
        URL.revokeObjectURL(url);
        return;
      }
      avatarUrl = url;
      const preview = new Image();
      preview.src = url;
      await preview.decode();
      if (!current()) return;
      avatar.src = url;
      avatar.hidden = false;
      status.textContent = '';
      request = null;
    } catch {
      fail('头像加载失败，请重试。');
    } finally {
      clearTimeout(task.timer);
      if (request === task) clearAvatar();
    }
  }

  dialog.onclose = () => {
    if (!dialog.open) clearAvatar();
  };
  window.addEventListener('pagehide', () => {
    if (dialog.open) dialog.close();
    clearAvatar();
  });

  function show(p) {
    const fields = [
      ['乘客编号', '#' + p.id],
      ['账号', p.username],
      ['昵称', p.nickname || '未设置昵称'],
      ['手机号', p.phone || '未绑定'],
      ['注册时间', p.registeredAt ? ui.date(p.registeredAt) : '历史账号'],
      ['账号状态', p.enabled ? '正常' : '已停用'],
      ['订单总数', p.trips + ' 单'],
    ];
    el('person').replaceChildren(
      ...fields.map(([label, value]) => {
        const field = node('div');
        field.append(node('dt', label), node('dd', value));
        return field;
      }),
    );
    el('trips').href = '/history.html?participant=' + p.id;
    retry.onclick = () => loadAvatar(p.avatarId);
    if (!dialog.open) dialog.showModal();
    void loadAvatar(p.avatarId);
  }

  const load = directoryPages('/admin/passengers', (p) => {
    const state = node('span', p.enabled ? '正常' : '已停用');
    state.className = p.enabled ? 'active' : 'inactive';
    const toggle = action(p.enabled ? '停用' : '恢复', async () => {
      const enabled = !p.enabled;
      const label = enabled ? '恢复' : '停用';
      if (!confirm('确认' + label + '账号 ' + p.username + '？')) return;
      const result = await ui.api('/admin/passengers/' + p.id + '/access', 'PUT', { enabled });
      p.enabled = result.enabled;
      state.textContent = p.enabled ? '正常' : '已停用';
      state.className = p.enabled ? 'active' : 'inactive';
      toggle.textContent = p.enabled ? '停用' : '恢复';
      ui.notice('已' + label + '账号 ' + p.username);
      await load();
    });
    addRow(
      '#' + p.id,
      p.username,
      p.nickname,
      p.phone,
      p.registeredAt ? ui.date(p.registeredAt) : '历史账号',
      p.trips,
      [state],
      [action('详情', () => show(p)), toggle],
    );
  });
  await load();
});
