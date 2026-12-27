import { classify } from './intent.js';
export const states = {
  WAITING: '等待接单',
  ACCEPTED: '司机已接单',
  PICKING_UP: '司机正在接驾',
  ARRIVED: '司机已到上车点',
  IN_PROGRESS: '行程中',
  FINISHED: '已送达，等待司机核对',
  PAYMENT_REQUESTED: '待支付',
  PAID: '已支付',
  CANCELLED: '已取消',
};
const money = (n) => (n == null ? '未生成' : '¥' + Number(n).toFixed(2));
const types = { ECONOMY: '经济型', PREMIUM: '舒适型', STANDARD: '标准型' };
const history = ['我的订单', '/history.html'],
  guide = ['使用指南', '/guides.html'];
const topics = {
  fare: ['这单费用是怎么算的？', /费用|收[了费]|车费|账单|多少钱|花了|明细|多扣|贵|价格|实际.{0,4}钱|算错/],
  rule: ['起步价和每公里单价是多少？', /规则|计价|单价|起步|每公里|每分钟|费率|怎么算钱/],
  gap: ['为什么实付和预估不同？', /预估|报价|差[异额价]|多收|不一样|比.*高/],
  route: ['行驶里程和规划路线一样吗？', /绕路|绕远|路线|轨迹|里程|距离|多远|多少公里|多长时间/],
  pay: ['这单支付成功了吗？', /支付|付款|扣款|付过|付钱|扣了|收款/],
  refund: ['退款到哪一步了？', /退款|退钱|退回|退费/],
  dispute: ['怎样申请账单复核？', /申诉|投诉|争议|报错|复核|不合理/],
  cancel: ['还可以取消订单吗？', /取消|撤单|不想坐/],
  wait: ['为什么还没人接单？', /没人|无人|等了|等多久|派单|匹配|没人接|不接|还没/],
  status: ['订单现在到哪一步了？', /进度|状态|到哪|多久|接单了|现在|我的订单|订单号/],
  contact: ['怎样联系司机或乘客？', /联系|电话|发消息|打给/],
  driver: ['为什么我收不到订单？', /接不到|收不到|出车|听单|接单条件|没单/],
  city: ['怎么设置运营城市？', /运营城市|切换城市|设置城市|选城市/],
  verify: ['怎么申请司机认证？', /认证|审核|证件|资质|注册司机|成为司机|申请司机/],
  wallet: ['在哪里查看钱包流水？', /钱包|余额|流水|收入|提现/],
  book: ['如何叫车和选择车型？', /叫车|下单|打车|选车型|发单|目的地|上车点|选车/],
  login: ['怎么登录或注册？', /登录|注册|密码|账号/],
  help: ['唐小天能帮我做什么？', /你好|小天|你会|你是|帮助|功能|谢谢|您好|嗨/],
  human: ['如何找人工客服？', /人工|客服|工单|真人/],
};
const priority = [
  'human',
  'dispute',
  'refund',
  'driver',
  'city',
  'verify',
  'wallet',
  'cancel',
  'contact',
  'route',
  'gap',
  'rule',
  'pay',
  'fare',
  'book',
  'login',
  'wait',
  'status',
  'help',
];
export function intent(text, previous) {
  const q = text.trim().replace(/\s/g, '');
  if (/^(那|还有|再|然后)?(呢|为什么|怎么回事|详细点|说具体点|这单呢|这笔呢|怎么算的)[?？。]*$/.test(q) && previous)
    return previous;
  if (/钱退|退到|退了|退回来/.test(q)) return 'refund';
  if (/(公里|分钟|千米).{0,3}(多少|几块|多少钱)|计费标准/.test(q)) return 'rule';
  if (/里程费|时长费|费用分项|扣了这么多|车钱/.test(q)) return 'fare';
  if (/绕|兜圈|走错路/.test(q)) return 'route';
  if (/查询订单|订单[号编号]*[：:#]?\d+$/.test(q)) return 'status';
  return priority.find((k) => topics[k][1].test(q)) || classify(q);
}
export function recommend(path, role, order, recent, offset) {
  const pages = /finance|funds/.test(path)
    ? ['pay', 'refund', 'wallet', 'fare']
    : /journey|history/.test(path)
      ? ['gap', 'fare', 'route', 'dispute']
      : /driver/.test(path)
        ? ['driver', 'city', 'verify', 'wallet']
        : /track|trip/.test(path)
          ? ['status', 'contact', 'route', 'fare']
          : /admin|pricing/.test(path)
            ? ['human', 'rule', 'wait', 'dispute']
            : ['book', 'rule', 'wait', 'cancel'];
  const phase =
    {
      WAITING: ['wait', 'cancel'],
      PAID: ['gap', 'fare', 'route', 'refund'],
      PAYMENT_REQUESTED: ['pay', 'gap', 'fare'],
      CANCELLED: ['cancel', 'refund'],
      IN_PROGRESS: ['fare', 'route', 'contact'],
      FINISHED: ['fare', 'gap'],
    }[order?.status] || (order ? ['status', 'contact', 'cancel'] : []);
  const choices =
    role === 'GUEST'
      ? ['login', 'book', 'help', 'verify']
      : Object.keys(topics).filter(
          (k) =>
            (role !== 'PASSENGER' || !['driver', 'city'].includes(k)) &&
            (order || !['gap', 'route', 'refund', 'status', 'contact', 'cancel', 'fare', 'pay'].includes(k)),
        );
  const weight = (k) =>
    (pages.includes(k) ? 30 - pages.indexOf(k) : 0) +
    (phase.includes(k) ? 32 - phase.indexOf(k) : 0) +
    (recent.includes(k) ? 20 - recent.indexOf(k) : 0) +
    (order?.paymentStatus === 'UNKNOWN' && k === 'pay' ? 40 : 0);
  choices.sort((a, b) => weight(b) - weight(a));
  return Array.from({ length: 4 }, (_, i) => topics[choices[(i + offset) % choices.length]][0]);
}
function rates(r) {
  return [
    ['起步价（含 ' + r.included_km + ' 公里）', money(r.base_amount)],
    ['超出每公里', money(r.per_km)],
    ['每分钟', money(r.per_minute)],
  ];
}
const reply = (text, rows = [], links = [], source = '行间使用指南') => ({ text, rows, links, source });
export function asksCityStatus(query) {
  return /城市(?:总开关|运营状态)/.test(query) && /什么|意思|怎么选|区别|作用|含义/.test(query);
}

export async function answer({ query, previous, id, role, api, cloudIntent }) {
  if (asksCityStatus(query))
    return reply(
      '城市运营状态决定全市是否接受新订单。正常运营时，乘客可以选择已启用的车型。暂停运营后，所有车型都不再接受新订单，已保存的价格仍保留。',
      [],
      role === 'ADMIN' ? [['管理城市计价', '/pricing.html']] : [],
    );
  const guest = role === 'GUEST';
  const key = Object.hasOwn(topics, cloudIntent) ? cloudIntent : intent(query, previous);
  const link = (label, url) => [label, url];
  const general = {
    help: reply(
      '我是唐小天，行间的出行助手。可以帮你查订单、拆解费用、核对支付，也可以把问题转给人工客服。试试问“这单为什么比预估贵？”',
    ),
    login: reply(
      '在登录页选择注册，按提示填写资料。已有账号直接登录即可，系统会按身份进入对应工作台。请勿在对话里发送密码或验证码。',
      [],
      guest ? [] : [['个人中心', '/account.html']],
    ),
    verify: reply(
      '注册时选择司机身份。登录后进入个人中心，提交驾驶证等资料。审核通过并绑定车辆后，在工作台设置运营城市。',
      [],
      guest ? [] : [['个人中心', '/account.html']],
    ),
    book: reply(
      '在地图叫车页选好上车点和目的地，确认城市和车型，查看路线与预估价后提交。需要重新规划时，请先核对上车点。',
      [],
      role === 'PASSENGER' ? [['去叫车', '/passenger/']] : [],
    ),
    city: reply(
      '收车后进入工作台的运营城市设置，选择已开通且符合车辆资格的城市并保存，再出车接单。',
      [],
      role === 'DRIVER' ? [['设置运营城市', '/driver/cities']] : [],
    ),
    wallet: reply(
      '进入我的钱包，可按时间核对收支和退款。需要核对某笔车费时，请在上方切换对应订单。',
      [],
      guest ? [] : [['查看资金记录', '/finance.html']],
    ),
    human: reply(
      guest ? '请先登录，再点下方的人工客服。' : '点击下方的人工客服，可以查看工单和回复。提交前可修改问题说明。',
    ),
  };
  if (general[key]) return general[key];
  if (guest) return reply('登录后我才能读取你的订单和账单。你也可以先问我如何注册、认证或叫车。');
  if (key === 'driver') {
    if (role !== 'DRIVER')
      return reply(
        '司机需要通过资质审核、绑定车辆、设置运营城市、出车并上报有效定位。还要核对车型是否符合订单要求。',
        [],
        [guide],
      );
    const w = await api('/work-status'),
      d = await api('/driver/eligibility');
    const s = w.data || w;
    return reply(
      '请核对下列状态，并在司机工作台保持在线、更新定位。如已有进行中的行程，请先完成该行程。',
      [
        ['出车状态', { OFFLINE: '已收车', ONLINE: '接单中', BUSY: '服务中' }[s.workStatus] || '待核对'],
        ['出车资格', d.eligible ? '符合' : d.disabledReason || '待核对'],
        ['运营城市', s.operatingCityCodes?.join('、') || '未设置'],
      ],
      [
        ['司机工作台', '/driver/workbench'],
        ['运营城市', '/driver/cities'],
      ],
      '司机资格与出车状态',
    );
  }
  if (!key) {
    const { items } = await api('/guides?page=0');
    const words = new Set();
    // Adjacent Han characters preserve order even without a word segmentation dictionary.
    for (let i = 0; i < query.length - 1; i++) words.add(query.slice(i, i + 2));
    const ranked = items
      .filter((a) => a.published)
      .map((a) => ({
        a,
        score: [...words].reduce((s, w) => s + (a.title.includes(w) ? 3 : a.content.includes(w) ? 1 : 0), 0),
      }))
      .sort((a, b) => b.score - a.score);
    if (ranked[0]?.score >= 3) {
      const a = ranked[0].a;
      return reply(a.content.slice(0, 420), [], [guide], a.title);
    }
    return reply('我暂时没找到能核实的答案。可以换个说法，或请人工客服继续处理。', [], [guide]);
  }
  if (key === 'rule' && (!id || /现行|最新|现在|当前城市/.test(query))) {
    const cities = await api('/pricing/cities');
    const city = cities.find((c) => query.includes(c.name)) || cities.find((c) => c.code === 'XIAN') || cities[0];
    if (!city) return reply('暂时没有查到可用城市的计价规则。');
    const rules = await api('/pricing/rules?cityCode=' + encodeURIComponent(city.code));
    const current = rules.filter((r, i) => rules.findIndex((x) => x.vehicle_type === r.vehicle_type) === i);
    return reply(
      city.name + '各车型最新发布的价格如下。历史订单请按下单时锁定的版本核对。',
      current.map((r) => [
        (types[r.vehicle_type] || r.vehicle_type) + ' v' + r.version,
        money(r.base_amount) +
          ' 含 ' +
          r.included_km +
          ' 公里，超出 ' +
          money(r.per_km) +
          '/公里，' +
          money(r.per_minute) +
          '/分钟',
      ]),
      [],
      '城市计价规则　' + city.name,
    );
  }
  if (!id)
    return reply('请在上方选择一笔订单，或在问题里写上“订单号 123”。我会根据你有权限查看的记录回答。', [], [history]);
  const { order: o, canCancel, cancellation } = await api('/order-history/' + id);
  const detail = link('订单详情', '/history.html?orderId=' + id + '#detail');
  const journey = link('行程与售后', '/journey.html?id=' + id);
  const bill = link('核对账单', '/finance.html?orderId=' + id);
  const source = '订单 #' + id;
  const state = states[o.status] || o.status;
  const status = '订单 #' + id + '　' + state + '。';
  if (key === 'wait' || key === 'status')
    return reply(
      status +
        (o.status === 'WAITING'
          ? '尚无司机确认接单。匹配会考虑司机在线状态、位置、城市和车型。没有足够数据判断还需多久。'
          : o.status === 'CANCELLED'
            ? '取消原因为' + (cancellation?.reason || '未填写') + '。'
            : '可查看订单时间线了解最新进度。'),
      [
        ['上车点', o.origin],
        ['目的地', o.destination],
        ['下单时间', new Date(o.createdAt).toLocaleString('zh-CN')],
      ],
      [detail, journey],
      source + '　行程记录',
    );
  if (key === 'cancel')
    return reply(
      status +
        (canCancel
          ? '你可以在订单详情中确认取消。我不会替你提交。'
          : '当前不能直接取消。若有异常，可在行程与售后中反馈。'),
      [],
      [detail, journey],
      source,
    );
  if (key === 'contact') return reply(status + '接单后到行程结束前，可以在行程页面发送消息。', [], [journey], source);
  if (key === 'pay' || key === 'refund') {
    const msg = {
      SUCCESS: '支付成功',
      FAILED: '支付失败',
      UNKNOWN: '结果待核对，请勿重复付款',
      PENDING: '处理中，请勿重复付款',
    }[o.paymentStatus];
    return reply(
      status + (msg || '暂未查到成功的支付记录') + '。' + (o.pendingRefund ? '有退款正在处理中。' : ''),
      [
        ['最终账单', money(o.billAmount)],
        ['已成功支付', o.paidAmount == null ? '暂无记录' : money(o.paidAmount)],
        ['已退款', money(o.refundedAmount ?? 0)],
      ],
      [detail, ...(o.billId && role !== 'DRIVER' ? [bill] : [])],
      source + '　支付与退款',
    );
  }
  const { rule: r, calculation: c, cases } = await api('/journeys/' + id);
  if (key === 'dispute')
    return reply(
      status +
        (o.billId ? '打开行程与售后，选择账单申诉，写明有疑问的收费项目并提交。' : '实际账单生成后才可申请账单复核。'),
      (cases || []).slice(0, 3).map((t) => ['售后 #' + t.id, t.state === 'OPEN' ? '处理中' : t.resolution || '已处理']),
      [journey],
      source + '　售后记录',
    );
  const ref = source + (r ? '　' + (types[r.vehicle_type] || r.vehicle_type) + '规则 v' + r.version : '');
  if (key === 'rule')
    return r
      ? reply('本单使用下单时锁定的规则。总价为起步价、超出里程费和时长费之和。', rates(r), [journey], ref)
      : reply('没有查到这单锁定的计价版本，不能用今天的价格推算旧账单。', [], [detail], ref);
  const rows = [];
  if (o.quoteAmount != null) rows.push(['下单预估', money(o.quoteAmount)]);
  if (o.distanceKm != null) rows.push(['规划里程', o.distanceKm + ' 公里']);
  if (o.actualKm != null) rows.push(['计费里程', o.actualKm + ' 公里'], ['计费时长', o.actualMinutes + ' 分钟']);
  if (key === 'route') {
    const diff = o.actualKm != null && o.distanceKm != null ? Number((o.actualKm - o.distanceKm).toFixed(2)) : null;
    return {
      ...reply(
        (diff == null
          ? '还缺少可比较的里程。'
          : diff === 0
            ? '两者里程一致。'
            : '计费里程比规划里程' + (diff > 0 ? '多' : '少') + Math.abs(diff) + ' 公里。') +
          '仅凭里程差无法认定绕路。可核对轨迹，必要时交给人工复核。',
        rows,
        [journey, detail],
        ref,
      ),
      routeId: id,
    };
  }
  if (!o.billId) {
    if (o.status === 'IN_PROGRESS') {
      const meter = await api('/orders/' + id + '/meter');
      rows.push(['已行驶', meter.distanceKm + ' 公里'], ['当前累计', money(meter.amount)]);
    }
    return reply(
      status +
        (o.status === 'CANCELLED'
          ? '该订单已取消。'
          : '还没有最终账单。预估价按规划路线计算，实际费用取决于上车后的有效里程和时长。'),
      rows.concat(r ? rates(r) : []),
      [detail],
      ref,
    );
  }
  const delta = o.quoteAmount == null ? null : Math.round(o.billAmount * 100) - Math.round(o.quoteAmount * 100);
  const intro =
    delta === null
      ? '本单没有可对比的预估价。'
      : delta === 0
        ? '账单和预估价一致。'
        : '最终账单比预估价' + (delta > 0 ? '高' : '低') + money(Math.abs(delta) / 100) + '。';
  if (c)
    rows.push(
      ['起步价（含 ' + c.includedKm + ' 公里）', money(c.base)],
      ['超出里程费', money(c.mileage)],
      ['时长费', money(c.time)],
    );
  const adjusted = c && Number(c.total) !== Number(o.billAmount);
  if (adjusted) rows.push(['按原规则计算', money(c.total)]);
  rows.push(['最终账单', money(o.billAmount)]);
  return {
    ...reply(
      intro +
        (adjusted
          ? '账单与原规则计算金额不同，请查看售后处理记录。'
          : '预估按规划路线算，实际计费采用上车后的有效里程和时长。'),
      rows,
      [journey, detail],
      ref,
    ),
    parts: c ? [c.base, c.mileage, c.time] : null,
  };
}
