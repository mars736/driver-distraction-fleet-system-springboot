ALTER TABLE alert_record
    ADD COLUMN archive_fleet_no VARCHAR(32) NULL COMMENT '告警归档时的车队编号',
    ADD COLUMN archive_username VARCHAR(64) NULL COMMENT '告警归档时的司机工号';

-- 旧记录只能用原告警的车队 ID 和迁移时仍可确认的司机归属回填。
UPDATE alert_record a
LEFT JOIN fleet f ON f.id=a.fleet_id
LEFT JOIN sys_user u ON u.id=a.driver_id AND u.fleet_id=f.id AND u.role='DRIVER'
SET a.archive_fleet_no=f.fleet_no,a.archive_username=u.username,a.update_time=a.update_time
WHERE a.record_type IN ('SMS_ALERT','BACKLOG');

-- 重放已完成的旧车队目录批次，在新路径保留原告警与版本编号。
UPDATE alert_archive_batch b
SET b.fleet_synced_at=NULL
WHERE b.fleet_synced_at IS NOT NULL
  AND EXISTS (SELECT 1 FROM alert_archive_outbox o WHERE o.batch_id=b.id);

UPDATE alert_archive_bundle b JOIN alert_record a ON a.id=b.alert_id
SET b.evidence_synced_at=NULL,b.next_attempt_at=NOW(3),b.lease_token=NULL,b.lease_until=NULL
WHERE b.evidence_synced_at IS NOT NULL;
