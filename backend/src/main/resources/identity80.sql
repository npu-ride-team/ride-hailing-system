CREATE TABLE IF NOT EXISTS ride_privacy (
  user_id BIGINT PRIMARY KEY,
  visible_avatar BOOLEAN NOT NULL,
  banners BOOLEAN NOT NULL,
  personalized BOOLEAN NOT NULL,
  greetings BOOLEAN NOT NULL,
  FOREIGN KEY (user_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_contacts (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  contact_name VARCHAR(30) NOT NULL,
  phone VARCHAR(11) NOT NULL,
  UNIQUE (user_id, phone),
  FOREIGN KEY (user_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_login_events (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  device VARCHAR(64) NOT NULL,
  logged_at TIMESTAMP NOT NULL,
  FOREIGN KEY (user_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_personal (
  user_id BIGINT PRIMARY KEY,
  gender VARCHAR(12),
  birthday DATE,
  home_city VARCHAR(20),
  signature VARCHAR(50),
  car_type VARCHAR(20),
  wishes VARCHAR(100),
  voice_alert BOOLEAN NOT NULL DEFAULT FALSE,
  route_mode VARCHAR(10),
  order_sort VARCHAR(12),
  sound_alert BOOLEAN NOT NULL DEFAULT FALSE,
  FOREIGN KEY (user_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_order_wishes (
  order_id BIGINT PRIMARY KEY,
  wishes VARCHAR(100) NOT NULL,
  FOREIGN KEY (order_id) REFERENCES ride_orders (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_place_priority (
  place_id BIGINT PRIMARY KEY,
  priority INT NOT NULL,
  FOREIGN KEY (place_id) REFERENCES ride_places (id) ON DELETE CASCADE
);

-- 身份、资质及车辆档案按业务键扩展，保留已有用户和司机绑定。
CREATE TABLE IF NOT EXISTS ride_identity (
  user_id BIGINT PRIMARY KEY,
  phone VARCHAR(11) UNIQUE,
  real_name VARCHAR(40),
  email VARCHAR(120),
  avatar_id VARCHAR(36),
  registered_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  has_password BOOLEAN NOT NULL DEFAULT TRUE,
  FOREIGN KEY (user_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_images (
  id VARCHAR(36) PRIMARY KEY,
  owner_id BIGINT NOT NULL,
  purpose VARCHAR(30) NOT NULL,
  photo MEDIUMBLOB NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (owner_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS driver_applications (
  driver_id BIGINT PRIMARY KEY,
  application_id VARCHAR(36),
  real_name VARCHAR(40) NOT NULL,
  identity_number VARBINARY(160) NOT NULL,
  licence_number VARBINARY(160) NOT NULL,
  registration_number VARBINARY(160) NOT NULL,
  identity_expiry DATE NOT NULL,
  licence_expiry DATE NOT NULL,
  registration_expiry DATE NOT NULL,
  plate_no VARCHAR(10) NOT NULL,
  vehicle_type VARCHAR(20) NOT NULL,
  city_code VARCHAR(20) NOT NULL,
  brand VARCHAR(40) NOT NULL,
  model VARCHAR(60) NOT NULL,
  color VARCHAR(30) NOT NULL,
  state VARCHAR(16) NOT NULL,
  feedback VARCHAR(240),
  submitted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  reviewed_at TIMESTAMP,
  reviewer BIGINT,
  FOREIGN KEY (driver_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS driver_reviews (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  driver_id BIGINT NOT NULL,
  reviewer BIGINT,
  state VARCHAR(16) NOT NULL,
  feedback VARCHAR(240),
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (driver_id) REFERENCES ride_users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS ride_vehicles (
  plate_no VARCHAR(10) PRIMARY KEY,
  vehicle_type VARCHAR(20) NOT NULL,
  city_code VARCHAR(20) NOT NULL,
  brand VARCHAR(40) NOT NULL,
  model VARCHAR(60) NOT NULL,
  color VARCHAR(30) NOT NULL,
  archived BOOLEAN NOT NULL DEFAULT FALSE,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ride_vehicle_changes (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  plate_no VARCHAR(10) NOT NULL,
  actor_id BIGINT,
  action_type VARCHAR(16) NOT NULL,
  details VARCHAR(400) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ride_simulations (order_id BIGINT PRIMARY KEY, FOREIGN KEY (order_id) REFERENCES ride_orders (id) ON DELETE CASCADE);

CREATE TABLE IF NOT EXISTS ride_style (
  user_id BIGINT PRIMARY KEY,
  theme VARCHAR(12) NOT NULL,
  outfit VARCHAR(12) NOT NULL,
  hat VARCHAR(12) NOT NULL,
  motion BOOLEAN NOT NULL,
  size_mode VARCHAR(12) NOT NULL,
  hints VARCHAR(12) NOT NULL,
  medal VARCHAR(20) NOT NULL,
  FOREIGN KEY (user_id) REFERENCES ride_users (id) ON DELETE CASCADE
);
