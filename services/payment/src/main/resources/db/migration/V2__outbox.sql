CREATE TABLE IF NOT EXISTS fund_events (
  event_id VARCHAR(36) PRIMARY KEY, event_type VARCHAR(32) NOT NULL, order_id BIGINT NOT NULL,
  payment_id VARCHAR(36) NOT NULL, refund_id VARCHAR(36), amount_fen BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL, attempts INT NOT NULL DEFAULT 0, state VARCHAR(12) NOT NULL,
  next_attempt TIMESTAMP(3) NOT NULL, last_error VARCHAR(100), INDEX fund_events_due(state,next_attempt)
);
