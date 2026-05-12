ALTER TABLE user_service.users_registered
    ADD COLUMN last_signed_in_at TIMESTAMPTZ NOT NULL DEFAULT NOW();

ALTER TABLE user_service.users_anonymous
    ADD COLUMN last_signed_in_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
