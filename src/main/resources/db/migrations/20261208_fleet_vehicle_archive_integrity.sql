-- Prevent deletion of fleet and vehicle archives that still have operational references.
-- MySQL validates existing rows when each restriction is added.

SET @archive_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND table_name = 'sys_user' AND constraint_name = 'fk_sys_user_fleet'),
    'DO 0',
    'ALTER TABLE sys_user ADD CONSTRAINT fk_sys_user_fleet
     FOREIGN KEY (fleet_id) REFERENCES fleet(id) ON DELETE RESTRICT'
);
PREPARE archive_stmt FROM @archive_ddl;
EXECUTE archive_stmt;
DEALLOCATE PREPARE archive_stmt;

SET @archive_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND table_name = 'transport_task' AND constraint_name = 'fk_transport_task_fleet'),
    'DO 0',
    'ALTER TABLE transport_task ADD CONSTRAINT fk_transport_task_fleet
     FOREIGN KEY (fleet_id) REFERENCES fleet(id) ON DELETE RESTRICT'
);
PREPARE archive_stmt FROM @archive_ddl;
EXECUTE archive_stmt;
DEALLOCATE PREPARE archive_stmt;

SET @archive_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND table_name = 'transport_task' AND constraint_name = 'fk_transport_task_vehicle'),
    'DO 0',
    'ALTER TABLE transport_task ADD CONSTRAINT fk_transport_task_vehicle
     FOREIGN KEY (vehicle_id) REFERENCES vehicle(id) ON DELETE RESTRICT'
);
PREPARE archive_stmt FROM @archive_ddl;
EXECUTE archive_stmt;
DEALLOCATE PREPARE archive_stmt;

SET @archive_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND table_name = 'driver_leave' AND constraint_name = 'fk_driver_leave_fleet'),
    'DO 0',
    'ALTER TABLE driver_leave ADD CONSTRAINT fk_driver_leave_fleet
     FOREIGN KEY (fleet_id) REFERENCES fleet(id) ON DELETE RESTRICT'
);
PREPARE archive_stmt FROM @archive_ddl;
EXECUTE archive_stmt;
DEALLOCATE PREPARE archive_stmt;

SET @archive_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND table_name = 'vehicle_maintenance_plan' AND constraint_name = 'fk_maintenance_plan_vehicle'),
    'DO 0',
    'ALTER TABLE vehicle_maintenance_plan ADD CONSTRAINT fk_maintenance_plan_vehicle
     FOREIGN KEY (vehicle_id) REFERENCES vehicle(id) ON DELETE RESTRICT'
);
PREPARE archive_stmt FROM @archive_ddl;
EXECUTE archive_stmt;
DEALLOCATE PREPARE archive_stmt;

SET @archive_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND table_name = 'vehicle_repair' AND constraint_name = 'fk_vehicle_repair_vehicle'),
    'DO 0',
    'ALTER TABLE vehicle_repair ADD CONSTRAINT fk_vehicle_repair_vehicle
     FOREIGN KEY (vehicle_id) REFERENCES vehicle(id) ON DELETE RESTRICT'
);
PREPARE archive_stmt FROM @archive_ddl;
EXECUTE archive_stmt;
DEALLOCATE PREPARE archive_stmt;

SET @archive_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND table_name = 'fuel_record' AND constraint_name = 'fk_fuel_record_vehicle'),
    'DO 0',
    'ALTER TABLE fuel_record ADD CONSTRAINT fk_fuel_record_vehicle
     FOREIGN KEY (vehicle_id) REFERENCES vehicle(id) ON DELETE RESTRICT'
);
PREPARE archive_stmt FROM @archive_ddl;
EXECUTE archive_stmt;
DEALLOCATE PREPARE archive_stmt;

