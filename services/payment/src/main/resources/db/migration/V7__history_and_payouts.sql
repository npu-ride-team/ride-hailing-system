CREATE TABLE IF NOT EXISTS fund_audit (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  operation VARCHAR(32) NOT NULL,
  reference_id VARCHAR(80) NOT NULL,
  actor_id BIGINT,
  source VARCHAR(24) NOT NULL,
  from_status VARCHAR(32),
  to_status VARCHAR(32) NOT NULL,
  amount_fen BIGINT,
  created_at TIMESTAMP(3) NOT NULL,
  INDEX ix_audit_reference (reference_id, id)
);

CREATE TABLE IF NOT EXISTS payout_sagas (
  withdrawal_id VARCHAR(36) PRIMARY KEY,
  state VARCHAR(20) NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  next_attempt TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  FOREIGN KEY (withdrawal_id) REFERENCES withdrawals(id),
  INDEX ix_payout_due (state, next_attempt)
);
