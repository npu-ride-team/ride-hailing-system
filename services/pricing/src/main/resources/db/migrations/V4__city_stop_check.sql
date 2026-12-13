CREATE TABLE IF NOT EXISTS pricing_city_stop_check (
  city_code VARCHAR(20) PRIMARY KEY,
  token VARCHAR(36) NOT NULL,
  expires_at TIMESTAMP(3) NOT NULL,
  FOREIGN KEY (city_code) REFERENCES pricing_city(code)
);
