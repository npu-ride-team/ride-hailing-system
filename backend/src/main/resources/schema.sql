CREATE TABLE IF NOT EXISTS ride_users (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 username VARCHAR(40) NOT NULL UNIQUE,
 password_hash VARCHAR(100) NOT NULL,
 role VARCHAR(20) NOT NULL,
 online BOOLEAN NOT NULL DEFAULT FALSE,
 approved BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE IF NOT EXISTS ride_orders (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 passenger_id BIGINT NOT NULL,
 driver_id BIGINT,
 city VARCHAR(40) NOT NULL,
 origin_name VARCHAR(120) NOT NULL,
 destination_name VARCHAR(120) NOT NULL,
 distance_km DECIMAL(8,2) NOT NULL,
 amount DECIMAL(8,2) NOT NULL,
 status VARCHAR(30) NOT NULL,
 origin_lng DECIMAL(10,6),
 origin_lat DECIMAL(10,6),
 dest_lng DECIMAL(10,6),
 dest_lat DECIMAL(10,6),
 version INT NOT NULL DEFAULT 0,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY (passenger_id) REFERENCES ride_users(id),
 FOREIGN KEY (driver_id) REFERENCES ride_users(id)
);
CREATE TABLE IF NOT EXISTS ride_events (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 order_id BIGINT NOT NULL,
 actor_id BIGINT NOT NULL,
 action VARCHAR(30) NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY (order_id) REFERENCES ride_orders(id)
);

-- D1/D2 additive schema: immutable price versions and quote/bill snapshots.
CREATE TABLE IF NOT EXISTS fare_cities (
 code VARCHAR(20) PRIMARY KEY, name VARCHAR(40) NOT NULL UNIQUE, enabled BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS fare_rules (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, city_code VARCHAR(20) NOT NULL,
 vehicle_type VARCHAR(20) NOT NULL, version INT NOT NULL,
 base_amount DECIMAL(12,2) NOT NULL, included_km DECIMAL(10,2) NOT NULL,
 per_km DECIMAL(12,2) NOT NULL, per_minute DECIMAL(12,2) NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(city_code,vehicle_type,version), FOREIGN KEY(city_code) REFERENCES fare_cities(code)
);
CREATE TABLE IF NOT EXISTS fare_quotes (
 id VARCHAR(36) PRIMARY KEY, owner_id BIGINT NOT NULL, rule_id BIGINT NOT NULL,
 route_id VARCHAR(120) NOT NULL, distance_km DECIMAL(10,2) NOT NULL,
 duration_minutes DECIMAL(10,2) NOT NULL, amount DECIMAL(16,2) NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, expires_at TIMESTAMP NOT NULL,
 FOREIGN KEY(owner_id) REFERENCES ride_users(id), FOREIGN KEY(rule_id) REFERENCES fare_rules(id)
);
CREATE TABLE IF NOT EXISTS fare_bills (
 id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL UNIQUE, quote_id VARCHAR(36) NOT NULL UNIQUE,
 rule_id BIGINT NOT NULL, distance_km DECIMAL(10,2) NOT NULL,
 duration_minutes DECIMAL(10,2) NOT NULL, amount DECIMAL(16,2) NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(order_id) REFERENCES ride_orders(id), FOREIGN KEY(quote_id) REFERENCES fare_quotes(id),
 FOREIGN KEY(rule_id) REFERENCES fare_rules(id)
);
CREATE TABLE IF NOT EXISTS fare_order_quotes (
 order_id BIGINT PRIMARY KEY, quote_id VARCHAR(36) NOT NULL UNIQUE,
 FOREIGN KEY(order_id) REFERENCES ride_orders(id), FOREIGN KEY(quote_id) REFERENCES fare_quotes(id)
);
CREATE TABLE IF NOT EXISTS money_wallets (
 owner_id BIGINT PRIMARY KEY, balance DECIMAL(16,2) NOT NULL DEFAULT 0,
 default_channel VARCHAR(20) NOT NULL DEFAULT 'ALIPAY',
 FOREIGN KEY(owner_id) REFERENCES ride_users(id), CHECK(balance>=0)
);
CREATE TABLE IF NOT EXISTS money_ledger (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, owner_id BIGINT NOT NULL, delta DECIMAL(16,2) NOT NULL,
 kind VARCHAR(30) NOT NULL, reference_id VARCHAR(36) NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(owner_id,kind,reference_id), FOREIGN KEY(owner_id) REFERENCES ride_users(id)
);
CREATE TABLE IF NOT EXISTS money_payments (
 id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL, bill_id VARCHAR(36) NOT NULL,
 passenger_id BIGINT NOT NULL, driver_id BIGINT NOT NULL, amount DECIMAL(16,2) NOT NULL,
 channel VARCHAR(20) NOT NULL, status VARCHAR(20) NOT NULL, request_key VARCHAR(80) NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(order_id,request_key), FOREIGN KEY(order_id) REFERENCES ride_orders(id), FOREIGN KEY(bill_id) REFERENCES fare_bills(id),
 FOREIGN KEY(passenger_id) REFERENCES ride_users(id), FOREIGN KEY(driver_id) REFERENCES ride_users(id)
);
CREATE TABLE IF NOT EXISTS money_topups (
 id VARCHAR(36) PRIMARY KEY, owner_id BIGINT NOT NULL, amount DECIMAL(16,2) NOT NULL,
 request_key VARCHAR(80) NOT NULL, actor_id BIGINT NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, UNIQUE(owner_id,request_key),
 FOREIGN KEY(owner_id) REFERENCES ride_users(id), FOREIGN KEY(actor_id) REFERENCES ride_users(id)
);
CREATE TABLE IF NOT EXISTS money_withdrawals (
 id VARCHAR(36) PRIMARY KEY, owner_id BIGINT NOT NULL, amount DECIMAL(16,2) NOT NULL,
 account_label VARCHAR(80) NOT NULL, status VARCHAR(20) NOT NULL, request_key VARCHAR(80) NOT NULL,
 reviewer_id BIGINT, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(owner_id,request_key), FOREIGN KEY(owner_id) REFERENCES ride_users(id), FOREIGN KEY(reviewer_id) REFERENCES ride_users(id)
);
CREATE TABLE IF NOT EXISTS money_refunds (
 id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL, payment_id VARCHAR(36) NOT NULL,
 amount DECIMAL(16,2) NOT NULL, status VARCHAR(20) NOT NULL, request_key VARCHAR(80) NOT NULL,
 reason VARCHAR(200) NOT NULL, actor_id BIGINT NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(order_id,request_key), FOREIGN KEY(order_id) REFERENCES ride_orders(id),
 FOREIGN KEY(payment_id) REFERENCES money_payments(id), FOREIGN KEY(actor_id) REFERENCES ride_users(id)
);

-- A: reference the existing order and D's immutable quote. No duplicate order state.
CREATE TABLE IF NOT EXISTS ride_booking (
 order_id BIGINT PRIMARY KEY, passenger_id BIGINT NOT NULL, request_key VARCHAR(80) NOT NULL,
 quote_id VARCHAR(36) NOT NULL UNIQUE, distance_meters INT NOT NULL, duration_seconds INT NOT NULL,
 UNIQUE(passenger_id,request_key), FOREIGN KEY(order_id) REFERENCES ride_orders(id)
);
CREATE TABLE IF NOT EXISTS ride_cancellation (
 order_id BIGINT PRIMARY KEY, actor_role VARCHAR(20) NOT NULL, prior_status VARCHAR(30) NOT NULL,
 reason VARCHAR(200) NOT NULL, trace_id VARCHAR(80), FOREIGN KEY(order_id) REFERENCES ride_orders(id)
);
CREATE TABLE IF NOT EXISTS ride_refund_receipt (
 refund_id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL, FOREIGN KEY(order_id) REFERENCES ride_orders(id)
);
