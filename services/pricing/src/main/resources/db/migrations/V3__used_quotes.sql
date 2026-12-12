CREATE TABLE IF NOT EXISTS pricing_order_binding (
  quote_id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL UNIQUE,
  FOREIGN KEY(quote_id) REFERENCES pricing_quote(id)
);
