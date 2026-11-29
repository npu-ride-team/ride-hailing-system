import { ref } from 'vue';
import { defineStore } from 'pinia';
import { locate } from '@rh/map';

export interface LngLat {
  lng: number;
  lat: number;
}

const BEIJING_CENTER: LngLat = { lng: 116.397428, lat: 39.90923 };

/**
 * 司机位置。
 *
 * 演示环境的两个现实问题：
 * 1. 桌面浏览器通常没有可用定位 → 失败时回落市中心坐标，仍可走完整流程；
 * 2. 需要在没有真车移动的情况下演示"接驾途中位置变化" → 提供模拟匀速移动，
 *    它产生的坐标与真实上报走同一条接口，不做前端特判。
 */
export const usePosition = defineStore('position', () => {
  const current = ref<LngLat>({ ...BEIJING_CENTER });
  const mode = ref<'sim' | 'gps'>('sim');
  const moving = ref(false);
  let timer: number | null = null;

  function set(point: LngLat) {
    current.value = { ...point };
  }

  /** 尝试真实定位；成功返回 true。坐标由 AMap.convertFrom 转成 GCJ-02。 */
  async function tryGps(): Promise<boolean> {
    const point = await locate();
    if (point) {
      current.value = point;
      mode.value = 'gps';
      return true;
    }
    mode.value = 'sim';
    return false;
  }

  /**
   * 朝目标匀速移动（每 2s 一步）。用于演示接驾与行程中的位置上报。
   *
   * @param seconds 预计抵达时间，决定步数；不会真的等这么久，只是步长
   */
  function simulateTowards(target: LngLat, seconds = 40) {
    stopSimulation();
    const start = { ...current.value };
    const deltaLng = target.lng - start.lng;
    const deltaLat = target.lat - start.lat;
    const steps = Math.max(6, Math.round(seconds / 2));
    let index = 0;
    moving.value = true;

    timer = window.setInterval(() => {
      index += 1;
      const progress = Math.min(1, index / steps);
      // 缓入缓出，视觉上更像真实行驶
      const eased = progress < 0.5 ? 2 * progress * progress : 1 - Math.pow(-2 * progress + 2, 2) / 2;
      current.value = {
        lng: start.lng + deltaLng * eased,
        lat: start.lat + deltaLat * eased,
      };
      if (progress >= 1) {
        stopSimulation();
      }
    }, 2000);
  }

  function stopSimulation() {
    if (timer !== null) {
      window.clearInterval(timer);
      timer = null;
    }
    moving.value = false;
  }

  return { current, mode, moving, set, tryGps, simulateTowards, stopSimulation };
});
