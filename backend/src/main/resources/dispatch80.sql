-- 计量锚点、服务器计时和最终轨迹事实。既有订单保留原始数据。
CREATE TABLE IF NOT EXISTS ride_trip_meter (
    order_id BIGINT PRIMARY KEY,
    driver_id BIGINT NOT NULL,
    rule_id BIGINT NOT NULL,
    start_seq BIGINT NOT NULL,
    start_lng DECIMAL(10,6) NOT NULL,
    start_lat DECIMAL(10,6) NOT NULL,
    started_ms BIGINT NOT NULL,
    ended_ms BIGINT,
    end_seq BIGINT,
    sample_count INT,
    distance_m BIGINT,
    duration_seconds BIGINT,
    amount DECIMAL(16,2)
);

-- 与建单同事务写入。进程在派单前退出，重启后仍可按原单重试。
CREATE TABLE IF NOT EXISTS t_dispatch_recovery (
    order_id BIGINT PRIMARY KEY,
    retry_at BIGINT NOT NULL,
    until_ms BIGINT NOT NULL,
    INDEX due_dispatch(retry_at, until_ms)
);

CREATE TABLE IF NOT EXISTS t_driver_heartbeat (
    driver_id VARCHAR(64) PRIMARY KEY,
    seen_ms BIGINT NOT NULL
);
