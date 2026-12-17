BEGIN;

SELECT pg_advisory_xact_lock(hashtext('moxtu_tasks_v1'));

ALTER TABLE moxtu_task_claims
    ALTER COLUMN started_at TYPE timestamp(6),
    ALTER COLUMN eligible_at TYPE timestamp(6),
    ALTER COLUMN expires_at TYPE timestamp(6);

COMMIT;
