-- Optimistic concurrency fence for DataHub-owned reusable project role templates.

ALTER TABLE core_roles
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 1 AFTER sort_order,
    ADD CONSTRAINT chk_core_roles_row_version CHECK (row_version > 0);
