// 只说明页面上的操作，不代替使用者修改业务数据。
const routes = {
  PASSENGER: [
    ['选上车点', '/passenger/', '#map-origin', '点上车点可搜索附近地点。核对地图上的位置，尽量选方便停车的路边入口。'],
    [
      '选目的地',
      '/passenger/',
      '#map-destination',
      '搜索目的地，核对同名地点的区县。路线出来后比较可用车型和价格。确认叫车会发出订单，练习时可以直接下一步。',
    ],
    [
      '跟踪订单',
      '/history.html',
      '#historyFilters',
      '按时间或状态找订单，打开详情查看司机、联系入口与行程进度。没有订单也可以先熟悉筛选。',
    ],
    [
      '核对车费',
      '/finance.html',
      '#walletAction',
      '从这里查看待支付订单，选中订单再核对账单。若结果待核对，先查询上次支付结果，避免重复付款。',
    ],
    [
      '查收消息',
      '/inbox.html',
      '#tools',
      '切换到未读列表，点查看打开相关页面。右侧勾号只标记一条，全部已读会处理当前及更早的消息。',
    ],
  ],
  DRIVER: [
    [
      '提交资料',
      '/drivers-docs.html',
      '#reviewState',
      '先看审核状态。待提交时向下填写司机和车辆资料，课程联调请使用虚构资料。已提交后等待管理员审核并绑定车辆。',
    ],
    [
      '选择城市',
      '/driver/cities',
      '.cities__head',
      '收车后设置运营城市。检查车牌、所属城市和已开通车型，不可选时查看原因。兼接低等级订单可自行选择。',
    ],
    [
      '准备出车',
      '/driver/workbench',
      '.controls .heading',
      '停车后允许定位，核对车辆、运营城市和连接状态。确认出车后才会接收派单，练习时可以跳过。',
    ],
    ['查行程', '/history.html', '#historyFilters', '按日期或状态查看行程，打开详情核对上下车时间、里程与费用。'],
    [
      '看收入',
      '/finance.html',
      '#balance',
      '可提现余额已扣除冻结和退款预留。切换每单收入、提现进度和余额流水，查看分账与退款。',
    ],
  ],
  ADMIN: [
    [
      '查看概览',
      '/operations.html',
      '#metrics',
      '点击下单量查看今天的订单。下方待办清单可直接进入司机审核、提现审核和行程预警。',
    ],
    [
      '配置城市',
      '/pricing.html',
      '#newCity',
      '先检查已有城市。新增时配置运营范围和各档车型的价格，确认需要开通的服务。练习时无需保存。',
    ],
    [
      '核对车辆',
      '/vehicles.html',
      '#workspace .section-title',
      '查询车牌，核对车辆档案、所属城市和服务类型。已有车牌应先查档，避免重复创建。',
    ],
    [
      '审核司机',
      '/admin/drivers/review',
      '.review .toolbar',
      '筛选待审核司机，打开详情核对证件，再检查绑定车辆。审核状态与是否出车分开显示。',
    ],
    [
      '监控派单',
      '/admin/dispatch/monitor',
      '.monitor .summary',
      '先对比在线司机和待响应任务，再检查超时与推送失败。每轮派单计一次任务。',
    ],
    [
      '资金对账',
      '/finance.html',
      '#moneyNav',
      '从资金管理进入对账或提现审核。核实订单、申请编号和金额后再操作，练习时不要提交审核。',
    ],
  ],
};
const names = { PASSENGER: '第一次叫车', DRIVER: '第一次出车', ADMIN: '从开城到对账' };
function state(user) {
  const steps = routes[user.role];
  const key = 'ride.guide.v1.' + user.role + '.' + user.id;
  let at = 0;
  try {
    at = Number(localStorage.getItem(key));
  } catch {}
  if (!Number.isInteger(at) || at < 0 || at > steps.length) at = 0;
  function save(index) {
    try {
      localStorage.setItem(key, String(index));
    } catch {}
  }
  return { steps, at, save };
}
function destination(steps, i) {
  return steps[i][1] + '?guideStep=' + (i + 1);
}
function control(label, fn) {
  const b = document.createElement('button');
  b.type = 'button';
  b.textContent = label;
  b.onclick = fn;
  return b;
}
export function onboarding(user, root) {
  const { steps, at, save } = state(user);
  const { el, link } = desk;
  let index = at % steps.length;
  const heading = el('div', null, 'walk-heading'),
    nav = el('div', null, 'walk-nav');
  const note = el('span'),
    detail = el('div', null, 'walk-detail'),
    copy = el('p');
  const start = link('带我操作', destination(steps, index));
  start.onclick = () => save(index);
  heading.append(el('h2', names[user.role]), note);
  detail.append(copy, start);
  copy.setAttribute('aria-live', 'polite');
  function select(i) {
    index = i;
    note.textContent = '第 ' + (i + 1) + ' 步，共 ' + steps.length + ' 步';
    copy.textContent = steps[i][3];
    start.href = destination(steps, i);
    Array.from(nav.children).forEach((b, n) => b.setAttribute('aria-pressed', String(n === i)));
  }
  steps.forEach(([title], i) => {
    const b = control(title, () => select(i));
    b.prepend(el('span', String(i + 1).padStart(2, '0')));
    nav.append(b);
  });
  select(index);
  if (at === steps.length) {
    note.textContent = '已看完全部步骤';
    start.textContent = '重新体验';
  }
  root.append(heading, nav, detail);
}
export function visit(user, value) {
  const { steps, save } = state(user);
  const i = Number(value) - 1;
  const step = steps[i];
  if (!step || step[1] !== location.pathname || document.getElementById('rideTour')) return;
  const sheet = document.createElement('link');
  sheet.rel = 'stylesheet';
  sheet.href = '/guides.css?v=2';
  document.head.append(sheet);
  const panel = document.createElement('aside');
  panel.id = 'rideTour';
  panel.setAttribute('aria-label', '操作引导');
  const title = document.createElement('strong'),
    text = document.createElement('p'),
    actions = document.createElement('div');
  title.textContent = i + 1 + ' / ' + steps.length + '　' + step[0];
  text.textContent = step[3];
  const url = new URL(location.href);
  url.searchParams.delete('guideStep');
  history.replaceState(history.state, '', url);
  save(i);
  let target, timer;
  function close() {
    clearInterval(timer);
    target?.classList.remove('tour-target');
    panel.remove();
    document.removeEventListener('keydown', escape);
    window.removeEventListener('popstate', close);
  }
  function escape(e) {
    if (e.key === 'Escape') close();
  }
  document.addEventListener('keydown', escape);
  window.addEventListener('popstate', close);
  actions.append(
    control('退出引导', close),
    control('指南', () => location.assign('/guides.html')),
  );
  if (i) actions.append(control('上一步', () => location.assign(destination(steps, i - 1))));
  actions.append(
    control(i === steps.length - 1 ? '完成' : '下一步', () => {
      save(i + 1);
      location.assign(i === steps.length - 1 ? '/guides.html' : destination(steps, i + 1));
    }),
  );
  panel.append(title, text, actions);
  document.body.append(panel);
  let attempts = 0;
  timer = setInterval(() => {
    const found = document.querySelector(step[2]);
    if (++attempts >= 60) clearInterval(timer);
    if (!found?.getClientRects().length) return;
    clearInterval(timer);
    target = found;
    target.classList.add('tour-target');
    target.scrollIntoView({ block: 'nearest', behavior: 'instant' });
    if (target.getBoundingClientRect().bottom > panel.getBoundingClientRect().top) panel.classList.add('tour-above');
  }, 100);
}
