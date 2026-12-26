openDirectory('ADMIN', async function prepareVehicles() {
  const form = el('car');
  const status = el('vehicleOptionsStatus');
  status.textContent = '正在加载运营城市和车型…';
  let options;
  try {
    options = await vehicleOptions(form);
  } catch (e) {
    if (e.name === 'AbortError') return;
    const retry = action('重新加载选项', prepareVehicles);
    retry.id = 'retryVehicleOptions';
    retry.className = 'secondary';
    status.replaceChildren(node('span', '未能加载运营城市和车型。' + e.message), retry);
    return;
  }
  status.hidden = true;
  el('addCar').disabled = false;
  el('filters').hidden = false;
  const carDialog = el('carDialog');
  const changeDialog = el('changeDialog');
  const submit = form.querySelector('[type=submit]');
  const path = '/admin/vehicles';
  const { areas, types } = options;
  setOptions(el('filters').elements.city, areas);
  setOptions(el('filters').elements.type, types);
  let editing,
    repairPath,
    cities,
    saving = false,
    opening = 0;
  const availability = el('carAvailability');
  function showAvailability() {
    const code = form.elements.cityCode.value;
    const type = form.elements.vehicleType.value;
    const city = cities?.find((c) => c.code === code);
    const active = city?.enabled && !city.archived && city.carTypes?.includes(type);
    availability.classList.toggle('warn', !active);
    if (!code || !type) availability.textContent = '';
    else if (cities === undefined) availability.textContent = '正在核对城市和车型服务…';
    else if (!city) availability.textContent = '未能核实运营状态，请在「城市计价」确认后再绑定。';
    else if (!city.enabled || city.archived) availability.textContent = city.name + '未开通运营，请选择其他城市。';
    else if (active) availability.textContent = city.name + '已开通' + types[type] + '服务。';
    else
      availability.textContent = city.name + '暂未开通' + types[type] + '服务。可保存档案，开通前无法接此车型的订单。';
  }
  form.elements.cityCode.onchange = form.elements.vehicleType.onchange = showAvailability;
  async function loadCatalog(attempt) {
    const catalog = await ui.api('/pricing/cities').catch(() => null);
    if (attempt !== opening || !carDialog.open) return;
    cities = Array.isArray(catalog) ? catalog : null;
    showAvailability();
  }
  function show(vehicle, repair) {
    if (saving || carDialog.open || changeDialog.open) return;
    const attempt = ++opening;
    cities = undefined;
    editing = Boolean(vehicle);
    repairPath = repair?.path;
    form.reset();
    form.elements.vehicleType.disabled = Boolean(repair);
    if (editing) {
      for (const key of ['plateNo', 'vehicleType', 'cityCode', 'brand', 'model', 'color'])
        form.elements.namedItem(key).value = vehicle[key];
    } else if (repair) {
      form.elements.plateNo.value = repair.plateNo;
      form.elements.vehicleType.value = repair.vehicleType;
      form.elements.cityCode.value = '';
    }
    el('carTitle').textContent = repair ? '补建车辆档案' : editing ? '修改车辆' : '新增车辆';
    el('carHelp').hidden = Boolean(repair);
    el('carError').textContent = '';
    form.elements.plateNo.readOnly = editing || Boolean(repair);
    showAvailability();
    carDialog.showModal();
    void loadCatalog(attempt);
  }
  async function loadChanges(plate) {
    const attempt = ++opening;
    const status = el('changesStatus');
    const list = el('changeRows');
    const retry = el('retryChanges');
    list.replaceChildren();
    status.hidden = false;
    status.textContent = '正在加载变更记录…';
    retry.hidden = true;
    el('changes').setAttribute('aria-busy', 'true');
    const labels = { BIND: '绑定', UNBIND: '解绑', EDIT: '修改', CREATE: '建档', ARCHIVE: '归档' };
    try {
      const rows = await ui.api(path + '/changes?plate=' + encodeURIComponent(plate));
      if (attempt !== opening || !changeDialog.open) return;
      if (!Array.isArray(rows)) throw Error('变更记录格式异常。');
      status.hidden = rows.length > 0;
      status.textContent = rows.length ? '' : '暂无变更记录';
      for (const row of rows) {
        const title = node(
          'strong',
          ui.date(row.created_at) + '　' + (labels[row.action_type] || '变更') + '　操作人 #' + row.actor_id,
        );
        list.append(title, node('p', row.details));
      }
    } catch (e) {
      if (attempt !== opening || !changeDialog.open || e.name === 'AbortError') return;
      list.replaceChildren();
      status.hidden = false;
      status.textContent = '变更记录加载失败，请重试。' + e.message;
      retry.hidden = false;
    } finally {
      if (attempt === opening) el('changes').setAttribute('aria-busy', 'false');
    }
  }
  function changes(plate) {
    if (carDialog.open) return;
    el('changeTitle').textContent = '车辆变更记录　' + plate;
    el('retryChanges').onclick = () => loadChanges(plate);
    if (!changeDialog.open) changeDialog.showModal();
    void loadChanges(plate);
  }
  async function remove(plate) {
    if (!confirm('确认删除车辆 ' + plate + '？历史订单和变更记录将保留。')) return;
    ++opening;
    await ui.api(path + '?' + new URLSearchParams({ plate, confirm: plate }), 'DELETE');
    ui.notice('已归档车辆 ' + plate);
    await load();
  }
  const load = directoryPages(path, ({ vehicle: v, username, driverId }) => {
    const bound = driverId != null || Boolean(username);
    const actions = [action('变更记录', () => changes(v.plateNo))];
    if (bound)
      actions.push(
        action('查看绑定', () => location.assign('/admin/drivers/review?plate=' + encodeURIComponent(v.plateNo))),
      );
    else
      actions.push(
        action('修改', () => show(v)),
        action('删除', () => remove(v.plateNo)),
      );
    addRow(
      v.plateNo,
      areas[v.cityCode] || v.cityCode,
      types[v.vehicleType] || v.vehicleType,
      v.brand + ' ' + v.model,
      v.color,
      username || (bound ? '已绑定' : '未绑定'),
      actions,
    );
  });
  el('addCar').onclick = () => show();
  el('closeCar').onclick = () => {
    if (!saving) carDialog.close();
  };
  carDialog.oncancel = (event) => {
    if (saving) event.preventDefault();
  };
  function setSaving(busy) {
    saving = busy;
    form.setAttribute('aria-busy', String(busy));
    for (const field of form.elements) field.disabled = busy;
    form.elements.vehicleType.disabled = busy || Boolean(repairPath);
    submit.textContent = busy ? '正在保存…' : '保存车辆';
  }
  form.oninput = () => {
    if (!saving) el('carError').textContent = '';
  };
  form.onsubmit = async (event) => {
    event.preventDefault();
    if (saving || !carDialog.open) return;
    try {
      const data = Object.fromEntries(new FormData(form));
      data.plateNo = data.plateNo.trim().toUpperCase();
      if (
        !/^[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼][A-HJ-NP-Z][A-HJ-NP-Z0-9]{5,6}$/.test(
          data.plateNo,
        )
      )
        throw Error('请输入有效车牌号码，如陕A12345');
      if (repairPath) data.vehicleType = form.elements.vehicleType.value;
      el('carError').textContent = '';
      setSaving(true);
      await ui.api(repairPath || path, editing ? 'PUT' : 'POST', data);
    } catch (e) {
      if (e.name !== 'AbortError')
        el('carError').textContent = (e.transport ? '尚未确认保存结果，' : '保存失败，') + '输入已保留。' + e.message;
      return;
    } finally {
      setSaving(false);
    }
    carDialog.close();
    ui.notice('车辆档案已保存');
    await load(1);
  };
  await load();
  const id = new URLSearchParams(location.search).get('driverId');
  if (/^[1-9]\d*$/.test(id) && !opening) {
    history.replaceState(null, '', location.pathname);
    const archive = '/admin/drivers/' + id + '/vehicle/archive';
    const attempt = ++opening;
    try {
      const binding = await ui.api(archive);
      if (attempt === opening) show(null, { ...binding, path: archive });
    } catch (e) {
      if (attempt === opening) throw e;
    }
  }
});
