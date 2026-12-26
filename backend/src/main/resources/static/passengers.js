openDirectory('ADMIN', async () => {
  async function show(p) {
    const avatar = el('passengerAvatar');
    if (avatar.src) URL.revokeObjectURL(avatar.src);
    avatar.hidden = !p.avatarId;
    if (p.avatarId) {
      try {
        avatar.src = await picture('avatars/' + p.avatarId);
      } catch {
        avatar.hidden = true;
      }
    }
    el('person').replaceChildren(
      node('p', '#' + p.id + '　' + p.username + '　' + (p.nickname || '未设置昵称')),
      node('p', '手机号 ' + (p.phone || '未绑定')),
      node('p', '注册时间 ' + (p.registeredAt ? ui.date(p.registeredAt) : '历史账号')),
      node('p', (p.enabled ? '正常' : '已停用') + '　共 ' + p.trips + ' 单'),
    );
    el('trips').href = '/history.html?participant=' + p.id;
    el('personDialog').showModal();
  }
  async function toggle(p, label) {
    if (!confirm('确认' + label + '账号 ' + p.username + '？')) return;
    await ui.api('/admin/passengers/' + p.id + '/access', 'PUT', { enabled: !p.enabled });
    await load();
    ui.notice('已' + label + '账号 ' + p.username);
  }
  const load = directoryPages('/admin/passengers', (p) => {
    const label = p.enabled ? '停用' : '恢复';
    addRow(
      '#' + p.id,
      p.username,
      p.nickname,
      p.phone,
      p.registeredAt ? ui.date(p.registeredAt) : '历史账号',
      p.trips,
      p.enabled ? '正常' : '已停用',
      [action('详情', () => show(p)), action(label, () => toggle(p, label))],
    );
  });
  await load();
});
