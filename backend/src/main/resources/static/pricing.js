desk.start(async (user) => {
  if (user.role !== 'ADMIN') return location.replace('/');
  const order = new URLSearchParams(location.search).get('orderId');
  if (order && /^[1-9]\d*$/.test(order)) return location.replace('/journey.html?id=' + order);
  const { byId, el, entry, button, form, pager, run } = desk;
  const { api, money } = ui;
  const types = await api('/pricing/vehicles');
  const query = byId('cityQuery'),
    city = byId('city'),
    rule = byId('rule');
  const setup = byId('setupRows'),
    publishEnabled = byId('publishEnabled');
  const priceKeys = ['baseAmount', 'includedKm', 'perKm', 'perMinute'];
  const priceInputs = priceKeys.map((key) => rule.elements[key].closest('label'));
  const state = (c) =>
    c.archived ? '已归档' : c.enabled && c.carTypes.length && c.lng != null ? '正常运营' : '暂停运营';
  let list = [],
    current,
    page = 0,
    request = 0;
  byId('admin').hidden = false;

  // 新城每个车型单独选状态，未配置行不参与表单校验，也不会把默认价写入库。
  function setupRow(code) {
    const row = el('div', null, 'setup-row');
    row.dataset.vehicleType = code;
    const label = el('label', types[code]);
    const select = el('select');
    select.name = 'serviceState';
    select.append(new Option('暂不配置', ''), new Option('启用', 'enabled'), new Option('仅存价格', 'disabled'));
    label.append(select);
    row.append(label);
    for (const source of priceInputs) {
      const copy = source.cloneNode(true);
      const input = copy.querySelector('input');
      input.value = '';
      input.placeholder = '—';
      input.disabled = true;
      input.setAttribute('aria-label', types[code] + copy.textContent.trim());
      row.append(copy);
    }
    select.onchange = () => {
      for (const input of row.querySelectorAll('input')) {
        input.disabled = !select.value;
        input.placeholder = select.value ? '必填' : '—';
      }
      setupHint();
    };
    return row;
  }
  function setupHint() {
    const opening = city.elements.enabled.value === 'true';
    const active = Array.from(setup.children)
      .filter((row) => row.querySelector('select').value === 'enabled')
      .map((row) => types[row.dataset.vehicleType]);
    const hint = byId('availabilityHint');
    hint.textContent = opening
      ? active.length
        ? '保存后可选' + active.join('、')
        : '设为正常运营前，请至少启用一种车型。'
      : active.length
        ? '已选 ' + active.join('、') + '，城市正常运营后可叫车。'
        : '';
    hint.className = opening && !active.length ? 'warn' : 'muted';
  }
  function initialRules() {
    const rules = [];
    for (const row of setup.children) {
      const state = row.querySelector('select').value;
      if (!state) continue;
      const data = { vehicleType: row.dataset.vehicleType, enabled: state === 'enabled' };
      for (const input of row.querySelectorAll('input')) data[input.name] = input.valueAsNumber;
      rules.push(data);
    }
    return rules;
  }
  function closeEditors() {
    ++request;
    clearImpact();
    current = null;
    byId('area').hidden = byId('tariff').hidden = true;
  }
  function edit(c) {
    closeEditors();
    byId('area').hidden = false;
    byId('heading').textContent = c ? '编辑运营范围' : '新增城市';
    city.reset();
    city.elements.code.readOnly = !!c;
    city.elements.enabled.options[1].disabled = !!c && !c.carTypes.length;
    byId('citySetup').hidden = !!c;
    setup.replaceChildren();
    city.elements.enabled.onchange = c ? null : setupHint;
    if (c) {
      for (const k of ['name', 'code', 'lng', 'lat']) city.elements[k].value = c[k] ?? '';
      city.elements.radius.value = c.radius / 1000;
      city.elements.enabled.value = String(state(c) === '正常运营');
      const hint = byId('availabilityHint');
      hint.className = c.carTypes.length ? 'muted' : 'warn';
      hint.textContent = c.carTypes.length
        ? '已启用车型　' + c.carTypes.map((t) => types[t]).join('、')
        : '请先在「管理价格」中启用至少一种车型，再将城市设为正常运营。';
    } else {
      for (const code of ['ECONOMY', 'STANDARD', 'PREMIUM']) setup.append(setupRow(code));
      setupHint();
    }
    byId('area').scrollIntoView({ block: 'nearest' });
  }
  async function save(data, creating = false) {
    if (creating) {
      data.rules = initialRules();
      if (data.enabled && !data.rules.some((r) => r.enabled)) throw Error('设为正常运营前，请至少启用一种车型。');
    }
    await api(creating ? '/pricing/cities/setup' : '/pricing/cities', 'POST', data);
    closeEditors();
    ui.notice(data.archived ? '城市已归档' : data.name + '的运营配置已保存');
    await refresh();
  }
  async function toggle(c, service) {
    const { vehicleType, enabled } = service;
    const title = c.name + '　' + types[vehicleType];
    if (enabled && c.enabled && c.carTypes.length === 1)
      throw Error('这是' + c.name + '最后一种已开通的车型。请先启用其他车型，或将城市运营状态改为「暂停运营」。');
    if (
      !confirm(
        enabled
          ? '停用' + title + '？价格和历史订单将保留。'
          : '开通' + title + '？' + (c.enabled ? '将使用当前价格接单。' : '城市正常运营后才可叫车。'),
      )
    )
      return;
    await api('/pricing/services', 'PUT', { cityCode: c.code, vehicleType, enabled: !enabled });
    closeEditors();
    await refresh();
    ui.notice(title + (enabled ? '已停用' : c.enabled ? '已开通' : '已启用，等待城市恢复运营'));
  }

  function serviceTable(c) {
    const table = el('table', null, 'service-table');
    table.setAttribute('aria-label', c.name + '车型与价格');
    const titles = ['车型', '服务状态', '起步价', '含公里数', '每公里', '每分钟', '操作'];
    const head = table.createTHead().insertRow();
    for (const title of titles) head.append(el('th', title));
    const body = table.createTBody();
    for (const s of c.services) {
      const row = body.insertRow();
      row.dataset.vehicleType = s.vehicleType;
      const status = !s.version
        ? '未开通'
        : !s.enabled
          ? '已停用'
          : state(c) === '正常运营'
            ? '已开通'
            : '城市暂停运营';
      row.insertCell().textContent = types[s.vehicleType];
      row
        .insertCell()
        .append(
          el(
            'span',
            status,
            'service-state' + (status === '已开通' ? ' open' : status === '城市暂停运营' ? ' waiting' : ''),
          ),
        );
      for (const key of priceKeys) {
        const cell = row.insertCell();
        cell.dataset.label = titles[cell.cellIndex];
        cell.textContent = !s.version ? '—' : key === 'includedKm' ? Number(s[key]) + ' 公里' : money(s[key]);
      }
      const actions = el('div', null, 'actions');
      actions.append(button(s.version ? '修改价格' : '配置价格', () => prices(c, s.vehicleType), 'plain'));
      if (s.version) actions.append(button(s.enabled ? '停用' : '开通', () => toggle(c, s), 'secondary'));
      row.insertCell().append(actions);
    }
    return table;
  }
  function display(n) {
    const { q, sort, state: filter } = Object.fromEntries(new FormData(query));
    const service = query.elements.service.value;
    const rows = list.filter(
      (c) =>
        (!service || (state(c) === '正常运营' && c.carTypes.includes(service))) &&
        (c.name + c.code).toLowerCase().includes(q.trim().toLowerCase()) &&
        (!filter || filter === state(c)),
    );
    rows.sort((a, b) =>
      sort === 'enabled' ? Number(b.enabled) - Number(a.enabled) : a[sort].localeCompare(b[sort], 'zh-CN'),
    );
    page = Math.max(0, Math.min(n, Math.ceil(rows.length / 8) - 1));
    byId('cityCount').textContent =
      '匹配 ' + rows.length + ' 个城市，其中 ' + rows.filter((c) => state(c) === '正常运营').length + ' 个正常运营';
    const box = byId('cities');
    box.replaceChildren();
    if (!rows.length) box.textContent = '没有匹配的城市';
    for (const c of rows.slice(page * 8, page * 8 + 8)) {
      const controls = [button(c.archived ? '恢复并编辑' : '编辑', () => edit(c))];
      if (!c.archived) {
        controls.push(button('管理价格', () => prices(c)));
        if (!c.enabled)
          controls.push(
            button('归档', () => {
              if (confirm('确认归档' + c.name + '？历史订单和价格记录将保留。')) {
                const { code, name, lng, lat, radius } = c;
                return save({ code, name, lng, lat, radius, enabled: false, archived: true });
              }
            }),
          );
      }
      const row = entry(
        c.name + '　' + c.code + '　' + state(c),
        (c.lng == null ? '待配置范围' : '服务半径 ' + c.radius / 1000 + ' 公里') +
          (c.archived ? '' : '　已启用 ' + c.carTypes.length + ' / ' + c.services.length + ' 种车型'),
        ...controls,
      );
      row.dataset.city = c.code;
      if (!c.archived) row.append(serviceTable(c));
      box.append(row);
    }
    pager(byId('pager'), page, (page + 1) * 8 < rows.length, display);
  }
  async function refresh() {
    list = await api('/pricing/cities');
    display(page);
  }
  async function prices(c, vehicleType) {
    closeEditors();
    const ticket = request;
    const rules = await api('/pricing/rules?cityCode=' + encodeURIComponent(c.code));
    if (ticket !== request) return;
    current = c;
    byId('ruleTitle').textContent = c.name + '价格版本';
    byId('tariff').hidden = false;
    const select = rule.elements.vehicleType;
    select.replaceChildren(...c.services.map((s) => new Option(types[s.vehicleType], s.vehicleType)));
    if (vehicleType) select.value = vehicleType;
    function fill() {
      clearImpact();
      const service = c.services.find((s) => s.vehicleType === select.value);
      for (const k of priceKeys) rule.elements[k].value = service.version ? service[k] : rule.elements[k].defaultValue;
      publishEnabled.checked = !service.version || service.enabled;
      byId('publishHint').textContent = c.enabled
        ? '新价格仅用于新报价。'
        : '城市已暂停运营，发布价格不会自动恢复运营。';
      byId('prediction').textContent = '';
    }
    select.onchange = fill;
    fill();
    ui.table(
      'rules',
      ['车型', '版本', '起步价', '含公里数', '每公里', '每分钟', '发布时间'],
      rules.map((r) => [
        types[r.vehicle_type] || r.vehicle_type + '（停用）',
        r.version,
        money(r.base_amount),
        r.included_km,
        money(r.per_km),
        money(r.per_minute),
        ui.date(r.created_at),
      ]),
      '尚未发布价格版本',
    );
    byId('tariff').scrollIntoView({ block: 'start' });
  }
  byId('newCity').onclick = () => edit();
  byId('close').onclick = byId('closePrices').onclick = closeEditors;
  form(city, (data) =>
    save(
      {
        code: data.code,
        name: data.name,
        lng: Number(data.lng),
        lat: Number(data.lat),
        radius: Math.round(Number(data.radius) * 1000),
        enabled: data.enabled === 'true',
      },
      !city.elements.code.readOnly,
    ),
  );
  form(query, () => {
    page = 0;
    return refresh();
  });
  for (const [key, label] of Object.entries(types)) query.elements.service.add(new Option(label, key));
  query.onreset = () => queueMicrotask(() => display(0));
  query.oninput = () => display(0);
  function values() {
    const { vehicleType, minutes, distanceKm, ...data } = Object.fromEntries(new FormData(rule));
    for (const k in data) data[k] = Number(data[k]);
    return {
      rule: { ...data, cityCode: current.code, vehicleType },
      minutes: Number(minutes),
      distanceKm: Number(distanceKm),
    };
  }
  let previewVersion = 0;
  rule.oninput = () => {
    ++previewVersion;
    clearImpact();
    byId('prediction').textContent = '';
  };
  let impactVersion = 0;
  function clearImpact() {
    ++impactVersion;
    byId('impactStatus').textContent = '';
    byId('impactResult').hidden = true;
    byId('simulateImpact').disabled = false;
  }
  byId('impactLimit').onchange = clearImpact;
  byId('simulateImpact').onclick = async () => {
    if (!current || !priceInputs.every((label) => label.querySelector('input').reportValidity())) return;
    clearImpact();
    const version = impactVersion;
    const button = byId('simulateImpact'),
      status = byId('impactStatus');
    const proposal = values().rule;
    const selection = current.name + '　' + types[proposal.vehicleType];
    button.disabled = true;
    status.textContent = '正在按新价格逐单试算…';
    try {
      const data = await api('/pricing/impact', 'POST', { rule: proposal, limit: Number(byId('impactLimit').value) });
      if (version !== impactVersion) return;
      if (!data.count) {
        status.textContent = selection + ' 暂无历史账单，可使用上方的单程试算。';
        return;
      }
      status.textContent = selection + '　共对比 ' + data.count + ' 笔账单';
      const bar = byId('impactBar'),
        counts = byId('impactCounts');
      bar.replaceChildren();
      counts.replaceChildren();
      for (const [key, label] of [
        ['lower', '降价'],
        ['same', '不变'],
        ['higher', '涨价'],
      ]) {
        const part = el('span', null, key);
        part.style.flexGrow = data[key];
        bar.append(part);
        counts.append(el('span', label + ' ' + data[key] + ' 单', key));
      }
      const rows = [
        ['passenger', '乘客应付'],
        ['driver', '司机分账'],
        ['platform', '平台分账'],
      ].map(([key, label]) => {
        const before = data.historical[key],
          after = data.proposed[key];
        const delta = Math.round(after * 100) - Math.round(before * 100);
        return [
          label,
          money(before),
          money(after),
          (delta > 0 ? '+' : delta < 0 ? '−' : '') + money(Math.abs(delta) / 100),
        ];
      });
      ui.table('impactTotals', ['项目', '原账单', '拟定价格', '变化'], rows);
      byId('impactResult').hidden = false;
    } catch (e) {
      if (version === impactVersion) status.textContent = '试算失败，请重试。' + e.message;
    } finally {
      if (version === impactVersion) button.disabled = false;
    }
  };
  byId('preview').onclick = () =>
    run(async () => {
      if (!rule.reportValidity()) return;
      const ticket = request,
        version = previewVersion;
      const x = await api('/pricing/preview', 'POST', values());
      if (ticket === request && version === previewVersion)
        byId('prediction').textContent =
          '起步 ' + money(x.base) + ' + 里程 ' + money(x.mileage) + ' + 时长 ' + money(x.time) + ' = ' + money(x.total);
    }, byId('preview'));
  form(rule, async () => {
    const data = { ...values().rule, enabled: publishEnabled.checked };
    const title = current.name + '　' + types[data.vehicleType];
    if (!confirm('发布' + title + '新价格并' + (data.enabled ? '启用' : '停用') + '此车型？已下单行程仍按原版本计费。'))
      return;
    const ticket = request;
    await api('/pricing/rules', 'POST', data);
    await refresh();
    if (ticket === request)
      await prices(
        list.find((c) => c.code === data.cityCode),
        data.vehicleType,
      );
    ui.notice(title + '价格已发布');
  });
  await refresh();
});
