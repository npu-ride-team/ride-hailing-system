import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { get, post, put, http, humanize, ApiError } from '@rh/api';
import type { DispatchTask, OrderBrief, WorkStatusView } from '@rh/api';
import { toast } from '@rh/ui-mobile';
import { integrated } from './session';
import { usePosition } from './position';

export type Phase = 'BOOT' | 'OFFLINE' | 'IDLE' | 'PUSHED' | 'PICKUP' | 'ARRIVED' | 'TRIP' | 'SETTLE' | 'DONE';

export interface PrimaryAction {
  action: string;
  label: string;
  hint?: string;
  disabled?: boolean;
}

interface DriverStats {
  todayOrderCount: number;
  todayIncomeFen: number;
  todayRefundFen: number;
  todayNetFen: number;
  cancelledCount: number;
  onlineSeconds: number;
}
export interface Eligibility {
  approved: boolean;
  eligible: boolean;
  disabled: boolean;
  disabledReason?: string;
  plateNo?: string;
  vehicleProblem?: string | null;
  vehicleType?: string;
  additionalServiceTypes?: string[];
  cityCode?: string;
  reviewState?: string;
  feedback?: string;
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
  const actionPending = ref(false);
  const workStatus = ref<WorkStatusView | null>(null);
  const order = ref<OrderBrief | null>(null);
  const task = ref<DispatchTask | null>(null);
  const position = usePosition();
  const statistics = ref<DriverStats | null>(null);
  const eligibility = ref<Eligibility | null>(null);
  // 后台挂起的单（已到达终点/待支付/已完成）：不占用运力，仅用于角标与支付结果查看
  const backgroundOrders = ref<OrderBrief[]>([]);
  const backgroundError = ref('');
  const taskError = ref('');
  const lastError = ref<string | null>(null);

  const pendingCount = computed(() => backgroundOrders.value.filter((o) => o.status === 6 || o.status === 7).length);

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

  const isOnline = computed(() => Boolean(workStatus.value && workStatus.value.workStatus !== 'OFFLINE'));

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
        return {
          action: 'ARRIVE_DEST',
          label: '到达目的地',
          disabled: position.simulation?.active && !position.simulation.arrived,
        };
      default:
        return null;
    }
  });

  // 收款列表可以晚于行程返回。刷新期间收到新事件时，再补读一次最新账单。
  let readingBackground = false;
  let repeatBackground = false;
  async function refreshBackground() {
    if (readingBackground) {
      repeatBackground = true;
      return;
    }
    readingBackground = true;
    try {
      backgroundOrders.value = await get<OrderBrief[]>('/api/order/background');
      backgroundError.value = '';
    } catch (error) {
      backgroundError.value = humanize(error);
    } finally {
      readingBackground = false;
      if (repeatBackground) {
        repeatBackground = false;
        void refreshBackground();
      }
    }
  }

  let refreshVersion = 0;
  async function refreshTask(version: number) {
    try {
      const offer = await get<DispatchTask | null>('/api/dispatch/tasks/current');
      if (version !== refreshVersion || order.value || workStatus.value?.workStatus !== 'ONLINE') return;
      task.value = offer && Date.parse(offer.expiresAt) - Date.now() >= 500 ? offer : null;
      taskError.value = '';
    } catch (error) {
      if (version !== refreshVersion) return;
      task.value = null;
      taskError.value = humanize(error);
    }
  }

  async function refresh() {
    const version = ++refreshVersion;
    loading.value = true;
    try {
      const [status, currentOrder] = await Promise.all([
        get<WorkStatusView>('/api/work-status'),
        get<OrderBrief | null>('/api/order/current'),
      ]);
      if (version !== refreshVersion) return;
      workStatus.value = status;
      order.value = currentOrder;
      position.syncTrip(currentOrder);
      // 在途不依赖派单和收款查询。只有核心状态读取失败才暂停当前行程定位。
      if (!currentOrder && status.workStatus === 'ONLINE') void refreshTask(version);
      else {
        task.value = null;
        taskError.value = '';
      }
      void refreshBackground();
      // 统计和车辆信息单独刷新，不能让统计查询超时吞掉派单的响应时间。
      void get<DriverStats>('/api/bill/statistics')
        .then((data) => {
          if (version === refreshVersion) statistics.value = data;
        })
        .catch(() => {
          if (version === refreshVersion) statistics.value = null;
        });
      void http
        .get<Eligibility>('/api/driver/eligibility')
        .then(({ data }) => {
          if (version === refreshVersion) eligibility.value = data;
        })
        .catch(() => {
          if (version === refreshVersion) eligibility.value = null;
        });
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
  function goOffline() {
    if (!window.confirm('确认收车？收车后将暂停接收新订单。')) return;
    return setOnlineTarget(false);
  }

  const cityIssues = ref<{ cityCode: string; reason: string }[]>([]);

  async function setAdditionalServices(additionalServiceTypes: string[]) {
    const binding = eligibility.value;
    if (actionPending.value || !binding?.eligible || workStatus.value?.workStatus !== 'OFFLINE') return false;
    actionPending.value = true;
    try {
      const { data } = await http.put<Eligibility>('/api/driver/additional-services', {
        plateNo: binding.plateNo,
        vehicleType: binding.vehicleType,
        additionalServiceTypes,
      });
      eligibility.value = data;
      toast('兼接设置已保存', 'success');
      return true;
    } catch (error) {
      handleError(error);
      return false;
    } finally {
      await refresh();
      actionPending.value = false;
    }
  }

  async function setCities(cityCodes: string[]) {
    if (actionPending.value) return false;
    actionPending.value = true;
    try {
      cityIssues.value = [];
      const result = await put<{ ignored: typeof cityIssues.value }>('/api/city/setting', {
        cityCodes,
        expectedVersion: workStatus.value?.version ?? 0,
      });
      cityIssues.value = result.ignored;
      if (result.ignored.length) toast('部分城市未能保存，请核对下方提示', 'info');
      else toast('运营城市已保存', 'success');
      await refresh();
      return true;
    } catch (error) {
      handleError(error);
      await refresh();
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
      const offer = task.value;
      const detail = await get<OrderBrief>(`/api/order/${offer.orderId}`);
      if (task.value?.attemptId !== offer.attemptId || detail.status !== 1 || Date.parse(offer.expiresAt) <= Date.now())
        throw Error('派单已更新，请重新确认');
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

  async function cancelCurrent() {
    const ride = order.value;
    if (!ride || ride.status >= 5 || actionPending.value) return;
    const reason = window.prompt(`确认取消订单 #${ride.orderId}？请输入原因（${ride.status >= 3 ? '必填' : '选填'}）`);
    if (reason === null) return;
    if (ride.status >= 3 && !reason.trim()) {
      toast('已出发接驾，请填写取消原因', 'error');
      return;
    }
    if (!window.confirm(`确认取消订单 #${ride.orderId}？取消后无法恢复。`)) return;
    actionPending.value = true;
    try {
      await http.post(`/api/orders/${ride.orderId}/cancel`, {
        reason: reason.trim(),
        expectedVersion: ride.version,
      });
      toast('订单已取消', 'info');
    } catch (error) {
      handleError(error);
    } finally {
      await refresh();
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
    const current = order.value;
    if (
      !current ||
      actionPending.value ||
      position.sending ||
      primaryAction.value?.action !== action ||
      primaryAction.value.disabled
    )
      return;
    actionPending.value = true;
    try {
      if (integrated && action === 'BOARD') {
        const url = '/api/travel/' + current.orderId;
        if ((await http.post(url + '/pin')).data.required) {
          const pin = window.prompt('请乘客出示四位乘车码');
          if (pin === null) return;
          if (!/^[0-9]{4}$/.test(pin)) throw Error('请输入四位数字');
          if (!(await http.post(url + '/verify', { pin })).data.ok) throw Error('乘车码错误，连续五次错误后请乘客换码');
        }
      }
      if (
        action === 'ARRIVE_DEST' &&
        !window.confirm(
          `确认已到达目的地？订单 #${current.orderId}。确认后将结束本次行程并进入待结算状态，请确保已安全停靠终点附近。`,
        )
      )
        return;
      if (action === 'ARRIVE_PICKUP' || action === 'BOARD' || action === 'ARRIVE_DEST') {
        const sameTrip = () =>
          isOnline.value && order.value?.orderId === current.orderId && order.value?.version === current.version;
        if (
          current.originLng == null ||
          current.originLat == null ||
          current.destLng == null ||
          current.destLat == null
        )
          throw Error('订单缺少路线坐标，请联系管理员核对。');
        const accepted = await position.report(current.orderId, sameTrip);
        if (!sameTrip()) throw Error('行程状态已变化，请查看最新订单。');
        if (!accepted) throw Error(position.issue || '定位未更新，请重新获取设备定位。');
      }
      const result = await put<{ status: number; version: number }>('/api/order', {
        orderId: current.orderId,
        action,
        expectedVersion: current.version,
      });
      toast(
        result.status === 7
          ? '已到达目的地并自动发起收款，等待乘客支付'
          : result.status === 6
            ? '已到达目的地，账单待核对'
            : `已${actionLabel(action)}`,
        'success',
      );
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
      ACCEPT: '接单',
      CANCEL: '取消订单',
    };
    return map[action] ?? action;
  }

  function clearTask() {
    task.value = null;
    if (!actionPending.value && !document.hidden) void refresh();
  }

  return {
    loading,
    actionPending,
    workStatus,
    order,
    task,
    statistics,
    eligibility,
    backgroundOrders,
    backgroundError,
    taskError,
    refreshBackground,
    pendingCount,
    phase,
    isOnline,
    primaryAction,
    lastError,
    refresh,
    goOnline,
    goOffline,
    setCities,
    setAdditionalServices,
    cityIssues,
    acceptTask,
    cancelCurrent,
    rejectTask,
    performAction,
    clearTask,
  };
});
