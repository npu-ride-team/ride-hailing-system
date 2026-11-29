/** 统一错误对象。后端 `code` 用于程序判断，`message` 才用于展示（禁止把 DOMAIN_REASON 弹给用户）。 */

export interface FieldViolation {
  field: string;
  message: string;
}

export class ApiError extends Error {
  readonly code: string;
  readonly httpStatus: number;
  readonly details?: FieldViolation[];
  readonly traceId?: string;
  readonly data?: unknown;

  constructor(params: {
    code: string;
    message: string;
    httpStatus: number;
    details?: FieldViolation[];
    traceId?: string;
    data?: unknown;
  }) {
    super(params.message);
    this.name = 'ApiError';
    this.code = params.code;
    this.httpStatus = params.httpStatus;
    this.details = params.details;
    this.traceId = params.traceId;
    this.data = params.data;
  }

  /** 冲突类错误需要前端"刷新后重新决策"，不能简单重试。 */
  get isConflict(): boolean {
    return this.httpStatus === 409;
  }

  get isNetworkIssue(): boolean {
    return this.code === 'NETWORK_ERROR' || this.code === 'UPSTREAM_TIMEOUT';
  }
}

/** 把错误翻译成可直接展示的中文；带 traceId 便于用户报障。 */
export function humanize(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.code === 'NETWORK_ERROR') return '网络连接失败，请检查网络后重试';
    if (error.code === 'UPSTREAM_TIMEOUT') return '操作超时，请稍后重试';
    return error.message;
  }
  if (error instanceof Error) return error.message;
  return '操作失败，请稍后重试';
}
