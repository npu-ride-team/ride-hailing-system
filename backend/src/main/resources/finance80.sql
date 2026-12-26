-- 一对一扩展表保留已有支付、提现与退款，首次补查时补录旧的挂起记录。
CREATE TABLE IF NOT EXISTS money_payment_checks (
  payment_id VARCHAR(36) PRIMARY KEY,
  attempts INT NOT NULL DEFAULT 0,
  last_checked TIMESTAMP NULL,
  escalated BOOLEAN NOT NULL DEFAULT FALSE,
  reviewer_id BIGINT,
  reviewed_at TIMESTAMP NULL,
  note VARCHAR(200),
  FOREIGN KEY (payment_id) REFERENCES money_payments (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS money_refund_reviews (
  refund_id VARCHAR(36) PRIMARY KEY,
  responsibility VARCHAR(16) NOT NULL DEFAULT 'UNASSIGNED',
  attempts INT NOT NULL DEFAULT 0,
  last_checked TIMESTAMP NULL,
  escalated BOOLEAN NOT NULL DEFAULT FALSE,
  reviewer_id BIGINT,
  reviewed_at TIMESTAMP NULL,
  note VARCHAR(200),
  FOREIGN KEY (refund_id) REFERENCES money_refunds (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS money_withdrawal_reviews (
  withdrawal_id VARCHAR(36) PRIMARY KEY,
  expected_at TIMESTAMP NOT NULL,
  reviewed_at TIMESTAMP NULL,
  reason VARCHAR(200),
  FOREIGN KEY (withdrawal_id) REFERENCES money_withdrawals (id) ON DELETE CASCADE
);

-- 费率单位为百分数。旧订单不补快照，继续按原有全额入账规则处理。
CREATE TABLE IF NOT EXISTS money_split_rates (
  city_code VARCHAR(20) NOT NULL,
  vehicle_type VARCHAR(20) NOT NULL,
  platform_rate DECIMAL(5, 2) NOT NULL CHECK (platform_rate BETWEEN 0 AND 100),
  actor_id BIGINT NOT NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (city_code, vehicle_type),
  FOREIGN KEY (city_code) REFERENCES fare_cities (code) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS money_order_splits (
  order_id BIGINT PRIMARY KEY,
  city_code VARCHAR(20) NOT NULL,
  vehicle_type VARCHAR(20) NOT NULL,
  platform_rate DECIMAL(5, 2) NOT NULL CHECK (platform_rate BETWEEN 0 AND 100),
  FOREIGN KEY (order_id) REFERENCES ride_orders (id) ON DELETE CASCADE
);

-- 收入和冲回分别以支付号和退款号唯一记账，金额均为正向数值，净额为两表之差。
CREATE TABLE IF NOT EXISTS money_payment_splits (
  payment_id VARCHAR(36) PRIMARY KEY,
  platform_rate DECIMAL(5, 2) NOT NULL CHECK (platform_rate BETWEEN 0 AND 100),
  platform_amount DECIMAL(16, 2) NOT NULL CHECK (platform_amount >= 0),
  driver_amount DECIMAL(16, 2) NOT NULL CHECK (driver_amount >= 0),
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (payment_id) REFERENCES money_payments (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS money_refund_splits (
  refund_id VARCHAR(36) PRIMARY KEY,
  platform_amount DECIMAL(16, 2) NOT NULL CHECK (platform_amount >= 0),
  driver_amount DECIMAL(16, 2) NOT NULL CHECK (driver_amount >= 0),
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (refund_id) REFERENCES money_refunds (id) ON DELETE CASCADE
);

-- 已支付但订单仍待支付时独立轮转，不覆盖支付结果复核人的记录。
CREATE TABLE IF NOT EXISTS money_payment_sync_retries (
  payment_id VARCHAR(36) PRIMARY KEY,
  attempts INT NOT NULL DEFAULT 0,
  next_check TIMESTAMP(3) NULL,
  alerted BOOLEAN NOT NULL DEFAULT FALSE,
  FOREIGN KEY (payment_id) REFERENCES money_payments (id) ON DELETE CASCADE
);
