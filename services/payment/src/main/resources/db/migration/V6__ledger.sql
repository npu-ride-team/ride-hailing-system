CREATE TABLE IF NOT EXISTS fund_journal (
  owner_id BIGINT NOT NULL,
  kind VARCHAR(32) NOT NULL,
  reference_id VARCHAR(36) NOT NULL,
  debit_account VARCHAR(16) NOT NULL,
  credit_account VARCHAR(16) NOT NULL,
  amount_fen BIGINT NOT NULL CHECK (amount_fen > 0),
  created_at TIMESTAMP(3) NOT NULL,
  PRIMARY KEY (owner_id, kind, reference_id),
  FOREIGN KEY (owner_id) REFERENCES wallets(owner_id),
  CHECK (debit_account <> credit_account)
);

CREATE TABLE IF NOT EXISTS fund_holds (
  owner_id BIGINT NOT NULL,
  kind VARCHAR(32) NOT NULL CHECK (kind IN ('PAYMENT_DEBIT','REFUND_HOLD','WITHDRAW_HOLD')),
  reference_id VARCHAR(36) NOT NULL,
  amount_fen BIGINT NOT NULL CHECK (amount_fen > 0),
  status VARCHAR(12) NOT NULL CHECK (status IN ('HELD','CAPTURED','RELEASED')),
  created_at TIMESTAMP(3) NOT NULL,
  PRIMARY KEY (owner_id, kind, reference_id),
  FOREIGN KEY (owner_id) REFERENCES wallets(owner_id),
  INDEX ix_holds_owner_status (owner_id, status, kind)
);
