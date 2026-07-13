-- V14__add_pending_email_change.sql
-- Supports the change-email flow: the new address is stored as pending and only swapped into
-- users_registered.email once the user confirms via the verification link. Verification tokens
-- gain a purpose discriminator so account-verification and email-change tokens can coexist
-- without invalidating each other; existing rows default to ACCOUNT_VERIFICATION, the only
-- purpose the table served until now. pending_email on the token row pins the target address
-- at request time so a later change request cannot redirect an already-sent link.

ALTER TABLE user_service.users_registered
    ADD COLUMN pending_email VARCHAR(255);

ALTER TABLE user_service.email_verification_tokens
    ADD COLUMN purpose VARCHAR(32) NOT NULL DEFAULT 'ACCOUNT_VERIFICATION';

ALTER TABLE user_service.email_verification_tokens
    ADD COLUMN pending_email VARCHAR(255);
