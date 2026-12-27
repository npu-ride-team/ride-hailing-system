// Shared trip card renderer for history records and safety sharing.
// Classic script: static pages include it by tag; the integrated passenger app loads it on demand from the same origin.
(() => {
  const CARD_WIDTH = 720;
  const PADDING = 56;
  const FONT = '"PingFang SC", "Noto Sans SC", "MiSans", sans-serif';
  const RECORD_NAME = '行间出行-行程记录.png';
  const SAFETY_NAME = '行间出行-安全分享卡.png';
  const RECORD_BACK = '#fbf5ea';
  const BRICK = '#b13a25';
  const INK = '#203238';
  const SAFETY_BACK = '#eff5f2';
  const DEEP_TEAL = '#10494c';
  const SAFETY_INK = '#123e41';
  const states = {
    WAITING: '等待接单',
    ACCEPTED: '已接单',
    PICKING_UP: '接驾中',
    ARRIVED: '已到上车点',
    IN_PROGRESS: '行程中',
    FINISHED: '已到终点',
    PAYMENT_REQUESTED: '待支付',
    PAID: '已支付',
    CANCELLED: '已取消',
  };

  function font(size, weight) {
    return (weight || 500) + ' ' + size + 'px ' + FONT;
  }

  function pad2(value) {
    return String(value).padStart(2, '0');
  }

  function timeText(value) {
    if (value === null || value === undefined || value === '') return '';
    const date = value instanceof Date ? value : new Date(value);
    if (Number.isNaN(date.getTime())) return '';
    return (
      date.getFullYear() +
      '-' +
      pad2(date.getMonth() + 1) +
      '-' +
      pad2(date.getDate()) +
      ' ' +
      pad2(date.getHours()) +
      ':' +
      pad2(date.getMinutes())
    );
  }

  function numberOrNull(value) {
    if (value === null || value === undefined || value === '') return null;
    const n = Number(value);
    return Number.isFinite(n) ? n : null;
  }

  function kmText(value) {
    const n = numberOrNull(value);
    return n === null ? '' : String(n);
  }

  function money(value) {
    const n = numberOrNull(value);
    return n === null ? '—' : '¥' + n.toFixed(2);
  }

  function stateOf(order, settings) {
    if (settings.stateText !== undefined && settings.stateText !== null && settings.stateText !== '')
      return String(settings.stateText);
    const status = order.status;
    return states[status] || (status ? String(status) : '');
  }

  // Only whitelisted order fields are read. Origin and destination join only when includeStops is strictly true.
  function recordModel(order, options) {
    const o = order || {};
    const settings = options || {};
    const status = o.status;
    const cancelled = status === 'CANCELLED';
    const billNo = o.billId ?? o.bill_id ?? null;
    const hasBill = billNo !== null && billNo !== '';
    const bill = numberOrNull(o.billAmount ?? o.bill_amount);
    const quote = numberOrNull(o.quoteAmount ?? o.quote_amount);
    const amount = numberOrNull(o.amount);
    const actualKm = numberOrNull(o.actualKm ?? o.actual_km);
    const distanceKm = numberOrNull(o.distanceKm ?? o.distance_km);
    let amountKind = 'order';
    let amountLabel = '订单金额';
    let amountTextValue = amount === null ? '—' : money(amount);
    let meterText = '';
    if (cancelled) {
      amountKind = 'none';
      amountLabel = '费用';
      amountTextValue = '未收费';
    } else if (hasBill) {
      amountKind = 'bill';
      amountLabel = '账单金额';
      amountTextValue = money(bill ?? amount);
      meterText = actualKm === null ? '' : '实际里程 ' + kmText(actualKm) + ' 公里';
    } else if (quote !== null) {
      amountKind = 'quote';
      amountLabel = '预估车费';
      amountTextValue = money(quote);
      meterText = distanceKm === null ? '' : '预估里程 ' + kmText(distanceKm) + ' 公里';
    } else if (distanceKm !== null) {
      meterText = '里程 ' + kmText(distanceKm) + ' 公里';
    }
    const pending = o.pendingRefund === true || o.pending_refund === true;
    const refunded = numberOrNull(o.refundedAmount ?? o.refunded_amount) ?? 0;
    const paid = numberOrNull(o.paidAmount ?? o.paid_amount);
    let refundValue = '';
    if (pending) refundValue = '退款处理中' + (refunded > 0 ? '　已退 ' + money(refunded) : '');
    else if (refunded > 0)
      refundValue = (paid !== null && refunded === paid ? '全额退款 ' : '部分退款 ') + money(refunded);
    let stopsText = '';
    if (settings.includeStops === true) {
      const origin = settings.originText !== undefined ? settings.originText : (o.origin ?? o.origin_name);
      const destination =
        settings.destinationText !== undefined ? settings.destinationText : (o.destination ?? o.destination_name);
      stopsText = String(origin ?? '') + ' → ' + String(destination ?? '');
    }
    const dateValue = o.createdAt ?? o.created_at;
    const dateTextValue =
      settings.dateText !== undefined && settings.dateText !== null ? String(settings.dateText) : timeText(dateValue);
    return {
      kind: 'record',
      brand: '行间出行',
      title: '行程记录',
      dateText: dateTextValue,
      city: o.city == null ? '' : String(o.city),
      stateText: stateOf(o, settings),
      stateKey: status == null ? '' : String(status),
      stopsText,
      amountKind,
      amountLabel,
      amountText: amountTextValue,
      meterText,
      refundLabel: refundValue ? '退款' : '',
      refundText: refundValue,
    };
  }

  // Only city and status feed the safety template. Identities, places, plates, order numbers and secrets never do.
  function safetyModel(order, options) {
    const o = order || {};
    const settings = options || {};
    const generated = settings.generatedAt;
    const generatedText =
      generated === undefined || generated === null
        ? timeText(Date.now())
        : generated instanceof Date
          ? timeText(generated)
          : String(generated);
    return {
      kind: 'safety',
      brand: '行间出行',
      title: '安全分享卡',
      city: o.city == null ? '—' : String(o.city) || '—',
      stateText: stateOf(o, settings) || '—',
      generatedAt: generatedText,
      notice: '静态卡片，非实时位置与行程进度',
      footer: '生成后不会自动更新，请以实际行程为准',
    };
  }

  function widthOf(ctx, value, face, size) {
    const content = String(value);
    if (typeof ctx.measureText === 'function') {
      ctx.font = face;
      const metrics = ctx.measureText(content);
      const measured = typeof metrics === 'number' ? metrics : Number(metrics?.width);
      if (Number.isFinite(measured) && measured > 0) return measured;
    }
    return Array.from(content).length * size * 0.96;
  }

  function wrap(ctx, value, maxWidth, face, size) {
    const content = String(value ?? '')
      .replace(/[\t\r\n ]+/g, ' ')
      .trim();
    if (!content) return [];
    const lines = [];
    let line = '';
    for (const ch of Array.from(content)) {
      const next = line + ch;
      if (line && widthOf(ctx, next, face, size) > maxWidth) {
        lines.push(line.trim());
        line = ch === ' ' ? '' : ch;
      } else {
        line = next;
      }
    }
    if (line.trim()) lines.push(line.trim());
    return lines;
  }

  function paint(ctx, layout) {
    ctx.fillStyle = layout.background;
    ctx.fillRect(0, 0, layout.width, layout.height);
    for (const op of layout.ops) {
      ctx.fillStyle = op.color;
      if (op.kind === 'rect') {
        ctx.fillRect(op.x, op.y, op.w, op.h);
      } else {
        ctx.font = op.font;
        ctx.fillText(op.text, op.x, op.y);
      }
    }
  }

  function layoutRecord(ctx, model, width) {
    const ops = [];
    const pad = PADDING;
    const inner = width - pad * 2;
    let cursor = 0;
    const rect = (x, y, w, h, color) => ops.push({ kind: 'rect', x, y, w, h, color });
    const text = (value, x, baseline, face, color) =>
      ops.push({ kind: 'text', text: value, x, y: baseline, font: face, color });
    const block = (lines, x, face, size, color, lineHeight, gapAfter) => {
      for (const line of lines) {
        text(line, x, cursor + size, face, color);
        cursor += lineHeight;
      }
      cursor += gapAfter;
    };
    rect(0, 0, width, 10, BRICK);
    cursor = 54;
    // Brand and title rows.
    block([model.brand], pad, font(30, 700), 30, BRICK, 42, 12);
    block([model.title], pad, font(62, 700), 62, INK, 80, 20);
    rect(pad, cursor, inner, 6, BRICK);
    cursor += 6 + 36;
    // Date row.
    if (model.dateText) {
      const dateFace = font(24, 500);
      block(wrap(ctx, model.dateText, inner, dateFace, 24), pad, dateFace, 24, '#6b584a', 36, 0);
    }
    cursor += 18;
    // City row and state tag.
    if (model.city) {
      const cityFace = font(31, 650);
      block(wrap(ctx, model.city, inner, cityFace, 31), pad, cityFace, 31, INK, 44, 0);
    }
    if (model.stateText) {
      const stateFace = font(24, 650);
      const stateLines = wrap(ctx, model.stateText, inner - 36, stateFace, 24);
      if (stateLines.length) {
        let tagWidth = 0;
        for (const line of stateLines) tagWidth = Math.max(tagWidth, widthOf(ctx, line, stateFace, 24) + 36);
        tagWidth = Math.min(inner, Math.max(96, tagWidth));
        const top = cursor + 6;
        const tagHeight = 20 + stateLines.length * 34;
        rect(pad, top, tagWidth, tagHeight, BRICK);
        let lineTop = top + 10;
        for (const line of stateLines) {
          text(line, pad + 18, lineTop + 24, stateFace, '#fffaf2');
          lineTop += 34;
        }
        cursor = top + tagHeight + 18;
      }
    }
    // Optional route row; only present when the caller explicitly opted in.
    if (model.stopsText) {
      const labelFace = font(22, 650);
      block(['行程'], pad, labelFace, 22, BRICK, 32, 6);
      const routeFace = font(27, 550);
      block(wrap(ctx, model.stopsText, inner, routeFace, 27), pad, routeFace, 27, '#3d4b49', 40, 0);
    }
    cursor += 22;
    rect(pad, cursor, inner, 2, '#dfd0bf');
    cursor += 34;
    // Amount block, kept visually apart from refunds below.
    const labelFace = font(23, 600);
    block([model.amountLabel], pad, labelFace, 23, '#7c5b45', 34, 4);
    const amountFace = font(68, 750);
    const amountColor = model.amountKind === 'none' ? '#4c5957' : '#a9341f';
    block([model.amountText], pad, amountFace, 68, amountColor, 86, 0);
    if (model.meterText) {
      const meterFace = font(25, 550);
      block(wrap(ctx, model.meterText, inner, meterFace, 25), pad, meterFace, 25, '#574a3f', 38, 0);
    }
    cursor += 8;
    if (model.refundText) {
      rect(pad, cursor, inner, 2, '#e2cebc');
      cursor += 30;
      const refundFace = font(26, 650);
      block(wrap(ctx, '退款　' + model.refundText, inner, refundFace, 26), pad, refundFace, 26, '#963a25', 40, 0);
    }
    cursor += 44;
    return { kind: 'record', width, height: Math.ceil(cursor), background: RECORD_BACK, ops };
  }

  function layoutSafety(ctx, model, width) {
    const ops = [];
    const pad = PADDING;
    const inner = width - pad * 2;
    let cursor = 0;
    const rect = (x, y, w, h, color) => ops.push({ kind: 'rect', x, y, w, h, color });
    const text = (value, x, baseline, face, color) =>
      ops.push({ kind: 'text', text: value, x, y: baseline, font: face, color });
    const block = (lines, x, face, size, color, lineHeight, gapAfter) => {
      for (const line of lines) {
        text(line, x, cursor + size, face, color);
        cursor += lineHeight;
      }
      cursor += gapAfter;
    };
    const label = (value) => {
      const face = font(24, 600);
      block([value], pad, face, 24, '#3d6f71', 36, 4);
    };
    rect(0, 0, width, 12, DEEP_TEAL);
    cursor = 56;
    block([model.brand], pad, font(30, 700), 30, DEEP_TEAL, 42, 12);
    block([model.title], pad, font(56, 700), 56, SAFETY_INK, 74, 22);
    rect(pad, cursor, inner, 6, DEEP_TEAL);
    cursor += 6 + 36;
    // City.
    label('城市');
    const cityFace = font(38, 650);
    block(wrap(ctx, model.city, inner, cityFace, 38), pad, cityFace, 38, SAFETY_INK, 54, 22);
    // Current state tag.
    label('当前状态');
    {
      const stateFace = font(32, 650);
      const stateLines = wrap(ctx, model.stateText, inner - 44, stateFace, 32);
      if (stateLines.length) {
        let tagWidth = 0;
        for (const line of stateLines) tagWidth = Math.max(tagWidth, widthOf(ctx, line, stateFace, 32) + 44);
        tagWidth = Math.min(inner, tagWidth);
        const top = cursor + 2;
        const tagHeight = 24 + stateLines.length * 44;
        rect(pad, top, tagWidth, tagHeight, DEEP_TEAL);
        let lineTop = top + 12;
        for (const line of stateLines) {
          text(line, pad + 22, lineTop + 32, stateFace, '#f4faf7');
          lineTop += 44;
        }
        cursor = top + tagHeight + 26;
      }
    }
    // Generated time.
    label('生成时间');
    const timeFace = font(28, 550);
    block(wrap(ctx, model.generatedAt, inner, timeFace, 28), pad, timeFace, 28, '#1c4e51', 42, 26);
    // Static disclaimer box.
    {
      const noticeFace = font(28, 650);
      const footerFace = font(23, 500);
      const noticeLines = wrap(ctx, model.notice, inner - 48, noticeFace, 28);
      const footerLines = wrap(ctx, model.footer, inner - 48, footerFace, 23);
      const top = cursor;
      const boxHeight = 24 + noticeLines.length * 42 + (footerLines.length ? 10 + footerLines.length * 34 : 0) + 22;
      rect(pad, top, inner, boxHeight, '#dcebe6');
      rect(pad, top, 5, boxHeight, DEEP_TEAL);
      let lineTop = top + 22;
      for (const line of noticeLines) {
        text(line, pad + 24, lineTop + 28, noticeFace, DEEP_TEAL);
        lineTop += 42;
      }
      if (footerLines.length) lineTop += 10;
      for (const line of footerLines) {
        text(line, pad + 24, lineTop + 23, footerFace, '#3f6c6e');
        lineTop += 34;
      }
      cursor = top + boxHeight + 44;
    }
    return { kind: 'safety', width, height: Math.ceil(cursor), background: SAFETY_BACK, ops };
  }

  function scaleOf(value) {
    const n = Number(value);
    return Number.isFinite(n) && n >= 1 && n <= 4 ? n : 2;
  }

  function createCanvas(layoutOf, scale) {
    const canvas = document.createElement('canvas');
    const first = canvas.getContext('2d');
    if (!first) throw Error('当前环境不支持图片绘制');
    const layout = layoutOf(first, CARD_WIDTH);
    canvas.width = CARD_WIDTH * scale;
    canvas.height = layout.height * scale;
    const ctx = canvas.getContext('2d');
    if (!ctx) throw Error('当前环境不支持图片绘制');
    if (typeof ctx.scale === 'function') ctx.scale(scale, scale);
    paint(ctx, layout);
    return canvas;
  }

  // The real canvas export takes a callback and the output mime type.
  function toBlob(canvas) {
    return new Promise((resolve, reject) => {
      if (!canvas || typeof canvas.toBlob !== 'function') {
        reject(Error('当前环境不支持导出图片'));
        return;
      }
      try {
        canvas.toBlob((blob) => {
          if (blob) resolve(blob);
          else reject(Error('图片导出失败'));
        }, 'image/png');
      } catch (error) {
        reject(error);
      }
    });
  }

  function canShareFile(file) {
    try {
      const navi = window.navigator;
      if (typeof navi?.canShare !== 'function' || typeof navi?.share !== 'function') return false;
      return navi.canShare({ files: [file] }) === true;
    } catch {
      return false;
    }
  }

  async function cardOf(name, order, options, layoutOf) {
    const settings = options || {};
    const scale = scaleOf(settings.scale);
    const canvas = createCanvas((ctx, width) => layoutOf(ctx, name, order, settings, width), scale);
    const blob = await toBlob(canvas);
    const file = new File([blob], name, { type: 'image/png' });
    return { blob, file, fileName: name, canShareFile: canShareFile(file) };
  }

  function record(order, options) {
    return cardOf(RECORD_NAME, order, options, (ctx, name, data, settings, width) =>
      layoutRecord(ctx, recordModel(data, settings), width),
    );
  }

  function safety(order, options) {
    return cardOf(SAFETY_NAME, order, options, (ctx, name, data, settings, width) =>
      layoutSafety(ctx, safetyModel(data, settings), width),
    );
  }

  // Download uses a short-lived object URL, then releases it.
  function save(card) {
    if (!card?.blob) throw Error('缺少图片数据');
    const url = URL.createObjectURL(card.blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = card.fileName || RECORD_NAME;
    try {
      link.click();
    } finally {
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    }
  }

  window.TripCard = { record, safety, save };
})();
