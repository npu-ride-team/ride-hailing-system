CREATE TABLE IF NOT EXISTS pricing_policy (
  id VARCHAR(36) PRIMARY KEY,
  city_code VARCHAR(20) NOT NULL, vehicle_type VARCHAR(20) NOT NULL,
  base_fen BIGINT NOT NULL, included_meters BIGINT NOT NULL,
  per_km_fen BIGINT NOT NULL, per_minute_fen BIGINT NOT NULL,
  night_start INT NOT NULL, night_end INT NOT NULL, night_fen BIGINT NOT NULL,
  holiday_dates VARCHAR(768) NOT NULL, holiday_fen BIGINT NOT NULL,
  effective_at BIGINT, state VARCHAR(12) NOT NULL,
  created_by BIGINT NOT NULL, created_at BIGINT NOT NULL,
  approved_by BIGINT, approved_at BIGINT, published_by BIGINT, published_at BIGINT,
  withdrawn_by BIGINT, withdrawn_at BIGINT,
  FOREIGN KEY(city_code) REFERENCES pricing_city(code),
  INDEX policy_timeline (city_code, vehicle_type, created_at)
);

CREATE TABLE IF NOT EXISTS pricing_quote_supplement (
  quote_id VARCHAR(36) PRIMARY KEY, priced_at BIGINT NOT NULL,
  night_fen BIGINT NOT NULL, holiday_fen BIGINT NOT NULL,
  FOREIGN KEY(quote_id) REFERENCES pricing_quote(id)
);
