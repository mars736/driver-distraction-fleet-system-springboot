CREATE TABLE IF NOT EXISTS alert_rule_config (
    id TINYINT PRIMARY KEY,
    version CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sms_consecutive_frames INT NOT NULL,
    other_hourly_threshold INT NOT NULL,
    silent_speed_kmh DOUBLE NOT NULL,
    effective_since_ms BIGINT NOT NULL,
    CONSTRAINT chk_alert_rule_config_singleton CHECK (id=1),
    CONSTRAINT chk_alert_rule_config_thresholds CHECK (
        sms_consecutive_frames>=1 AND other_hourly_threshold>=1 AND silent_speed_kmh>=0
    )
) COMMENT '当前全局告警阈值';
