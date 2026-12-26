openDirectory('ADMIN', async () => {
  const form = el('car');
  const path = '/admin/vehicles';
  const { areas, types } = await vehicleOptions(form);
  setOptions(el('filters').elements.city, areas);
  setOptions(el('filters').elements.type, types);
  let editing,
    repairPath,
    cities,
    opening = 0;
  const availability = el('carAvailability');
  function showAvailability() {
    const code = form.elements.cityCode.value;
    const type = form.elements.vehicleType.value;
    const city = cities?.find((c) => c.code === code);
    const active = city?.enabled && !city.archived && city.carTypes.includes(type);
    availability.classList.toggle('warn', !active);
    if (!code || !type) availability.textContent = '';
    else if (!city) availability.textContent = '未能核实运营状态，请在「城市计价」确认后再绑定。';
    else if (active) availability.textContent = city.name + '已开通' + types[type] + '服务。';
    else
      availability.textContent = city.name + '暂未开通' + types[type] + '服务。可保存档案，开通前无法接此车型的订单。';
  }
  form.elements.cityCode.onchange = form.elements.vehicleType.onchange = showAvailability;
  async function show(vehicle, repair) {
    const attempt = ++opening;
    const catalog = await ui.api('/pricing/cities').catch(() => null);
    if (attempt !== opening || el('carDialog').open) return;
    cities = catalog;
    editing = Boolean(vehicle);
    repairPath = repair?.path;
    form.reset();
    form.elements.vehicleType.disabled = Boolean(repair);
    if (editing) {
      for (const [key, value] of Object.entries(vehicle)) form.elements.namedItem(key).value = value;
    } else if (repair) {
      form.elements.plateNo.value = repair.plateNo;
      form.elements.vehicleType.value = repair.vehicleType;
      form.elements.cityCode.value = '';
    }
    el('carTitle').textContent = repair ? '补建车辆档案' : editing ? '修改车辆' : '新增车辆';
    el('carError').textContent = '';
    form.elements.plateNo.readOnly = editing || Boolean(repair);
    showAvailability();
    el('carDialog').showModal();
  }
  async function changes(plate) {
    const rows = await ui.api(path + '/changes?plate=' + encodeURIComponent(plate));
    const labels = { BIND: '绑定', UNBIND: '解绑', EDIT: '修改', CREATE: '建档', ARCHIVE: '归档' };
    el('changes').replaceChildren();
    for (const row of rows) {
      const title = node(
        'strong',
        ui.date(row.created_at) + '　' + labels[row.action_type] + '　操作人 #' + row.actor_id,
      );
      el('changes').append(title, node('p', row.details));
    }
    if (!rows.length) el('changes').textContent = '暂无变更记录';
    el('changeDialog').showModal();
  }
  async function remove(plate) {
    if (!confirm('确认删除车辆 ' + plate + '？历史订单和变更记录将保留。')) return;
    await ui.api(path + '?' + new URLSearchParams({ plate, confirm: plate }), 'DELETE');
    ui.notice('已归档车辆 ' + plate);
    await load();
  }
  const load = directoryPages(path, ({ vehicle: v, username }) => {
    const actions = [action('变更记录', () => changes(v.plateNo)), action('修改', () => show(v))];
    if (username)
      actions.push(
        action('查看绑定', () => location.assign('/admin/drivers/review?plate=' + encodeURIComponent(v.plateNo))),
      );
    else actions.push(action('删除', () => remove(v.plateNo)));
    addRow(
      v.plateNo,
      areas[v.cityCode] || v.cityCode,
      types[v.vehicleType],
      v.brand + ' ' + v.model,
      v.color,
      username || '未绑定',
      actions,
    );
  });
  el('addCar').onclick = () => show();
  el('closeCar').onclick = () => el('carDialog').close();
  form.onsubmit = async (event) => {
    event.preventDefault();
    const button = form.querySelector('[type=submit]');
    if (button.disabled) return;
    button.disabled = true;
    try {
      const data = Object.fromEntries(new FormData(form));
      if (
        !/^[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼][A-HJ-NP-Z][A-HJ-NP-Z0-9]{5,6}$/.test(
          data.plateNo.trim().toUpperCase(),
        )
      )
        throw Error('请输入有效车牌号码，如陕A12345');
      if (repairPath) data.vehicleType = form.elements.vehicleType.value;
      await ui.api(repairPath || path, editing ? 'PUT' : 'POST', data);
      el('carDialog').close();
      ui.notice('车辆档案已保存');
      await load(1);
    } catch (e) {
      el('carError').textContent = e.message;
    } finally {
      button.disabled = false;
    }
  };
  await load();
  const id = new URLSearchParams(location.search).get('driverId');
  if (/^[1-9]\d*$/.test(id)) {
    history.replaceState(null, '', location.pathname);
    const archive = '/admin/drivers/' + id + '/vehicle/archive';
    const binding = await ui.api(archive);
    show(null, { ...binding, path: archive });
  }
});
