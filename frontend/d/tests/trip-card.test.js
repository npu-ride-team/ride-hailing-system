import { expect, test, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const source = readFileSync(resolve('../../backend/src/main/resources/static/trip-card.js'), 'utf8');

// Render with a canvas stand-in that follows the real HTMLCanvasElement contract:
// ctx.scale(scale, scale) applies the pixel ratio, and toBlob(callback, 'image/png') returns the PNG Blob via callback.
function renderer(setting = {}) {
  const frames = [];
  const links = [];
  const timers = [];
  const urls = [];
  const revoked = [];
  const blobs = setting.blob === undefined ? { bytes: 1024, kind: 'non-empty-png-blob' } : setting.blob;
  class FakeFile {
    constructor(parts, name, options) {
      this.parts = parts;
      this.name = name;
      this.type = options?.type;
    }
  }
  const URLMock = {
    createObjectURL: vi.fn().mockImplementation((blob) => {
      const url = 'blob:mock/' + urls.length;
      urls.push(url);
      return url;
    }),
    revokeObjectURL: vi.fn().mockImplementation((url) => revoked.push(url)),
  };
  const documentMock = {
    createElement(tag) {
      if (tag === 'canvas') {
        const record = { texts: [], rects: [], scales: [], mime: '' };
        const ctx = {
          fillStyle: '',
          font: '',
          fillRect(x, y, w, h) {
            record.rects.push({ x, y, w, h, color: this.fillStyle });
          },
          fillText(text, x, y) {
            record.texts.push(String(text));
          },
          measureText(text) {
            return { width: Array.from(String(text)).length * 18 };
          },
          scale(x, y) {
            record.scales.push([x, y]);
          },
        };
        const canvas = {
          record,
          width: 0,
          height: 0,
          getContext(kind) {
            return kind === '2d' && !setting.noContext ? ctx : null;
          },
        };
        if (!setting.noToBlob) {
          canvas.toBlob = (callback, mime) => {
            record.mime = mime;
            if (setting.toBlobThrows) throw Error('导出异常');
            if (typeof callback !== 'function') throw Error('toBlob 必须使用回调');
            if (setting.nullBlob) {
              callback(null);
              return;
            }
            if (!setting.neverCallback) callback(blobs);
          };
        }
        frames.push(canvas ?? canvas);
        return canvas;
      }
      if (tag === 'a') {
        const link = { href: '', download: '', click: vi.fn() };
        links.push(link);
        return link;
      }
      throw Error('未预期的元素 ' + tag);
    },
  };
  const win = { navigator: setting.navigator };
  new Function('window', 'document', 'File', 'URL', 'setTimeout', source)(
    win,
    documentMock,
    FakeFile,
    URLMock,
    (fn, delay) => timers.push({ fn, delay }),
  );
  return { cards: win.TripCard, frames, links, timers, blobs, urls, revoked, FakeFile, URLMock, win };
}

const drawnOf = (bench) => bench.frames.at(-1).record.texts.join('\n');

function recordOrder(extra = {}) {
  return {
    id: '987654',
    orderId: '987654',
    createdAt: '2026-12-01T08:00:00Z',
    city: '西安',
    status: 'PAID',
    origin: '西安钟楼',
    destination: '西安大雁塔',
    origin_name: '西安钟楼',
    destination_name: '西安大雁塔',
    amount: 28,
    quoteAmount: 28,
    billId: 66,
    billAmount: 35.6,
    actualKm: 12.4,
    distanceKm: 5.8,
    paidAmount: 35.6,
    refundedAmount: 0,
    pendingRefund: false,
    passenger: '乘客秘密甲',
    driver: '司机秘密乙',
    plate: '陕A99999',
    plate_no: '陕A99999',
    phone: '13800009999',
    cancelReason: '取消原因秘密丙',
    secret: 'SecretToken-丁',
    token: 'Bearer-戊',
    shareLink: 'https://secret.example/己',
    ...extra,
  };
}

const secrets = [
  '987654',
  '乘客秘密甲',
  '司机秘密乙',
  '陕A99999',
  '13800009999',
  '取消原因秘密丙',
  'SecretToken-丁',
  'Bearer-戊',
  'secret.example',
];

test('TripCard 只公开 record、safety、save，卡片暴露必要字段', async () => {
  const bench = renderer();
  const { cards, blobs } = bench;
  expect(Object.keys(cards).sort()).toEqual(['record', 'safety', 'save']);
  const record = await cards.record(recordOrder(), {});
  expect(Object.keys(record).sort()).toEqual(['blob', 'canShareFile', 'file', 'fileName']);
  expect(record.blob).toBe(blobs);
  expect(record.fileName).toBe('行间出行-行程记录.png');
  expect(record.file.parts).toEqual([blobs]);
  expect(record.file.name).toBe('行间出行-行程记录.png');
  expect(record.file.type).toBe('image/png');
  expect(record.canShareFile).toBe(false);
  const safety = await cards.safety(recordOrder(), { generatedAt: '2026-12-27 11:30' });
  expect(Object.keys(safety).sort()).toEqual(['blob', 'canShareFile', 'file', 'fileName']);
  expect(safety.fileName).toBe('行间出行-安全分享卡.png');
  expect(safety.file.name).toBe('行间出行-安全分享卡.png');
  expect(safety.file.type).toBe('image/png');
  expect(safety.file.parts).toEqual([blobs]);
  expect(safety.blob).toBe(blobs);
});

test.each([
  ['未传选项', undefined],
  ['空选项', {}],
  ['明确关闭', { includeStops: false }],
  ['字符串 true 不算勾选', { includeStops: 'true' }],
  ['数字 1 不算勾选', { includeStops: 1 }],
  ['只给起终点文本但未勾选', { includeStops: false, originText: '隐藏起点甲', destinationText: '隐藏终点乙' }],
])('历史记录图片默认不含起终点：%s', async (label, options) => {
  const bench = renderer();
  const card = await bench.cards.record(recordOrder(), options);
  const drawn = drawnOf(bench);
  for (const stop of ['西安钟楼', '西安大雁塔', '钟楼', '大雁塔', '隐藏起点甲', '隐藏终点乙'])
    expect(drawn).not.toContain(stop);
  expect(drawn.split('\n').includes('行程')).toBe(false);
  expect(drawn).toContain('行间出行');
  expect(drawn).toContain('行程记录');
  expect(card.blob).toBe(bench.blobs);
});

test('勾选后才显示起终点，定制起终点文本生效', async () => {
  const bench = renderer();
  await bench.cards.record(recordOrder(), {
    includeStops: true,
    originText: '定制起点丙',
    destinationText: '定制终点丁',
  });
  let drawn = drawnOf(bench);
  expect(drawn.split('\n').includes('行程')).toBe(true);
  expect(drawn).toContain('定制起点丙 → 定制终点丁');
  expect(drawn).not.toContain('西安钟楼');
  expect(drawn).not.toContain('西安大雁塔');
  await bench.cards.record(recordOrder(), { includeStops: true });
  drawn = drawnOf(bench);
  expect(drawn).toContain('西安钟楼 → 西安大雁塔');
});

test('记录卡片只读白名单字段，不渲染姓名、车牌、取消原因和密钥', async () => {
  const reads = new Set();
  const order = new Proxy(recordOrder(), {
    get(target, key) {
      reads.add(key);
      return target[key];
    },
  });
  const bench = renderer();
  const card = await bench.cards.record(order, { includeStops: false });
  const drawn = drawnOf(bench);
  for (const secret of secrets) expect(drawn).not.toContain(secret);
  for (const forbidden of [
    'id',
    'orderId',
    'origin',
    'origin_name',
    'destination',
    'destination_name',
    'passenger',
    'driver',
    'plate',
    'plate_no',
    'phone',
    'cancelReason',
    'secret',
    'token',
    'shareLink',
  ])
    expect(reads.has(forbidden)).toBe(false);
  expect(drawn).toContain('西安');
  expect(drawn).toContain('已支付');
  expect(drawn).toContain('账单金额');
  expect(drawn).toContain('¥35.60');
  expect(drawn).toContain('实际里程 12.4 公里');
  expect(card.blob).toBe(bench.blobs);
});

test('记录卡片金额区分账单、预估、订单金额、取消未收费与各类退款', async () => {
  const cases = [
    [
      '账单与部分退款',
      { status: 'PAID', paidAmount: 35.6, refundedAmount: 5.6, pendingRefund: false },
      ['账单金额', '¥35.60', '实际里程 12.4 公里', '退款　部分退款 ¥5.60'],
      ['预估车费', '全额退款', '退款处理中', '未收费'],
    ],
    [
      '账单与全额退款',
      { status: 'PAID', paidAmount: 35.6, refundedAmount: 35.6, pendingRefund: false },
      ['账单金额', '¥35.60', '退款　全额退款 ¥35.60'],
      ['部分退款', '退款处理中'],
    ],
    [
      '退款处理中已退',
      { status: 'PAID', paidAmount: 35.6, refundedAmount: 3, pendingRefund: true },
      ['退款　退款处理中　已退 ¥3.00'],
      ['全额退款', '部分退款'],
    ],
    [
      '退款处理中未退',
      { status: 'PAID', paidAmount: 35.6, refundedAmount: 0, pendingRefund: true },
      ['退款　退款处理中'],
      ['已退', '全额退款', '部分退款'],
    ],
    [
      '仅预估',
      {
        status: 'WAITING',
        billId: null,
        billAmount: null,
        quoteAmount: 18.5,
        distanceKm: 5.8,
        amount: 18.5,
        paidAmount: null,
        refundedAmount: null,
        pendingRefund: false,
      },
      ['预估车费', '¥18.50', '预估里程 5.8 公里'],
      ['账单金额', '¥35.60', '退款'],
    ],
    [
      '仅订单金额',
      {
        status: 'WAITING',
        billId: null,
        billAmount: null,
        quoteAmount: null,
        distanceKm: null,
        amount: 20,
        paidAmount: null,
        refundedAmount: null,
        pendingRefund: false,
      },
      ['订单金额', '¥20.00'],
      ['预估车费', '预估里程', '账单金额', '退款'],
    ],
  ];
  for (const [label, extra, present, absent] of cases) {
    const bench = renderer();
    await bench.cards.record(recordOrder(extra), { dateText: '2026-12-01 08:00' });
    const drawn = drawnOf(bench);
    for (const text of present) expect(drawn, label + ' 缺少 ' + text).toContain(text);
    for (const text of absent) expect(drawn, label + ' 误含 ' + text).not.toContain(text);
  }
  const cancelled = renderer();
  await cancelled.cards.record(
    recordOrder({
      status: 'CANCELLED',
      amount: 26.8,
      quoteAmount: 26.8,
      billId: null,
      billAmount: null,
      paidAmount: 26.8,
      refundedAmount: 0,
      pendingRefund: false,
    }),
    { dateText: '2026-12-01 08:00' },
  );
  const drawn = drawnOf(cancelled);
  expect(drawn).toContain('费用');
  expect(drawn).toContain('未收费');
  expect(drawn).not.toContain('¥');
  expect(drawn).not.toContain('预估车费');
  expect(drawn).not.toContain('账单金额');
  expect(drawn).not.toContain('退款');
});

test('记录卡片兼容下划线字段名，日期与里程沿用白名单', async () => {
  const bench = renderer();
  await bench.cards.record(
    {
      city: '西安',
      status: 'PAID',
      created_at: '2026-12-01T08:00:00+08:00',
      bill_id: 77,
      bill_amount: '35.6',
      actual_km: '12.4',
      paid_amount: '35.6',
      refunded_amount: '5.6',
      pending_refund: false,
    },
    {},
  );
  const drawn = drawnOf(bench);
  expect(/2026-12-01 \d{2}:\d{2}/.test(drawn)).toBe(true);
  expect(drawn).toContain('账单金额');
  expect(drawn).toContain('¥35.60');
  expect(drawn).toContain('实际里程 12.4 公里');
  expect(drawn).toContain('部分退款 ¥5.60');
  const overriden = renderer();
  await overriden.cards.record(recordOrder(), { dateText: '自定义日期 2026-12-02' });
  const drawn2 = drawnOf(overriden);
  expect(drawn2).toContain('自定义日期 2026-12-02');
  expect(drawn2).not.toContain('2026-12-01 08:00');
});

test.each([
  ['WAITING', '等待接单'],
  ['ACCEPTED', '已接单'],
  ['PICKING_UP', '接驾中'],
  ['ARRIVED', '已到上车点'],
  ['IN_PROGRESS', '行程中'],
  ['FINISHED', '已到终点'],
  ['PAYMENT_REQUESTED', '待支付'],
  ['PAID', '已支付'],
  ['CANCELLED', '已取消'],
])('记录卡片状态 %s 显示为 %s', async (status, text) => {
  const bench = renderer();
  await bench.cards.record(recordOrder({ status, billId: null, billAmount: null, refundedAmount: 0 }), {
    dateText: '2026-12-01 08:00',
  });
  expect(drawnOf(bench)).toContain(text);
});

test('记录卡片状态文案可覆盖，空字符串回退到状态映射', async () => {
  const bench = renderer();
  await bench.cards.record(recordOrder({ status: 'WAITING' }), { stateText: '预约待确认' });
  expect(drawnOf(bench)).toContain('预约待确认');
  expect(drawnOf(bench)).not.toContain('等待接单');
  await bench.cards.record(recordOrder({ status: 'WAITING' }), { stateText: '' });
  expect(drawnOf(bench)).toContain('等待接单');
});

test('长城市、状态按可用宽度换行，内容不丢失且卡片随之增高', async () => {
  const bench = renderer();
  await bench.cards.record(recordOrder({ city: '短城' }), { dateText: '2026-12-01 08:00' });
  const shortHeight = bench.frames.at(-1).height;
  const city = '西安市未央区长乐东路与大雁塔北侧交汇处 '.repeat(12).trim();
  const stateText = '等待确认与支付结果同步'.repeat(10);
  await bench.cards.record(recordOrder({ city }), {
    stateText,
    dateText: '2026-12-01 08:00',
  });
  const long = bench.frames.at(-1);
  expect(long.height > shortHeight).toBe(true);
  const texts = long.record.texts;
  const compact = (value) => value.replace(/\s+/g, '');
  const cityLines = texts.filter((line) => city.includes(line));
  expect(cityLines.length > 1).toBe(true);
  expect(compact(cityLines.join(''))).toBe(compact(city));
  for (const line of cityLines) expect(Array.from(line).length * 18 <= 720 - 112).toBe(true);
  const stateLines = texts.filter((line) => stateText.includes(line));
  expect(stateLines.length > 1).toBe(true);
  expect(compact(stateLines.join(''))).toBe(compact(stateText));
  for (const line of stateLines) expect(Array.from(line).length * 18 <= 720 - 112 - 36).toBe(true);
});

test('安全分享卡只读城市与状态，忽略其它字段且不泄露联系方式、地点、车牌与密钥', async () => {
  const reads = new Set();
  const order = new Proxy(recordOrder({ status: 'IN_PROGRESS', city: '西安' }), {
    get(target, key) {
      reads.add(key);
      return target[key];
    },
  });
  const bench = renderer();
  await bench.cards.safety(order, { generatedAt: '2026-12-27 11:30' });
  const drawn = drawnOf(bench);
  expect([...reads].sort()).toEqual(['city', 'status']);
  for (const text of [
    '行间出行',
    '安全分享卡',
    '城市',
    '西安',
    '当前状态',
    '行程中',
    '生成时间',
    '2026-12-27 11:30',
    '静态卡片，非实时位置与行程进度',
    '生成后不会自动更新，请以实际行程为准',
  ])
    expect(drawn).toContain(text);
  for (const secret of [
    ...secrets,
    '西安钟楼',
    '西安大雁塔',
    '钟楼',
    '大雁塔',
    '¥35.60',
    '¥28.00',
    '35.60',
    '28.00',
    '2026-12-01',
    '12.4',
    '5.8',
    '→',
  ])
    expect(drawn).not.toContain(secret);
});

test('安全分享卡状态可覆盖，缺少城市或状态时显示占位符，支持 Date 生成时间', async () => {
  const bench = renderer();
  await bench.cards.safety(recordOrder({ status: 'IN_PROGRESS' }), {
    generatedAt: '2026-12-27 11:30',
    stateText: '已取消',
  });
  expect(drawnOf(bench)).toContain('已取消');
  expect(drawnOf(bench)).not.toContain('行程中');
  await bench.cards.safety({}, { generatedAt: new Date('2026-12-27T11:30:00+08:00') });
  const empty = drawnOf(bench);
  expect(empty).toContain('—');
  expect(/2026-12-2[67] \d{2}:\d{2}/.test(empty)).toBe(true);
  await bench.cards.safety({ city: '', status: '' }, { generatedAt: '2026-12-27 11:30' });
  expect(drawnOf(bench)).toContain('—');
});

test('导出走标准 canvas 回调与 image/png，并按 scale 缩放画布与上下文', async () => {
  const bench = renderer();
  const card = await bench.cards.record(recordOrder(), { scale: 3 });
  const canvas = bench.frames.at(-1);
  expect(canvas.record.mime).toBe('image/png');
  expect(card.blob).toBe(bench.blobs);
  expect(card.blob).not.toBeNull();
  expect(canvas.record.scales).toEqual([[3, 3]]);
  expect(canvas.width).toBe(2160);
  expect(canvas.height > 0).toBe(true);
  expect(canvas.record.rects.length > 0).toBe(true);
  expect(canvas.record.rects[0]).toMatchObject({ x: 0, y: 0, w: 720 });

  const fallback = renderer();
  await fallback.cards.record(recordOrder(), {});
  expect(fallback.frames.at(-1).record.scales).toEqual([[2, 2]]);
  expect(fallback.frames.at(-1).width).toBe(1440);
  await fallback.cards.record(recordOrder(), { scale: 99 });
  expect(fallback.frames.at(-1).record.scales).toEqual([[2, 2]]);
  expect(fallback.frames.at(-1).width).toBe(1440);
  await fallback.cards.safety(recordOrder(), { scale: 1, generatedAt: '2026-12-27 11:30' });
  expect(fallback.frames.at(-1).record.scales).toEqual([[1, 1]]);
  expect(fallback.frames.at(-1).record.mime).toBe('image/png');
  expect(fallback.frames.at(-1).width).toBe(720);
});

test('分享资格仅在 canShare 与 share 同步可用且 canShare 严格返回 true 时成立', async () => {
  const cases = [
    ['同步可分享', { canShare: () => true, share: () => {} }, true],
    ['canShare 拒绝', { canShare: () => false, share: () => {} }, false],
    ['缺少 share', { canShare: () => true }, false],
    ['canShare 返回 Promise', { canShare: async () => true, share: () => {} }, false],
    ['canShare 返回 1', { canShare: () => 1, share: () => {} }, false],
    [
      'canShare 抛出错误',
      {
        canShare: () => {
          throw Error('不可用');
        },
        share: () => {},
      },
      false,
    ],
    ['没有 navigator', undefined, false],
  ];
  for (const [label, navigator, expected] of cases) {
    const bench = renderer({ navigator });
    expect((await bench.cards.record(recordOrder(), {})).canShareFile, label).toBe(expected);
    expect((await bench.cards.safety(recordOrder(), {})).canShareFile, label).toBe(expected);
  }
  let provided;
  const bench = renderer({
    navigator: {
      canShare: ({ files }) => {
        provided = files;
        return true;
      },
      share: () => {},
    },
  });
  const card = await bench.cards.record(recordOrder(), {});
  expect(card.canShareFile).toBe(true);
  expect(provided).toEqual([card.file]);
});

test('保存卡片触发下载并延迟释放对象地址，缺少图片数据时报错', async () => {
  const bench = renderer();
  const card = await bench.cards.safety(recordOrder(), { generatedAt: '2026-12-27 11:30' });
  bench.cards.save(card);
  expect(bench.URLMock.createObjectURL).toHaveBeenCalledOnce();
  expect(bench.URLMock.createObjectURL.mock.calls[0][0]).toBe(card.blob);
  expect(bench.links).toHaveLength(1);
  expect(bench.links[0].href).toBe('blob:mock/0');
  expect(bench.links[0].download).toBe('行间出行-安全分享卡.png');
  expect(bench.links[0].click).toHaveBeenCalledOnce();
  expect(bench.URLMock.revokeObjectURL).not.toHaveBeenCalled();
  expect(bench.timers).toHaveLength(1);
  expect(bench.timers[0].delay).toBe(1000);
  bench.timers[0].fn();
  expect(bench.URLMock.revokeObjectURL).toHaveBeenCalledOnce();
  expect(bench.URLMock.revokeObjectURL.mock.calls[0][0]).toBe('blob:mock/0');
  expect(bench.revoked).toEqual(['blob:mock/0']);

  for (const invalid of [undefined, null, {}, { file: card.file }]) {
    let error;
    try {
      bench.cards.save(invalid);
    } catch (e) {
      error = e;
    }
    expect(error?.message).toContain('缺少图片数据');
  }
  expect(bench.links).toHaveLength(1);
});

test('导出失败、缺少回调结果、绘制上下文或导出方法时拒绝且不生成卡片', async () => {
  const cases = [
    ['回调收到空图片', { nullBlob: true }, '图片导出失败'],
    ['导出抛出异常', { toBlobThrows: true }, '导出异常'],
    ['不支持绘制', { noContext: true }, '当前环境不支持图片绘制'],
    ['不支持导出', { noToBlob: true }, '当前环境不支持导出图片'],
  ];
  for (const [label, setting, expected] of cases) {
    const bench = renderer(setting);
    let error;
    try {
      await bench.cards.record(recordOrder(), {});
    } catch (e) {
      error = e;
    }
    expect(error?.message, label).toBe(expected);
    expect(bench.links, label).toHaveLength(0);
  }
});
