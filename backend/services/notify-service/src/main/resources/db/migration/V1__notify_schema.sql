-- notify-service 初始结构
-- 事件表用于幂等去重与事后补查；投递表记录每个目标的投递结果（在线/离线/失败）。

CREATE TABLE IF NOT EXISTS t_notify_event
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id    VARCHAR(48)     NOT NULL COMMENT 'evt_ + ULID，生产端生成，重试复用',
    event_type  VARCHAR(48)     NOT NULL COMMENT 'ORDER_PUSH / ORDER_STATUS / DRIVER_LOCATION / PAY_REQUEST / PAY_RESULT',
    order_id    VARCHAR(64)     NULL,
    biz_version BIGINT          NULL COMMENT '业务版本，客户端据此拒绝旧事件',
    producer    VARCHAR(32)     NOT NULL COMMENT 'dispatch-service / order-service / payment-service',
    payload     JSON            NOT NULL,
    occurred_at DATETIME(3)     NOT NULL,
    created_at  DATETIME(3)     NOT NULL,
    expires_at  DATETIME(3)     NOT NULL COMMENT '默认 7 天后可清理',
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_id (event_id),
    KEY idx_order (order_id, occurred_at),
    KEY idx_expires (expires_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='推送事件（幂等键 + 补查依据）';

CREATE TABLE IF NOT EXISTS t_notify_delivery
(
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id       VARCHAR(48)     NOT NULL,
    target_user_id VARCHAR(64)     NOT NULL,
    target_role    VARCHAR(16)     NOT NULL,
    status         VARCHAR(12)     NOT NULL COMMENT 'PENDING / SENT / OFFLINE / FAILED',
    attempts       INT             NOT NULL DEFAULT 0,
    last_error     VARCHAR(256)    NULL,
    sent_at        DATETIME(3)     NULL,
    created_at     DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_target (event_id, target_user_id, target_role),
    KEY idx_user (target_user_id, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='投递记录（离线不重试，客户端重连后补查）';
