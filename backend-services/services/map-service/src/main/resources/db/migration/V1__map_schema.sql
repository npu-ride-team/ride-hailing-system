-- map-service 初始结构
-- 路线缓存：同一 routeKey 复用同一条路线，保证"地图展示 / 报价 / 订单"用同一条路线（IF-04）。

CREATE TABLE IF NOT EXISTS t_route_cache
(
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    route_key        CHAR(64)        NOT NULL COMMENT 'sha256(起点|终点|策略|坐标系)，6 位小数归一',
    route_id         VARCHAR(40)     NOT NULL COMMENT 'ULID，对外暴露的路线标识',
    origin_lng       DECIMAL(10, 6)  NOT NULL,
    origin_lat       DECIMAL(10, 6)  NOT NULL,
    dest_lng         DECIMAL(10, 6)  NOT NULL,
    dest_lat         DECIMAL(10, 6)  NOT NULL,
    strategy         VARCHAR(16)     NULL,
    distance_meters  INT             NOT NULL COMMENT '高德返回的里程（米），不得为 0',
    duration_seconds INT             NOT NULL,
    polyline         MEDIUMTEXT      NOT NULL COMMENT 'JSON 数组 [[lng,lat],...]，已抽稀',
    provider         VARCHAR(16)     NOT NULL COMMENT 'AMAP / MOCK',
    created_at       DATETIME(3)     NOT NULL,
    expires_at       DATETIME(3)     NOT NULL,
    hit_count        INT             NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_route_key (route_key),
    UNIQUE KEY uk_route_id (route_id),
    KEY idx_expires (expires_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='路线缓存（C 独占写入）';
