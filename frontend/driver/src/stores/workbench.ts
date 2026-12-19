import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { get, post, put, humanize, ApiError } from '@rh/api';
import type { DispatchTask, OrderBrief, WorkStatusView } from '@rh/api';
import { toast } from '@rh/ui-mobile';

export type Phase = 'BOOT' | 'OFFLINE' | 'IDLE' | 'PUSHED' | 'PICKUP' | 'ARRIVED' | 'TRIP' | 'SETTLE' | 'DONE';

interface DailyStats {
  todayOrderCount: number;
  todayIncomeFen: number;
  cancelledCount: number;
}

export interface PrimaryAction {
  action: string;
  label: string;
  hint?: string;
  disabled?: boolean;
}

/**
 * 司机工作台状态机。
 *
 * 三条铁律：
 * 1. **阶段由服务端事实派生**，前端不自己"加一格"；
 * 2. **动作失败不做乐观推进**，只刷新（避免页面显示已到达、服务端还在接驾）；
 * 3. 有当前订单时忽略派单任务（A 的停派回调可能晚到，防止重复弹窗）。
 */
export const useWorkbench = defineStore('workbench', () => {
  const loading = ref(false);
  const statistics = ref<DailyStats | null>(null);
  let refreshVersion = 0;
  const actionPending = ref(false);
  const workStatus = ref<WorkStatusView | null>(null);
  const order = ref<OrderBrief | null>(null);
  const task = ref<DispatchTask | null>(null);
  // 后台挂起的单（已到达终点/待支付/已完成）：不占用运力，仅用于角标与支付结果查看
  const backgroundOrders = ref<OrderBrief[]>([]);
  const lastError = ref<string | null>(null);

  const pendingCount = computed(() =>
    backgroundOrders.value.filter((o) => o.status === 6 || o.status === 7).length,
  );

  const phase = computed<Phase>(() => {
    if (!workStatus.value) return 'BOOT';
    if (order.value) {
      switch (order.value.status) {
        case 2:
        case 3:
          return 'PICKUP';
        case 4:
          return 'ARRIVED';
        case 5:
          return 'TRIP';
        case 6:
        case 7:
          return 'SETTLE';
        case 8:
          return 'DONE';
        default:
          break;
      }
    }
    if (task.value) return 'PUSHED';
    return workStatus.value.workStatus === 'OFFLINE' ? 'OFFLINE' : 'IDLE';
  });

  const isOnline = computed(() => workStatus.value?.workStatus !== 'OFFLINE');

  const primaryAction = computed<PrimaryAction | null>(() => {
    if (!order.value) return null;
    switch (order.value.status) {
      case 2:
        return { action: 'DEPART_PICKUP', label: '出发接乘客' };
      case 3:
        return { action: 'ARRIVE_PICKUP', label: '到达上车点' };
      case 4:
        return { action: 'BOARD', label: '接到乘客' };
      case 5:
        // 到达目的地已内含"自动发起收款"，司机到此即可结束行程、继续接单
        return { action: 'ARRIVE_DEST', label: '到达目的地' };
      default:
        return null;
    }
  });

  async function refresh() {
    const version = ++refreshVersion;
    loading.value = true;
    try {
      const [status, currentOrder, currentTask, pending, daily] = await Promise.all([
        get<WorkStatusView>('/api/work-status'),
        get<OrderBrief | null>('/api/order/current'),
        get<DispatchTask | null>('/api/dispatch/tasks/current').catch(() => null),
        get<OrderBrief[]>('/api/order/background').catch(() => []),
        get<DailyStats>('/api/bill/statistics').catch(() => null),
      ]);
      if (version !== refreshVersion) return;
      statistics.value = daily;
      workStatus.value = status;
      order.value = currentOrder;
      backgroundOrders.value = pending;
      // 有进行中的订单时不再展示派单弹窗，避免 A 的停派回调延迟造成重复提示
      task.value = currentOrder ? null : currentTask;
      lastError.value = null;
    } catch (error) {
      if (version !== refreshVersion) return;
      lastError.value = humanize(error);
      if (error instanceof ApiError && error.httpStatus === 401) {
        toast('登录已失效，请重新登录', 'error');
      }
    } finally {
      if (version === refreshVersion) loading.value = false;
    }
  }

  async function setOnlineTarget(online: boolean) {
    if (actionPending.value) return;
    actionPending.value = true;
    try {
      const result = await put<WorkStatusView>('/api/driver-user-work-status', {
        workStatus: online ? 'ONLINE' : 'OFFLINE',
        expectedVersion: workStatus.value?.version ?? 0,
      });
      workStatus.value = result;
      toast(online ? '接单已开启，等待订单' : '已收车，不再接收新订单', 'success');
      await refresh();
    } catch (error) {
      handleError(error);
      await refresh();
    } finally {
      actionPending.value = false;
    }
  }

  const goOnline = () => setOnlineTarget(true);
  const goOffline = () => setOnlineTarget(false);

  async function setCities(cityCodes: string[]) {
    actionPending.value = true;
    try {
      await put('/api/city/setting', {
        cityCodes,
        expectedVersion: workStatus.value?.version ?? 0,
      });
      toast('运营城市已保存', 'success');
      await refresh();
      return true;
    } catch (error) {
      handleError(error);
      return false;
    } finally {
      actionPending.value = false;
    }
  }

  /** 接单：必须走 A 的接口，A 返回成功才算成功；C 的派单状态由 A 回调更新。 */
  async function acceptTask() {
    if (!task.value || actionPending.value) return;
    actionPending.value = true;
    try {
      const detail = await get<OrderBrief>(`/api/order/${task.value.orderId}`);
      await put('/api/order', {
        orderId: detail.orderId,
        action: 'ACCEPT',
        expectedVersion: detail.version,
      });
      toast('接单成功，前往接乘客', 'success');
      await refresh();
    } catch (error) {
      handleError(error);
      await refresh();
    } finally {
      actionPending.value = false;
    }
  }

  async function rejectTask() {
    if (!task.value || actionPending.value) return;
    actionPending.value = true;
    try {
      await post(`/api/dispatch/tasks/${task.value.attemptId}/reject`, { reasonCode: 'DRIVER_REJECT' });
      toast('已拒单', 'info');
      task.value = null;
      await refresh();
    } catch (error) {
      handleError(error);
      await refresh();
    } finally {
      actionPending.value = false;
    }
  }

  async function performAction(action: string) {
    if (!order.value || actionPending.value) return;
    actionPending.value = true;
    try {
      const result = await put<{ status: number; version: number }>('/api/order', {
        orderId: order.value.orderId,
        action,
        expectedVersion: order.value.version,
      });
      toast(`操作成功：${actionLabel(action)}`, 'success');
      order.value = { ...order.value, status: result.status, version: result.version };
      await refresh();
    } catch (error) {
      // 绝不乐观推进：失败一律以服务端为准
      handleError(error);
      await refresh();
    } finally {
      actionPending.value = false;
    }
  }

  function handleError(error: unknown) {
    if (error instanceof ApiError) {
      if (error.isConflict) {
        toast('订单状态已变化，正在刷新…', 'error');
        return;
      }
      if (error.code === 'DRIVER_NOT_APPROVED' || error.code === 'DRIVER_DISABLED') {
        toast(error.message, 'error');
        return;
      }
      if (error.code === 'CITY_NOT_SET') {
        toast('请先设置运营城市，再开启接单', 'error');
        return;
      }
      if (error.code === 'ACTIVE_ORDER_EXISTS') {
        toast('您有未完成的订单，请先处理', 'error');
        return;
      }
      toast(error.message, 'error');
      return;
    }
    toast(humanize(error), 'error');
  }

  function actionLabel(action: string): string {
    const map: Record<string, string> = {
      DEPART_PICKUP: '出发接乘客',
      ARRIVE_PICKUP: '到达上车点',
      BOARD: '接到乘客',
      ARRIVE_DEST: '到达目的地',
      REQUEST_PAY: '发起收款',
      ACCEPT: '接单',
      CANCEL: '取消订单',
    };
    return map[action] ?? action;
  }

  function clearTask() {
    task.value = null;
  }

  return {
    loading,
    actionPending,
    workStatus,
    order,
    task,
    statistics,
    backgroundOrders,
    pendingCount,
    phase,
    isOnline,
    primaryAction,
    lastError,
    refresh,
    goOnline,
    goOffline,
    setCities,
    acceptTask,
    rejectTask,
    performAction,
    clearTask,
  };
});
