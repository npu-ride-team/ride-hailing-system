CREATE TABLE IF NOT EXISTS wallets (
  owner_id BIGINT PRIMARY KEY, balance_fen BIGINT NOT NULL DEFAULT 0 CHECK(balance_fen>=0),
  default_channel VARCHAR(20) NOT NULL DEFAULT 'ALIPAY', account_label VARCHAR(80)
);
CREATE TABLE IF NOT EXISTS entries (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, owner_id BIGINT NOT NULL, delta_fen BIGINT NOT NULL,
  kind VARCHAR(32) NOT NULL, reference_id VARCHAR(36) NOT NULL, created_at TIMESTAMP(3) NOT NULL,
  UNIQUE(owner_id,kind,reference_id), FOREIGN KEY(owner_id) REFERENCES wallets(owner_id)
);
CREATE TABLE IF NOT EXISTS order_locks (order_id BIGINT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS payments (
  id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL, bill_id VARCHAR(80) NOT NULL,
  passenger_id BIGINT NOT NULL, driver_id BIGINT NOT NULL, amount_fen BIGINT NOT NULL,
  channel VARCHAR(20) NOT NULL, outcome VARCHAR(16) NOT NULL, status VARCHAR(16) NOT NULL,
  request_key VARCHAR(80) NOT NULL, created_at TIMESTAMP(3) NOT NULL,
  UNIQUE(order_id,request_key)
);
CREATE TABLE IF NOT EXISTS refunds (
  id VARCHAR(36) PRIMARY KEY, payment_id VARCHAR(36) NOT NULL, order_id BIGINT NOT NULL,
  amount_fen BIGINT NOT NULL, reason VARCHAR(200) NOT NULL, actor_id BIGINT NOT NULL, settled_at TIMESTAMP(3) NULL,
  status VARCHAR(16) NOT NULL, request_key VARCHAR(80) NOT NULL, created_at TIMESTAMP(3) NOT NULL,
  UNIQUE(order_id,request_key), FOREIGN KEY(payment_id) REFERENCES payments(id)
);
CREATE TABLE IF NOT EXISTS withdrawals (
  id VARCHAR(36) PRIMARY KEY, owner_id BIGINT NOT NULL, amount_fen BIGINT NOT NULL,
  account_label VARCHAR(80) NOT NULL, status VARCHAR(16) NOT NULL, request_key VARCHAR(80) NOT NULL,
  created_at TIMESTAMP(3) NOT NULL, UNIQUE(owner_id,request_key)
);
CREATE TABLE IF NOT EXISTS topups (
  id VARCHAR(36) PRIMARY KEY, owner_id BIGINT NOT NULL, amount_fen BIGINT NOT NULL, actor_id BIGINT NOT NULL,
  request_key VARCHAR(80) NOT NULL, UNIQUE(owner_id,request_key)
);
