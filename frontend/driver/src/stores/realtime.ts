import { ref } from 'vue';
import { defineStore } from 'pinia';
import { SseClient, type SseEventPayload, type SseState } from '@rh/api';

export interface RealtimeLog {
  id: number;
  at: string;
  level: 'info' | 'warn' | 'error';
  message: string;
  extra?: unknown;
}

export interface RealtimeHooks {
  onEvent?: (event: SseEventPayload) => void;
  onResync?: () => Promise<void> | void;
}

/**
 * 实时链路状态与日志（200 条环形缓冲，可导出）。
 *
 * 把 SSE 的"看不见的部分"暴露出来：连接状态、重连次数、每次事件与补查，
 * 演示与排障时直接看这一页就能定位"是没连上、还是服务端没推"。
 */
export const useRealtime = defineStore('realtime', () => {
  const state = ref<SseState>('idle');
  const attempts = ref(0);
  const logs = ref<RealtimeLog[]>([]);
  const lastEvent = ref<SseEventPayload | null>(null);

  let client: SseClient | null = null;
  let seq = 0;

  function addLog(level: RealtimeLog['level'], message: string, extra?: unknown) {
    logs.value.unshift({
      id: ++seq,
      at: new Date().toLocaleTimeString('zh-CN', { hour12: false }),
      level,
      message,
      extra,
    });
    if (logs.value.length > 200) {
      logs.value.length = 200;
    }
  }

  function start(hooks: RealtimeHooks = {}) {
    if (client) return;
    client = new SseClient('', {
      onState: (next) => {
        state.value = next;
        attempts.value = client?.reconnectAttempt ?? 0;
        addLog('info', `连接状态 → ${next}`);
      },
      onEvent: (event) => {
        lastEvent.value = event;
        addLog('info', `事件 ${event.type}`, event.data);
        hooks.onEvent?.(event);
      },
      onLog: (level, message, extra) => addLog(level, message, extra),
      resync: async () => {
        addLog('info', '连接建立/重连完成，开始补查真实状态');
        await hooks.onResync?.();
      },
    });
    void client.start();
  }

  function stop() {
    client?.close();
    client = null;
    state.value = 'closed';
  }

  function clear() {
    logs.value = [];
  }

  function exportLogs(): string {
    return logs.value
      .slice()
      .reverse()
      .map((item) => `[${item.at}] ${item.level.toUpperCase()} ${item.message}${item.extra ? ' ' + safeJson(item.extra) : ''}`)
      .join('\n');
  }

  function safeJson(value: unknown): string {
    try {
      return typeof value === 'string' ? value : JSON.stringify(value);
    } catch {
      return String(value);
    }
  }

  return { state, attempts, logs, lastEvent, start, stop, clear, exportLogs };
});
