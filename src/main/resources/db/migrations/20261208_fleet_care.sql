-- Apply once to the schema through 20261203, with application writers stopped.
-- Legacy repairs, fuel, certificates, and reminders have no rows in the deployment database.
-- Abort before changing persistent tables if any unexpected history needs a separate data mapping.
CREATE TEMPORARY TABLE fleet_care_migration_guard (
    compatible TINYINT NOT NULL,
    CHECK (compatible = 1)
);
INSERT INTO fleet_care_migration_guard (compatible)
SELECT NOT (
    EXISTS(SELECT 1 FROM vehicle_repair) OR EXISTS(SELECT 1 FROM vehicle_repair_event)
    OR EXISTS(SELECT 1 FROM fuel_record) OR EXISTS(SELECT 1 FROM fuel_record_revision)
    OR EXISTS(SELECT 1 FROM operation_certificate) OR EXISTS(SELECT 1 FROM operation_reminder)
    OR EXISTS(SELECT 1 FROM vehicle_maintenance_plan WHERE enabled=1 GROUP BY vehicle_id HAVING COUNT(*) > 1)
);
DROP TEMPORARY TABLE fleet_care_migration_guard;

ALTER TABLE vehicle
    ADD COLUMN gps_total_km DECIMAL(20,9) NOT NULL DEFAULT 0,
    ADD COLUMN gps_last_telemetry_id BIGINT NULL;

-- The first accepted sample after deployment initializes the pointer without adding distance.
DELETE FROM vehicle_maintenance_plan WHERE enabled=0;
ALTER TABLE vehicle_maintenance_plan
    ADD COLUMN baseline_on DATE NULL,
    ADD COLUMN baseline_km DECIMAL(20,9) NOT NULL DEFAULT 0;
UPDATE vehicle_maintenance_plan
    SET baseline_on=COALESCE(last_service_date, DATE_SUB(next_date, INTERVAL interval_days DAY),
        DATE(UTC_TIMESTAMP() + INTERVAL 8 HOUR));
ALTER TABLE vehicle_maintenance_plan
    DROP COLUMN name, DROP COLUMN next_date, DROP COLUMN next_odometer_km,
    DROP COLUMN last_service_date, DROP COLUMN last_service_odometer_km, DROP COLUMN enabled,
    DROP INDEX idx_maintenance_vehicle,
    MODIFY COLUMN interval_km DECIMAL(18,6) NULL,
    MODIFY COLUMN baseline_on DATE NOT NULL,
    ALTER COLUMN baseline_km DROP DEFAULT,
    ADD UNIQUE KEY uk_maintenance_vehicle (vehicle_id),
    ADD CONSTRAINT chk_maintenance_intervals CHECK (
        (interval_days IS NOT NULL OR interval_km IS NOT NULL)
        AND (interval_days IS NULL OR interval_days > 0)
        AND (interval_km IS NULL OR interval_km > 0)
    );

DROP TABLE vehicle_odometer, vehicle_repair_event, fuel_record_revision,
    vehicle_repair, fuel_record, operation_reminder;
ALTER TABLE operation_certificate DROP COLUMN version;

CREATE TABLE IF NOT EXISTS vehicle_repair (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    vehicle_id BIGINT NOT NULL,
    driver_id BIGINT NOT NULL,
    description VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    KEY idx_repair_vehicle (vehicle_id, id),
    KEY idx_repair_driver (driver_id, id)
) COMMENT '司机报修和维修处理记录';

CREATE TABLE IF NOT EXISTS fuel_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    vehicle_id BIGINT NOT NULL,
    driver_id BIGINT NOT NULL,
    fueled_at DATETIME(6) NOT NULL,
    amount DECIMAL(18,6) NOT NULL,
    latitude DECIMAL(12,9) NOT NULL,
    longitude DECIMAL(12,9) NOT NULL,
    coordinate_system VARCHAR(8) NOT NULL,
    KEY idx_fuel_at (fueled_at, id),
    KEY idx_fuel_vehicle_at (vehicle_id, fueled_at, id),
    KEY idx_fuel_driver_at (driver_id, fueled_at, id)
) COMMENT '司机加油记录';

CREATE TABLE IF NOT EXISTS operation_certificate_image (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    certificate_id BIGINT NOT NULL,
    content_type VARCHAR(16) NOT NULL,
    image_bytes MEDIUMBLOB NOT NULL,
    KEY idx_certificate_image (certificate_id, id),
    CONSTRAINT fk_certificate_image_certificate FOREIGN KEY (certificate_id)
        REFERENCES operation_certificate (id) ON DELETE CASCADE
) COMMENT '当前证照图片';

CREATE TABLE IF NOT EXISTS operation_reminder (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    source_type VARCHAR(16) NOT NULL,
    source_id BIGINT NOT NULL,
    cycle_key VARCHAR(32) NOT NULL,
    fleet_id BIGINT NULL,
    vehicle_id BIGINT NULL,
    driver_id BIGINT NOT NULL,
    title VARCHAR(120) NOT NULL,
    due_date DATE NULL,
    created_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_operation_reminder (source_type, source_id, cycle_key, driver_id),
    KEY idx_operations_reminder_fleet (fleet_id, id),
    KEY idx_operations_reminder_driver (driver_id, id)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci COMMENT '发送给司机的证照与保养提醒历史';
