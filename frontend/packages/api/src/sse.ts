import { post } from './http';

export type SseState = 'idle' | 'ticketing' | 'connecting' | 'open' | 'reconnecting' | 'closed';

export interface SseEventPayload {
  type: string;
  id?: string;
  data: Record<string, unknown>;
}

export interface SseHandlers {
  onState?: (state: SseState) => void;
  onEvent?: (event: SseEventPayload) => void;
  onLog?: (level: 'info' | 'warn' | 'error', message: string, extra?: unknown) => void;
  /** 连接建立后必须调用：恢复真实状态，不依赖补发历史事件 */
  resync?: () => Promise<void> | void;
}

export const SSE_EVENT_TYPES = [
  'CONNECTED',
  'ORDER_PUSH',
  'ORDER_STATUS',
  'DRIVER_LOCATION',
  'PAY_REQUEST',
  'PAY_RESULT',
  'HEARTBEAT',
];

const BACKOFF_SECONDS = [1, 2, 4, 8, 15, 30];
const WATCHDOG_MS = 45_000;
const WATCHDOG_TICK_MS = 10_000;

/**
 * SSE 客户端（ticket → EventSource → 心跳看门狗 → 指数退避重连 → 补查）。
 *
 * 三个必须自己实现、不能依赖浏览器的点：
 * 1. **不能靠 EventSource 自动重连**：ticket 一次性，浏览器重连会带着已消费的 ticket 得到 401；
 * 2. **必须有看门狗**：网络半死时 onerror 不一定触发，45s 收不到任何事件就主动重连；
 * 3. **重连后必须补查**：服务端不保证事件不丢，只保证可查询。
 */
export class SseClient {
  private source: EventSource | null = null;
  private watchdogTimer: number | null = null;
  private reconnectTimer: number | null = null;
  private attempt = 0;
  private lastEventAt = 0;
  private state: SseState = 'idle';
  private closedByUser = false;
  private generation = 0;
  private readonly onOffline = () => {
    if (this.closedByUser) return;
    this.disconnect();
    this.setState('reconnecting');
  };
  private readonly onOnline = () => {
    if (!this.closedByUser && this.state === 'reconnecting') void this.start();
  };
  private readonly seenEventIds = new Set<string>();

  constructor(
    private readonly baseUrl = '',
    private readonly handlers: SseHandlers = {},
  ) {}

  get currentState(): SseState {
    return this.state;
  }

  get reconnectAttempt(): number {
    return this.attempt;
  }

  get secondsSinceLastEvent(): number {
    return this.lastEventAt === 0 ? 0 : Math.round((Date.now() - this.lastEventAt) / 1000);
  }

  async start(): Promise<void> {
    if (this.closedByUser) return;
    window.addEventListener('offline', this.onOffline);
    window.addEventListener('online', this.onOnline);
    if (!navigator.onLine) return this.onOffline();
    if (this.state === 'ticketing' || this.state === 'connecting' || this.state === 'open') return;
    this.disconnect();
    // 旧请求、旧 EventSource 可能在新连接建立后才返回。仅当前连接负责补查与重试。
    const generation = this.generation;
    const current = () => generation === this.generation && !this.closedByUser;

    try {
      this.setState('ticketing');
      const ticket = await post<{ ticket: string; expiresIn: number }>('/api/sse/ticket');
      if (!current()) return;
      this.log('info', `获取 ticket 成功（${ticket.expiresIn}s 有效）`);

      this.setState('connecting');
      const url = `${this.baseUrl}/api/connect?ticket=${encodeURIComponent(ticket.ticket)}`;
      const source = new EventSource(url);
      this.source = source;

      source.onopen = async () => {
        if (!current()) return;
        this.attempt = 0;
        this.lastEventAt = Date.now();
        this.setState('open');
        this.startWatchdog();
        this.log('info', 'SSE 已连接，开始补查当前真实状态');
        try {
          await this.handlers.resync?.();
        } catch (error) {
          this.log('warn', '补查失败', String(error));
        }
      };

      source.onerror = () => {
        if (!current()) return;
        this.log('warn', 'SSE 连接异常');
        this.scheduleReconnect('error');
      };

      const receive = (event: Event) => {
        if (current()) this.dispatch(event as MessageEvent);
      };
      source.onmessage = receive;

      for (const type of SSE_EVENT_TYPES) {
        source.addEventListener(type, receive);
      }
    } catch (error) {
      if (!current()) return;
      this.log('error', '获取 ticket 失败', String(error));
      this.scheduleReconnect('ticket-failed');
    }
  }

  /** 用户主动断开（退出登录/离开页面）。 */
  close(): void {
    this.closedByUser = true;
    window.removeEventListener('offline', this.onOffline);
    window.removeEventListener('online', this.onOnline);
    this.disconnect();
    this.setState('closed');
    this.log('info', 'SSE 已手动关闭');
  }

  private dispatch(event: MessageEvent): void {
    this.lastEventAt = Date.now();
    const type = event.type;
    if (type === 'HEARTBEAT') return;

    if (event.lastEventId) {
      if (this.seenEventIds.has(event.lastEventId)) {
        this.log('info', `重复事件已忽略 ${type} ${event.lastEventId}`);
        return;
      }
      this.seenEventIds.add(event.lastEventId);
      if (this.seenEventIds.size > 200) {
        const oldest = this.seenEventIds.values().next().value;
        if (oldest !== undefined) this.seenEventIds.delete(oldest);
      }
    }

    let data: Record<string, unknown> = {};
    try {
      data = event.data ? JSON.parse(event.data) : {};
    } catch {
      data = { raw: event.data };
    }

    this.log('info', `收到事件 ${type}`);
    this.handlers.onEvent?.({ type, id: event.lastEventId, data });
  }

  private disconnect(): void {
    ++this.generation;
    this.clearTimer();
    this.source?.close();
    this.source = null;
    this.stopWatchdog();
  }

  private scheduleReconnect(reason: string): void {
    if (this.closedByUser) return;
    if (!navigator.onLine) return this.onOffline();
    this.disconnect();

    const delay = BACKOFF_SECONDS[Math.min(this.attempt, BACKOFF_SECONDS.length - 1)];
    this.attempt += 1;
    this.setState('reconnecting');
    this.log('warn', `${delay}s 后重连（第 ${this.attempt} 次，原因：${reason}）`);

    this.reconnectTimer = window.setTimeout(() => {
      void this.start();
    }, delay * 1000);
  }

  private startWatchdog(): void {
    this.stopWatchdog();
    this.watchdogTimer = window.setInterval(() => {
      if (Date.now() - this.lastEventAt > WATCHDOG_MS) {
        this.log('warn', '超过 45s 未收到任何事件，判定连接假死，主动重连');
        this.scheduleReconnect('watchdog');
      }
    }, WATCHDOG_TICK_MS);
  }

  private stopWatchdog(): void {
    if (this.watchdogTimer !== null) {
      window.clearInterval(this.watchdogTimer);
      this.watchdogTimer = null;
    }
  }

  private clearTimer(): void {
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private setState(state: SseState): void {
    this.state = state;
    this.handlers.onState?.(state);
  }

  private log(level: 'info' | 'warn' | 'error', message: string, extra?: unknown): void {
    this.handlers.onLog?.(level, message, extra);
  }
}
