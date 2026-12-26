-- Additive and idempotent on existing unified H2 and MySQL databases.
CREATE TABLE IF NOT EXISTS ride_initial_content (content_key VARCHAR(48) PRIMARY KEY, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP);

CREATE TABLE IF NOT EXISTS fare_areas (
  city_code VARCHAR(20) PRIMARY KEY,
  lng DECIMAL(10, 6) NOT NULL,
  lat DECIMAL(10, 6) NOT NULL,
  radius_m INT NOT NULL,
  archived BOOLEAN NOT NULL DEFAULT FALSE,
  FOREIGN KEY (city_code) REFERENCES fare_cities (code) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_messages (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recipient BIGINT NOT NULL,
  topic VARCHAR(64) NOT NULL,
  content VARCHAR(1000) NOT NULL,
  order_id BIGINT,
  read_at TIMESTAMP NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (recipient) REFERENCES ride_users (id) ON DELETE CASCADE,
  INDEX idx_messages_owner (recipient, id)
);

CREATE TABLE IF NOT EXISTS ride_guides (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  category VARCHAR(32) NOT NULL,
  title VARCHAR(90) NOT NULL,
  content TEXT NOT NULL,
  published BOOLEAN NOT NULL DEFAULT FALSE,
  faq BOOLEAN NOT NULL DEFAULT FALSE,
  editor BIGINT NOT NULL,
  revision INT NOT NULL DEFAULT 1,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ride_places (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  owner_id BIGINT NOT NULL,
  label VARCHAR(18) NOT NULL,
  city_code VARCHAR(20) NOT NULL,
  address VARCHAR(120) NOT NULL,
  lng DECIMAL(10, 6) NOT NULL,
  lat DECIMAL(10, 6) NOT NULL,
  UNIQUE (owner_id, label),
  FOREIGN KEY (owner_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_parties (
  order_id BIGINT NOT NULL,
  party VARCHAR(12) NOT NULL,
  display_name VARCHAR(60) NOT NULL,
  plate_no VARCHAR(12),
  vehicle_type VARCHAR(20),
  vehicle_info VARCHAR(160),
  PRIMARY KEY (order_id, party),
  FOREIGN KEY (order_id) REFERENCES ride_orders (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_reviews (
  order_id BIGINT PRIMARY KEY,
  rating INT NOT NULL,
  comment_text VARCHAR(400) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (order_id) REFERENCES ride_orders (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_cases (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  order_id BIGINT NOT NULL,
  submitter BIGINT NOT NULL,
  category VARCHAR(20) NOT NULL,
  note VARCHAR(600) NOT NULL,
  state VARCHAR(24) NOT NULL,
  reviewer BIGINT,
  resolution VARCHAR(600),
  previous_amount DECIMAL(16, 2),
  revised_amount DECIMAL(16, 2),
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  closed_at TIMESTAMP NULL,
  FOREIGN KEY (order_id) REFERENCES ride_orders (id) ON DELETE CASCADE,
  INDEX idx_cases_state (state, id)
);

CREATE TABLE IF NOT EXISTS ride_audit (
  event_id BIGINT PRIMARY KEY,
  previous_state VARCHAR(30),
  current_state VARCHAR(30) NOT NULL,
  note VARCHAR(600),
  actor_name VARCHAR(60) NOT NULL,
  actor_role VARCHAR(20) NOT NULL,
  FOREIGN KEY (event_id) REFERENCES ride_events (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_chat (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  order_id BIGINT NOT NULL,
  sender BIGINT NOT NULL,
  content VARCHAR(300) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (order_id) REFERENCES ride_orders (id) ON DELETE CASCADE,
  INDEX idx_chat_order (order_id, id)
);

CREATE TABLE IF NOT EXISTS ride_support_ticket (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  owner_id BIGINT NOT NULL,
  owner_role VARCHAR(16) NOT NULL,
  order_id BIGINT,
  subject VARCHAR(120) NOT NULL,
  state VARCHAR(16) NOT NULL,
  updated_ms BIGINT NOT NULL,
  rating INT,
  INDEX idx_ticket_owner (owner_id, updated_ms),
  INDEX idx_ticket_queue (state, updated_ms)
);

CREATE TABLE IF NOT EXISTS ride_support_message (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ticket_id BIGINT NOT NULL,
  sender_id BIGINT NOT NULL,
  sender_role VARCHAR(16) NOT NULL,
  content VARCHAR(600) NOT NULL,
  sent_ms BIGINT NOT NULL,
  FOREIGN KEY (ticket_id) REFERENCES ride_support_ticket (id) ON DELETE CASCADE,
  INDEX idx_support_message (ticket_id, id)
);
