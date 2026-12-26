const dispatchStates = {
  CREATED: '已建任务',
  PUSHED: '已推送',
  ACCEPTED: '已接单',
  REJECTED: '已拒单',
  EXPIRED: '已超时',
  CANCELLED: '已撤回',
};
const reasons = {
  DRIVER_REJECT: '司机主动拒单',
  TIMEOUT: '超时未接',
  OFFLINE: '司机收车',
  COMPLETED: '行程结束',
  CANCELLED: '订单取消',
  ADMIN: '管理员撤回',
};
const channels = { WECHAT: '微信', ALIPAY: '支付宝', BALANCE: '余额' };
const refundStates = { PENDING: '退款处理中', FAILED: '退款失败', SUCCESS: '退款成功', REJECTED: '退款已驳回' };
const parties = { PASSENGER: '乘客', DRIVER: '司机', PLATFORM: '平台', OTHER: '其他', UNASSIGNED: '未判定' };

function duration(seconds) {
  if (seconds == null || !Number.isFinite(seconds) || seconds < 0) return '暂无记录';
  if (seconds < 1) return '不足 1 秒';
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  return (hours ? hours + ' 时 ' : '') + (minutes ? minutes + ' 分 ' : '') + Math.floor(seconds % 60) + ' 秒';
}

function elapsed(from, to) {
  return duration((Date.parse(to) - Date.parse(from)) / 1000);
}

// 缺失快照沿用空态，不套用当前价格、费率或虚构时间。所有接口文字通过 textContent 输出。
export function renderTrace(root, trace, { node, date, money, actions, orderStates, paymentStates, vehicles }) {
  const { quote, attempts, events, meter, bill, payments, refunds } = trace;
  const output = document.createDocumentFragment();
  const eventAt = (...keys) => events.find((e) => keys.includes(e.action))?.createdAt;
  const accepted = eventAt('accept');
  output.append(
    node('p', '订单 #' + trace.orderId + '　' + (orderStates[trace.status] ?? trace.status) + '　北京时间'),
  );
  const times = node('div', '', 'trace-times');
  for (const [title, value] of [
    ['下单至接单', elapsed(trace.createdAt, accepted)],
    ['接单至到达起点', elapsed(accepted, eventAt('arrive'))],
    [
      '行程用时',
      meter?.seconds != null ? duration(meter.seconds) : elapsed(eventAt('start'), eventAt('finish', 'interrupt')),
    ],
    ['发起收款至确认', elapsed(eventAt('request-payment'), eventAt('PAYMENT_CONFIRMED', 'pay', 'payment-restored'))],
  ]) {
    const item = node('div', title);
    item.append(node('strong', value));
    times.append(item);
  }
  output.append(times);

  function section(title, empty, count) {
    output.append(node('h3', title + (count != null ? '　' + count : '')));
    const list = node('ol', '');
    if (empty) output.append(node('p', empty));
    else output.append(list);
    return (heading, at, lines = [], warning = false) => {
      const item = node('li', '');
      item.dataset.warning = String(warning);
      item.append(node('strong', heading));
      if (at) {
        const time = node('time', date(at));
        time.dateTime = at;
        item.append(time);
      }
      for (const line of lines.filter(Boolean)) item.append(node('p', line));
      list.append(item);
    };
  }
  const plan = section('预估报价', !quote && '未记录报价快照');
  if (quote)
    plan('预估 ' + money(quote.amount), quote.createdAt, [
      [
        vehicles[quote.vehicleType] ?? quote.vehicleType,
        quote.ruleVersion != null && '规则 v' + quote.ruleVersion,
        quote.distanceKm + ' 公里',
        quote.minutes + ' 分钟',
      ]
        .filter(Boolean)
        .join('　'),
      '报价号 ' + quote.id,
      quote.routeId && '路线号 ' + quote.routeId,
    ]);

  const dispatch = section('派单记录', !attempts.length && '暂无派单任务', attempts.length);
  for (const a of attempts) {
    // 任务完结时 responded_at 会被收尾时间覆盖，接单时间只取业务事件。
    const end = a.status === 'ACCEPTED' ? accepted : a.respondedAt;
    const start = a.pushedAt || a.createdAt;
    dispatch(
      '第 ' + a.round + ' 轮　司机 #' + a.driverId + '　' + (dispatchStates[a.status] ?? a.status),
      start,
      [
        a.reason && (reasons[a.reason] ?? a.reason),
        end && (a.status === 'ACCEPTED' ? '接单 ' : '处理 ') + date(end) + '　用时 ' + elapsed(start, end),
        !end && a.status === 'PUSHED' && '截止 ' + date(a.expiresAt),
        '任务号 ' + a.id,
      ],
      ['REJECTED', 'EXPIRED'].includes(a.status),
    );
  }
  const progress = section('订单事件', !events.length && '未记录订单事件', events.length);
  for (const event of events) progress(actions[event.action] ?? event.action, event.createdAt);

  const settle = section('计量与账单');
  if (meter)
    settle(meter.endedAt ? '计量已封存' : '计量未封存', meter.startedAt, [
      meter.endedAt && '结束 ' + date(meter.endedAt),
      [
        meter.meters != null && meter.meters + ' 米',
        meter.seconds != null && meter.seconds + ' 秒',
        meter.samples != null && meter.samples + ' 个采样点',
      ]
        .filter(Boolean)
        .join('　'),
      meter.amount != null && '计量金额 ' + money(meter.amount),
    ]);
  else settle('暂无计量记录');
  if (bill)
    settle('最终账单 ' + money(bill.amount), bill.createdAt, [
      bill.distanceKm + ' 公里　' + bill.minutes + ' 分钟',
      '账单号 ' + bill.id,
    ]);
  else settle('暂无最终账单');

  const pay = section('支付与分账', !payments.length && '暂无支付记录', payments.length);
  for (const p of payments) {
    const s = p.split;
    pay(
      (paymentStates[p.status] ?? p.status) + '　' + money(p.amount),
      p.createdAt,
      [
        '支付方式 ' + (channels[p.channel] ?? p.channel),
        '支付号 ' + p.id,
        '账单号 ' + p.billId,
        s ? '分账 ' + date(s.createdAt) + '　费率 ' + p.platformRate + '%' : '无分账记录',
        s && '平台 ' + money(s.platform) + '　司机 ' + money(s.driver),
      ],
      p.status !== 'SUCCESS',
    );
  }
  const refund = section('退款与分账冲回', !refunds.length && '暂无退款记录', refunds.length);
  for (const r of refunds) {
    const s = r.reversal;
    refund(
      (refundStates[r.status] ?? r.status) + '　' + money(r.amount),
      r.createdAt,
      [
        r.responsibility && '责任方 ' + (parties[r.responsibility] ?? r.responsibility),
        r.reason && '原因 ' + r.reason,
        '退款号 ' + r.id,
        '原支付号 ' + r.paymentId,
        s ? '冲回 ' + date(s.createdAt) : '无冲回记录',
        s && '平台退回 ' + money(s.platform) + '　司机扣回 ' + money(s.driver),
      ],
      r.status !== 'SUCCESS',
    );
  }
  const host = node('div', '');
  root.replaceChildren(host, output);
  import('/replay.js')
    .then((m) => m.replay(host, trace, { node, date, money, actions }))
    .catch(() => {
      host.textContent = '回放暂不可用，仍可核对下方记录';
    });
}
