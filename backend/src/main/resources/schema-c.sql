-- C 模块表结构：与 A/B/D 的表同库，但由统一应用进程独占写入。
-- 本文件同时兼容 H2(MySQL 模式) 与 MySQL 8，避免"本地能跑、容器建表失败"。

CREATE TABLE IF NOT EXISTS t_driver_work_status (
    driver_id VARCHAR(64) NOT NULL PRIMARY KEY,
    work_status VARCHAR(16) NOT NULL DEFAULT 'OFFLINE',
    online_since DATETIME(3),
    current_order_id VARCHAR(64),
    operating_city_codes VARCHAR(2000),
    last_lng DECIMAL(10,6),
    last_lat DECIMAL(10,6),
    last_fix_at DATETIME(3),
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL
);

CREATE TABLE IF NOT EXISTS t_driver_location (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    driver_id VARCHAR(64) NOT NULL,
    seq BIGINT NOT NULL,
    order_id VARCHAR(64),
    city_code VARCHAR(16),
    lng DECIMAL(10,6) NOT NULL,
    lat DECIMAL(10,6) NOT NULL,
    accuracy_m INT,
    speed_mps DECIMAL(6,2),
    collected_at DATETIME(3) NOT NULL,
    received_at DATETIME(3) NOT NULL,
    trace_id VARCHAR(32),
    CONSTRAINT uk_driver_location_seq UNIQUE (driver_id, seq)
);

CREATE TABLE IF NOT EXISTS t_dispatch_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    attempt_id VARCHAR(40) NOT NULL,
    order_id VARCHAR(64) NOT NULL,
    round TINYINT NOT NULL DEFAULT 1,
    driver_id VARCHAR(64) NOT NULL,
    passenger_id VARCHAR(64) NOT NULL,
    city_code VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    active_flag TINYINT DEFAULT 1,
    pickup_lng DECIMAL(10,6) NOT NULL,
    pickup_lat DECIMAL(10,6) NOT NULL,
    pickup_address VARCHAR(255),
    dest_lng DECIMAL(10,6),
    dest_lat DECIMAL(10,6),
    dest_address VARCHAR(255),
    distance_meters INT,
    duration_seconds INT,
    estimated_amount_fen BIGINT,
    expires_at DATETIME(3) NOT NULL,
    pushed_at DATETIME(3),
    responded_at DATETIME(3),
    reject_reason VARCHAR(64),
    version BIGINT NOT NULL DEFAULT 0,
    trace_id VARCHAR(32),
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CONSTRAINT uk_dispatch_attempt UNIQUE (attempt_id),
    CONSTRAINT uk_dispatch_order_active UNIQUE (order_id, active_flag)
);

CREATE TABLE IF NOT EXISTS t_driver_online_duration (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    driver_id VARCHAR(64) NOT NULL,
    session_id VARCHAR(40) NOT NULL,
    started_at DATETIME(3) NOT NULL,
    ended_at DATETIME(3),
    duration_seconds INT,
    close_reason VARCHAR(16),
    created_at DATETIME(3) NOT NULL,
    CONSTRAINT uk_online_session UNIQUE (session_id)
);

CREATE TABLE IF NOT EXISTS t_event_outbox (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(48) NOT NULL,
    destination VARCHAR(16) NOT NULL,
    event_type VARCHAR(48) NOT NULL,
    aggregate_id VARCHAR(80) NOT NULL,
    aggregate_version BIGINT,
    payload TEXT NOT NULL,
    status VARCHAR(12) NOT NULL DEFAULT 'NEW',
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME(3) NOT NULL,
    locked_until DATETIME(3),
    last_error VARCHAR(512),
    trace_id VARCHAR(32),
    created_at DATETIME(3) NOT NULL,
    sent_at DATETIME(3),
    CONSTRAINT uk_outbox_event UNIQUE (event_id)
);

CREATE TABLE IF NOT EXISTS t_route_cache (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    route_key VARCHAR(64) NOT NULL,
    route_id VARCHAR(40) NOT NULL,
    origin_lng DECIMAL(10,6) NOT NULL,
    origin_lat DECIMAL(10,6) NOT NULL,
    dest_lng DECIMAL(10,6) NOT NULL,
    dest_lat DECIMAL(10,6) NOT NULL,
    strategy VARCHAR(16),
    distance_meters INT NOT NULL,
    duration_seconds INT NOT NULL,
    polyline TEXT NOT NULL,
    provider VARCHAR(16) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    hit_count INT NOT NULL DEFAULT 0,
    CONSTRAINT uk_route_key UNIQUE (route_key),
    CONSTRAINT uk_route_id UNIQUE (route_id)
);

CREATE TABLE IF NOT EXISTS t_notify_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(48) NOT NULL,
    event_type VARCHAR(48) NOT NULL,
    order_id VARCHAR(64),
    biz_version BIGINT,
    producer VARCHAR(32) NOT NULL,
    payload TEXT NOT NULL,
    occurred_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    CONSTRAINT uk_notify_event UNIQUE (event_id)
);

CREATE TABLE IF NOT EXISTS t_notify_delivery (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(48) NOT NULL,
    target_user_id VARCHAR(64) NOT NULL,
    target_role VARCHAR(16) NOT NULL,
    status VARCHAR(12) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    last_error VARCHAR(256),
    sent_at DATETIME(3),
    created_at DATETIME(3) NOT NULL,
    CONSTRAINT uk_notify_target UNIQUE (event_id, target_user_id, target_role)
);

-- IF-09 每名司机只保留当前定位来源，原始登录令牌不入库。
CREATE TABLE IF NOT EXISTS t_driver_location_lease (
    driver_id VARCHAR(64) PRIMARY KEY,
    order_scope VARCHAR(64) NOT NULL,
    session_ref VARCHAR(64) NOT NULL,
    reporter_id VARCHAR(64) NOT NULL,
    location_source VARCHAR(16) NOT NULL,
    expires_ms BIGINT NOT NULL
);
