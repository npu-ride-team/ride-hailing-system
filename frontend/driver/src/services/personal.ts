import { computed, ref, watch, onMounted, onUnmounted } from 'vue';
import { http, type OrderBrief } from '@rh/api';
import { integrated } from '../stores/session';

interface Preferences {
  order_sort?: string;
  route_mode?: string;
  sound_alert?: boolean;
  voice_alert?: boolean;
}
export function usePersonal(order: () => OrderBrief | null | undefined) {
  const profile = ref<Preferences>({});
  const wishes = ref('');
  const strategy = ref('0');
  const routing = computed(() => (order()?.status === 5 ? strategy.value : profile.value.route_mode || '0'));
  const routeOptions = computed(() => (routing.value === '0' ? {} : { strategy: routing.value }));
  // Preferences stay visible only while the service still accepts this active order.
  const activeOrderId = () => {
    const current = order();
    const status = Number(current?.status);
    const id = String(current?.orderId ?? '');
    return /^[1-9]\d{0,18}$/.test(id) && status >= 2 && status <= 5 ? id : '';
  };
  if (integrated) {
    onMounted(() => {
      http
        .get('/api/personal')
        .then(({ data }) => {
          profile.value = data.profile;
        })
        .catch(() => {});
    });
    watch(
      activeOrderId,
      async (id) => {
        wishes.value = '';
        strategy.value = '0';
        if (!id) return;
        try {
          const { data } = await http.get('/api/personal/orders/' + id + '/wishes');
          if (activeOrderId() !== id) return;
          const next = typeof data?.strategy === 'string' && data.strategy ? data.strategy : '0';
          const text = typeof data?.wishes === 'string' ? data.wishes.trim() : '';
          strategy.value = next;
          const route = next === '13' ? '尽量不走高速' : next === '12' ? '躲避拥堵' : '';
          wishes.value = [text, route].filter(Boolean).join('、');
        } catch {
          /* 待支付及已结束订单不展示乘客偏好 */
        }
      },
      { immediate: true },
    );
  }
  return { profile, wishes, routeOptions };
}

export function useOfferAlerts(profile: () => Preferences, offer: () => string | undefined) {
  let audio: AudioContext | undefined;
  function prepare() {
    if (!profile().sound_alert || !window.AudioContext) return;
    audio ??= new AudioContext();
    void audio.resume().catch(() => {});
  }
  onMounted(() => window.addEventListener('pointerdown', prepare));
  onUnmounted(() => {
    window.removeEventListener('pointerdown', prepare);
    void audio?.close();
  });
  watch(offer, (id) => {
    if (!id) return;
    const p = profile();
    if (p.voice_alert && window.speechSynthesis) {
      const msg = new SpeechSynthesisUtterance('您有新的派单，请及时查看');
      msg.lang = 'zh-CN';
      window.speechSynthesis.speak(msg);
    }
    if (p.sound_alert && audio?.state === 'running') {
      const beep = audio.createOscillator(),
        gain = audio.createGain();
      beep.frequency.value = 720;
      gain.gain.value = 0.06;
      gain.gain.exponentialRampToValueAtTime(0.001, audio.currentTime + 0.25);
      beep.connect(gain).connect(audio.destination);
      beep.start();
      beep.stop(audio.currentTime + 0.25);
    }
  });
}
