import { ref } from 'vue';
import { get, http, post, humanize } from '@rh/api';
import type { PlaceItem, RouteInfo } from './useBooking';
import { checkStops, isAmapRoute } from './places';

export type RouteMode = '0' | '13' | '12';

interface RouteModeChoice {
  mode: RouteMode;
  label: string;
}

export const routeModeOptions: RouteModeChoice[] = [
  { mode: '0', label: '默认路线' },
  { mode: '13', label: '尽量不走高速' },
  { mode: '12', label: '躲避拥堵' },
];

export function normalizeRouteMode(mode: string): RouteMode {
  return mode === '13' || mode === '12' ? mode : '0';
}

// Structural copy of useBooking's unexported Quote; comparison never imports or writes that state.
export interface QuoteLike {
  details?: unknown;
  id: string;
  amount: number;
  expires_at: string;
  routeId: string;
  carType: string;
}

interface CachedQuote {
  details?: unknown;
  quoteId: string;
  amountFen: number;
  expiresAt: string;
  routeId: string;
  carType: string;
}

export interface RouteComparisonTarget {
  mode: string;
  disabled: boolean;
  origin: PlaceItem;
  destination: PlaceItem | null;
  via: PlaceItem[];
  city: string;
  vehicle: string;
  route: RouteInfo | null;
  quote: QuoteLike | null;
}

export interface RouteComparisonTransport {
  token(): string;
  planRoute(request: { origin: PlaceItem; destination: PlaceItem; strategy: RouteMode }): Promise<RouteInfo>;
  viaRoute(request: { legs: string[]; city: string; token: string }): Promise<RouteInfo>;
  getQuote(request: { routeId: string; cityCode: string; carType: string; token: string }): Promise<CachedQuote>;
}

// Same endpoints and auth shape as useMapTrip/useBooking, but completely separate requests.
const routeComparisonTransport: RouteComparisonTransport = {
  token: () => sessionStorage.getItem('ride.token') || '',
  planRoute: ({ origin, destination, strategy }) =>
    get<RouteInfo>('/api/route', {
      originLng: Number(origin.lng),
      originLat: Number(origin.lat),
      destLng: Number(destination.lng),
      destLat: Number(destination.lat),
      ...(strategy === '0' ? {} : { strategy }),
    }),
  async viaRoute({ legs, city, token }) {
    const response = await http.get<{ data: RouteInfo }>('/api/travel/via', {
      params: { city, legs: legs.join(',') },
      headers: { Authorization: 'Bearer ' + token },
    });
    return response.data.data;
  },
  getQuote: ({ routeId, cityCode, carType, token }) =>
    post<CachedQuote>(
      '/api/order/quote',
      { routeId, cityCode, carType },
      {
        Authorization: 'Bearer ' + token,
        'Cache-Control': 'no-store',
      },
    ),
};

export interface RouteComparisonRow {
  mode: RouteMode;
  label: string;
  routeId: string;
  distanceMeters: number | null;
  durationSeconds: number | null;
  amount: number | null;
  expiresAt: string | null;
  routeIssue: string;
  priceIssue: string;
}

function validQuote(quote: QuoteLike | null | undefined, routeId: string, carType: string, now: number): boolean {
  if (!quote || typeof quote !== 'object') return false;
  if (typeof quote.id !== 'string' || !quote.id.trim()) return false;
  if (quote.routeId !== routeId || quote.carType !== carType) return false;
  if (typeof quote.amount !== 'number' || !Number.isFinite(quote.amount) || quote.amount < 0) return false;
  if (typeof quote.expires_at !== 'string') return false;
  const deadline = Date.parse(quote.expires_at);
  return Number.isFinite(deadline) && deadline > now;
}

function cachedQuoteProblem(
  quote: CachedQuote | null | undefined,
  routeId: string,
  carType: string,
  now: number,
): string {
  if (!quote || typeof quote !== 'object') return '参考报价无效，请重新对比';
  if (quote.routeId !== routeId || quote.carType !== carType) return '报价与路线或车型不符，请重新对比';
  if (
    typeof quote.quoteId !== 'string' ||
    !quote.quoteId.trim() ||
    !Number.isSafeInteger(quote.amountFen) ||
    quote.amountFen < 0
  )
    return '参考报价无效，请重新对比';
  if (typeof quote.expiresAt !== 'string' || !Number.isFinite(Date.parse(quote.expiresAt)))
    return '参考报价无效，请重新对比';
  if (Date.parse(quote.expiresAt) <= now) return '参考报价已过期，请重新对比';
  return '';
}

const pointKey = (point: PlaceItem | null | undefined) => (point ? [point.lng, point.lat].join(',') : '');

// Only selection fields that affect planned routes or quote ownership; quote refresh alone stays valid.
export function routeComparisonKey(target: RouteComparisonTarget): string {
  return [
    normalizeRouteMode(target.mode),
    target.vehicle || '',
    target.city || '',
    pointKey(target.origin),
    pointKey(target.destination),
    (target.via || []).map(pointKey).join(';'),
    target.route?.routeId || '',
  ].join('|');
}

function expireRows(rows: RouteComparisonRow[], at: number): RouteComparisonRow[] {
  let changed = false;
  const next = rows.map((row) => {
    if (row.amount == null || row.expiresAt == null) return row;
    const deadline = Date.parse(row.expiresAt);
    if (Number.isFinite(deadline) && deadline > at) return row;
    changed = true;
    return { ...row, amount: null, expiresAt: null, priceIssue: row.priceIssue || '参考价已过期，请重新对比' };
  });
  return changed ? next : rows;
}

export function useRouteComparison(options: {
  target: () => RouteComparisonTarget;
  transport?: RouteComparisonTransport;
  now?: () => number;
}) {
  const transport = options.transport || routeComparisonTransport;
  const now = options.now || (() => Date.now());
  const comparing = ref(false);
  const rows = ref<RouteComparisonRow[]>([]);
  const issue = ref('');
  let revision = 0;
  let activeTask: Promise<void> | undefined;

  function invalidate() {
    ++revision;
    activeTask = undefined;
    comparing.value = false;
    rows.value = [];
    issue.value = '';
  }

  function expire(at = now()) {
    if (!rows.value.length) return;
    rows.value = expireRows(rows.value, at);
  }

  function snapshot(): RouteComparisonTarget {
    const current = options.target();
    return {
      ...current,
      via: current.via ? current.via.slice() : [],
    };
  }

  async function planForMode(
    input: RouteComparisonTarget,
    strategy: RouteMode,
    token: string,
    seq: number,
  ): Promise<RouteInfo | null> {
    const destination = input.destination;
    if (!destination) throw Error('请先选择目的地');
    const stops = [input.origin, ...input.via, destination];
    const legs = await Promise.all(
      stops.slice(1).map((end, i) => {
        const start = stops[i];
        checkStops(start, end);
        return transport.planRoute({ origin: start, destination: end, strategy });
      }),
    );
    for (const leg of legs) {
      if (!isAmapRoute(leg)) throw Error('未取得有效高德路线，请检查地图服务并选择相距 0.1 至 200 公里的地点。');
    }
    if (seq !== revision || transport.token() !== token) return null;
    if (legs.length === 1) return legs[0];
    if (!token) throw Error('请重新登录乘客账号');
    const route = await transport.viaRoute({
      legs: legs.map((leg) => leg.routeId),
      city: input.city,
      token,
    });
    if (seq !== revision || transport.token() !== token) return null;
    if (!isAmapRoute(route)) throw Error('未取得有效高德路线，请检查地图服务并选择相距 0.1 至 200 公里的地点。');
    return route;
  }

  async function compareMode(
    option: RouteModeChoice,
    input: RouteComparisonTarget,
    selected: RouteMode,
    token: string,
    seq: number,
  ): Promise<RouteComparisonRow | null> {
    let route: RouteInfo | null = null;
    let routeIssue = '';
    let priceIssue = '';
    let amount: number | null = null;
    let expiresAt: string | null = null;
    if (option.mode === selected) {
      if (isAmapRoute(input.route as RouteInfo)) route = input.route;
      else routeIssue = '当前路线尚未就绪，请重新规划后再对比';
    } else {
      try {
        route = await planForMode(input, option.mode, token, seq);
        if (!route) return null;
      } catch (error) {
        routeIssue = humanize(error) || '路线暂不可用';
      }
    }
    if (route) {
      try {
        if (option.mode === selected && validQuote(input.quote, route.routeId, input.vehicle, now())) {
          const quote = input.quote as QuoteLike;
          amount = quote.amount;
          expiresAt = quote.expires_at;
        } else {
          if (!input.vehicle) throw Error('请先选择车型');
          if (!token) throw Error('请重新登录乘客账号');
          if (seq !== revision || transport.token() !== token) return null;
          const cached = await transport.getQuote({
            routeId: route.routeId,
            cityCode: input.city,
            carType: input.vehicle,
            token,
          });
          if (seq !== revision || transport.token() !== token) return null;
          const problem = cachedQuoteProblem(cached, route.routeId, input.vehicle, now());
          if (problem) throw Error(problem);
          amount = cached.amountFen / 100;
          expiresAt = cached.expiresAt;
        }
      } catch (error) {
        amount = null;
        expiresAt = null;
        priceIssue = humanize(error) || '暂未取得参考价';
      }
    }
    if (seq !== revision) return null;
    return {
      mode: option.mode,
      label: option.label,
      routeId: route?.routeId || '',
      distanceMeters: route?.distanceMeters ?? null,
      durationSeconds: route?.durationSeconds ?? null,
      amount,
      expiresAt,
      routeIssue,
      priceIssue,
    };
  }

  async function runCompare(
    input: RouteComparisonTarget,
    selected: RouteMode,
    token: string,
    key: string,
    seq: number,
  ): Promise<void> {
    try {
      const settled = await Promise.all(
        routeModeOptions.map((option) => compareMode(option, input, selected, token, seq)),
      );
      if (seq !== revision || routeComparisonKey(options.target()) !== key || transport.token() !== token) return;
      const list: RouteComparisonRow[] = [];
      for (const row of settled) if (row) list.push(row);
      rows.value = expireRows(list, now());
    } catch (error) {
      if (seq === revision) issue.value = humanize(error) || '暂时无法对比，请稍后重试';
    } finally {
      if (seq === revision) {
        comparing.value = false;
        activeTask = undefined;
      }
    }
  }

  function compare(): Promise<void> {
    if (comparing.value && activeTask) return activeTask;
    const input = snapshot();
    if (input.disabled) return Promise.resolve();
    if (!input.origin || !input.destination) {
      rows.value = [];
      issue.value = '请先选择上车点和目的地';
      return Promise.resolve();
    }
    const seq = ++revision;
    const token = transport.token();
    const key = routeComparisonKey(input);
    const selected = normalizeRouteMode(input.mode);
    comparing.value = true;
    issue.value = '';
    rows.value = [];
    const task = runCompare(input, selected, token, key, seq);
    activeTask = task;
    return task;
  }

  return { comparing, rows, issue, compare, invalidate, expire };
}
