import { post } from '@rh/api';

/**
 * 位置上报器。
 *
 * 频率策略：空闲 15s / 有单 5s，页面隐藏时暂停（手机端省电与省流量）。
 * 序号用 sessionStorage 保存：刷新页面后继续递增，避免服务端把它当乱序丢弃。
 */
export class LocationReporter {
  private timer: number | null = null;
  private lastSentAt = 0;
  private seq = Number(sessionStorage.getItem('rh.location.seq') || '0');
  private orderId: string | null = null;
  private intervalMs = 15_000;
  private seqRetryPending = false;
  private onResult?: (result: { accepted: boolean; reason?: string; lastSeq: number }) => void;

  constructor(private readonly getPosition: () => { lng: number; lat: number } | null) {
    document.addEventListener('visibilitychange', this.handleVisibility);
  }

  private handleVisibility = () => {
    if (document.hidden) {
      this.pause();
    } else if (this.timer === null) {
      this.start();
    }
  };

  setOrder(orderId: string | null | undefined) {
    this.orderId = orderId ?? null;
  }

  setIntervalMs(ms: number) {
    this.intervalMs = Math.max(3000, ms);
  }

  setResultHandler(handler: (result: { accepted: boolean; reason?: string; lastSeq: number }) => void) {
    this.onResult = handler;
  }

  start() {
    if (this.timer !== null) return;
    void this.tick(true);
    this.timer = window.setInterval(() => void this.tick(false), 3000);
  }

  pause() {
    if (this.timer !== null) {
      window.clearInterval(this.timer);
      this.timer = null;
    }
  }

  stop() {
    this.pause();
    document.removeEventListener('visibilitychange', this.handleVisibility);
  }

  private async tick(force: boolean) {
    const now = Date.now();
    if (!force && now - this.lastSentAt < this.intervalMs) {
      return;
    }
    const position = this.getPosition();
    if (!position) return;

    this.lastSentAt = now;
    this.seq += 1;
    sessionStorage.setItem('rh.location.seq', String(this.seq));

    try {
      const result = await post<{ accepted: boolean; reason?: string; lastSeq: number }>('/api/point/upload', {
        orderId: this.orderId ?? undefined,
        lng: position.lng,
        lat: position.lat,
        accuracyM: 20,
        collectedAt: new Date().toISOString(),
        seq: this.seq,
      });
      if (!result.accepted && result.reason === 'SEQ_OUT_OF_ORDER' && result.lastSeq >= this.seq) {
        this.seq = result.lastSeq;
        sessionStorage.setItem('rh.location.seq', String(this.seq));
        // 换了标签页/服务端 Redis 仍有旧序号时，立即用 lastSeq+1 补一次，
        // 不等到下一个 15s 周期，否则司机刚出车会短暂没有可用位置。
        if (!this.seqRetryPending) {
          this.seqRetryPending = true;
          window.setTimeout(() => {
            this.seqRetryPending = false;
            void this.tick(true);
          }, 80);
        }
      } else if (result.accepted) {
        this.seqRetryPending = false;
      }
      this.onResult?.(result);
    } catch {
      // 网络抖动：不发提示，下一轮继续；服务端有幂等与乱序保护
    }
  }
}
