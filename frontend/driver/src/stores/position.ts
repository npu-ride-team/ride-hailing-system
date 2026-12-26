import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { ApiError, humanize, type OrderBrief } from '@rh/api';
import { locate } from '@rh/map';
import { uploadPosition } from '../services/locationReporter';
import { describeLocateFailure } from '../utils/locate';
import { createTripSimulation } from './tripSimulation';

export interface LngLat {
  lng: number;
  lat: number;
}

/** 常规构建只使用设备采集。本机演示构建可对已上车的订单显式切换定位来源。 */
export const usePosition = defineStore('position', () => {
  const current = ref<LngLat | null>(null);
  const located = computed(() => current.value !== null);
  // 有过成功上报才启动采样。临时丢包时清掉旧坐标，但让下一轮重新采集。
  const tracking = ref(false);
  const issue = ref('');
  const sending = ref(false);
  const accuracy = ref<number | null>(null);
  let revision = 0;

  const simulation: ReturnType<typeof createTripSimulation> | undefined =
    import.meta.env.MODE === 'trip-demo' && location.hostname === '127.0.0.1'
      ? createTripSimulation(
          () => {
            ++revision;
            tracking.value = false;
            issue.value = '';
            return current.value;
          },
          (id, point) => report(id, () => !!simulation?.matches(id), true, point),
        )
      : undefined;

  async function startSimulation(order: OrderBrief, restoring = false) {
    if (!simulation || sending.value) return;
    const start = await simulation.start(order, restoring);
    if (start && simulation.matches(order.orderId)) current.value = start;
  }

  function syncTrip(order: OrderBrief | null) {
    if (!simulation) return;
    if (order?.status !== 5) {
      if (simulation.active) reset();
      else simulation.clear();
    } else if (!simulation.matches(order.orderId)) {
      if (simulation.active) reset();
      if (simulation.saved(order.orderId)) void startSimulation(order, true);
    }
  }

  function reset() {
    ++revision;
    simulation?.clear();
    tracking.value = false;
    current.value = null;
    accuracy.value = null;
    sending.value = false;
    issue.value = '';
  }

  // 按钮和行程动作始终重新采样；后台查询晚于用户点击返回时丢弃旧结果。
  async function report(
    orderId: string | undefined,
    stillCurrent: () => boolean,
    background = false,
    sample?: LngLat,
  ): Promise<boolean> {
    if (sending.value || !stillCurrent()) return false;
    if (simulation?.active) {
      if (!simulation.matches(orderId)) return false;
      if (!background) sample = simulation.endpoint();
      if (!sample) return false;
    } else if (sample) return false;
    const request = ++revision;
    if (!background) sending.value = true;
    try {
      const result = sample ? { ...sample, ok: true as const, accuracy: 5, timestamp: Date.now() } : await locate();
      if (request !== revision || !stillCurrent()) return false;
      if (!result.ok) {
        if (!['timeout', 'unavailable', 'stale', 'inaccurate'].includes(result.reason)) tracking.value = false;
        current.value = null;
        accuracy.value = null;
        issue.value = describeLocateFailure(result.reason);
        return false;
      }
      const { lng, lat, accuracy: meters, timestamp } = result;
      const accuracyM = Math.ceil(meters);
      const uploaded = await uploadPosition({ lng, lat, accuracyM, timestamp }, orderId);
      if (request !== revision || !stillCurrent()) return false;
      if (!uploaded.accepted) {
        if (uploaded.reason === 'INACCURATE') throw Error(describeLocateFailure('inaccurate'));
        if (uploaded.reason === 'STALE') throw Error(describeLocateFailure('stale'));
        if (uploaded.reason === 'SEQ_OUT_OF_ORDER') throw Error('请关闭同一司机账号的其他窗口，再更新定位。');
        throw Error('位置未被接受，请重新获取设备定位。');
      }
      current.value = { lng, lat };
      tracking.value = !sample;
      accuracy.value = accuracyM;
      issue.value = '';
      return true;
    } catch (error) {
      if (request === revision && stillCurrent()) {
        if (!(error instanceof ApiError && (error.httpStatus === 0 || error.httpStatus >= 500))) {
          tracking.value = false;
        }
        issue.value = humanize(error);
        if (!sample) {
          current.value = null;
          accuracy.value = null;
        }
      }
      return false;
    } finally {
      if (request === revision) sending.value = false;
    }
  }

  return { current, located, tracking, issue, sending, accuracy, reset, report, simulation, startSimulation, syncTrip };
});
