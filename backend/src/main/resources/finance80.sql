-- 一对一扩展表保留已有支付、提现与退款，首次补查时补录旧的挂起记录。
CREATE TABLE IF NOT EXISTS money_payment_checks (
 payment_id VARCHAR(36) PRIMARY KEY,
 attempts INT NOT NULL DEFAULT 0, last_checked TIMESTAMP NULL, escalated BOOLEAN NOT NULL DEFAULT FALSE,
 reviewer_id BIGINT, reviewed_at TIMESTAMP NULL, note VARCHAR(200),
 FOREIGN KEY(payment_id) REFERENCES money_payments(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS money_refund_reviews (
 refund_id VARCHAR(36) PRIMARY KEY,
 responsibility VARCHAR(16) NOT NULL DEFAULT 'UNASSIGNED',
 attempts INT NOT NULL DEFAULT 0, last_checked TIMESTAMP NULL, escalated BOOLEAN NOT NULL DEFAULT FALSE,
 reviewer_id BIGINT, reviewed_at TIMESTAMP NULL, note VARCHAR(200),
 FOREIGN KEY(refund_id) REFERENCES money_refunds(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS money_withdrawal_reviews (
 withdrawal_id VARCHAR(36) PRIMARY KEY,
 expected_at TIMESTAMP NOT NULL, reviewed_at TIMESTAMP NULL, reason VARCHAR(200),
 FOREIGN KEY(withdrawal_id) REFERENCES money_withdrawals(id) ON DELETE CASCADE
);
