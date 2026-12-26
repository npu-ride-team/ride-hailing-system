import { computed, ref } from 'vue';
import { ApiError, humanize } from '@rh/api';

export interface Reservation {
  quote_id: string;
  due_ms: number;
  state: 'PENDING' | 'SENT' | 'FAILED' | 'CANCELLED';
  origin_name: string;
  destination_name: string;
  vehicle: string;
  ceiling_amount: number;
  use_pin: boolean;
  order_id?: number;
}

interface Booking {
  quoteId: string;
  routeId: string;
  carType: string;
  originAddress: string;
  destAddress: string;
  usePin: boolean;
}

type Operation = { key: string; action: 'create' | 'cancel' };
type Request = <T>(path: string, body?: object) => Promise<T>;
const base = 'travel/reservations';
const minute = 60000;

// datetime-local 没有时区。显示、输入和确认都使用同一个北京时间。
export function beijingTime(ms: number) {
  return new Date(ms + 480 * minute).toISOString().slice(0, 16);
}

export function reservationTimeIssue(value: string, now = Date.now()) {
  const time = Date.parse(value + '+08:00');
  if (!Number.isFinite(time) || beijingTime(time) !== value) return '请选择有效的发单日期和时间';
  if (time - now < minute) return '发单时间至少要比现在晚 1 分钟';
  if (time - now > 1440 * minute) return '请选择接下来 24 小时内的发单时间';
  return '';
}

function validRows(rows: Reservation[]) {
  return (
    Array.isArray(rows) &&
    rows.every(
      (r) =>
        r &&
        typeof r.quote_id === 'string' &&
        r.quote_id &&
        Number.isSafeInteger(r.due_ms) &&
        Math.abs(r.due_ms) < 8.64e15 - 480 * minute &&
        ['PENDING', 'SENT', 'FAILED', 'CANCELLED'].includes(r.state),
    )
  );
}

export function useReservations(request: Request, clearFares?: () => void) {
  const reservations = ref<Reservation[]>([]);
  const pendingReservation = computed(() => reservations.value.find((r) => r.state === 'PENDING'));
  const due = ref('');
  const reservationBusy = ref(false);
  const reservationLoading = ref(false);
  const reservationError = ref('');
  const reservationCheck = ref<Operation | null>(null);
  const noMatch = ref(false);
  let revision = 0;
  let reading: Promise<void> | undefined;

  function invalidateList() {
    ++revision;
    reading = undefined;
    reservationLoading.value = false;
  }

  function resetReservations() {
    invalidateList();
    reservations.value = [];
    due.value = reservationError.value = '';
    reservationCheck.value = null;
    reservationBusy.value = noMatch.value = false;
  }

  function scheduleList() {
    if (reservationBusy.value || reservationCheck.value) return;
    if (reading) return reading;
    const seq = revision;
    reservationLoading.value = true;
    reading = request<Reservation[]>(base)
      .then((rows) => {
        if (seq !== revision) return;
        if (!validRows(rows)) throw Error();
        reservations.value = rows;
        reservationError.value = '';
      })
      .catch(() => {
        if (seq === revision) reservationError.value = '预约记录更新失败，请重新加载后确认最新状态。';
      })
      .finally(() => {
        if (seq === revision) {
          reading = undefined;
          reservationLoading.value = false;
        }
      });
    return reading;
  }

  function applyResult(op: Operation, rows: Reservation[]) {
    reservations.value = rows;
    reservationCheck.value = null;
    reservationError.value = '';
    if (op.action === 'create') {
      due.value = '';
      clearFares?.();
    }
  }

  async function submit(op: Operation, path: string, body: object) {
    invalidateList();
    const seq = revision;
    reservationBusy.value = true;
    reservationError.value = '';
    try {
      const rows = await request<Reservation[]>(path, body);
      if (seq !== revision) return;
      const state = op.action === 'create' ? 'PENDING' : 'CANCELLED';
      if (!validRows(rows) || !rows.some((r) => r.quote_id === op.key && r.state === state)) throw Error();
      applyResult(op, rows);
    } catch (e) {
      if (seq !== revision) return;
      if (e instanceof ApiError && [400, 401, 403, 422, 429].includes(e.httpStatus)) {
        reservationError.value = humanize(e);
        return;
      }
      if (op.action === 'create' && e instanceof ApiError && e.isConflict) {
        // 服务器已明确拒绝这次创建。报价失效、已有预约等情况需要刷新后再决策。
        clearFares?.();
        reservationError.value = humanize(e);
        return;
      }
      reservationCheck.value = op;
      reservationError.value = (op.action === 'create' ? '预约' : '取消预约') + '结果待确认，请先核对，避免重复操作。';
    } finally {
      if (seq === revision) reservationBusy.value = false;
    }
  }

  function createReservation(booking: Booking) {
    if (reservationBusy.value || reservationCheck.value) return;
    reservationError.value = pendingReservation.value
      ? '已有待发单预约，请先取消原预约。'
      : reservationTimeIssue(due.value);
    if (reservationError.value) return;
    const time = Date.parse(due.value + '+08:00');
    if (
      !globalThis.confirm(
        '确认于北京时间 ' +
          due.value.replace('T', ' ') +
          ' 发单？\n' +
          booking.originAddress +
          ' → ' +
          booking.destAddress +
          '\n发单后开始匹配司机，预估价上涨时不会发单。',
      )
    )
      return;
    reservationError.value = reservationTimeIssue(due.value);
    if (reservationError.value) return;
    return submit({ key: booking.quoteId, action: 'create' }, base + '?due=' + time, booking);
  }

  function cancelReservation(key: string) {
    const row = pendingReservation.value;
    if (reservationBusy.value || reservationCheck.value || !row || row.quote_id !== key) return;
    if (
      !globalThis.confirm(
        '确认取消北京时间 ' + beijingTime(row.due_ms).replace('T', ' ') + ' 的预约？\n取消后将不再自动叫车。',
      )
    )
      return;
    return submit({ key, action: 'cancel' }, base + '/' + encodeURIComponent(key) + '/cancel', {});
  }

  async function checkReservation() {
    const op = reservationCheck.value;
    if (!op || reservationBusy.value) return;
    const seq = revision;
    reservationBusy.value = true;
    noMatch.value = false;
    try {
      const rows = await request<Reservation[]>(base + '?quoteId=' + encodeURIComponent(op.key));
      if (seq !== revision) return;
      if (!validRows(rows)) throw Error();
      if (!rows.length && op.action === 'create') {
        noMatch.value = true;
        reservationError.value = '暂未查到本次预约。请稍后再次核对，或返回列表确认是否有待发单预约。';
        return;
      }
      if (rows.length !== 1 || rows[0].quote_id !== op.key) throw Error();
      applyResult(op, [...rows, ...reservations.value.filter((r) => r.quote_id !== op.key)].slice(0, 20));
      if (op.action === 'cancel' && rows[0].state === 'PENDING')
        reservationError.value = '预约仍在等待发单。如需取消，请再次确认取消预约。';
    } catch {
      if (seq === revision) reservationError.value = '暂时无法核对本次预约，请稍后重试。';
    } finally {
      if (seq === revision) reservationBusy.value = false;
    }
  }

  async function returnToReservations() {
    const op = reservationCheck.value;
    if (!op || !noMatch.value || reservationBusy.value) return;
    const seq = revision;
    reservationBusy.value = true;
    try {
      const rows = await request<Reservation[]>(base);
      if (seq !== revision) return;
      if (!validRows(rows)) throw Error();
      noMatch.value = false;
      if (rows.some((row) => row.quote_id === op.key)) applyResult(op, rows);
      else {
        reservations.value = rows;
        clearFares?.();
        reservationCheck.value = null;
        reservationError.value = '列表中未找到本次预约。请确认预约和订单记录后再重新预估。';
      }
    } catch {
      if (seq === revision) reservationError.value = '预约列表更新失败，请稍后重试。';
    } finally {
      if (seq === revision) reservationBusy.value = false;
    }
  }

  return {
    due,
    reservations,
    pendingReservation,
    reservationBusy,
    reservationLoading,
    reservationError,
    reservationCheck,
    noMatch,
    scheduleList,
    createReservation,
    cancelReservation,
    checkReservation,
    returnToReservations,
    resetReservations,
  };
}
