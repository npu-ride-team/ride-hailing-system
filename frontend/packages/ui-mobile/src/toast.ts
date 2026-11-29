import { reactive } from 'vue';

export type ToastType = 'info' | 'success' | 'error';

export interface ToastItem {
  id: number;
  message: string;
  type: ToastType;
}

const state = reactive<{ items: ToastItem[] }>({ items: [] });
let seq = 0;

/** 轻提示。失败提示统一走这里，保证文案来自服务端 `message` 而不是裸错误码。 */
export function toast(message: string, type: ToastType = 'info', duration = 2400): void {
  const id = ++seq;
  state.items.push({ id, message, type });
  window.setTimeout(() => {
    const index = state.items.findIndex((item) => item.id === id);
    if (index >= 0) state.items.splice(index, 1);
  }, duration);
}

export function useToastState() {
  return state;
}
