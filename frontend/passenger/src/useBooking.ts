import { computed, onMounted, onUnmounted, ref, watch, type Ref } from 'vue';
import { ApiError, http, post, humanize, type ApiEnvelope, type TrackView } from '@rh/api';
import { checkStops, stopLabel, isAmapRoute } from './places';

export interface PlaceItem {
  name: string;
  address: string;
  lng: string;
  lat: string;
  adcode?: string;
  accuracy?: number;
  locatedAt?: number;
}

export interface RouteInfo {
  provider: string;
  routeId: string;
  distanceMeters: number;
  durationSeconds: number;
  polyline: [number, number][];
}

interface Passenger {
  id?: number;
  username: string;
  role: string;
  nickname?: string;
}
interface City {
  code: string;
  name: string;
  lng: number;
  lat: number;
  carTypes: string[];
}
interface Charges {
  base: number;
  includedKm: number;
  mileage: number;
  time: number;
  ruleVersion: number;
}
export interface SavedPlace {
  id: number;
  label: string;
  city_code: string;
  address: string;
  lng: number;
  lat: number;
}
interface Quote {
  details: Charges;
  id: string;
  amount: number;
  expires_at: string;
  routeId: string;
  carType: string;
}
export type FareOption = { quote: Quote; issue?: never } | { issue: string; quote?: never };
interface CachedQuote {
  details: Charges;
  quoteId: string;
  amountFen: number;
  expiresAt: string;
  routeId: string;
  carType: string;
}
interface CreatedOrder {
  dispatchUntilMs?: number;
  orderId: string;
  dispatchStatus?: string;
  routeId?: string;
}
export interface Order {
  id: number;
  version: number;
  status: string;
  city?: string;
  origin_name: string;
  destination_name: string;
  origin_lng: number | null;
  origin_lat: number | null;
  dest_lng: number | null;
  dest_lat: number | null;
  distance_km: number;
  amount: number;
  bill_id?: string | number | null;
  driver_id: number | null;
  driver_display?: string;
  plate_no?: string;
  vehicle_info?: string;
  vehicle_type?: string;
  payment_status?: string;
  reminded_at?: string;
  dispatchStatus?: string;
  dispatchMessage?: string;
}

export const tripStates: Record<string, string> = {
  WAITING: '等待司机接单',
  ACCEPTED: '司机已接单',
  PICKING_UP: '司机接驾中',
  ARRIVED: '司机已到达',
  IN_PROGRESS: '行程中',
};
export const canCancel = (status: string) => ['WAITING', 'ACCEPTED', 'PICKING_UP', 'ARRIVED'].includes(status);
export const cancelPath = (order: Order) => 'orders/' + order.id + '/cancel?expectedVersion=' + order.version;
export const awaitingResult = (order: Order) => ['PENDING', 'UNKNOWN'].includes(order.payment_status || '');
export const historyUrl = (id: number | string) => '/history.html?orderId=' + id + '#detail';
export const canPay = (order: Order) =>
  order.status === 'PAYMENT_REQUESTED' && !!order.bill_id && order.payment_status !== 'SUCCESS';
export function paymentHint(order: Order) {
  if (order.status === 'FINISHED') return order.bill_id ? '等待司机发起收款' : '等待结算';
  if (order.status !== 'PAYMENT_REQUESTED') return '';
  if (order.payment_status === 'SUCCESS') return '已付款，正在同步订单';
  if (!order.bill_id) return '等待结算';
  if (awaitingResult(order)) return '支付待核对，请勿重复付款';
  if (order.payment_status === 'FAILED') return '支付未成功，可重试';
  return order.reminded_at ? '司机已提醒支付' : '';
}
const dispatchLabels: Record<string, string> = {
  PUSHED: '已发送派单，请稍候',
  NO_DRIVER: '附近暂无可用司机，可稍后重新匹配',
  UNAVAILABLE: '派单暂不可用，可稍后重新匹配',
  EXPIRED: '派单超时，请重新匹配',
  NO_LOCATION: '该订单缺少上车点坐标，无法派单。请取消后重新选择地点。',
  FAILED: '尚未匹配到司机，请稍后重新匹配',
  REASSIGNING: '派单已超时，正在重新匹配',
};
export const vehicleNames: Record<string, string> = {
  ECONOMY: '经济型',
  STANDARD: '标准型',
  PREMIUM: '舒适型',
};

export function tripInput(route: RouteInfo, origin: PlaceItem, destination: PlaceItem) {
  checkStops(origin, destination);
  const originAddress = stopLabel(origin);
  const destAddress = stopLabel(destination);
  if (originAddress === destAddress) throw Error('请选择不同的上车点和目的地');
  if (!isAmapRoute(route)) throw Error('未取得有效高德路线，请重新规划');
  return { routeId: route.routeId, originAddress, destAddress };
}

export function useBooking(
  route: Ref<RouteInfo | null>,
  origin: Ref<PlaceItem>,
  destination: Ref<PlaceItem | null>,
  routeMode?: Ref<string>,
) {
  let preferredCar = '';
  const defaultVehicle = () => (vehicles.value.includes(preferredCar) ? preferredCar : vehicles.value[0] || '');
  const passenger = ref<Passenger | null>(null);
  const cities = ref<City[]>([]);
  const city = ref('');
  // 按服务等级展示当前城市已开通的车型。历史价格中可能包含已停用的车型。
  const vehicles = computed(() => {
    const enabled = cities.value.find((c) => c.code === city.value)?.carTypes;
    return Object.keys(vehicleNames).filter((type) => Array.isArray(enabled) && enabled.includes(type));
  });
  const vehicle = ref('');
  const fares = ref<Record<string, FareOption>>({});
  const quote = computed(() => fares.value[vehicle.value]?.quote ?? null);
  const current = ref<Order | null>(null);
  const waitingPlan = ref<RouteInfo | null>(null);
  let plannedOrderId: number | undefined;
  let planRetries = 0;
  const track = ref<TrackView | null>(null);
  const usePin = ref(false),
    due = ref('');
  type Reservation = { state: string; quote_id: string; due_ms: number; destination_name: string };
  const reservations = ref<Reservation[]>([]);
  async function scheduleList(key?: string) {
    reservations.value = await request<Reservation[]>(
      'travel/reservations' + (key ? '/' + key + '/cancel' : ''),
      key ? {} : undefined,
    );
  }
  const unpaid = ref<Order[]>([]);
  const busy = ref(false);
  const error = ref('');
  const syncError = ref('');
  const dispatchHint = ref('');
  function setDispatch(status = '', message = '') {
    dispatchHint.value = message || dispatchLabels[status] || '';
  }
  const cancelledByOther = ref<number | null>(null);
  const hasSession = ref(Boolean(sessionStorage.getItem('ride.token')));
  let revision = 0;
  let pollRevision = 0;
  let polling = false;
  // 轨迹请求可能比订单轮询慢。仅在司机、订单或会话改变时作废。
  let trackRequest: symbol | undefined;
  function resetTrack() {
    trackRequest = undefined;
    track.value = null;
  }
  let timer: number;
  let token = sessionStorage.getItem('ride.token') || '';
  const canBook = computed(() => !busy.value && canEstimate());

  function clearFares() {
    ++revision;
    fares.value = {};
  }
  // 同一路线切换车型时仅切换所选报价，保持各自的价格版本和有效期。
  watch([route, origin, destination, city, passenger], clearFares, { flush: 'sync' });

  function expireFares() {
    const now = Date.now();
    for (const [type, option] of Object.entries(fares.value)) {
      if (option.quote && Date.parse(option.quote.expires_at) <= now)
        fares.value[type] = { issue: '报价已过期，请重新预估' };
    }
  }

  watch(
    current,
    (order, previous) => {
      if (!order || order.id !== previous?.id || order.status !== 'WAITING') planRetries = 0;
      if (!order?.driver_id || order.id !== previous?.id || order.driver_id !== previous?.driver_id) resetTrack();
      if (!order) setDispatch();
      if (order?.status !== 'WAITING' || order.id !== plannedOrderId) {
        waitingPlan.value = null;
        plannedOrderId = undefined;
      }
    },
    { flush: 'sync' },
  );

  function clearSession() {
    ++pollRevision;
    polling = false;
    if (token === sessionStorage.getItem('ride.token')) sessionStorage.removeItem('ride.token');
    token = '';
    passenger.value = current.value = null;
    cancelledByOther.value = null;
    resetTrack();
    city.value = vehicle.value = syncError.value = '';
    setDispatch();
    cities.value = [];
    unpaid.value = [];
    hasSession.value = false;
  }

  // A 的 /order 写操作用 post 统一解包。GET 保留各接口的响应格式。
  async function request<T>(path: string, body?: object, key?: string): Promise<T> {
    const active = token;
    if (!active || active !== sessionStorage.getItem('ride.token')) throw Error('请重新登录乘客账号');
    try {
      const url = '/api/' + path;
      const headers = { Authorization: 'Bearer ' + active, 'Cache-Control': 'no-store' };
      const data =
        body && path.startsWith('order/')
          ? await post<T>(url, body, key ? { ...headers, 'Idempotency-Key': key } : headers)
          : (await http.request<T>({ url, method: body ? 'POST' : 'GET', data: body, headers })).data;
      if (active !== token || active !== sessionStorage.getItem('ride.token')) throw Error('登录身份已变更');
      return data;
    } catch (e) {
      if (active === token && e instanceof ApiError && e.httpStatus === 401) {
        clearSession();
        error.value = '登录已过期，请重新登录';
      }
      throw e;
    }
  }

  // 轨迹读取失败不影响订单状态或支付。旧订单的迟到位置不能出现在新行程中。
  async function loadTrack(order: Order) {
    if (trackRequest) return;
    const requestId = Symbol();
    trackRequest = requestId;
    try {
      const result = await request<ApiEnvelope<TrackView>>('point/track/' + order.id);
      if (requestId === trackRequest && result.code === '0' && Number(result.data?.orderId) === order.id)
        track.value = result.data;
    } catch {
      if (requestId === trackRequest) track.value = null;
    } finally {
      if (requestId === trackRequest) trackRequest = undefined;
    }
  }

  // 刷新后只复用本单的原路线缓存。缓存已过期时仅显示起终点，不重新规划或伪造轨迹。
  async function restorePlan(id: number, routeId?: string) {
    if (!routeId || plannedOrderId === id) return;
    plannedOrderId = id;
    try {
      const result = await request<ApiEnvelope<RouteInfo>>('route/' + encodeURIComponent(routeId));
      if (
        plannedOrderId === id &&
        current.value?.id === id &&
        current.value.status === 'WAITING' &&
        result.code === '0' &&
        result.data?.routeId === routeId &&
        isAmapRoute(result.data)
      )
        waitingPlan.value = result.data;
    } catch (e) {
      // 用后续轮询补读暂时失败的路线，不重建路线、不重发订单。失效的缓存无需重试。
      const retryable = e instanceof ApiError && (e.isNetworkIssue || e.httpStatus >= 500);
      if (retryable && plannedOrderId === id && current.value?.id === id && planRetries < 2) {
        ++planRetries;
        plannedOrderId = undefined;
      }
    }
  }

  // 派单可以在订单仍为 WAITING 时超时、重派或耗尽。只查有坐标的待接单行程。
  async function refreshDispatch(order: Order, seq: number) {
    try {
      const result = await request<ApiEnvelope<CreatedOrder>>('order/' + order.id + '/detail');
      if (result.code !== '0' || Number(result.data?.orderId) !== order.id) throw Error('派单信息无效');
      if (seq === pollRevision) {
        const until = result.data.dispatchUntilMs;
        if (until && until <= Date.now() && result.data.dispatchStatus !== 'PUSHED')
          setDispatch('EXPIRED', '本轮匹配已暂停，可重新匹配 5 分钟或免费取消。');
        else
          setDispatch(
            result.data.dispatchStatus,
            until && result.data.dispatchStatus === 'FAILED'
              ? '附近暂无可用司机，系统将自动补派至 ' + new Date(until).toLocaleTimeString('zh-CN', { hour12: false })
              : undefined,
          );
        void restorePlan(order.id, result.data.routeId);
      }
    } catch {
      if (seq === pollRevision) setDispatch('', '派单进度暂不可用，正在等待更新');
    }
  }

  async function refresh(dispatched?: Order) {
    if (!passenger.value || globalThis.navigator?.onLine === false) return;
    const seq = ++pollRevision;
    polling = true;
    try {
      const rows: Order[] = [];
      let before = '';
      while (true) {
        const part = await request<Order[]>('orders?open=true' + before);
        rows.push(...part);
        if (part.length < 100 || seq !== pollRevision) break;
        before = '&beforeId=' + part[part.length - 1].id;
      }
      if (seq !== pollRevision) return;
      const next = rows.find((o) => o.status in tripStates) || null;
      if (next) cancelledByOther.value = null;
      else if (current.value && !rows.some((o) => o.id === current.value?.id)) {
        const old = await request<Order>('orders/' + current.value.id);
        if (seq !== pollRevision) return;
        if (old.status === 'CANCELLED') cancelledByOther.value = old.id;
      }
      if (next?.id !== current.value?.id || next?.status !== 'WAITING') setDispatch();
      if (next) clearFares();
      current.value = next;
      if (next?.driver_id) void loadTrack(next);
      unpaid.value = rows.filter((o) => ['FINISHED', 'PAYMENT_REQUESTED'].includes(o.status));
      syncError.value = '';
      if (next?.status === 'WAITING') {
        if (next.origin_lng == null || next.origin_lat == null) setDispatch('NO_LOCATION');
        else if (next.dispatchStatus) setDispatch(next.dispatchStatus);
        else if (dispatched?.id !== next.id || !dispatched.dispatchStatus) await refreshDispatch(next, seq);
      }
    } catch (e) {
      if (seq === pollRevision) syncError.value = '订单同步失败，' + humanize(e);
    } finally {
      if (seq === pollRevision) polling = false;
    }
  }

  async function run(action: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = '';
    try {
      await action();
    } catch (e) {
      if (!error.value) error.value = humanize(e);
    } finally {
      busy.value = false;
    }
  }

  function setCities(latest: City[]) {
    const preferred = city.value || localStorage.getItem('ride.city.' + passenger.value?.id) || 'XIAN';
    const previousTypes = vehicles.value;
    cities.value = latest;
    city.value = latest.find((c) => c.code === preferred)?.code || latest[0]?.code || '';
    if (previousTypes.join() !== vehicles.value.join()) clearFares();
    if (!vehicles.value.includes(vehicle.value)) vehicle.value = defaultVehicle();
    if (!city.value) error.value = '暂无已开通城市，请联系管理员';
    else if (!vehicle.value) error.value = '本市暂无可用车型，请切换城市或联系管理员';
  }

  async function loadFares() {
    setCities(await request<City[]>('pricing/cities'));
  }

  function changeCity() {
    if (passenger.value?.id) localStorage.setItem('ride.city.' + passenger.value.id, city.value);
    vehicle.value = defaultVehicle();
    error.value = vehicle.value ? '' : '本市暂无可用车型，请切换城市或联系管理员';
  }

  async function identify(user: Passenger, signedInHere = false) {
    if (user.role !== 'PASSENGER') {
      // 只有通过本页表单新建的错误角色会话才应撤销。深链误入不能登出司机或管理员。
      if (signedInHere) {
        try {
          await request('auth/logout', {});
        } finally {
          clearSession();
        }
      }
      throw Error('请使用乘客账号登录');
    }
    passenger.value = user;
    if (routeMode) {
      const settings = await request<{ profile: { home_city?: string; car_type?: string; route_mode?: string } }>(
        'personal',
      ).catch(() => null);
      if (!passenger.value || passenger.value.id !== user.id) return;
      preferredCar = settings?.profile.car_type || '';
      routeMode.value = settings?.profile.route_mode || '0';
      if (settings?.profile.home_city) city.value = settings.profile.home_city;
    }
    await refresh();
    if (passenger.value) await loadFares();
  }

  function login(username: string, password: string) {
    return run(async () => {
      const { data } = await http.post<{ token: string; user: Passenger }>('/api/auth/login', {
        username: username.trim(),
        password,
      });
      token = data.token;
      hasSession.value = true;
      sessionStorage.setItem('ride.token', token);
      await identify(data.user, true);
    });
  }

  function restore() {
    if (token) return run(async () => identify(await request<Passenger>('auth/me')));
  }

  function logout() {
    return run(async () => {
      try {
        await request('auth/logout', {});
      } finally {
        clearSession();
      }
    });
  }

  function estimate() {
    return run(async () => {
      if (!canEstimate() || !route.value || !destination.value) return;
      clearFares();
      const { routeId } = tripInput(route.value, origin.value, destination.value);
      const seq = revision;
      const cityCode = city.value;
      const types = vehicles.value;
      const options = await Promise.all(
        types.map(async (carType): Promise<FareOption> => {
          try {
            const q = await request<CachedQuote>('order/quote', { routeId, cityCode, carType });
            if (q.routeId !== routeId || q.carType !== carType) throw Error('报价与路线或车型不符，请重新预估');
            if (
              !q.quoteId ||
              !Number.isSafeInteger(q.amountFen) ||
              q.amountFen < 0 ||
              !Number.isFinite(Date.parse(q.expiresAt))
            )
              throw Error('报价无效，请重新预估');
            return {
              quote: {
                id: q.quoteId,
                carType,
                amount: q.amountFen / 100,
                expires_at: q.expiresAt,
                details: q.details,
                routeId,
              },
            };
          } catch (e) {
            return { issue: humanize(e) };
          }
        }),
      );
      if (seq !== revision || !canEstimate()) return;
      fares.value = Object.fromEntries(types.map((type, i) => [type, options[i]]));
      expireFares();
    });
  }

  function canEstimate() {
    return !current.value && !syncError.value && vehicles.value.includes(vehicle.value) && !!passenger.value;
  }

  function orderAction(action: 'book' | 'cancel' | 'redispatch') {
    return run(async () => {
      ++pollRevision; // 此前的轮询不能覆盖刚建单或刚取消的状态。
      let dispatched: Order | undefined;
      try {
        let order: Order;
        if (action === 'book') {
          expireFares();
          if (!canEstimate() || !quote.value || !route.value || !destination.value) return;
          const { id: quoteId, routeId, carType } = quote.value;
          const plan = route.value;
          // 页面挂起期间定位可能已经失效，发送之前再次核验。
          const input = tripInput(plan, origin.value, destination.value);
          if (input.routeId !== routeId) throw Error('路线已变更，请重新预估');
          if (due.value) {
            const time = new Date(due.value).getTime();
            if (!confirm('确认在 ' + new Date(time).toLocaleString() + ' 自动叫车？预估价上涨时不会发单。')) return;
            reservations.value = await request<Reservation[]>('travel/reservations?due=' + time, {
              quoteId,
              carType,
              ...input,
              usePin: usePin.value,
            });
            clearFares();
            due.value = '';
            return;
          }
          const created = await request<CreatedOrder>(
            'order/add',
            {
              quoteId,
              carType,
              ...input,
              ...(usePin.value ? { usePin: true } : {}),
            },
            'book-' + quoteId,
          );
          order = await request<Order>('orders/' + created.orderId);
          order.dispatchStatus = created.dispatchStatus;
          if (order.status === 'WAITING') {
            plannedOrderId = order.id;
            waitingPlan.value = plan;
          }
          clearFares();
        } else {
          if (
            !current.value ||
            (action === 'cancel' ? !canCancel(current.value.status) : current.value.status !== 'WAITING')
          )
            return;
          const path = action === 'cancel' ? cancelPath(current.value) : 'orders/' + current.value.id + '/redispatch';
          order = await request<Order>(path, {});
          if (action === 'cancel') {
            current.value = null;
            return;
          }
        }
        current.value = order;
        dispatched = order;
        setDispatch(order.dispatchStatus, order.dispatchMessage);
      } catch (e) {
        // 网络超时保留原报价，服务端按报价编号幂等。状态冲突要求重新预估。
        if (action === 'book' && e instanceof ApiError && (e.isConflict || e.httpStatus === 400)) clearFares();
        throw e;
      } finally {
        await refresh(dispatched);
      }
    });
  }

  const saved = ref<SavedPlace[]>([]);
  async function loadPlaces() {
    saved.value = await request<SavedPlace[]>('places');
  }
  function savePlace(label: string, end: boolean) {
    return run(async () => {
      const point = end ? destination.value : origin.value;
      if (!point || !label.trim()) throw Error('请先选择地点并填写地址名称');
      await request('places', {
        label: label.trim(),
        city: city.value,
        address: stopLabel(point),
        lng: Number(point.lng),
        lat: Number(point.lat),
      });
      await loadPlaces();
    });
  }
  function removePlace(id: number) {
    return run(async () => {
      await http.delete('/api/places/' + id, { headers: { Authorization: 'Bearer ' + token } });
      await loadPlaces();
    });
  }
  watch(passenger, (user) => {
    if (user)
      void loadPlaces().catch(() => {
        saved.value = [];
      });
    else saved.value = [];
  });
  async function syncCities() {
    if (globalThis.navigator?.onLine === false || !passenger.value || busy.value || current.value || document.hidden)
      return;
    try {
      const latest = await request<City[]>('pricing/cities');
      if (!busy.value && !current.value && JSON.stringify(latest) !== JSON.stringify(cities.value)) setCities(latest);
    } catch {
      /* 重新联网后再同步 */
    }
  }
  let lastCatalog = 0;
  function poll() {
    expireFares();
    if (globalThis.navigator?.onLine !== false && !document.hidden && !busy.value && !polling) {
      if ((sessionStorage.getItem('ride.token') || '') !== token) location.reload();
      else void refresh();
    }
  }
  function reconnect() {
    if (document.hidden || !token || busy.value) return;
    if (!passenger.value) {
      void restore();
      return;
    }
    // 即使离线前的读取尚未结束，也重新拉取订单。refresh 通过版本号丢弃迟到结果。
    void refresh();
    void syncCities();
    void loadPlaces().catch(() => undefined);
  }
  function onShow(event: PageTransitionEvent) {
    if (event.persisted) location.reload();
  }
  onMounted(() => {
    void restore();
    timer = window.setInterval(() => {
      expireFares();
      if (Date.now() - lastCatalog > 30000) {
        lastCatalog = Date.now();
        poll();
        void syncCities();
      } else if (current.value || unpaid.value.length || syncError.value) poll();
    }, 4000);
    window.addEventListener('focus', poll);
    window.addEventListener('online', reconnect);
    window.addEventListener('focus', syncCities);
    window.addEventListener('pageshow', onShow);
  });
  onUnmounted(() => {
    ++revision;
    ++pollRevision;
    resetTrack();
    window.clearInterval(timer);
    window.removeEventListener('focus', poll);
    window.removeEventListener('online', reconnect);
    window.removeEventListener('focus', syncCities);
    window.removeEventListener('pageshow', onShow);
  });

  return {
    passenger,
    hasSession,
    busy,
    error,
    syncError,
    cities,
    city,
    vehicles,
    vehicle,
    fares,
    quote,
    current,
    unpaid,
    waitingPlan,
    dispatchHint,
    cancelledByOther,
    track,
    canBook,
    login,
    logout,
    restore,
    refresh: () => refresh(),
    estimate,
    orderAction,
    request,
    usePin,
    due,
    reservations,
    scheduleList,
    reloadFares: () => run(loadFares),
    changeCity,
    saved,
    savePlace,
    removePlace,
  };
}
