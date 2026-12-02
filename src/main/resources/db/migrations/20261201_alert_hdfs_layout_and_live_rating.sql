ALTER TABLE alert_archive_batch
    ADD COLUMN fleet_synced_at DATETIME(3) NULL,
    ADD KEY idx_alert_archive_fleet_due (fleet_synced_at, next_attempt_at, id);

ALTER TABLE alert_archive_outbox
    ADD KEY idx_alert_archive_driver_version (driver_id, alert_id, revision);

CREATE TABLE IF NOT EXISTS alert_archive_bundle (
    alert_id BIGINT PRIMARY KEY,
    fleet_id BIGINT NULL,
    driver_id BIGINT NULL,
    captured_at DATETIME(3) NOT NULL,
    next_attempt_at DATETIME(3) NOT NULL,
    lease_token CHAR(36) NULL,
    lease_until DATETIME(3) NULL,
    evidence_synced_at DATETIME(3) NULL,
    frame_mask TINYINT UNSIGNED NOT NULL DEFAULT 0,
    KEY idx_alert_bundle_due (evidence_synced_at, next_attempt_at, alert_id)
);

CREATE TABLE IF NOT EXISTS driver_safety_rating_refresh (
    driver_id BIGINT PRIMARY KEY,
    requested_at DATETIME(3) NULL,
    current_batch_id CHAR(36) NULL,
    KEY idx_driver_rating_refresh (requested_at, driver_id)
);
