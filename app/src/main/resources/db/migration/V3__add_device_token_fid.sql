-- V3__add_device_token_fid.sql
-- FCM moved device targeting from registration tokens to Firebase Installation IDs (FIDs). Devices
-- register an FID; rows from builds that predate it keep only their token. A row needs at least one.

ALTER TABLE notification_service.device_tokens
    ADD COLUMN fid VARCHAR(255);

-- FID-registered clients stop using the token APIs, so their rows carry no token.
ALTER TABLE notification_service.device_tokens
    ALTER COLUMN token DROP NOT NULL;

-- One row per app installation; NULLs (pre-FID rows) do not collide.
ALTER TABLE notification_service.device_tokens
    ADD CONSTRAINT idx_device_tokens_fid UNIQUE (fid);

ALTER TABLE notification_service.device_tokens
    ADD CONSTRAINT device_tokens_target_check
        CHECK (token IS NOT NULL OR fid IS NOT NULL);
