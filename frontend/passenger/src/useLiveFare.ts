import { onUnmounted, ref, watch } from 'vue';
import { http } from '@rh/api';

interface Reading {
  amount: number;
  distanceKm: number;
  durationMinutes: number;
  ruleVersion: number;
}

export function useLiveFare(orderId: () => number) {
  const reading = ref<Reading>();
  const failed = ref(false);
  let pending: symbol | undefined;

  async function update() {
    if (document.hidden || pending) return;
    const request = Symbol();
    pending = request;
    try {
      const { data } = await http.get<Reading>('/api/orders/' + orderId() + '/meter', {
        headers: { Authorization: 'Bearer ' + sessionStorage.getItem('ride.token') },
      });
      if (pending !== request) return;
      reading.value = data;
      failed.value = false;
    } catch {
      if (pending === request) failed.value = true;
    } finally {
      if (pending === request) pending = undefined;
    }
  }

  watch(
    orderId,
    () => {
      pending = undefined;
      reading.value = undefined;
      failed.value = false;
      void update();
    },
    { immediate: true, flush: 'sync' },
  );
  const timer = window.setInterval(update, 5000);
  document.addEventListener('visibilitychange', update);
  window.addEventListener('online', update);
  onUnmounted(() => {
    pending = undefined;
    window.clearInterval(timer);
    document.removeEventListener('visibilitychange', update);
    window.removeEventListener('online', update);
  });
  return { reading, failed };
}
