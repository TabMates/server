SET search_path = group_service;

ALTER TABLE groups
    ADD COLUMN invite_token VARCHAR(43);

UPDATE groups
SET invite_token = replace(gen_random_uuid()::text, '-', '') ||
                   substr(replace(gen_random_uuid()::text, '-', ''), 1, 11)
WHERE invite_token IS NULL;

ALTER TABLE groups
    ALTER COLUMN invite_token SET NOT NULL,
    ADD CONSTRAINT uq_groups_invite_token UNIQUE (invite_token);
