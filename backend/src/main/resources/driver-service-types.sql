-- 仅持久化司机主动勾选的较低服务档位；本级始终取车辆档案，历史司机默认不兼接。
CREATE TABLE IF NOT EXISTS driver_additional_services (
  driver_id BIGINT NOT NULL,
  plate_no VARCHAR(8) NOT NULL,
  vehicle_type VARCHAR(20) NOT NULL,
  service_type VARCHAR(20) NOT NULL,
  PRIMARY KEY (driver_id, service_type),
  FOREIGN KEY (driver_id) REFERENCES ride_users (id) ON DELETE CASCADE,
  CHECK (
    (
      vehicle_type = 'STANDARD'
      AND service_type = 'ECONOMY'
    )
    OR (
      vehicle_type = 'PREMIUM'
      AND service_type IN ('ECONOMY', 'STANDARD')
    )
  )
);
