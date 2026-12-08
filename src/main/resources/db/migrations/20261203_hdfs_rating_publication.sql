ALTER TABLE driver_safety_rating_batch
    ADD COLUMN target_driver_id BIGINT NULL,
    ADD COLUMN hdfs_path VARCHAR(350) NULL;

ALTER TABLE driver_safety_rating_roster
    ADD COLUMN fleet_no VARCHAR(32) NULL,
    ADD COLUMN username VARCHAR(64) NULL,
    ADD COLUMN input_version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE alert_archive_outbox ADD INDEX idx_archive_driver_input_version (driver_id,id);

CREATE TABLE IF NOT EXISTS transport_task_rating_reference (
    task_id BIGINT PRIMARY KEY,
    hdfs_path VARCHAR(500) NOT NULL,
    CONSTRAINT fk_task_rating_ref_task FOREIGN KEY (task_id) REFERENCES transport_task(id) ON DELETE CASCADE
);
