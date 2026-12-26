function setupPersonal(user, identity) {
  const driver = user.role === 'DRIVER',
    rider = user.role === 'PASSENGER',
    admin = user.role === 'ADMIN';
  const api = ui.api;
  const text = (id, value) => (get(id).textContent = value);
  const value = (id) => get(id).value;
  const node = (tag, content = '', style = '') => {
    const el = document.createElement(tag);
    el.textContent = content;
    el.className = style;
    return el;
  };
  const run = (fn) => async (event) => {
    event?.preventDefault();
    const button = event?.currentTarget?.querySelector('button:not([type=reset])') || event?.currentTarget;
    if (button?.disabled) return;
    if (button) button.disabled = true;
    try {
      await fn();
    } catch (error) {
      ui.notice(error.message, true);
    } finally {
      if (button) button.disabled = false;
    }
  };
  const action = (label, fn) => {
    const b = node('button', label, 'ink-link');
    b.type = 'button';
    b.onclick = run(fn);
    return b;
  };
  const row = (name, detail, ...actions) => {
    const box = node('div', '', 'setting-row'),
      part = node('div');
    part.append(node('strong', name), node('small', detail));
    box.append(part, ...actions);
    return box;
  };
  const day = (d) => String(d || '').slice(0, 10);
  const today = new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });
  const mask = (s) => s.replace(/^(\d{3})\d{4}/, '$1****');
  const privacyKeys = ['visibleAvatar', 'banners', 'personalized', 'greetings'];
  const types = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型' };
  const setRole = (id, enabled) => (get(id).hidden = !enabled);
  const fail = (error) => {
    text('centerError', error.message);
    ui.notice(error.message, true);
  };
  let profile, driverData, privacy;
  text('securitySummary', (identity.hasPassword ? '已设置密码' : '未设密码') + '　' + get('currentPhone').textContent);
  get('copyId').onclick = run(async () => {
    await navigator.clipboard.writeText(String(user.id));
    ui.notice('用户编号已复制');
  });
  get('customPhoto').onclick = () => get('avatarFile').click();
  mountPortraits();
  const travel = setupTravel(user, identity, { node, row, action, run, fail, day, today, drawStats });
  setRole('placesJump', rider);
  for (const id of ['prefsJump', 'statsJump', 'emergencyJump', 'mailJump']) setRole(id, !admin);
  setRole('riderOptions', rider);
  setRole('driverOptions', driver);
  if (driver) {
    for (const id of ['prefsJump', 'prefHeading']) text(id, '接单偏好');
    for (const id of ['statsJump', 'statsTitle']) text(id, '服务数据');
    text('docsJump', '车辆与证件');
  }
  function checkbox(parent, label) {
    const item = node('label'),
      check = node('input');
    check.type = 'checkbox';
    check.value = label;
    item.append(check, document.createTextNode(label));
    get(parent).append(item);
    return check;
  }
  const wishes = ['安静乘车', '希望开空调', '行李较多', '需要后备箱'].map((s) => checkbox('wishes', s));
  function showProfile(data) {
    profile = data.profile;
    travel.profile(profile);
    driverData = data.driver;
    if (profile.registered_at) {
      const date = day(profile.registered_at);
      text(
        'tenure',
        date +
          ' 加入行间　相伴 ' +
          (Math.max(0, Math.round((Date.parse(today) - Date.parse(date)) / 86400000)) + 1) +
          ' 天',
      );
    }
    if (admin) return;
    for (const city of data.cities) get('homeCity').add(new Option(city.name, city.code));
    get('nickname').required = !!user.nickname;
    get('birthday').max = today;
    get('birthday').value = day(profile.birthday);
    get('homeCity').value = profile.home_city || '';
    if (get('homeCity').selectedIndex < 0) get('homeCity').selectedIndex = 0;
    get('gender').value = profile.gender || '';
    get('signature').value = profile.signature || '';
    text('motto', profile.signature || '');
    get('preferredCar').value = profile.car_type || '';
    get('voiceAlert').checked = !!profile.voice_alert;
    get('soundAlert').checked = !!profile.sound_alert;
    get('orderSort').value = profile.order_sort || 'NEAR';
    get('routeMode').value = profile.route_mode || '0';
    for (const check of wishes) check.checked = (profile.wishes || '').split('、').includes(check.value);
    bindSettings(true);
    bindSettings(false);
    if (driver) {
      const d = driverData;
      const desc = [d.plate_no, types[d.vehicle_type], d.color, d.brand, d.model].filter(Boolean).join('　');
      get('driverVehicle').hidden = false;
      text('driverVehicle', desc ? [d.city, desc].filter(Boolean).join('　') : '暂未绑定车辆');
      for (const [label, key] of [
        ['身份证', 'identity_expiry'],
        ['驾驶证', 'licence_expiry'],
        ['行驶证', 'registration_expiry'],
      ]) {
        const date = day(d[key]),
          days = (Date.parse(date) - Date.parse(today)) / 86400000;
        const warning = days < 0 ? '已过期' : days === 0 ? '今天到期' : days <= 30 ? '还有 ' + days + ' 天到期' : '';
        const line = row(label, date ? '有效期至 ' + date : '尚无有效期信息');
        if (warning) {
          const link = node('a', warning + '，去更新');
          link.href = '/drivers-docs.html';
          line.append(link);
        }
        get('expiryList').append(line);
      }
      const preview = row(d.display_name || user.nickname || user.username, desc || '暂未绑定车辆');
      get('driverPreview').append(preview);
      get('driverPreview').parentElement.addEventListener('toggle', () => {
        preview.querySelector('strong').textContent = d.display_name || get('username').textContent;
        preview.querySelector('img')?.remove();
        if (privacy?.visibleAvatar && !get('avatar').hidden) {
          const image = new Image(48, 48);
          image.alt = '乘客可见头像';
          image.src = get('avatar').src;
          image.style.borderRadius = '50%';
          preview.prepend(image);
        }
      });
    }
    text('mailStatus', profile.email ? '已绑定 ' + profile.email : '尚未绑定邮箱');
    api('/personal/email')
      .then(({ ready }) => {
        get('sendMail').disabled = get('confirmMail').disabled = !ready;
        if (!ready) text('mailNote', '尚未配置发信服务，暂时无法发送验证码。');
      })
      .catch(fail);
  }
  // 每个表单单独记录已确认的值，只提交本页实际改动，避免覆盖其他窗口的更新。
  function bindSettings(basic) {
    const form = get(basic ? 'personalForm' : 'preferenceForm');
    const status = get(basic ? 'personalNote' : 'prefNote');
    const button = form.querySelector('button[type=submit]');
    const snapshot = () => {
      if (basic)
        return {
          nickname: value('nickname').trim(),
          birthday: value('birthday') || null,
          signature: value('signature').trim(),
          gender: value('gender'),
          homeCity: value('homeCity'),
        };
      const routeMode = value('routeMode');
      if (rider)
        return {
          carType: value('preferredCar'),
          wishes: wishes.filter((w) => w.checked).map((w) => w.value),
          routeMode,
        };
      return {
        voiceAlert: get('voiceAlert').checked,
        soundAlert: get('soundAlert').checked,
        orderSort: value('orderSort'),
        routeMode,
      };
    };
    let saved = snapshot();
    const changes = (draft) =>
      Object.fromEntries(
        Object.entries(draft).filter(([key, item]) => JSON.stringify(item) !== JSON.stringify(saved[key])),
      );
    function feedback(message, state = 'info') {
      status.dataset.state = state;
      status.textContent = message;
    }
    function edited() {
      if (basic) text('signatureCount', value('signature').length + ' / 50');
      if (!button.disabled) feedback(Object.keys(changes(snapshot())).length ? '有修改尚未保存' : '');
    }
    form.oninput = edited;
    form.onsubmit = run(async () => {
      const draft = snapshot();
      if (basic) {
        const error = fields.nickname(value('nickname'), !user.nickname);
        if (error) {
          note('nickname', error);
          get('nickname').focus();
          return;
        }
      }
      const patch = changes(draft);
      if (!Object.keys(patch).length) return feedback('没有需要保存的修改');
      feedback('正在保存…');
      try {
        await api('/personal', 'PUT', { section: basic ? 'BASIC' : 'PREFERENCES', ...patch });
      } catch (error) {
        if (error.name === 'AbortError') return;
        // 响应丢失时不能假定服务器仍是旧值。保留待核对字段，不自动重发。
        if (!error.status || error.status >= 500) for (const key of Object.keys(patch)) delete saved[key];
        if (basic && error.field === 'nickname' && snapshot().nickname === draft.nickname) {
          note('nickname', error.message);
          get('nickname').focus();
        }
        feedback(error.message + ' 当前填写内容已保留。', 'error');
        return;
      }
      saved = draft;
      if (basic) {
        profile.home_city = draft.homeCity;
        text('motto', draft.signature);
        if (Object.hasOwn(patch, 'nickname')) {
          user.nickname = draft.nickname;
          get('nickname').required = !!user.nickname;
          text('username', user.nickname || user.username);
          if (snapshot().nickname === draft.nickname) note('nickname', '');
          await ui.identity(user);
        }
      }
      if (Object.keys(changes(snapshot())).length) feedback('上次修改已保存，当前还有未保存的内容');
      else feedback(basic ? '资料已保存' : '偏好已保存', 'ok');
    });
    form.hidden = false;
    button.disabled = false;
    edited();
  }
  get('sendMail').onclick = run(async () => {
    if (!get('emailAddress').reportValidity()) return;
    await api('/personal/email', 'POST', { email: value('emailAddress') });
    text('mailNote', '验证码已发送，5 分钟内有效。');
  });
  get('bindEmail').onsubmit = run(async () => {
    await api('/personal/email', 'PUT', { email: value('emailAddress'), code: value('mailCode') });
    text('mailStatus', '已绑定 ' + value('emailAddress'));
    text('mailNote', '邮箱已验证');
    get('bindEmail').reset();
  });
  get('privacyForm').onsubmit = run(async () => {
    privacy = await api('/personal/privacy', 'PUT', Object.fromEntries(privacyKeys.map((k) => [k, get(k).checked])));
    window.dispatchEvent(new CustomEvent('ride-privacy', { detail: privacy }));
    text('privacyNote', '设置已保存');
  });
  api('/personal/privacy')
    .then((p) => {
      privacy = p;
      for (const k of privacyKeys) get(k).checked = p[k];
      get('privacyForm').querySelector('button').disabled = false;
    })
    .catch(fail);
  async function devices() {
    const data = await api('/personal/devices');
    get('deviceList').replaceChildren(
      ...data.sessions.map((s) => row(s.name, ui.date(s.login), node('span', s.current ? '当前登录' : '其他登录'))),
    );
    get('loginList').replaceChildren(...data.history.map((h) => row(h.device, ui.date(h.logged_at))));
    get('leaveOthers').disabled = data.sessions.length < 2;
  }
  get('leaveOthers').onclick = async () => {
    if (!confirm('退出此账号的其他登录？当前页面将保持登录。')) return;
    try {
      await api('/personal/devices/others', 'DELETE');
      await devices();
      ui.notice('其他登录已退出');
    } catch (e) {
      fail(e);
    }
  };
  async function places() {
    const items = await api('/places');
    const list = get('placeList');
    list.replaceChildren();
    if (!items.length) list.append(node('p', '还没有常用地址。', 'hint'));
    for (const [i, p] of items.entries()) {
      const link = node('a', '去这里');
      link.href = '/passenger/?place=' + p.id;
      const edit = action('换地点', () => editPlace(p));
      const line = row(
        p.label,
        ui.displayStop(p.address),
        link,
        edit,
        action('改名', async () => {
          const dialog = get('renamePlace');
          get('newPlaceLabel').value = p.label;
          dialog.returnValue = '';
          const label = await new Promise((resolve) => {
            dialog.onclose = () => resolve(dialog.returnValue === 'confirm' ? value('newPlaceLabel').trim() : '');
            dialog.showModal();
          });
          if (!label || label === p.label) return;
          await api('/places/' + p.id, 'PUT', { label });
          await places();
        }),
      );
      if (i)
        line.append(
          action('上移', async () => {
            const ids = items.map((item) => item.id);
            [ids[i - 1], ids[i]] = [ids[i], ids[i - 1]];
            await api('/places/order', 'PUT', ids);
            await places();
          }),
        );
      line.append(
        action('删除', async () => {
          if (confirm('删除常用地址“' + p.label + '”？')) {
            await api('/places/' + p.id, 'DELETE');
            await places();
          }
        }),
      );
      list.append(line);
    }
  }
  const editor = get('placeEditor');
  let map,
    point,
    pin,
    A,
    searchVersion = 0;
  function selectPoint(lng, lat, address) {
    point = { lng: Number(lng), lat: Number(lat) };
    get('placeAddress').value = address;
    text('placeHint', '已选坐标 ' + point.lng.toFixed(5) + '，' + point.lat.toFixed(5));
    if (map) {
      pin?.setMap(null);
      pin = new A.Marker({ map, position: [point.lng, point.lat] });
      map.setCenter([point.lng, point.lat]);
    }
  }
  async function editPlace(place) {
    const cities = await api('/pricing/cities');
    const city = get('placeCity');
    city.replaceChildren(...cities.map((c) => new Option(c.name, c.code)));
    const code = place?.city_code || profile?.home_city;
    if (cities.some((c) => c.code === code)) city.value = code;
    get('placeName').value = place?.label || '';
    get('placeName').readOnly = !!place;
    editor.showModal();
    city.onchange = () => {
      ++searchVersion;
      point = null;
      pin?.setMap(null);
      get('placeMatches').replaceChildren();
      get('placeKeyword').value = '';
      get('placeAddress').value = '';
      text('placeHint', '搜索地点或点击地图后，核对详细地址。');
      const c = cities.find((c) => c.code === city.value);
      if (c && map) map.setZoomAndCenter(11, [c.lng, c.lat]);
    };
    city.onchange();
    if (place && city.value === place.city_code) selectPoint(place.lng, place.lat, ui.displayStop(place.address));
    const version = searchVersion;
    try {
      A = await (await import('/personal-map.js')).loadAmap();
      if (!editor.open || map) return;
      const c = cities.find((c) => c.code === city.value);
      if (!c) return;
      map = new A.Map('placeMap', { zoom: 12, center: [c.lng, c.lat] });
      map.on('click', (e) => selectPoint(e.lnglat.getLng(), e.lnglat.getLat(), ''));
      if (point) selectPoint(point.lng, point.lat, value('placeAddress'));
    } catch {
      if (version === searchVersion) text('placeMap', '地图暂不可用，仍可搜索地点。');
    }
  }
  get('addPlace').onclick = run(() => editPlace());
  get('closePlace').onclick = () => editor.close();
  editor.onclose = () => {
    ++searchVersion;
    map?.destroy();
    map = pin = point = null;
    get('placeMap').replaceChildren();
  };
  get('placeSearch').onsubmit = run(async () => {
    const version = ++searchVersion;
    const params = new URLSearchParams({
      cityCode: value('placeCity'),
      keyword: value('placeKeyword').trim(),
      limit: '8',
    });
    try {
      const response = await api('/address/search?' + params);
      if (searchVersion !== version) return;
      const results = response.data || [];
      get('placeMatches').replaceChildren(
        ...results.map((p) =>
          action([p.name, p.address].filter(Boolean).join('　'), () => {
            selectPoint(p.lng, p.lat, [p.name, p.address].filter(Boolean).join('　').slice(0, 120));
            get('placeMatches').replaceChildren();
          }),
        ),
      );
      text('placeHint', results.length ? '请选择搜索结果' : response.message || '未找到地点，请换个关键词。');
    } catch (e) {
      text('placeHint', e.message);
    }
  });
  get('placeEditorForm').onsubmit = run(async () => {
    if (!point) return text('placeHint', '请先选择搜索结果或在地图上选点。');
    try {
      const label = value('placeName').trim();
      if (!get('placeName').readOnly && (await api('/places')).some((p) => p.label === label)) {
        text('placeHint', '名称已存在，请改名或使用换地点。');
        return;
      }
      await api('/places', 'POST', {
        ...point,
        label,
        city: value('placeCity'),
        address: value('placeAddress').trim(),
      });
      editor.close();
      await places();
    } catch (e) {
      text('placeHint', e.message);
    }
  });
  const contactForm = get('emergencyForm');
  let editing = null;
  async function contacts() {
    const items = await api('/personal/contacts');
    get('contactList').replaceChildren(
      ...items.map((c) =>
        row(
          c.contact_name,
          mask(c.phone),
          action('编辑', () => {
            editing = c.id;
            get('contactName').value = c.contact_name;
            get('contactPhone').value = c.phone;
            get('contactName').focus();
          }),
          action('删除', async () => {
            if (confirm('删除这位紧急联系人？')) {
              await api('/personal/contacts/' + c.id, 'DELETE');
              contactForm.reset();
              await contacts();
            }
          }),
        ),
      ),
    );
  }
  contactForm.onreset = () => {
    editing = null;
  };
  contactForm.onsubmit = run(async () => {
    await api('/personal/contacts', 'PUT', {
      id: editing,
      name: value('contactName').trim(),
      phone: value('contactPhone'),
    });
    contactForm.reset();
    await contacts();
    ui.notice('紧急联系人已保存');
  });
  const loadTab = () => {
    const task = { '#devices': devices, '#placesPanel': rider && places, '#emergency': !admin && contacts }[
      location.hash
    ];
    if (task) task().catch(fail);
  };
  window.addEventListener('hashchange', loadTab);
  loadTab();
  if (rider) {
    api('/finance/wallet')
      .then((w) => {
        get('preferredPayment').hidden = false;
        get('payMethod').value = w.default_channel || 'WECHAT';
      })
      .catch(() => get('preferences').append(node('p', '暂时无法加载默认支付方式，请到钱包查看。', 'hint')));
    get('preferredPayment').onsubmit = run(async () => {
      await api('/finance/preference', 'PUT', { channel: value('payMethod') });
      text('paymentNote', '已同步到钱包');
    });
  }
  let loading = false;
  const loaders = [get('personalLoad'), get('prefLoad')];
  function loadingState(failed) {
    for (const panel of loaders) {
      panel.hidden = admin;
      panel.querySelector('span').textContent = failed ? '资料和偏好暂时无法加载，请检查网络。' : '正在加载资料和偏好…';
      panel.querySelector('button').hidden = !failed;
    }
  }
  async function loadSettings() {
    if (loading || profile) return;
    loading = true;
    loadingState(false);
    try {
      const data = await api('/personal');
      showProfile(data);
      for (const panel of loaders) panel.hidden = true;
      window.removeEventListener('ride:reconnected', loadSettings);
    } catch (error) {
      if (error.name === 'AbortError') return;
      if (admin || profile) fail(error);
      else loadingState(true);
    } finally {
      loading = false;
    }
  }
  for (const panel of loaders) panel.querySelector('button').onclick = loadSettings;
  window.addEventListener('ride:reconnected', loadSettings);
  loadSettings();
  function drawStats(data) {
    const totals = data.totals,
      strip = get('summaryStrip'),
      root = get('insights');
    const dist = (n) =>
      n == null ? '暂无' : Number(n).toLocaleString('zh-CN', { maximumFractionDigits: 2 }) + ' 公里';
    const score = totals.ratings ? Number(totals.rating).toFixed(2) + ' 分' : '暂无评分';
    const metric = (name, n) => {
      const box = node('div');
      box.append(node('strong', n), node('span', name));
      return box;
    };
    root.querySelector('.personal-map')?.dispose?.();
    root.replaceChildren();
    strip.replaceChildren();
    strip.hidden = false;
    strip.append(
      metric(driver ? '完成订单' : '完成出行', totals.trips + ' 次'),
      metric('账单里程', dist(totals.km)),
      driver ? metric('服务评分', score) : metric('足迹城市', data.cities.length + ' 座'),
      metric('出行天数', data.days.length + ' 天'),
      node('span', '详情 →'),
    );
    const details = node('div', '', 'metric-grid');
    details.append(
      metric('最长行程', dist(totals.longest)),
      metric('累计时长', totals.minutes == null ? '暂无' : totals.minutes + ' 分钟'),
    );
    if (driver) {
      details.append(
        metric('名下订单', data.assigned + ' 单'),
        metric(
          '完成率',
          totals.trips + data.cancelled
            ? ((100 * totals.trips) / (totals.trips + data.cancelled)).toFixed(1) + '%'
            : '暂无',
        ),
        metric('累计在线', (data.seconds / 3600).toFixed(1) + ' 小时'),
        metric('收到评价', totals.ratings + ' 条'),
      );
    } else details.append(metric('实付扣除退款', ui.money(data.spent)));
    root.append(
      details,
      node(
        'p',
        '按下单日期统计，历史未标记订单可能包含模拟行程。里程和时长仅计入有账单的 ' +
          totals.measured +
          ' 单。' +
          (driver ? '完成率仅统计已完成及已取消订单。在线时长包含当前出车，不按来源拆分。' : ''),
        'hint',
      ),
    );
    const chart = node('div', '', 'trip-trend');
    const [year, month] = data.firstMonth.split('-').map(Number);
    const peak = Math.max(1, ...data.trend.map((d) => d.trips));
    for (let i = 0; i < 6; i++) {
      const date = new Date(year, month - 1 + i, 1);
      const n = data.trend.find((d) => d.yy === date.getFullYear() && d.mm === date.getMonth() + 1)?.trips || 0;
      const bar = node('div'),
        fill = node('i');
      fill.style.height = (n / peak) * 95 + 2 + 'px';
      bar.append(node('b', n), fill, node('span', date.getMonth() + 1 + ' 月'));
      chart.append(bar);
    }
    if (value('period') === 'all' || value('period') === 'year')
      root.append(node('h3', '所选范围内近六个月完成行程'), chart);
    root.append(node('h3', '城市足迹'));
    if (!data.cities.length) root.append(node('p', '完成首单后，这里会记录你到过的城市。'));
    else {
      const points = data.cities.filter((c) => c.lng != null && c.lat != null);
      if (points.length) {
        const canvas = node('div', '', 'personal-map');
        root.append(canvas);
        const observer = new IntersectionObserver(async (entries) => {
          if (!canvas.isConnected) {
            observer.disconnect();
            return;
          }
          if (!entries[0].isIntersecting) return;
          observer.disconnect();
          try {
            const A = await (await import('/personal-map.js')).loadAmap();
            const map = new A.Map(canvas, { zoom: 4, center: [105, 35] });
            for (const c of points) {
              const light = node('span', String(c.trips), 'city-light');
              map.add(
                new A.Marker({
                  position: [c.lng, c.lat],
                  content: light,
                  anchor: 'center',
                  title: c.city_name + ' ' + c.trips + ' 次',
                }),
              );
            }
            const focus = action('聚焦足迹城市', () => {
              if (points.length === 1) map.setZoomAndCenter(10, [points[0].lng, points[0].lat]);
              else map.setFitView();
            });
            canvas.after(focus);
            canvas.dispose = () => map.destroy();
          } catch {
            canvas.replaceChildren(node('p', '地图暂时不可用，请查看下方城市记录。'));
            canvas.className = 'hint';
          }
        });
        observer.observe(canvas);
      }
      for (const c of data.cities) root.append(row(c.city_name, c.trips + ' 次'));
    }
    if (driver) {
      root.append(node('h3', '最近评价'));
      if (!data.reviews.length) root.append(node('p', '暂未收到乘客评价'));
      for (const r of data.reviews)
        root.append(row(r.rating + ' 分　' + day(r.created_at), r.comment_text || '未填写评语'));
    }
  }
  function mountPortraits() {
    const library = get('portraits');
    const palette = [
      ['唐小天', '#f9dfba'],
      ['青衫书生', '#c4e1d8'],
      ['飞花仕女', '#f5d1c4'],
      ['长安侠客', '#f1dba4'],
    ];
    palette.push(['踏青书生', '#abd4c7'], ['紫衣仕女', '#f5cedf'], ['青衣侠客', '#8cb5bf']);
    for (const [i, [name, bg]] of palette.entries()) {
      const button = action('', async () => {
        if (!confirm('使用“' + name + '”作为你的头像？')) return;
        await image.decode();
        const canvas = document.createElement('canvas');
        canvas.width = canvas.height = 384;
        const ctx = canvas.getContext('2d');
        ctx.fillStyle = bg;
        ctx.fillRect(0, 0, 384, 384);
        ctx.filter = image.style.filter || 'none';
        ctx.drawImage(image, 0, 0, 384, 384);
        await ui.refreshAvatar(await api('/identity/avatar', 'PUT', { image: canvas.toDataURL('image/jpeg', 0.94) }));
        ui.notice('头像已更新');
      });
      const image = new Image();
      image.alt = name;
      button.title = name;
      if (i > 3) image.style.filter = 'hue-rotate(' + [0, 0, 0, 0, 55, 285, 170][i] + 'deg)';
      image.src = i ? '/portrait-' + (((i - 1) % 3) + 1) + '.svg' : '/tang/tang.png';
      image.style.backgroundColor = bg;
      button.append(image);
      library.append(button);
    }
  }
}
