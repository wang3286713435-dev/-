ALTER TABLE core_users
    ADD COLUMN delete_token BIGINT NOT NULL DEFAULT 0 AFTER deleted;

UPDATE core_users
SET delete_token = id
WHERE deleted = 1
  AND delete_token = 0;

ALTER TABLE core_users
    DROP INDEX uk_core_users_username,
    DROP INDEX uk_core_users_phone_number,
    ADD UNIQUE KEY uk_core_users_username_token (username, delete_token),
    ADD UNIQUE KEY uk_core_users_phone_number_token (phone_number, delete_token),
    ADD CONSTRAINT chk_core_users_delete_token CHECK (
        (deleted = 0 AND delete_token = 0)
        OR (deleted = 1 AND delete_token > 0)
    );
