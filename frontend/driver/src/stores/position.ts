import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { ApiError, humanize } from '@rh/api';
import { locate } from '@rh/map';
import { uploadPosition } from '../services/locationReporter';
import { describeLocateFailure } from '../utils/locate';

export interface LngLat {
  lng: number;
  lat: number;
}

/** 位置只来自设备采集。地图视野、上下车点和历史轨迹均不参与定位上报。 */
export const usePosition = defineStore('position', () => {
  const current = ref<LngLat | null>(null);
  const located = computed(() => current.value !== null);
  // 有过成功上报才启动采样。临时丢包时清掉旧坐标，但让下一轮重新采集。
  const tracking = ref(false);
  const issue = ref('');
  const sending = ref(false);
  const accuracy = ref<number | null>(null);
  let revision = 0;

  function reset() {
    ++revision;
    tracking.value = false;
    current.value = null;
    accuracy.value = null;
    sending.value = false;
    issue.value = '';
  }

  // 按钮和行程动作始终重新采样；后台查询晚于用户点击返回时丢弃旧结果。
  async function report(orderId: string | undefined, stillCurrent: () => boolean, background = false) {
    if (sending.value || !stillCurrent()) return false;
    const request = ++revision;
    if (!background) sending.value = true;
    try {
      const result = await locate();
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
      tracking.value = true;
      accuracy.value = accuracyM;
      issue.value = '';
      return true;
    } catch (error) {
      if (request === revision && stillCurrent()) {
        if (!(error instanceof ApiError && (error.httpStatus === 0 || error.httpStatus >= 500))) {
          tracking.value = false;
        }
        issue.value = humanize(error);
        current.value = null;
        accuracy.value = null;
      }
      return false;
    } finally {
      if (request === revision) sending.value = false;
    }
  }

  return { current, located, tracking, issue, sending, accuracy, reset, report };
});
