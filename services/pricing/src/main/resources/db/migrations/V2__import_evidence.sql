CREATE TABLE IF NOT EXISTS pricing_import_evidence (
  doc_kind VARCHAR(8) NOT NULL, doc_id VARCHAR(36) NOT NULL,
  distance_km DECIMAL(10,2) NOT NULL, duration_minutes DECIMAL(10,2) NOT NULL, created_epoch_ms BIGINT NOT NULL,
  PRIMARY KEY(doc_kind,doc_id)
);
