-- Run after all preceding schema migrations and with the old application stopped.
-- Run without --force so a failed preflight aborts before any persistent DDL.
DROP TEMPORARY TABLE IF EXISTS retirement_preflight;
CREATE TEMPORARY TABLE retirement_preflight (
    unexpected_rows BIGINT NOT NULL,
    CONSTRAINT retired_business_data_must_be_empty CHECK (unexpected_rows = 0)
);

SELECT GROUP_CONCAT(CONCAT('SELECT COUNT(*) FROM `', table_name, '`') SEPARATOR ' UNION ALL ')
INTO @retire_counts
FROM information_schema.tables
WHERE table_schema=DATABASE() AND table_name IN (
    'driver_shift_revision', 'driver_attendance', 'driver_shift', 'work_order_legacy_revocation_note',
    'transport_task_dispatch_rating', 'vehicle_offline_notice'
);
SET @retire_ddl = COALESCE(CONCAT('INSERT INTO retirement_preflight ', @retire_counts), 'DO 0');
PREPARE retire_stmt FROM @retire_ddl;
EXECUTE retire_stmt;
DEALLOCATE PREPARE retire_stmt;

INSERT INTO retirement_preflight
SELECT COUNT(*)
FROM violation_work_order w JOIN alert_record a ON a.id=w.alert_id
WHERE w.status='CANCELED' AND a.status='REVOKED' AND w.started_at IS NOT NULL
    AND w.closed_at IS NULL AND w.revocation_source IS NULL;
DROP TEMPORARY TABLE retirement_preflight;

DROP TABLE IF EXISTS
    driver_shift_revision,
    driver_attendance,
    driver_shift,
    work_order_legacy_revocation_note,
    transport_task_dispatch_rating,
    driver_safety_rating_result,
    vehicle_offline_notice;

SET @retire_ddl = IF(
    EXISTS(
        SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='driver_safety_rating_control'
            AND column_name='published_batch_id'
    ),
    'ALTER TABLE driver_safety_rating_control DROP COLUMN published_batch_id',
    'DO 0'
);
PREPARE retire_stmt FROM @retire_ddl;
EXECUTE retire_stmt;
DEALLOCATE PREPARE retire_stmt;

SET @retire_ddl = IF(
    EXISTS(
        SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='driver_safety_rating_refresh'
            AND column_name='current_batch_id'
    ),
    'ALTER TABLE driver_safety_rating_refresh DROP COLUMN current_batch_id',
    'DO 0'
);
PREPARE retire_stmt FROM @retire_ddl;
EXECUTE retire_stmt;
DEALLOCATE PREPARE retire_stmt;
