package com.rh.common.error;

/**
 * 全系统统一业务错误码（service-catalog §9）。
 *
 * <p>规则：</p>
 * <ul>
 *   <li>{@code code} 为字符串，成功码固定为 {@code "0"}；</li>
 *   <li>{@code httpStatus} 表达协议层结果，与业务码必须自洽；</li>
 *   <li>{@code defaultMessage} 是可直接展示给用户的中文，程序判断请用 {@code code}；</li>
 *   <li>本枚举<b>只允许追加</b>；改语义或删除必须由 B + C 双签并更新 service-catalog §9。</li>
 * </ul>
 */
public enum ErrorCode {

    // ---- 400 参数/格式错误 ----
    INVALID_PARAM(400, "INVALID_PARAM", "请求参数不合法"),
    PHONE_INVALID(400, "PHONE_INVALID", "请输入正确的手机号"),
    NICKNAME_INVALID(400, "NICKNAME_INVALID", "昵称不符合要求"),
    FILE_TYPE_UNSUPPORTED(400, "FILE_TYPE_UNSUPPORTED", "仅支持 JPG/PNG 格式图片"),
    FILE_TOO_LARGE(400, "FILE_TOO_LARGE", "图片大小不能超过 2MB"),

    // ---- 401 未认证 ----
    UNAUTHENTICATED(401, "UNAUTHENTICATED", "请先登录"),
    TOKEN_EXPIRED(401, "TOKEN_EXPIRED", "登录已过期，请重新登录"),
    TOKEN_REVOKED(401, "TOKEN_REVOKED", "登录状态已失效，请重新登录"),
    SSE_TICKET_INVALID(401, "SSE_TICKET_INVALID", "实时连接票据无效或已使用，请重新连接"),

    // ---- 403 已认证但无权 ----
    FORBIDDEN(403, "FORBIDDEN", "没有权限执行该操作"),
    RESOURCE_NOT_OWNED(403, "RESOURCE_NOT_OWNED", "无权查看或操作该资源"),
    SUBSCRIBE_FORBIDDEN(403, "SUBSCRIBE_FORBIDDEN", "无权订阅该实时数据"),

    // ---- 404 资源不存在 ----
    ORDER_NOT_FOUND(404, "ORDER_NOT_FOUND", "订单不存在"),
    RESOURCE_NOT_FOUND(404, "RESOURCE_NOT_FOUND", "资源不存在"),
    QUOTE_NOT_FOUND(404, "QUOTE_NOT_FOUND", "报价不存在"),
    ROUTE_NOT_FOUND(404, "ROUTE_NOT_FOUND", "路线不存在或已过期"),
    TASK_NOT_FOUND(404, "TASK_NOT_FOUND", "派单任务不存在"),

    // ---- 409 状态/并发/幂等冲突 ----
    ORDER_STATE_CONFLICT(409, "ORDER_STATE_CONFLICT", "订单当前状态不支持该操作"),
    ORDER_ALREADY_ACCEPTED(409, "ORDER_ALREADY_ACCEPTED", "该订单已被其他司机接单"),
    VERSION_CONFLICT(409, "VERSION_CONFLICT", "数据已被更新，请刷新后重试"),
    ACTIVE_ORDER_EXISTS(409, "ACTIVE_ORDER_EXISTS", "您有未完成的订单，请先处理"),
    QUOTE_EXPIRED(409, "QUOTE_EXPIRED", "报价已过期，请重新获取"),
    CITY_NOT_OPEN(409, "CITY_NOT_OPEN", "该城市暂未开通服务"),
    OUT_OF_SERVICE_AREA(409, "OUT_OF_SERVICE_AREA", "超出当前城市服务范围"),
    DRIVER_NOT_APPROVED(409, "DRIVER_NOT_APPROVED", "账号资质未通过审核，暂不能接单"),
    DRIVER_DISABLED(409, "DRIVER_DISABLED", "账号异常，无法接单"),
    DRIVER_BUSY(409, "DRIVER_BUSY", "当前有进行中的订单"),
    VEHICLE_BOUND_BY_OTHER(409, "VEHICLE_BOUND_BY_OTHER", "该车辆已被其他司机绑定"),
    CANCEL_NOT_ALLOWED(409, "CANCEL_NOT_ALLOWED", "当前状态不允许取消"),
    PAYMENT_ALREADY_PAID(409, "PAYMENT_ALREADY_PAID", "订单已支付"),
    REFUND_EXCEEDS_PAID(409, "REFUND_EXCEEDS_PAID", "退款金额超过可退金额"),
    WITHDRAW_INSUFFICIENT(409, "WITHDRAW_INSUFFICIENT", "可提现余额不足"),
    IDEMPOTENT_IN_PROGRESS(409, "IDEMPOTENT_IN_PROGRESS", "请求处理中，请稍后查询结果"),
    RESOURCE_IN_USE(409, "RESOURCE_IN_USE", "资源仍被使用，无法删除"),
    TASK_ALREADY_HANDLED(409, "TASK_ALREADY_HANDLED", "该派单任务已处理"),

    // ---- 422 业务规则不满足（可读） ----
    AMOUNT_OUT_OF_RANGE(422, "AMOUNT_OUT_OF_RANGE", "金额超出允许范围"),
    DRIVER_TOO_FAR(422, "DRIVER_TOO_FAR", "距离目标位置过远，请前往指定位置"),
    SETTLEMENT_REQUIRED(422, "SETTLEMENT_REQUIRED", "订单尚未完成结算"),
    NO_DRIVER_AVAILABLE(422, "NO_DRIVER_AVAILABLE", "当前城市暂无可用司机"),
    CITY_NOT_SET(422, "CITY_NOT_SET", "请先设置运营城市，再开启接单"),
    SEQ_OUT_OF_ORDER(422, "SEQ_OUT_OF_ORDER", "位置序号过期或乱序，已丢弃"),

    // ---- 429 限流 ----
    RATE_LIMITED(429, "RATE_LIMITED", "操作过于频繁，请稍后再试"),
    VERIFY_CODE_TOO_FREQUENT(429, "VERIFY_CODE_TOO_FREQUENT", "验证码发送过于频繁，请稍后再试"),

    // ---- 500 服务内部错误 ----
    INTERNAL_ERROR(500, "INTERNAL_ERROR", "服务开小差了，请稍后重试"),

    // ---- 502/503 依赖不可用 ----
    UPSTREAM_UNAVAILABLE(503, "UPSTREAM_UNAVAILABLE", "依赖服务暂时不可用，请稍后重试"),
    MAP_UNAVAILABLE(503, "MAP_UNAVAILABLE", "地图服务暂时不可用，请稍后重试"),
    ROUTE_UNAVAILABLE(503, "ROUTE_UNAVAILABLE", "路线规划失败，请稍后重试"),
    PAYMENT_CHANNEL_ERROR(503, "PAYMENT_CHANNEL_ERROR", "支付渠道暂时不可用"),

    // ---- 504 依赖超时 ----
    UPSTREAM_TIMEOUT(504, "UPSTREAM_TIMEOUT", "依赖服务响应超时，请稍后重试"),
    PAYMENT_UNKNOWN(504, "PAYMENT_UNKNOWN", "支付结果确认中，请稍后查询");

    private final int httpStatus;
    private final String code;
    private final String defaultMessage;

    ErrorCode(int httpStatus, String code, String defaultMessage) {
        this.httpStatus = httpStatus;
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    /** 按业务码反查（未知返回 {@link #INTERNAL_ERROR}）。 */
    public static ErrorCode fromCode(String code) {
        if (code != null) {
            for (ErrorCode value : values()) {
                if (value.code.equals(code)) {
                    return value;
                }
            }
        }
        return INTERNAL_ERROR;
    }
}
