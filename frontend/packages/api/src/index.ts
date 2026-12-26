export * from './errors';
export * from './http';
export * from './sse';

export const serviceTypeLabels: Record<string, string> = {
  ECONOMY: '经济型',
  STANDARD: '标准型',
  PREMIUM: '舒适型',
};

/** 派单任务（与服务端 DispatchDtos.TaskView 对齐） */
export interface DispatchTask {
  serviceType?: string | null;
  attemptId: string;
  orderId: string;
  round: number;
  status: string;
  expiresAt: string;
  expiresInSeconds: number;
  origin: { lng: string; lat: string; address?: string };
  dest?: { lng: string; lat: string; address?: string };
  distanceMeters?: number;
  durationSeconds?: number;
  estimatedAmountFen?: number;
  version: number;
}

/** 司机工作状态 */
export interface WorkStatusView {
  lastCloseReason?: string | null;
  workStatus: 'OFFLINE' | 'ONLINE' | 'BUSY';
  operatingCityCodes: string[];
  onlineSecondsToday: number;
  currentOrderId?: string | null;
  version: number;
  onlineSince?: string | null;
  updatedAt?: string | null;
}

/** 订单摘要（服务端 OrderBrief 裁剪后） */
export interface OrderBrief {
  orderId: string;
  status: number;
  statusCode?: string;
  statusName?: string;
  version: number;
  passengerId?: string;
  driverId?: string | null;
  cityCode?: string;
  originAddress?: string;
  destAddress?: string;
  originLng?: string | number;
  originLat?: string | number;
  destLng?: string | number;
  destLat?: string | number;
  estimatedAmountFen?: number;
}

export interface CityView {
  cityCode: string;
  name: string;
  opened: boolean;
  ruleVersion?: string | null;
  carTypes?: string[];
  /** 城市中心（仅 mock/D 提供时存在），用于定位失败时把地图落到所选城市 */
  centerLng?: number;
  centerLat?: number;
}

export interface TrackView {
  orderId: string;
  points: { lng: string; lat: string; collectedAt: string }[];
  distanceMeters: number;
  durationSeconds: number;
  sampled: boolean;
  totalPoints: number;
}
