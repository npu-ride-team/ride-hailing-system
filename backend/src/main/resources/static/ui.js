// 同一条消息从顶栏或收件箱进入同一个业务页面。仅服务端返回的编号参与路径拼接。
window.rideMailTarget = (role, item) => {
  const admin = role === 'ADMIN',
    driver = role === 'DRIVER';
  const topic = item.topic || '';
  const id = /^[1-9]\d{0,18}$/.test(item.order_id) ? item.order_id : null;
  const target = (label, href) => ({ label, href });
  if (/^客服(咨询|回复)$/.test(topic)) return target('查看工单', '/inbox.html');
  if (topic.includes('提现')) return target(admin ? '审核提现' : '查看提现', '/finance.html#withdrawalPanel');
  if (topic === '余额变动') return target('查看流水', '/finance.html#ledgerPanel');
  if (topic === '资质审核' && admin) return target('审核资料', '/admin/drivers/review?review=PENDING');
  if (driver && /资质审核|运营资格|车辆档案/.test(topic)) return target('查看资质', '/drivers-docs.html');
  if (admin && /^运行(告警|恢复)/.test(topic)) return target('查看运行状态', '/operations.html#health');
  if (role === 'PASSENGER' && topic === '预约未发单') return target('重新叫车', '/passenger/');
  if (role === 'PASSENGER' && topic === '预约已发单' && id) return target('查看进度', '/passenger/track/' + id);
  if (item.category === 'WALLET' || /支付|账单|退款|结算/.test(topic)) {
    if (admin)
      return target(
        '核对资金',
        id
          ? '/finance.html?orderId=' + id + '#orders'
          : '/finance.html#' + (topic.includes('退款') ? 'refunds' : 'payments'),
      );
    if (id && driver) return target('查看订单', '/history.html?orderId=' + id + '#detail');
    return id ? target('查看账单', '/finance.html?orderId=' + id) : target('查看钱包', '/finance.html');
  }
  if (id) {
    const journey = '/journey.html?id=' + id;
    if (topic.includes('售后')) return target('查看售后', journey + '#casePanel');
    if (topic.includes('评价')) return target('查看评价', journey + '#reviewPanel');
    if (topic === '行程联系') return target('查看联系', journey + '#chatPanel');
    return target('查看行程', journey);
  }
  return target('个人中心', '/account.html');
};

// 订单、城市和钱包页面的共用显示逻辑。动态内容始终用文本节点写入。
const ui = (() => {
  const token = sessionStorage.getItem('ride.token');
  const header = document.getElementById('appHeader');
  const mode =
    header && token
      ? fetch('/api/ui/manifest', { cache: 'no-store', signal: AbortSignal.timeout(12000) })
          .then((res) => res.json())
          .then((info) => info.integrated === true)
          .catch(() => false)
      : Promise.resolve(false);
  if (header) {
    const css = document.createElement('link');
    css.rel = 'stylesheet';
    css.href = '/portal.css?v=nav-avatar1';
    document.head.append(css);
  }
  const destinations = {
    orders: '/orders.html',
    funds: '/funds/',
    monitor: '/admin/dispatch/monitor',
    cities: '/driver/cities',
    realtime: '/driver/realtime',
    track: '/passenger/track/',
    pricing: '/pricing.html',
    finance: '/finance.html',
    account: '/account.html',
    history: '/history.html',
    journey: '/journey.html',
    inbox: '/inbox.html',
    guides: '/guides.html',
    operations: '/operations.html',
    vehicles: '/vehicles.html',
    passengers: '/passengers.html',
    credentials: '/drivers-docs.html',
  };

  // 只保留已知站内入口和数字订单号，换号、退出或会话过期时清除旧上下文。
  function loginPath() {
    const track = location.pathname.match(/^\/passenger\/track\/(\d+)$/);
    if (track) return '/login.html?next=track&orderId=' + track[1];
    const target = Object.keys(destinations).find((key) => destinations[key] === location.pathname);
    const order = new URLSearchParams(location.search).get(target === 'journey' ? 'id' : 'orderId');
    if (!target) return '/login.html';
    return (
      '/login.html?next=' +
      target +
      (['finance', 'history', 'funds', 'orders', 'pricing', 'journey'].includes(target) && /^[1-9]\d{0,18}$/.test(order)
        ? '&orderId=' + order + (target === 'history' && location.hash === '#detail' ? '&detail=1' : '')
        : '')
    );
  }
  function enter() {
    const params = new URLSearchParams(location.search);
    const next = params.get('next');
    const path = Object.hasOwn(destinations, next) ? destinations[next] : '/';
    const order = params.get('orderId');
    if (next === 'journey') return location.replace(/^[1-9]\d*$/.test(order) ? path + '?id=' + order : '/history.html');
    if (next === 'track') return location.replace(/^\d+$/.test(order) ? path + order : '/');
    location.replace(
      path +
        (['finance', 'history', 'funds', 'orders', 'pricing'].includes(next) && /^[1-9]\d{0,18}$/.test(order)
          ? '?orderId=' + order + (next === 'history' && params.get('detail') === '1' ? '#detail' : '')
          : ''),
    );
  }
  if (header && !token) location.replace(loginPath());
  // 后退缓存可能仍保有另一位用户的页面，恢复前重新校验会话。
  window.addEventListener('pagehide', () => {
    if (header) {
      header.hidden = true;
      document.getElementById('workspace').hidden = true;
    }
  });
  window.addEventListener('pageshow', (e) => {
    if (e.persisted) location.reload();
  });
  // 其他标签页可能刚改过密码。回到没有订单轮询的页面时也要复核令牌。
  if (header && token) {
    // 恢复时只查会话和页面数据，禁止重放支付、派单等写操作。
    const status = document.createElement('div');
    status.id = 'networkStatus';
    status.setAttribute('role', 'status');
    status.hidden = true;
    header.after(status);
    let checkingConnection = false;
    let retryTimer;
    // 仅真实输入续期，后台推送和自动刷新不续期。失败时留给下一次交互重试。
    let nextActivity = 0;
    const recordActivity = (event) => {
      if (!event.isTrusted || document.hidden || !navigator.onLine || Date.now() < nextActivity) return;
      nextActivity = Date.now() + 30000;
      api('/auth/activity', 'POST').catch(() => {
        nextActivity = Date.now() + 3000;
      });
    };
    for (const name of ['pointerdown', 'keydown', 'wheel']) {
      window.addEventListener(name, recordActivity, { passive: true });
    }
    function disconnected() {
      clearTimeout(retryTimer);
      status.hidden = false;
      status.textContent = '网络已断开，页面信息可能已过期。请勿重复提交。';
    }
    async function recheck() {
      if (checkingConnection || !navigator.onLine) return;
      clearTimeout(retryTimer);
      checkingConnection = true;
      status.textContent = '正在重新连接…';
      try {
        const me = await api('/auth/me');
        if (!navigator.onLine) return;
        if (header.hidden) {
          // 初次读取失败、还没有可编辑页面时重新加载，避免跳错入口。
          location.reload();
          return;
        }
        await identity(me);
        status.hidden = true;
        window.dispatchEvent(new Event('ride:reconnected'));
      } catch (error) {
        if (error.name === 'AbortError' || !navigator.onLine) return;
        status.textContent = '暂时无法连接服务，稍后自动重试。请勿重复提交。';
        retryTimer = setTimeout(recheck, 5000);
      } finally {
        checkingConnection = false;
      }
    }
    if (!navigator.onLine) disconnected();
    window.addEventListener('offline', disconnected);
    window.addEventListener('online', recheck);
    window.addEventListener(
      'pagehide',
      () => {
        clearTimeout(retryTimer);
        window.removeEventListener('offline', disconnected);
        window.removeEventListener('online', recheck);
      },
      { once: true },
    );
    window.addEventListener('focus', async () => {
      if (header.hidden) return;
      try {
        identity(await api('/auth/me'));
      } catch (error) {
        if (error.name !== 'AbortError') notice(error.message, true);
      }
    });
  }
  function endSession(reason) {
    if (header) {
      header.hidden = true;
      get('workspace').hidden = true;
    }
    sessionStorage.removeItem('ride.token');
    location.replace('/login.html?reason=' + reason);
  }

  // 只有明确列出的只读请求可以补查一次。写请求、鉴权失败、限流和用户取消均不重放。
  async function api(path, method = 'GET', body, options = {}) {
    const resource = path.split('?')[0];
    const safe =
      method === 'GET' &&
      body === undefined &&
      [
        '/finance/wallet',
        '/finance/summary',
        '/finance/passenger-statement',
        '/finance/ledger',
        '/finance/withdrawals',
        '/operations',
        '/operations/supply',
        '/operations/business',
        '/finance/reports/daily',
      ].includes(resource);
    try {
      return await request(path, method, body, options);
    } catch (e) {
      if (!safe || !navigator.onLine || (![502, 503, 504].includes(e.status) && !e.transport)) throw e;
      await new Promise((resolve) => setTimeout(resolve, 250 + Math.random() * 300));
      if (!navigator.onLine) throw e;
      return request(path, method, body, options);
    }
  }
  async function request(path, method, body, options) {
    if (header && (!token || token !== sessionStorage.getItem('ride.token')))
      throw new DOMException('登录身份已改变', 'AbortError');
    let response, raw;
    try {
      if (!navigator.onLine) throw Error('offline');
      response = await fetch('/api' + path, {
        method,
        signal: AbortSignal.timeout(options.timeout ?? 12000),
        cache: 'no-store',
        headers: {
          ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
          ...(header && token ? { Authorization: 'Bearer ' + token } : {}),
        },
        body: body === undefined ? undefined : JSON.stringify(body),
      });
      raw = await response.text();
    } catch (error) {
      if (!navigator.onLine) throw Error('网络已断开，请在恢复后核对操作结果。');
      const timedOut = error.name === 'TimeoutError' || error.name === 'AbortError';
      const message = timedOut ? '请求超时' : '暂时无法连接服务';
      throw Object.assign(
        Error(message + (method === 'GET' ? '，请检查网络后重试' : '，请先核对操作结果，勿重复提交。')),
        { transport: error.name !== 'AbortError' },
      );
    }
    if (header && token !== sessionStorage.getItem('ride.token'))
      throw new DOMException('登录身份已改变', 'AbortError');
    if (header && response.status === 401) {
      endSession('expired');
      throw new DOMException('登录已过期', 'AbortError');
    }
    let data;
    try {
      data = raw ? JSON.parse(raw) : null;
    } catch {
      throw Object.assign(Error('服务响应异常，请稍后重试'), { status: response.status });
    }
    if (!response.ok) {
      const error = Error(data?.details?.[0]?.message || data?.message || '操作失败，请稍后重试');
      error.status = response.status;
      error.field = data?.details?.[0]?.field;
      throw error;
    }
    return data;
  }
  const get = (id) => document.getElementById(id);
  const roles = { PASSENGER: '乘客', DRIVER: '司机', ADMIN: '管理员' };
  const create = (tag, text) => {
    const element = document.createElement(tag);
    if (text !== undefined) element.textContent = text;
    return element;
  };
  const money = (value) => '¥' + Number(value).toFixed(2);
  const date = (value) => new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false });
  function links(role, integrated) {
    if (!integrated) {
      if (role === 'ADMIN')
        return [
          ['/orders.html', '司机审核'],
          ['/history.html', '订单管理'],
          ['/pricing.html', '城市计价'],
          ['/finance.html', '资金管理'],
        ];
      return [
        ['/history.html', role === 'DRIVER' ? '行程记录' : '我的订单'],
        ['/finance.html', '我的钱包'],
      ];
    }
    const items = {
      PASSENGER: [
        ['/passenger/', '地图叫车'],
        ['/history.html', '我的订单'],
        ['/finance.html', '我的钱包'],
      ],
      DRIVER: [
        ['/driver/workbench', '司机工作台'],
        ['/history.html', '行程记录'],
        ['/finance.html', '我的钱包'],
      ],
      ADMIN: [
        ['/operations.html', '概览'],
        ['/passengers.html', '乘客'],
        ['/vehicles.html', '车辆'],
        ['/admin/drivers/review', '司机审核'],
        ['/admin/dispatch/monitor', '派单监控'],
        ['/history.html', '订单管理'],
        ['/pricing.html', '城市计价'],
        ['/finance.html', '资金管理'],
        ['/guides.html', '指南'],
      ],
    };
    return [...items[role], ['/account.html', '个人中心']];
  }
  function navPath() {
    const path = location.pathname;
    if (path === '/journey.html') return '/history.html';
    if (path === '/drivers-docs.html') return '/account.html';
    if (path === '/pricing.html' && new URLSearchParams(location.search).has('orderId')) return '/history.html';
    if (path.startsWith('/passenger/')) return '/passenger/';
    if (path.startsWith('/driver/')) return '/driver/workbench';
    if (path.startsWith('/funds')) {
      return new URLSearchParams(location.search).has('orderId') ? '/history.html' : '/finance.html';
    }
    return path;
  }
  // 离开 Vue 工作台后 SSE 随页面卸载。其他页面只提醒仍有效的派单，接单统一回工作台。
  function watchOffers() {
    const link = create('a');
    link.id = 'driverOffer';
    link.href = '/driver/workbench';
    link.hidden = true;
    link.setAttribute('aria-live', 'polite');
    header.append(link);
    let checking = false;
    let expiry;
    async function check() {
      if (checking || document.hidden || header.hidden || header.dataset.online !== 'true') return;
      checking = true;
      try {
        const { data } = await api('/dispatch/tasks/current');
        clearTimeout(expiry);
        link.hidden = !data || data.expiresInSeconds <= 0 || data.status !== 'PUSHED';
        if (!link.hidden) {
          link.textContent = '收到新订单 #' + data.orderId + '，返回工作台接单 →';
          expiry = setTimeout(() => {
            link.hidden = true;
          }, data.expiresInSeconds * 1000);
        }
      } catch {
        link.hidden = true;
      } finally {
        checking = false;
      }
    }
    const timer = setInterval(check, 4000);
    document.addEventListener('visibilitychange', check);
    window.addEventListener(
      'pagehide',
      () => {
        clearInterval(timer);
        clearTimeout(expiry);
        document.removeEventListener('visibilitychange', check);
      },
      { once: true },
    );
    queueMicrotask(check);
  }
  // 头像接口要求登录。资料卡与导航共用同一份图片，旧请求不能覆盖新头像。
  let avatarVersion = 0,
    avatarKey,
    avatarUrl;
  async function refreshAvatar(profile) {
    const version = ++avatarVersion;
    const current = () => version === avatarVersion && token === sessionStorage.getItem('ride.token');
    const info = profile || (await api('/identity'));
    if (!current()) return;
    const id = info.avatarId;
    let next = avatarUrl;
    if (!id) next = null;
    else if (id !== avatarKey || !next) {
      const response = await fetch('/api/identity/avatars/' + encodeURIComponent(id), {
        headers: { Authorization: 'Bearer ' + token },
        signal: AbortSignal.timeout(10000),
      });
      if (!response.ok) throw Error('无法加载头像');
      const blob = await response.blob();
      if (!current()) return;
      next = URL.createObjectURL(blob);
      // 图片损坏或解码期间切换账号时，保留原图并释放尚未用到的链接。
      try {
        const preview = new Image();
        preview.src = next;
        await preview.decode();
      } catch {
        URL.revokeObjectURL(next);
        if (!current()) return;
        throw Error('无法读取头像');
      }
      if (!current()) {
        URL.revokeObjectURL(next);
        return;
      }
    }
    for (const image of [get('navAvatar'), get('avatar')]) {
      if (!image) continue;
      if (next) image.src = next;
      else image.removeAttribute('src');
      image.hidden = !next;
    }
    if (avatarUrl && avatarUrl !== next) URL.revokeObjectURL(avatarUrl);
    avatarKey = id;
    avatarUrl = next;
  }
  window.addEventListener('pagehide', (e) => {
    if (!e.persisted && avatarUrl) URL.revokeObjectURL(avatarUrl);
  });

  function icon(path) {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    const shape = document.createElementNS(ns, 'path');
    shape.setAttribute('d', path);
    svg.append(shape);
    return svg;
  }
  function accountControl() {
    const button = create('button');
    button.type = 'button';
    button.id = 'identity';
    const portrait = create('span');
    portrait.className = 'portrait';
    portrait.setAttribute('aria-hidden', 'true');
    const photo = create('img');
    photo.id = 'navAvatar';
    photo.alt = '';
    photo.hidden = true;
    photo.onerror = () => {
      photo.hidden = true;
      avatarKey = null;
    };
    portrait.append(photo);
    const name = create('span');
    name.id = 'navName';
    const role = create('span');
    role.id = 'navRole';
    button.append(portrait, name, role, icon('M6 9l6 6 6-6'));
    const panel = create('div');
    panel.id = 'profilePanel';
    panel.popover = 'auto';
    button.popoverTargetElement = panel;
    button.setAttribute('aria-controls', panel.id);
    button.setAttribute('aria-expanded', 'false');
    const title = create('strong');
    title.id = 'profileTitle';
    panel.append(title);
    for (const [hash, label] of [
      ['profileForm', '编辑个人资料'],
      ['passwordForm', '修改密码'],
      ['phoneForm', '管理手机号'],
    ]) {
      const link = create('a', label);
      link.href = '/account.html#' + hash;
      link.onclick = () => panel.hidePopover();
      panel.append(link);
    }
    function position() {
      const bounds = button.getBoundingClientRect();
      if (bounds.bottom <= 0 || bounds.top >= innerHeight) {
        panel.hidePopover();
        return;
      }
      panel.style.top = bounds.bottom + 8 + 'px';
      panel.style.right = Math.max(12, innerWidth - bounds.right) + 'px';
    }
    panel.addEventListener('beforetoggle', (e) => {
      const open = e.newState === 'open';
      button.setAttribute('aria-expanded', String(open));
      if (open) position();
    });
    // 回到页首后可能还有延迟送达的滚动事件。头像仍在视口时保持菜单贴合头像。
    const followButton = () => {
      if (panel.matches(':popover-open')) position();
    };
    window.addEventListener('resize', followButton);
    window.addEventListener('scroll', followButton, { passive: true });
    return [button, panel];
  }
  async function identity(user, profileData) {
    if (!user || !Object.hasOwn(roles, user.role)) {
      endSession('expired');
      return;
    }
    const integrated = await mode;
    if (!token || token !== sessionStorage.getItem('ride.token')) return;
    header.dataset.online = String(user.online);
    if (!user.online && get('driverOffer')) get('driverOffer').hidden = true;
    if (!header.hasChildNodes()) {
      header.dataset.role = user.role;
      const bar = create('div');
      bar.className = 'container topbar';
      const brand = create('a');
      brand.className = 'brand';
      brand.href = '/';
      brand.append(create('i'), '行间');
      const nav = create('nav');
      nav.setAttribute('aria-label', '主导航');
      for (const [href, label] of links(user.role, integrated)) {
        const link = create('a', label);
        link.href = href;
        if (href === navPath()) link.setAttribute('aria-current', 'page');
        nav.append(link);
      }
      const profile = create('div');
      profile.className = 'profile';
      const [name, panel] = accountControl();
      const logout = create('button', '退出登录');
      logout.className = 'plain';
      logout.id = 'logout';
      logout.onclick = async () => {
        logout.disabled = true;
        try {
          await api('/auth/logout', 'POST');
          endSession('logout');
        } catch (e) {
          if (e.name !== 'AbortError') endSession('offline');
        }
      };
      const mail = create('a');
      const unread = create('span');
      unread.className = 'unread';
      unread.hidden = true;
      mail.append(
        icon('M18 9a6 6 0 0 0-12 0c0 5-2 6-2 8h16c0-2-2-3-2-8M10 20q2 3 4 0M12 2v1'),
        create('span', '消息'),
        unread,
      );
      mail.title = '消息中心';
      mail.href = '/inbox.html';
      mail.className = 'settings';
      mail.id = 'messageBadge';
      mail.setAttribute('aria-live', 'polite');
      profile.append(mail);
      if (user.role !== 'ADMIN') {
        const guide = create('a');
        guide.title = '使用指南';
        guide.setAttribute('aria-label', '使用指南');
        guide.append(icon('M12 6Q7 3 2 5v14q5-2 10 1 5-3 10-1V5q-5-2-10 1v14'));
        guide.href = '/guides.html';
        guide.className = 'settings';
        profile.append(guide);
      }
      let highestId, mailRequest, bannerTimer, showBanners;
      const clearBanner = () => {
        clearTimeout(bannerTimer);
        get('mailAlert')?.remove();
      };
      const privacyReady = api('/personal/privacy')
        .then((p) => {
          // 用户刚修改过偏好时，忽略页面加载时发出的旧请求。
          showBanners ??= p.banners;
        })
        .catch(() => {});
      const mailPrivacy = (e) => {
        showBanners = e.detail.banners;
        if (!showBanners) clearBanner();
      };
      window.addEventListener('ride-privacy', mailPrivacy);
      const checkMail = async () => {
        if (document.hidden || mailRequest || header.hidden) return;
        const request = Symbol();
        mailRequest = request;
        try {
          const data = await api('/inbox?unread=true&size=1');
          if (request !== mailRequest || document.hidden || header.hidden) return;
          const count = Math.max(0, Number(data.unread) || 0);
          unread.hidden = !count;
          unread.textContent = count ? (count > 99 ? '99+' : String(count)) : '';
          mail.setAttribute('aria-label', count ? '消息，未读 ' + count + ' 条' : '消息');
          const item = data.items[0];
          const latestId = item?.id || 0;
          window.dispatchEvent(new CustomEvent('inbox-snapshot', { detail: { unread: count, latestId } }));
          // 标已读后，下一条旧消息可能成为未读列表首条，不能把它当成新通知。
          const isNew = highestId === undefined ? item?.topic === '支付提醒' : latestId > highestId;
          if (latestId !== highestId || !count) clearBanner();
          highestId = Math.max(highestId || 0, latestId);
          if (isNew && count && item && !location.pathname.endsWith('inbox.html')) {
            await privacyReady;
            if (!showBanners || request !== mailRequest || document.hidden || header.hidden) return;
            const bannerHref = /^客服/.test(item.topic)
              ? '/inbox.html'
              : window.rideMailTarget?.(user.role, item)?.href || '/inbox.html';
            const banner = create('a');
            banner.id = 'mailAlert';
            banner.href = bannerHref;
            banner.textContent = ui.displayStop(item.content) + '　查看 →';
            // Clicking the banner marks only the shown message read; showing it or entering the inbox never writes.
            let bannerPending = false,
              bannerRead = false;
            async function markBanner(follow) {
              bannerPending = true;
              let go = follow;
              try {
                await api('/inbox/' + item.id + '/read?through=false', 'POST');
                bannerRead = true;
                window.dispatchEvent(new Event('inbox-change'));
              } catch (e) {
                if (e.name === 'AbortError') go = false;
              } finally {
                bannerPending = false;
                if (go) location.assign(bannerHref);
              }
            }
            banner.onclick = (e) => {
              const modified = Boolean(
                e.ctrlKey ||
                  e.metaKey ||
                  e.shiftKey ||
                  e.altKey ||
                  (e.button !== undefined && e.button !== null && e.button !== 0),
              );
              if (!modified) e.preventDefault();
              if (bannerPending) return;
              if (modified) {
                if (!bannerRead) void markBanner(false);
                return;
              }
              if (bannerRead) {
                location.assign(bannerHref);
                return;
              }
              void markBanner(true);
            };
            header.append(banner);
            bannerTimer = setTimeout(clearBanner, 9000);
          }
        } catch {
          /* 断线自动重试，登录态由 api 统一处理 */
        } finally {
          if (mailRequest === request) mailRequest = undefined;
        }
      };
      // 普通轮询只允许一个在途请求。已读、重连和恢复可见时立即补查，作废此前的响应。
      const refreshMail = () => {
        mailRequest = undefined;
        if (document.hidden) clearBanner();
        else void checkMail();
      };
      const heartbeat = async () => {
        if (!header.hidden && !document.hidden) {
          try {
            await api('/driver/heartbeat', 'POST');
          } catch {
            /* 下一次心跳恢复 */
          }
        }
      };
      const poll = window.setInterval(checkMail, 10000);
      const beat = user.role === 'DRIVER' ? window.setInterval(heartbeat, 20000) : 0;
      window.addEventListener('online', refreshMail);
      window.addEventListener('inbox-change', refreshMail);
      document.addEventListener('visibilitychange', refreshMail);
      window.addEventListener(
        'pagehide',
        () => {
          mailRequest = undefined;
          clearBanner();
          clearInterval(poll);
          clearInterval(beat);
          window.removeEventListener('ride-privacy', mailPrivacy);
          window.removeEventListener('online', refreshMail);
          window.removeEventListener('inbox-change', refreshMail);
          document.removeEventListener('visibilitychange', refreshMail);
        },
        { once: true },
      );
      queueMicrotask(checkMail);
      if (!integrated) {
        const settings = create('a', '个人中心');
        settings.href = '/account.html';
        settings.className = 'settings';
        profile.append(settings);
      }
      logout.title = '退出登录';
      logout.setAttribute('aria-label', '退出登录');
      logout.replaceChildren(icon('M10 4H4v16h6M9 12h12m-5-5 5 5-5 5'));
      profile.append(name, panel, logout);
      bar.append(brand, nav, profile);
      header.append(bar);
      const help = bar.querySelector('a[href="/guides.html"]');
      const seenGuide = 'ride.guide.seen.' + user.role + '.' + user.id;
      try {
        if (location.pathname === '/guides.html') localStorage.setItem(seenGuide, '1');
        else if (help && !localStorage.getItem(seenGuide)) {
          help.classList.add('guide-intro');
          help.title = '第一次使用？点这里跟着步骤操作';
        }
      } catch {
        /* 浏览器未开放本地存储，仍保留入口 */
      }
      window.dispatchEvent(new Event('ride:header-ready'));
      if (integrated && user.role === 'DRIVER' && !location.pathname.startsWith('/driver/')) watchOffers();
      new ResizeObserver(() => {
        document.documentElement.style.setProperty('--ride-nav-height', header.offsetHeight + 'px');
        const active = nav.querySelector('[aria-current]');
        if (active) nav.scrollLeft = active.offsetLeft - nav.offsetLeft - 12;
      }).observe(header);
    }
    const name = get('identity');
    const label = user.nickname || user.username;
    get('navName').textContent = label;
    get('navRole').textContent = roles[user.role];
    get('profileTitle').textContent = user.username;
    name.setAttribute('aria-label', label + '，' + roles[user.role] + '，账号菜单');
    name.querySelector('.portrait').dataset.initial = Array.from(label)[0]?.toUpperCase() || '';
    refreshAvatar(profileData).catch(() => {
      /* 头像暂不可用时仍可使用导航 */
    });
    header.hidden = false;
    get('workspace').hidden = false;
    const tourStep = new URLSearchParams(location.search).get('guideStep');
    if (tourStep && !document.getElementById('rideTour')) {
      import('/guide-walk.js')
        .then((m) => m.visit(user, tourStep))
        .catch(() => notice('引导加载失败，请返回指南重试。', true));
    }
  }
  function notice(message, error = false) {
    const host = get('notice');
    host.replaceChildren();
    host.classList.toggle('error', error);
    if (!message) return;
    const dismiss = create('button', '×');
    dismiss.className = 'plain';
    dismiss.setAttribute('aria-label', '关闭消息');
    dismiss.onclick = () => host.replaceChildren();
    host.append(create('span', message), dismiss);
  }
  function table(id, columns, rows, empty, raw) {
    const target = get(id);
    target.replaceChildren();
    if (!rows.length) {
      const note = create('p', empty);
      note.className = 'muted';
      target.append(note);
      return;
    }
    const wrap = create('div');
    wrap.className = 'data';
    const table = create('table');
    const head = table.createTHead().insertRow();
    for (const title of columns) head.append(create('th', title));
    const body = table.createTBody();
    for (const cells of rows) {
      const row = body.insertRow();
      for (const [i, value] of cells.entries()) {
        const cell = row.insertCell();
        cell.dataset.label = columns[i];
        cell.textContent = value;
      }
    }
    wrap.append(table);
    target.append(wrap);
    if (raw) {
      const details = create('details');
      details.append(create('summary', '查看原始记录'), create('pre', JSON.stringify(raw, null, 2)));
      target.append(details);
    }
  }
  function requestKey() {
    if (crypto.randomUUID) return crypto.randomUUID();
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  }
  return {
    api,
    mode,
    token,
    identity,
    refreshAvatar,
    enter,
    endSession,
    roles,
    notice,
    table,
    money,
    date,
    requestKey,
    displayStop(value) {
      return (value ?? '').replace(/ \u00b7 /g, '　');
    },
  };
})();

// 与业务路由独立，助手模块加载失败不会影响下单或支付。
import('/tang/start.js').then((m) => m.mount(ui, true)).catch(() => console.warn('唐小天暂时无法加载。'));
