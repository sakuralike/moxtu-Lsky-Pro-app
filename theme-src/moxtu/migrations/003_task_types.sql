BEGIN;

SELECT pg_advisory_xact_lock(hashtext('moxtu_tasks_v1'));

ALTER TABLE moxtu_tasks
    DROP CONSTRAINT IF EXISTS moxtu_tasks_type_check,
    ADD CONSTRAINT moxtu_tasks_type_check CHECK (type IN ('ad', 'share', 'checkin'));

ALTER TABLE moxtu_task_claims
    ADD COLUMN IF NOT EXISTS verified_share_id bigint;

CREATE UNIQUE INDEX IF NOT EXISTS moxtu_claim_verified_share_unique
    ON moxtu_task_claims (verified_share_id)
    WHERE verified_share_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS moxtu_task_checkins (
    id bigserial PRIMARY KEY,
    task_id bigint NOT NULL REFERENCES moxtu_tasks(id) ON DELETE CASCADE,
    user_id bigint NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    checkin_date date NOT NULL,
    streak_days smallint NOT NULL,
    reward_claim_id bigint REFERENCES moxtu_task_claims(id) ON DELETE SET NULL,
    created_at timestamp(0) without time zone NOT NULL,
    CONSTRAINT moxtu_task_checkins_streak_check CHECK (streak_days BETWEEN 1 AND 365),
    CONSTRAINT moxtu_task_checkins_date_unique UNIQUE (task_id, user_id, checkin_date)
);

CREATE INDEX IF NOT EXISTS moxtu_task_checkins_user_date_idx
    ON moxtu_task_checkins (user_id, checkin_date DESC);

COMMIT;
