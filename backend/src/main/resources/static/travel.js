function setupTravel(user, identity, { node, row, action, run, fail, day, today, drawStats }) {
  const $ = (id) => document.getElementById(id),
    api = ui.api,
    driver = user.role === 'DRIVER',
    admin = user.role === 'ADMIN';
  const link = (name, url) => {
    const item = node('a', name);
    item.href = url;
    return item;
  };
  const signal = (name, detail) => window.dispatchEvent(new CustomEvent(name, { detail }));
  const labels = {
    WAITING: '等待接单',
    ACCEPTED: '已接单',
    PICKING_UP: '接驾中',
    ARRIVED: '已到上车点',
    IN_PROGRESS: '行程中',
    FINISHED: '已送达',
    PAYMENT_REQUESTED: '待支付',
    PAID: '已支付',
    CANCELLED: '已取消',
  };
  $('medalJump').hidden = $('recentBlock').hidden = admin;
  const links = admin
    ? [
        ['联系方式', '#contactForm'],
        ['登录记录', '#devices'],
        ['隐私设置', '#privacy'],
      ]
    : [
        ['行程记录', '/history.html'],
        ['我的钱包', '/finance.html'],
        driver ? ['车辆证件', '#driverDocs'] : ['常用地址', '#placesPanel'],
        ['出行偏好', '#preferences'],
      ];
  for (const [label, url] of links) $('shortLinks').append(link(label, url));
  const outfits = { red: '朱砂红', jade: '碧玉青', blue: '青金蓝', purple: '紫藤色', honey: '桂花黄' };
  const hats = { court: '金翅冠', flower: '簪花', party: '生日帽', crown: '小王冠', none: '不戴帽' };
  const themes = { city: '长安城', night: '长安夜色', tower: '雁塔夕照', palace: '盛唐宫阙', mountain: '秦岭云海' };
  let style,
    draft,
    preview,
    start,
    angle = 0,
    profile,
    all,
    loaded = false,
    revision = 0,
    current,
    ticker;
  const horse = $('fittingHorse');
  function interact(pose, line) {
    preview?.pose(pose);
    $('reaction').textContent = line;
    if (!preview || !draft?.motion) return;
    clearTimeout(interact.timer);
    interact.timer = setTimeout(() => preview.pose('idle'), 2300);
  }
  function tryOn() {
    if (!draft) return;
    document.querySelector('.account-landscape').dataset.theme = draft.theme;
    const stage = document.querySelector('.stage');
    stage.dataset.theme = draft.theme;
    $('flatHorse').style.filter =
      'hue-rotate(' + { red: 0, jade: 154, blue: 212, purple: 271, honey: 32 }[draft.outfit] + 'deg)';
    preview?.dress(draft);
    for (const button of document.querySelectorAll('[data-option]'))
      button.setAttribute('aria-pressed', String(draft[button.dataset.option] === button.value));
    $('petMotion').checked = draft.motion;
    $('petSize').value = draft.size;
    $('petHints').value = draft.hints;
  }
  function showWardrobe() {
    if (location.hash !== '#wardrobe') {
      if (style) {
        draft = { ...style };
        tryOn();
      }
      return;
    }
    if (loaded) return;
    loaded = true;
    import('/tang/horse.js')
      .then((m) => {
        preview = m.horse(horse);
        tryOn();
        interact('wave', '你好呀！摸摸我的头，或拖动让我转身。');
      })
      .catch(() => {
        horse.hidden = true;
        $('flatHorse').hidden = false;
        $('reaction').textContent = '当前设备使用静态配色预览，立体头饰需要 WebGL。';
      });
  }
  window.addEventListener('hashchange', showWardrobe);
  showWardrobe();
  for (const [id, key, choices] of [
    ['swatches', 'outfit', outfits],
    ['hats', 'hat', hats],
    ['themes', 'theme', themes],
  ]) {
    for (const [v, name] of Object.entries(choices)) {
      const b = node('button', name);
      b.type = 'button';
      b.value = v;
      b.dataset.option = key;
      b.onclick = () => {
        if (!draft) return;
        draft[key] = v;
        tryOn();
        interact('happy', name + '，喜欢这套吗？');
        $('dressStatus').textContent = '试穿中，保存后全站生效';
      };
      $(id).append(b);
    }
  }
  for (const [pose, name, line] of [
    ['pet', '摸摸头', '舒服！再摸一下吧。'],
    ['spin', '转一圈', '看，后面还有小尾巴！'],
    ['wave', '击个掌', '成交！一路顺风。'],
    ['stretch', '伸懒腰', '一起放松一下肩膀吧。'],
  ]) {
    const b = node('button', name);
    b.onclick = () => {
      angle = 0;
      preview?.turn(0);
      interact(pose, line);
    };
    $('playActions').append(b);
  }
  horse.onpointerdown = (e) => {
    start = { x: e.clientX, angle };
    horse.setPointerCapture(e.pointerId);
  };
  horse.onpointermove = (e) => {
    if (start) {
      angle = start.angle + (e.clientX - start.x) * 0.025;
      preview?.turn(angle);
    }
  };
  horse.onpointerup = (e) => {
    if (start && Math.abs(e.clientX - start.x) < 5) interact('pet', '好开心，今天也陪你出发！');
    start = null;
  };
  horse.onpointercancel = () => (start = null);
  $('petMotion').onchange = () => {
    if (draft) {
      draft.motion = $('petMotion').checked;
      tryOn();
    }
  };
  $('dressReset').onclick = () => {
    if (style) {
      draft = { ...style };
      angle = 0;
      preview?.turn(0);
      tryOn();
      $('dressStatus').textContent = '已恢复';
    }
  };
  async function save(next) {
    style = await api('/personal/style', 'PUT', next);
    draft = { ...style };
    tryOn();
    signal('ride-style', style);
  }
  $('dressSave').onclick = run(async () => {
    await save({ ...draft, hints: $('petHints').value, size: $('petSize').value });
    $('dressStatus').textContent = '已保存，唐小天换好啦！';
    interact('spin', '我的新衣服好看吗？');
  });
  api('/personal/style')
    .then((data) => {
      style = data;
      draft = { ...data };
      tryOn();
      $('dressSave').disabled = false;
      medals();
    })
    .catch(fail);
  function medals() {
    if (!all || !profile || !style || admin) return;
    const t = all.totals,
      km = Number(t.km || 0),
      n = t.trips;
    const stars = all.stars?.find((v) => v.rating === 5)?.n || 0;
    const joined = day(profile.registered_at);
    const year = joined && today >= String(Number(joined.slice(0, 4)) + 1) + joined.slice(4);
    const list = driver
      ? [
          ['first', '初执缰绳', '驭', n, 1, '单'],
          ['century', '百程相伴', '程', n, 100, '单'],
          ['far', '千里良驹', '骥', km, 1000, '公里'],
          ['rated', '五星车夫', '誉', stars, 10, '次五星'],
          ['master', '盛唐达人', '唐', Math.min(n, stars * 5), 100, '分，需百单和 20 次五星'],
        ]
      : [
          ['first', '初入长安', '安', n, 1, '次'],
          ['ten', '十里春风', '风', n, 10, '次'],
          ['hundred', '百里行客', '行', km, 100, '公里'],
          ['far', '千里之行', '远', km, 1000, '公里'],
          ['cities', '行遍九州', '州', all.cities.length, 9, '城'],
          ['year', '长安故人', '岁', year ? 1 : 0, 1, '周年'],
          [
            'night',
            '星夜归人',
            '月',
            all.hours.filter((h) => h.hh >= 22 || h.hh < 6).reduce((sum, h) => sum + h.trips, 0),
            1,
            '次夜间出行',
          ],
        ];
    const grid = $('medalGrid'),
      unlocked = [];
    grid.replaceChildren();
    $('worn').hidden = true;
    for (const [id, title, glyph, num, target, unit] of list) {
      const earned = num >= target,
        worn = style.medal === id && earned;
      const tile = node('div', '', 'medal ' + (earned ? 'earned' : 'locked'));
      const bar = node('progress');
      bar.max = target;
      bar.value = num;
      const seal = node('i', glyph);
      seal.style.setProperty('--tone', String(12 + list.findIndex((a) => a[0] === id) * 43));
      tile.append(
        seal,
        node('strong', title),
        bar,
        node('small', Math.min(target, Math.floor(num)) + ' / ' + target + ' ' + unit),
      );
      if (earned) {
        unlocked.push(id);
        tile.append(
          action(worn ? '取消佩戴' : '佩戴', async () => {
            await save({ ...style, medal: worn ? '' : id });
            medals();
          }),
        );
        if (worn) {
          $('worn').hidden = false;
          $('worn').textContent = '荣誉　' + title;
        }
      } else tile.append(node('span', '未解锁'));
      grid.append(tile);
    }
    const key = 'travel.medals.' + user.id,
      old = (localStorage.getItem(key) || '').split(',');
    const fresh = list.find(([id]) => unlocked.includes(id) && !old.includes(id));
    if (fresh) {
      setTimeout(() => signal('ride-celebrate', '解锁勋章「' + fresh[1] + '」'), 1600);
      $('medalJump').textContent = '我的勋章　新';
      localStorage.setItem(key, unlocked.join(','));
    }
  }
  function overview(data) {
    const root = $('recentTrips');
    root.replaceChildren();
    if (!data.recent.length) root.append(node('p', '还没有行程，完成第一单后再来看看吧。', 'hint'));
    for (const o of data.recent)
      root.append(
        row(
          ui.displayStop(o.origin_name) + ' → ' + ui.displayStop(o.destination_name),
          [day(o.created_at), labels[o.status] || o.status, o.demo ? '模拟行程' : ''].filter(Boolean).join('　'),
          link('详情', '/journey.html?id=' + o.id),
        ),
      );
    const n = data.totals.trips;
    $('tripHint').textContent = n
      ? '你已完成 ' + n + ' 次出行，点我换身新衣一起出发。'
      : '摸摸头、击个掌，给我挑一套新唐装吧。';
  }
  const fmt = (n) => Number(n).toFixed(1),
    hours = (sec) => fmt(sec / 3600) + ' 小时';
  function extra(data) {
    const panel = $('moreStats'),
      t = data.totals;
    panel.replaceChildren();
    clearInterval(ticker);
    panel.append(node('h3', '出行日历'));
    const counts = new Map(data.days.map((d) => [day(d.travel_day), d.trips]));
    const month = node('input');
    month.type = 'month';
    month.max = today.slice(0, 7);
    month.value = month.max;
    month.setAttribute('aria-label', '日历月份');
    const calendar = node('div', '', 'heatmap');
    function heat() {
      if (!month.value) return;
      const [y, m] = month.value.split('-').map(Number);
      calendar.replaceChildren(...Array.from('一二三四五六日', (v) => node('b', v)));
      for (let d = 1; d <= new Date(y, m, 0).getDate(); d++) {
        const date = month.value + '-' + String(d).padStart(2, '0'),
          n = counts.get(date) || 0;
        const box = node('span', String(d));
        box.title = date + '　' + n + ' 单';
        if (n) {
          box.dataset.level = Math.min(3, n);
          box.append(node('small', n + ' 单'));
        }
        if (d === 1) box.style.gridColumnStart = String(((new Date(y, m - 1, 1).getDay() + 6) % 7) + 1);
        calendar.append(box);
      }
    }
    month.onchange = heat;
    heat();
    panel.append(month, calendar);
    const peak = data.hours[0];
    if (peak) panel.append(row('常用出行时段', peak.hh + ' 时至 ' + (peak.hh + 1) + ' 时，共 ' + peak.trips + ' 单'));
    for (const p of data.popular) panel.append(row(ui.displayStop(p.place), '到访 ' + p.trips + ' 次'));
    if (driver) {
      const settled = t.trips + data.cancelled,
        net = data.earnings.reduce((sum, x) => sum + Number(x.amount), 0);
      panel.append(
        node('h3', '经营分析'),
        row('已取消 ' + data.cancelled + ' 单', '进行中 ' + (data.assigned - settled) + ' 单'),
        row('净收入 ' + ui.money(net), '按入账日扣除退款，单均与时薪供参考。'),
        row('每单收入', t.trips ? ui.money(net / t.trips) : '暂无'),
      );
      const live = row('在线与服务时长', '');
      panel.append(live);
      const started = Date.now();
      const tick = () => {
        const delta = data.currentSeconds ? Math.floor((Date.now() - started) / 1000) : 0,
          sec = data.seconds + delta;
        live.querySelector('small').textContent =
          '在线 ' +
          hours(sec) +
          '　' +
          (data.currentSeconds ? '本次已在线 ' + (data.currentSeconds + delta) + ' 秒　' : '') +
          '服务 ' +
          hours((t.minutes || 0) * 60) +
          (sec && $('source').value === 'all'
            ? '　估算空闲 ' +
              hours(Math.max(0, sec - (t.minutes || 0) * 60)) +
              '　每小时 ' +
              ui.money((net * 3600) / sec)
            : '　选择全部订单可对比在线效率');
      };
      tick();
      if (data.currentSeconds) ticker = setInterval(tick, 1000);
      if (peak)
        panel.append(row('出车建议', '你在 ' + peak.hh + ' 时完成的订单较多，可结合休息安排出车。这仅反映个人历史。'));
      panel.append(node('h3', '评分分布'));
      for (let i = 5; i; i--)
        panel.append(row('★'.repeat(i), (data.stars.find((v) => v.rating === i)?.n || 0) + ' 条'));
      const words = ['准时', '礼貌', '平稳', '干净', '热情', '专业', '安全', '耐心'].filter((w) =>
        data.reviews.some((r) => r.comment_text.includes(w)),
      );
      if (words.length) panel.append(row('近期评语关键词', words.join('、')));
      for (const d of data.earnings.slice(0, 7)) panel.append(row(day(d.earned_day), ui.money(d.amount)));
    } else {
      panel.append(row('平均每次出行净支出', t.trips ? ui.money(data.spent / t.trips) : '暂无'));
      if (data.costs.length) panel.append(node('h3', '月度净支出'));
      const max = Math.max(1, ...data.costs.map((v) => v.cost));
      for (const m of data.costs) {
        const chart = node('div', '', 'monthly-cost'),
          bar = node('i');
        bar.style.width = Math.max(0, (100 * m.cost) / max) + '%';
        chart.append(node('span', m.yy + ' 年 ' + m.mm + ' 月'), bar, node('b', ui.money(m.cost)));
        panel.append(chart);
      }
    }
  }
  async function load() {
    const rev = ++revision,
      period = $('period').value,
      source = $('source').value;
    $('exportReport').disabled = true;
    const data = await api('/personal/stats?period=' + period + '&source=' + source);
    if (rev !== revision) return;
    current = data;
    if (!all && period === 'all' && source === 'normal') {
      all = data;
      overview(data);
      medals();
    }
    drawStats(data);
    extra(data);
    $('exportReport').disabled = false;
  }
  $('period').onchange = $('source').onchange = () => load().catch(fail);
  $('exportReport').onclick = () => {
    if (!current) return;
    const t = current.totals,
      canvas = node('canvas');
    canvas.width = 900;
    canvas.height = 1440;
    const ctx = canvas.getContext('2d'),
      g = ctx.createLinearGradient(0, 0, 0, 1440);
    g.addColorStop(0, '#fff1d8');
    g.addColorStop(1, '#fffdf6');
    ctx.fillStyle = g;
    ctx.fillRect(0, 0, 900, 1440);
    ctx.fillStyle = '#c14326';
    ctx.beginPath();
    ctx.arc(763, 97, 74, 0, Math.PI * 2);
    ctx.fill();
    function line(v, y, size = 34, c = '#203f49') {
      ctx.font = 'bold ' + size + 'px sans-serif';
      ctx.fillStyle = c;
      ctx.fillText(v, 68, y, 744);
    }
    line('行间出行', 109, 38, '#a9341f');
    line(driver ? '我的服务报告' : '我的出行报告', 235, 68);
    line($('period').selectedOptions[0].text + '　' + $('source').selectedOptions[0].text + '　截至 ' + today, 310, 28);
    line(t.trips + ' 次出行', 450, 76, '#b43e24');
    line(current.days.length + ' 个出行日　' + current.cities.length + ' 座城市', 532, 40);
    line('账单里程　' + fmt(t.km || 0) + ' 公里', 640);
    line('服务时长　' + (t.minutes || 0) + ' 分钟', 725);
    line(
      (driver ? '净收入' : '累计净支出') +
        '　' +
        ui.money(driver ? current.earnings.reduce((n, v) => n + Number(v.amount), 0) : current.spent),
      810,
    );
    line($('hideAddress').checked ? '足迹城市' : '常去地点', 950, 36, '#b43e24');
    const places = $('hideAddress').checked
      ? current.cities.map((c) => c.city_name)
      : current.popular.map((c) => ui.displayStop(c.place));
    places.slice(0, 3).forEach((v, i) => line(v, 1020 + i * 64, 29));
    line('唐小天祝你下一程也一路顺风', 1320, 34);
    line('按已完成行程统计，历史订单可能含模拟行程', 1382, 24);
    const a = link('下载', canvas.toDataURL('image/png'));
    a.download = '行间出行报告-' + today + '.png';
    a.click();
  };
  if (!admin) load().catch(fail);
  return {
    profile(p) {
      profile = p;
      medals();
    },
  };
}
