import axios, { AxiosError } from 'axios';
import { ApiError } from './errors';

export type Role = 'PASSENGER' | 'DRIVER' | 'ADMIN';
export type Terminal = 'passenger' | 'driver' | 'admin';

export interface Identity {
  userId: string;
  role: Role;
  terminal: Terminal;
}

export interface ApiEnvelope<T> {
  code: string;
  message: string;
  data: T;
  traceId?: string;
  requestId?: string;
  timestamp?: string;
  details?: { field: string; message: string }[];
}

let identityProvider: () => Identity | null = () => null;

/**
 * 由 app 注入身份来源（Pinia store 或 localStorage）。
 * 状态管理不写进本包，避免 packages/api 反向依赖 app。
 */
export function setIdentityProvider(provider: () => Identity | null): void {
  identityProvider = provider;
}

export const http = axios.create({ timeout: 12000 });

http.interceptors.request.use((config) => {
  const identity = identityProvider();
  if (identity) {
    // 网关就绪前用 dev 身份头；网关就绪后由 B 的 gateway 用令牌解析，前端只需换成 Authorization
    const headers = (config.headers ?? {}) as Record<string, string>;
    headers['X-Dev-User-Id'] = identity.userId;
    headers['X-Dev-Role'] = identity.role;
    headers['X-Dev-Terminal'] = identity.terminal;
    config.headers = headers as never;
  }
  return config;
});

http.interceptors.response.use(
  (response) => response,
  (error: AxiosError<ApiEnvelope<unknown>>) => {
    if (!error.response) {
      return Promise.reject(
        new ApiError({
          code: error.code === 'ECONNABORTED' ? 'UPSTREAM_TIMEOUT' : 'NETWORK_ERROR',
          message: '网络连接失败，请检查网络后重试',
          httpStatus: 0,
        }),
      );
    }
    const body = error.response.data;
    return Promise.reject(
      new ApiError({
        code: body?.code || 'INTERNAL_ERROR',
        message: body?.message || '操作失败，请稍后重试',
        httpStatus: error.response.status,
        details: body?.details,
        traceId: body?.traceId,
        data: body?.data,
      }),
    );
  },
);

function unwrap<T>(envelope: ApiEnvelope<T>): T {
  if (!envelope || typeof envelope !== 'object' || !('code' in envelope)) {
    throw new ApiError({ code: 'UPSTREAM_UNAVAILABLE', message: '服务返回格式异常', httpStatus: 0 });
  }
  if (envelope.code !== '0') {
    throw new ApiError({
      code: envelope.code,
      message: envelope.message,
      httpStatus: 200,
      details: envelope.details,
      traceId: envelope.traceId,
      data: envelope.data,
    });
  }
  return envelope.data;
}

export async function get<T>(url: string, params?: Record<string, unknown>): Promise<T> {
  const response = await http.get<ApiEnvelope<T>>(url, { params });
  return unwrap(response.data);
}

export async function post<T>(url: string, body?: unknown, headers?: Record<string, string>): Promise<T> {
  const response = await http.post<ApiEnvelope<T>>(url, body ?? {}, { headers });
  return unwrap(response.data);
}

export async function put<T>(url: string, body?: unknown, headers?: Record<string, string>): Promise<T> {
  const response = await http.put<ApiEnvelope<T>>(url, body ?? {}, { headers });
  return unwrap(response.data);
}

export async function del<T = void>(url: string, params?: Record<string, unknown>): Promise<T> {
  const response = await http.delete<ApiEnvelope<T>>(url, { params });
  return unwrap(response.data);
}
