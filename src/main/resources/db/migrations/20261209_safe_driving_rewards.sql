-- Existing batches, including unfinished ones, keep the rule used by their inputs.
ALTER TABLE driver_safety_rating_batch
    ADD COLUMN day_key DATE NULL,
    ADD COLUMN rule_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'lifetime-decay-v1',
    ADD UNIQUE KEY uk_safety_rating_day (day_key);

CREATE TABLE IF NOT EXISTS driver_safety_rating_task_interval (
    batch_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id BIGINT NOT NULL,
    driver_id BIGINT NOT NULL,
    actual_departed_at DATETIME(3) NOT NULL,
    actual_end_exclusive_at DATETIME(3) NOT NULL,
    PRIMARY KEY (batch_id, task_id),
    KEY idx_rating_task_interval_order (batch_id, driver_id, actual_departed_at, task_id),
    CONSTRAINT fk_rating_task_interval_batch FOREIGN KEY (batch_id)
        REFERENCES driver_safety_rating_batch(id) ON DELETE CASCADE
) COMMENT '评级批次冻结的实际行驶区间';
