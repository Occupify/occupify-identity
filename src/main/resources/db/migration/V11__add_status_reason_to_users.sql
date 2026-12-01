-- V11__add_status_reason_to_users.sql
-- Adds nullable moderation reason column when an account is locked (BANNED) or soft-deleted (DELETED)

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS status_reason TEXT NULL;
