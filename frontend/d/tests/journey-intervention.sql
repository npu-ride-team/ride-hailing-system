-- 仅供 journey-intervention-flow.mjs 的 H2 内存库。JVM 与轨迹时间统一按 UTC 写入。
SET
  @ongoing = DATEADD ('SECOND', -180, CAST(CURRENT_TIMESTAMP AS TIMESTAMP(0)));

SET
  @legacy = DATEADD ('MINUTE', -30, @ongoing);

INSERT INTO
  ride_users (id, username, password_hash, role, approved)
VALUES
  (101, 'fixture_rider', 'disabled', 'PASSENGER', TRUE),
  (102, 'fixture_driver', 'disabled', 'DRIVER', TRUE);

INSERT INTO
  fare_cities (code, name, enabled)
VALUES
  ('XIAN', '西安', TRUE);

INSERT INTO
  fare_rules (id, city_code, vehicle_type, version, base_amount, included_km, per_km, per_minute)
VALUES
  (1, 'XIAN', 'ECONOMY', 1, 10, 3, 2, 0.50);

INSERT INTO
  fare_quotes (id, owner_id, rule_id, route_id, distance_km, duration_minutes, amount, created_at, expires_at)
VALUES
  (
    'ongoing',
    101,
    1,
    'route-active',
    4,
    12,
    18,
    DATEADD ('MINUTE', -5, @ongoing),
    DATEADD ('MINUTE', 10, @ongoing)
  ),
  (
    'legacy',
    101,
    1,
    'route-legacy',
    1,
    6,
    13,
    DATEADD ('MINUTE', -5, @legacy),
    DATEADD ('MINUTE', 10, @legacy)
  );

INSERT INTO
  ride_orders (
    id,
    passenger_id,
    driver_id,
    city,
    origin_name,
    destination_name,
    distance_km,
    amount,
    status,
    origin_lng,
    origin_lat,
    dest_lng,
    dest_lat,
    version,
    created_at,
    updated_at
  )
VALUES
  (
    801,
    101,
    102,
    '西安',
    '钟楼北口',
    '大雁塔北广场',
    4,
    18,
    'IN_PROGRESS',
    108.94,
    34.26,
    108.96,
    34.22,
    5,
    DATEADD ('MINUTE', -4, @ongoing),
    @ongoing
  ),
  (
    802,
    101,
    102,
    '西安',
    '南门地铁站',
    '钟楼北口',
    1,
    13,
    'FINISHED',
    108.94,
    34.25,
    108.94,
    34.26,
    6,
    DATEADD ('MINUTE', -4, @legacy),
    DATEADD ('SECOND', 120, @legacy)
  );

INSERT INTO
  fare_order_quotes (order_id, quote_id)
VALUES
  (801, 'ongoing'),
  (802, 'legacy');

INSERT INTO
  ride_events (order_id, actor_id, action, created_at)
VALUES
  (802, 102, 'start', @legacy),
  (802, 102, 'finish', DATEADD ('SECOND', 120, @legacy)),
  (801, 102, 'start', @ongoing);

-- 已送达的历史单只有上下车事件和两次定位，没有计量记录或账单。行驶中的单已有上车锚点。
INSERT INTO
  t_driver_location (driver_id, seq, order_id, city_code, lng, lat, accuracy_m, collected_at, received_at)
VALUES
  (
    '102',
    1,
    '802',
    'XIAN',
    108.94,
    34.25,
    5,
    DATEADD ('SECOND', 1, @legacy),
    DATEADD ('SECOND', 1, @legacy)
  ),
  (
    '102',
    2,
    '802',
    'XIAN',
    108.94,
    34.26,
    5,
    DATEADD ('SECOND', 119, @legacy),
    DATEADD ('SECOND', 119, @legacy)
  ),
  ('102', 3, '801', 'XIAN', 108.94, 34.26, 5, @ongoing, @ongoing),
  (
    '102',
    4,
    '801',
    'XIAN',
    108.94,
    34.255,
    5,
    DATEADD ('SECOND', 60, @ongoing),
    DATEADD ('SECOND', 60, @ongoing)
  );

INSERT INTO
  ride_trip_meter (order_id, driver_id, rule_id, start_seq, start_lng, start_lat, started_ms)
VALUES
  (801, 102, 1, 3, 108.94, 34.26, DATEDIFF('MILLISECOND', TIMESTAMP '1970-01-01 00:00:00', @ongoing));

INSERT INTO
  t_driver_work_status (driver_id, work_status, current_order_id, created_at, updated_at)
VALUES
  ('102', 'BUSY', '801', @ongoing, @ongoing);
