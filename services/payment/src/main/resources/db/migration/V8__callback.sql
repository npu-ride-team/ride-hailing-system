CREATE TABLE IF NOT EXISTS channel_callbacks (
    event_id VARBINARY(80) PRIMARY KEY,
    body_sha256 CHAR(64) NOT NULL,
    kind VARCHAR(12) NOT NULL,
    reference_id VARCHAR(36) NOT NULL,
    received_at TIMESTAMP(3) NOT NULL
);
