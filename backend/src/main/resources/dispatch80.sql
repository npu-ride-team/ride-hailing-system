-- 计量锚点、服务器计时和最终轨迹事实。既有订单保留原始数据。
CREATE TABLE IF NOT EXISTS ride_trip_meter (
  order_id BIGINT PRIMARY KEY,
  driver_id BIGINT NOT NULL,
  rule_id BIGINT NOT NULL,
  start_seq BIGINT NOT NULL,
  start_lng DECIMAL(10, 6) NOT NULL,
  start_lat DECIMAL(10, 6) NOT NULL,
  started_ms BIGINT NOT NULL,
  ended_ms BIGINT,
  end_seq BIGINT,
  sample_count INT,
  distance_m BIGINT,
  duration_seconds BIGINT,
  amount DECIMAL(16, 2)
);

-- 与建单同事务写入。进程在派单前退出，重启后仍可按原单重试。
CREATE TABLE IF NOT EXISTS t_dispatch_recovery (
  order_id BIGINT PRIMARY KEY,
  retry_at BIGINT NOT NULL,
  until_ms BIGINT NOT NULL,
  INDEX due_dispatch (retry_at, until_ms)
);

CREATE TABLE IF NOT EXISTS t_driver_heartbeat (driver_id VARCHAR(64) PRIMARY KEY, seen_ms BIGINT NOT NULL);

CREATE TABLE IF NOT EXISTS ride_board_code (order_id BIGINT PRIMARY KEY, pin VARCHAR(4) NOT NULL, failures INT DEFAULT 0, verified_by BIGINT);

CREATE TABLE IF NOT EXISTS ride_share_link (order_id BIGINT PRIMARY KEY, secret VARCHAR(64) UNIQUE NOT NULL, until_ms BIGINT NOT NULL);

CREATE TABLE IF NOT EXISTS ride_driver_reviews (
  order_id BIGINT PRIMARY KEY,
  rating INT NOT NULL,
  comment_text VARCHAR(400) NOT NULL,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ride_reservation (
  quote_id VARCHAR(36) PRIMARY KEY,
  passenger_id BIGINT NOT NULL,
  due_ms BIGINT NOT NULL,
  origin_name VARCHAR(120),
  destination_name VARCHAR(120),
  city_code VARCHAR(20),
  vehicle VARCHAR(20),
  route_id VARCHAR(64),
  ceiling_amount DECIMAL(16, 2),
  use_pin BOOLEAN,
  state VARCHAR(16),
  order_id BIGINT,
  INDEX ride_res_due (state, due_ms),
  INDEX ride_res_owner (passenger_id, due_ms)
);

CREATE TABLE IF NOT EXISTS ride_meter_samples (
  order_id BIGINT NOT NULL,
  sample_bucket BIGINT NOT NULL,
  at_ms BIGINT NOT NULL,
  meters BIGINT NOT NULL,
  amount DECIMAL(16, 2) NOT NULL,
  PRIMARY KEY (order_id, sample_bucket)
);
