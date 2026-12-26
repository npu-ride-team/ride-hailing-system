CREATE TABLE IF NOT EXISTS d_inbox (
  event_id VARCHAR(80) NOT NULL PRIMARY KEY,
  fact_kind VARCHAR(32) NOT NULL,
  fact_id VARCHAR(80) NOT NULL,
  payment_id VARCHAR(80) NOT NULL,
  order_id BIGINT NOT NULL,
  payload VARCHAR(2048) NOT NULL,
  state VARCHAR(10) NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  next_try TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE (fact_kind, fact_id),
  INDEX ix_pending (state, next_try)
);
