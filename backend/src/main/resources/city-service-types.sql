-- 历史城市沿用已发布的车型，只有显式停用时才有记录。价格与账单历史不变。
CREATE TABLE IF NOT EXISTS fare_paused_services (
    city_code VARCHAR(20) NOT NULL,
    vehicle_type VARCHAR(20) NOT NULL,
    paused_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (city_code, vehicle_type),
    FOREIGN KEY (city_code) REFERENCES fare_cities(code) ON DELETE CASCADE
);
