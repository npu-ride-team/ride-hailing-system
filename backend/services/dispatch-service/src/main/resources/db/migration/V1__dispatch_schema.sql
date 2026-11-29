-- dispatch-service 初始结构（C 侧数据边界）
-- 口径：金额 BIGINT 分；坐标 DECIMAL(10,6) GCJ-02 经度在前；时间 DATETIME(3) 存 UTC。
-- 生成列 + 唯一索引用于表达"只能有一份有效记录"，不依赖应用层自觉。

CREATE TABLE IF NOT EXISTS t_driver_work_status
(
    driver_id            VARCHAR(64)   NOT NULL COMMENT '司机 ID（取自令牌，不是请求参数）',
    work_status          VARCHAR(16)   NOT NULL DEFAULT 'OFFLINE' COMMENT 'OFFLINE / ONLINE / BUSY',
    online_since         DATETIME(3)   NULL COMMENT '本次上线开始时刻（UTC）',
    current_order_id     VARCHAR(64)   NULL COMMENT '进行中订单',
    operating_city_codes JSON          NULL COMMENT '运营城市 adcode 数组，如 ["110100"]',
    last_lng             DECIMAL(10, 6) NULL,
    last_lat             DECIMAL(10, 6) NULL,
    last_fix_at          DATETIME(3)   NULL COMMENT '最后一次有效定位时刻（UTC）',
    version              BIGINT        NOT NULL DEFAULT 0 COMMENT '乐观锁',
    created_at           DATETIME(3)   NOT NULL,
    updated_at           DATETIME(3)   NOT NULL,
    PRIMARY KEY (driver_id),
    KEY idx_ws_status (work_status),
    KEY idx_ws_order (current_order_id),
    KEY idx_ws_city ((CAST(operating_city_codes AS CHAR(16) ARRAY))) COMMENT '多值索引：按城市筛候选',
    CONSTRAINT ck_ws_status CHECK (work_status IN ('OFFLINE', 'ONLINE', 'BUSY'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='司机工作状态（C 独占写入）';

CREATE TABLE IF NOT EXISTS t_driver_location
(
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    driver_id    VARCHAR(64)     NOT NULL,
    seq          BIGINT          NOT NULL COMMENT '司机端单调递增序号，用于丢弃乱序/重放',
    order_id     VARCHAR(64)     NULL COMMENT '空表示空闲态定位',
    city_code    VARCHAR(16)     NULL,
    lng          DECIMAL(10, 6)  NOT NULL,
    lat          DECIMAL(10, 6)  NOT NULL,
    accuracy_m   INT             NULL,
    speed_mps    DECIMAL(6, 2)   NULL,
    collected_at DATETIME(3)     NOT NULL COMMENT '采集时刻（UTC）',
    received_at  DATETIME(3)     NOT NULL COMMENT '服务端接收时刻（UTC）',
    trace_id     CHAR(32)        NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_driver_seq (driver_id, seq),
    KEY idx_order_seq (order_id, seq),
    KEY idx_driver_time (driver_id, collected_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='司机位置点（保留 90 天，定时清理）';

CREATE TABLE IF NOT EXISTS t_dispatch_task
(
    id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    attempt_id           VARCHAR(40)     NOT NULL COMMENT 'ULID，一次派单尝试',
    order_id             VARCHAR(64)     NOT NULL,
    round                TINYINT         NOT NULL DEFAULT 1 COMMENT '第几轮派单',
    driver_id            VARCHAR(64)     NOT NULL,
    passenger_id         VARCHAR(64)     NOT NULL,
    city_code            VARCHAR(16)     NOT NULL,
    status               VARCHAR(16)     NOT NULL COMMENT 'CREATED/PUSHED/ACCEPTED/REJECTED/EXPIRED/CANCELLED',
    active_flag          TINYINT GENERATED ALWAYS AS
                         (CASE WHEN status IN ('CREATED', 'PUSHED', 'ACCEPTED') THEN 1 ELSE NULL END) STORED
        COMMENT '有效任务标记：终态置 NULL，配合唯一索引保证一单只有一个有效任务',
    pickup_lng           DECIMAL(10, 6)  NOT NULL,
    pickup_lat           DECIMAL(10, 6)  NOT NULL,
    pickup_address       VARCHAR(255)    NULL,
    dest_lng             DECIMAL(10, 6)  NULL,
    dest_lat             DECIMAL(10, 6)  NULL,
    dest_address         VARCHAR(255)    NULL,
    distance_meters      INT             NULL COMMENT '路线距离（来自 map-service）',
    duration_seconds     INT             NULL COMMENT '预计时长',
    estimated_amount_fen BIGINT          NULL COMMENT '预估价（来自 D，仅展示）',
    expires_at           DATETIME(3)     NOT NULL COMMENT '任务失效时刻（UTC）',
    pushed_at            DATETIME(3)     NULL,
    responded_at         DATETIME(3)     NULL,
    reject_reason        VARCHAR(64)     NULL,
    version              BIGINT          NOT NULL DEFAULT 0,
    trace_id             CHAR(32)        NULL,
    created_at           DATETIME(3)     NOT NULL,
    updated_at           DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_attempt (attempt_id),
    UNIQUE KEY uk_order_active (order_id, active_flag),
    KEY idx_status_expire (status, expires_at),
    KEY idx_driver_status (driver_id, status),
    KEY idx_order_round (order_id, round),
    CONSTRAINT ck_task_status CHECK (status IN ('CREATED', 'PUSHED', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'CANCELLED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='派单任务（一行 = 一轮尝试；C 独占写入）';

CREATE TABLE IF NOT EXISTS t_driver_online_duration
(
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    driver_id        VARCHAR(64)  NOT NULL,
    session_id       VARCHAR(40)  NOT NULL,
    started_at       DATETIME(3)  NOT NULL,
    ended_at         DATETIME(3)  NULL,
    duration_seconds INT          NULL,
    close_reason     VARCHAR(16)  NULL COMMENT 'OFFLINE / LOGOUT / STALE / SHIFT_END',
    open_flag        TINYINT GENERATED ALWAYS AS (CASE WHEN ended_at IS NULL THEN 1 ELSE NULL END) STORED
        COMMENT '未结束会话标记，配合唯一索引保证一人只有一个进行中会话',
    created_at       DATETIME(3)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_session (session_id),
    UNIQUE KEY uk_driver_open (driver_id, open_flag),
    KEY idx_driver_start (driver_id, started_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='司机在线区间（今日在线时长由此汇总）';

CREATE TABLE IF NOT EXISTS t_event_outbox
(
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id          VARCHAR(48)  NOT NULL COMMENT 'evt_ + ULID，消费端据此去重',
    destination       VARCHAR(16)  NOT NULL COMMENT 'NOTIFY / ORDER',
    event_type        VARCHAR(48)  NOT NULL COMMENT 'ORDER_PUSH / DRIVER_LOCATION / DISPATCH_NO_DRIVER ...',
    aggregate_id      VARCHAR(80)  NOT NULL COMMENT '如 order:10086',
    aggregate_version BIGINT       NULL COMMENT 'bizVersion，消费端拒绝旧事件覆盖新事实',
    payload           JSON         NOT NULL,
    status            VARCHAR(12)  NOT NULL DEFAULT 'NEW' COMMENT 'NEW/SENDING/SENT/FAILED/DEAD',
    retry_count       INT          NOT NULL DEFAULT 0,
    next_retry_at     DATETIME(3)  NOT NULL,
    locked_until      DATETIME(3)  NULL,
    last_error        VARCHAR(512) NULL,
    trace_id          CHAR(32)     NULL,
    created_at        DATETIME(3)  NOT NULL,
    sent_at           DATETIME(3)  NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_event (event_id),
    KEY idx_claim (status, next_retry_at),
    KEY idx_aggregate (aggregate_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='事务性发件箱：DB 提交与消息发送分离，由 OutboxRelay 重试';
