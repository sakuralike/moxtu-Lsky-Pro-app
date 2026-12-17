BEGIN;

SELECT pg_advisory_xact_lock(hashtext('moxtu_tasks_v1'));

CREATE TABLE IF NOT EXISTS moxtu_tasks (
    id bigserial PRIMARY KEY,
    slug varchar(120) NOT NULL UNIQUE,
    title varchar(160) NOT NULL,
    description text,
    type varchar(32) NOT NULL DEFAULT 'ad',
    validator_config jsonb NOT NULL DEFAULT '{}'::jsonb,
    ad_image_path varchar(512),
    ad_title varchar(160),
    ad_text text,
    ad_url varchar(2048),
    countdown_seconds integer NOT NULL DEFAULT 15,
    period varchar(16) NOT NULL DEFAULT 'daily',
    max_claims integer NOT NULL DEFAULT 0,
    reward_type varchar(32) NOT NULL DEFAULT 'capacity',
    reward_config jsonb NOT NULL DEFAULT '{}'::jsonb,
    active_from timestamp(0) without time zone,
    active_until timestamp(0) without time zone,
    enabled boolean NOT NULL DEFAULT false,
    sort integer NOT NULL DEFAULT 0,
    created_by bigint REFERENCES users(id) ON DELETE SET NULL,
    created_at timestamp(0) without time zone,
    updated_at timestamp(0) without time zone,
    deleted_at timestamp(0) without time zone,
    CONSTRAINT moxtu_tasks_type_check CHECK (type = 'ad'),
    CONSTRAINT moxtu_tasks_period_check CHECK (period IN ('once', 'daily', 'weekly', 'monthly')),
    CONSTRAINT moxtu_tasks_reward_type_check CHECK (reward_type IN ('capacity', 'group', 'combined')),
    CONSTRAINT moxtu_tasks_countdown_check CHECK (countdown_seconds BETWEEN 1 AND 3600),
    CONSTRAINT moxtu_tasks_max_claims_check CHECK (max_claims >= 0)
);

CREATE INDEX IF NOT EXISTS moxtu_tasks_active_idx
    ON moxtu_tasks (enabled, active_from, active_until, sort);

CREATE TABLE IF NOT EXISTS moxtu_task_claims (
    id bigserial PRIMARY KEY,
    task_id bigint NOT NULL REFERENCES moxtu_tasks(id) ON DELETE CASCADE,
    user_id bigint NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    period_key varchar(32) NOT NULL,
    session_token_hash varchar(128) NOT NULL,
    started_at timestamp(6) without time zone NOT NULL,
    eligible_at timestamp(6) without time zone NOT NULL,
    expires_at timestamp(6) without time zone NOT NULL,
    clicked_at timestamp(0) without time zone,
    completed_at timestamp(0) without time zone,
    status varchar(16) NOT NULL DEFAULT 'pending',
    evidence jsonb NOT NULL DEFAULT '{}'::jsonb,
    ip_hash varchar(128),
    user_agent_hash varchar(128),
    created_at timestamp(0) without time zone,
    updated_at timestamp(0) without time zone,
    CONSTRAINT moxtu_claims_status_check CHECK (status IN ('pending', 'completed', 'expired', 'rejected')),
    CONSTRAINT moxtu_claims_period_unique UNIQUE (task_id, user_id, period_key),
    CONSTRAINT moxtu_claims_token_unique UNIQUE (session_token_hash)
);

CREATE INDEX IF NOT EXISTS moxtu_claims_user_status_idx
    ON moxtu_task_claims (user_id, status);

CREATE INDEX IF NOT EXISTS moxtu_claims_task_status_idx
    ON moxtu_task_claims (task_id, status);

CREATE TABLE IF NOT EXISTS moxtu_reward_ledger (
    id bigserial PRIMARY KEY,
    claim_id bigint NOT NULL REFERENCES moxtu_task_claims(id) ON DELETE CASCADE,
    user_id bigint NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    reward_type varchar(32) NOT NULL,
    native_record_id bigint,
    idempotency_key varchar(180) NOT NULL UNIQUE,
    starts_at timestamp(0) without time zone NOT NULL,
    expires_at timestamp(0) without time zone,
    status varchar(16) NOT NULL DEFAULT 'granted',
    metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at timestamp(0) without time zone,
    updated_at timestamp(0) without time zone,
    CONSTRAINT moxtu_ledger_reward_type_check CHECK (reward_type IN ('capacity', 'group')),
    CONSTRAINT moxtu_ledger_status_check CHECK (status IN ('granted', 'expired', 'revoked'))
);

CREATE INDEX IF NOT EXISTS moxtu_ledger_user_status_idx
    ON moxtu_reward_ledger (user_id, status);

CREATE INDEX IF NOT EXISTS moxtu_ledger_expires_idx
    ON moxtu_reward_ledger (expires_at);

INSERT INTO themes (id, payload, created_at, updated_at)
SELECT 'moxtu', payload, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM themes
WHERE id = 'default'
ON CONFLICT (id) DO NOTHING;

DO $$
DECLARE
    default_group_id bigint;
    reward_group_id bigint;
    default_options jsonb;
BEGIN
    SELECT id, options
    INTO default_group_id, default_options
    FROM groups
    WHERE is_default = true AND deleted_at IS NULL
    ORDER BY id
    LIMIT 1;

    IF default_group_id IS NULL
       OR NOT (default_options->>'file_expire_seconds' = '0')
       OR (default_options->>'limit_concurrent_upload')::integer > 5
       OR (default_options->>'limit_per_minute')::integer NOT BETWEEN 1 AND 20 THEN
        RETURN;
    END IF;

    SELECT id
    INTO reward_group_id
    FROM groups
    WHERE name = '任务奖励·上传' AND deleted_at IS NULL
    ORDER BY id
    LIMIT 1;

    IF reward_group_id IS NOT NULL THEN
        RETURN;
    END IF;

    INSERT INTO groups (name, intro, options, is_default, is_guest, created_at, updated_at)
    VALUES (
        '任务奖励·上传',
        '任务奖励专用上传角色组',
        default_options || '{"limit_concurrent_upload":5,"limit_per_minute":20}'::jsonb,
        false, false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
    )
    RETURNING id INTO reward_group_id;

    INSERT INTO group_storage (group_id, storage_id, sort)
    SELECT reward_group_id, storage_id, sort
    FROM group_storage
    WHERE group_id = default_group_id
    ON CONFLICT DO NOTHING;

    INSERT INTO group_driver (type, group_id, driver_id, sort)
    SELECT type, reward_group_id, driver_id, sort
    FROM group_driver
    WHERE group_id = default_group_id
    ON CONFLICT DO NOTHING;
END $$;

COMMIT;
