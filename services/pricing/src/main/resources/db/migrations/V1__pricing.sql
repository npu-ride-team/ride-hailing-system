CREATE TABLE IF NOT EXISTS pricing_city (
  code VARCHAR(20) PRIMARY KEY, name VARCHAR(60) NOT NULL UNIQUE, enabled BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS pricing_rule (
  id VARCHAR(36) PRIMARY KEY, city_code VARCHAR(20) NOT NULL, vehicle_type VARCHAR(20) NOT NULL,
  rule_version INT NOT NULL, base_fen BIGINT NOT NULL, included_meters BIGINT NOT NULL,
  per_km_fen BIGINT NOT NULL, per_minute_fen BIGINT NOT NULL,
  UNIQUE(city_code, vehicle_type, rule_version),
  FOREIGN KEY(city_code) REFERENCES pricing_city(code)
);
CREATE TABLE IF NOT EXISTS pricing_quote (
  id VARCHAR(36) PRIMARY KEY, passenger_id BIGINT NOT NULL, route_id VARCHAR(120) NOT NULL,
  rule_id VARCHAR(36) NOT NULL, distance_meters BIGINT NOT NULL, duration_seconds BIGINT NOT NULL,
  base_fen BIGINT NOT NULL, distance_fen BIGINT NOT NULL, time_fen BIGINT NOT NULL, amount_fen BIGINT NOT NULL,
  expires_at BIGINT NOT NULL, FOREIGN KEY(rule_id) REFERENCES pricing_rule(id)
);
CREATE TABLE IF NOT EXISTS pricing_bill (
  id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL UNIQUE, quote_id VARCHAR(36) NOT NULL UNIQUE,
  measurement_ref VARCHAR(120) NOT NULL, distance_meters BIGINT NOT NULL, duration_seconds BIGINT NOT NULL,
  base_fen BIGINT NOT NULL, distance_fen BIGINT NOT NULL, time_fen BIGINT NOT NULL, amount_fen BIGINT NOT NULL,
  FOREIGN KEY(quote_id) REFERENCES pricing_quote(id)
);
CREATE TABLE IF NOT EXISTS pricing_booking_guard (
  quote_id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL UNIQUE, city_code VARCHAR(20) NOT NULL,
  FOREIGN KEY(quote_id) REFERENCES pricing_quote(id), FOREIGN KEY(city_code) REFERENCES pricing_city(code)
);
