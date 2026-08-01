-- Optimistic concurrency fence for two-stage organization role changes.
-- V79 remains immutable; the parent organization row is locked before this
-- version is compared and updated.

ALTER TABLE core_organization_unit_system_roles
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 1 AFTER assignment_source,
    ADD CONSTRAINT chk_core_org_system_role_row_version CHECK (row_version > 0);
