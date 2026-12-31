-- KangleiSana BGMCloud PostgreSQL Schema (Neon)
-- Strictly metadata-only: existing S3 objects inside telegram-archive buckets are NEVER modified.

CREATE TABLE IF NOT EXISTS ks_users (
    id UUID PRIMARY KEY,
    username TEXT UNIQUE NOT NULL,
    email TEXT UNIQUE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'ADMIN')),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ks_access_codes (
    id UUID PRIMARY KEY,
    code_hash TEXT NOT NULL UNIQUE,
    user_id UUID NOT NULL REFERENCES ks_users(id) ON DELETE CASCADE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ks_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES ks_users(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    refresh_hash TEXT NOT NULL UNIQUE,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ks_videos (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    storage_project TEXT NOT NULL CHECK (
        storage_project IN ('bgmCloud-01','bgmCloud-02','bgmCloud-03','bgmCloud-04','bgmCloud-05')
    ),
    bucket_name TEXT NOT NULL DEFAULT 'telegram-archive',
    object_key TEXT NOT NULL,
    duration_ms BIGINT NOT NULL DEFAULT 0,
    size_bytes BIGINT NOT NULL DEFAULT 0,
    width INT NOT NULL DEFAULT 1080,
    height INT NOT NULL DEFAULT 1920,
    visible BOOLEAN NOT NULL DEFAULT TRUE,
    available BOOLEAN NOT NULL DEFAULT TRUE,
    sha256 TEXT,
    UNIQUE (storage_project, bucket_name, object_key)
);

-- Separate WATCHED history (NEVER counts as offline download)
CREATE TABLE IF NOT EXISTS ks_watched_history (
    user_id UUID NOT NULL REFERENCES ks_users(id) ON DELETE CASCADE,
    video_id TEXT NOT NULL REFERENCES ks_videos(id) ON DELETE CASCADE,
    progress_ms BIGINT NOT NULL DEFAULT 0,
    watch_count INT NOT NULL DEFAULT 1,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    last_watched_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, video_id)
);

-- Explicit offline save authorization audit log
CREATE TABLE IF NOT EXISTS ks_offline_authorizations (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES ks_users(id) ON DELETE CASCADE,
    video_id TEXT NOT NULL REFERENCES ks_videos(id) ON DELETE CASCADE,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Reward verification tokens (prevent client-side replay/spoofing)
CREATE TABLE IF NOT EXISTS ks_reward_tokens (
    token_hash TEXT PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES ks_users(id) ON DELETE CASCADE,
    ad_unit_id TEXT NOT NULL,
    consumed BOOLEAN NOT NULL DEFAULT FALSE,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Backend-enforced global controls
CREATE TABLE IF NOT EXISTS ks_controls (
    id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    app_access_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    streaming_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    offline_save_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    offline_save_expiry_hours INT NOT NULL DEFAULT 72,
    banner_ads_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    rewarded_ads_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    require_reward_for_offline_save BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO ks_controls (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

CREATE INDEX IF NOT EXISTS idx_ks_videos_project ON ks_videos(storage_project);
CREATE INDEX IF NOT EXISTS idx_ks_videos_visible ON ks_videos(visible, available);
CREATE INDEX IF NOT EXISTS idx_ks_sessions_user ON ks_sessions(user_id, revoked);

-- ---------------------------------------------------------------------------
-- Additive tables for FREE rewarded-ad access tickets (existing tables intact)
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS ks_ticket_batches (
    id UUID PRIMARY KEY,
    user_id UUID REFERENCES ks_users(id) ON DELETE CASCADE,
    device_id_hash TEXT NOT NULL,
    package_id TEXT NOT NULL CHECK (package_id IN ('PACK_1', 'PACK_5', 'PACK_30')),
    required_ads INT NOT NULL CHECK (required_ads IN (1, 5, 30)),
    completed_ads INT NOT NULL DEFAULT 0 CHECK (completed_ads >= 0),
    reward_minutes INT NOT NULL CHECK (reward_minutes IN (1, 5, 30)),
    status TEXT NOT NULL DEFAULT 'IN_PROGRESS' CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ks_reward_completions (
    completion_hash TEXT PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES ks_ticket_batches(id) ON DELETE CASCADE,
    ad_unit_id TEXT NOT NULL,
    verified_via TEXT NOT NULL CHECK (verified_via IN ('S2S_HMAC', 'CALLBACK_PROOF')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ks_access_tickets (
    id UUID PRIMARY KEY,
    ticket_code_hash TEXT NOT NULL UNIQUE,
    ticket_code_masked TEXT NOT NULL,
    user_id UUID REFERENCES ks_users(id) ON DELETE CASCADE,
    device_id_hash TEXT NOT NULL,
    package_id TEXT NOT NULL CHECK (package_id IN ('PACK_1', 'PACK_5', 'PACK_30')),
    reward_minutes INT NOT NULL CHECK (reward_minutes IN (1, 5, 30)),
    status TEXT NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE', 'REDEEMED', 'EXPIRED')),
    issued_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    redeemed_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL,
    redeemed_session_id UUID REFERENCES ks_sessions(id) ON DELETE SET NULL
);

CREATE INDEX IF NOT EXISTS idx_ks_ticket_batches_device ON ks_ticket_batches(device_id_hash, status);
CREATE INDEX IF NOT EXISTS idx_ks_access_tickets_user ON ks_access_tickets(user_id, status);
CREATE INDEX IF NOT EXISTS idx_ks_access_tickets_device ON ks_access_tickets(device_id_hash, status);

CREATE TABLE IF NOT EXISTS ks_free_access_profiles (
    user_id UUID PRIMARY KEY REFERENCES ks_users(id) ON DELETE CASCADE,
    device_id_hash TEXT NOT NULL UNIQUE,
    key_issued_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    access_expires_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ks_free_access_device ON ks_free_access_profiles(device_id_hash);

-- ---------------------------------------------------------------------------
-- Additive tables for Remote Version Control & Non-PII Streaming Analytics
-- ---------------------------------------------------------------------------
ALTER TABLE ks_sessions ADD COLUMN IF NOT EXISTS app_version TEXT;

CREATE TABLE IF NOT EXISTS ks_version_policy (
    id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    latest_version TEXT NOT NULL DEFAULT '1.0.0',
    min_supported_version TEXT NOT NULL DEFAULT '1.0.0',
    update_message TEXT NOT NULL DEFAULT 'A new version of KangleiSana is required to continue. Please update to the latest version.',
    download_url TEXT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_by_user_id UUID REFERENCES ks_users(id) ON DELETE SET NULL,
    updated_by_username TEXT
);

INSERT INTO ks_version_policy (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

CREATE TABLE IF NOT EXISTS ks_blocked_versions (
    version TEXT PRIMARY KEY,
    reason TEXT,
    blocked_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    blocked_by_user_id UUID REFERENCES ks_users(id) ON DELETE SET NULL,
    blocked_by_username TEXT
);

CREATE TABLE IF NOT EXISTS ks_streaming_analytics (
    id UUID PRIMARY KEY,
    event_type TEXT NOT NULL CHECK (
        event_type IN ('STARTUP', 'BUFFERING', 'ERROR', 'URL_REFRESH', 'RECOVERY')
    ),
    video_id TEXT,
    startup_ms INT,
    ttff_ms INT,
    buffer_duration_ms INT,
    buffer_count INT,
    http_status INT,
    error_category TEXT,
    refresh_attempts INT,
    recovery_success BOOLEAN,
    low_data_mode BOOLEAN NOT NULL DEFAULT FALSE,
    app_version TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ks_sessions_app_version ON ks_sessions(app_version);
CREATE INDEX IF NOT EXISTS idx_ks_streaming_analytics_created ON ks_streaming_analytics(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_ks_streaming_analytics_event ON ks_streaming_analytics(event_type, created_at DESC);


