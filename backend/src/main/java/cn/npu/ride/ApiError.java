package cn.npu.ride;

/**
 * A/B/D 业务代码沿用的轻量失败类型。
 *
 * <p>
 * 原先它还兼任全局异常处理器；统一后端后，HTTP 响应体由 {@code com.rh.web3} 的唯一异常处理器输出，避免两个 {@code @RestControllerAdvice} 互相抢异常。
 * </p>
 */
public final class ApiError {

    private ApiError() {}

    public static class Failure extends RuntimeException {
        public final int status;

        public Failure(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    public static void require(boolean condition, int status, String message) {
        if (!condition) {
            throw new Failure(status, message);
        }
    }
}
