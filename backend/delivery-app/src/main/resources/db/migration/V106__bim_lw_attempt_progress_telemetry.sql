ALTER TABLE visualization_bim_lw_attempts
    ADD COLUMN detail_phase VARCHAR(32)
        CHARACTER SET ascii COLLATE ascii_bin NULL AFTER failure_message,
    ADD COLUMN progress_basis_points INT UNSIGNED NULL AFTER detail_phase,
    ADD COLUMN progress_completed_units BIGINT UNSIGNED NULL
        AFTER progress_basis_points,
    ADD COLUMN progress_total_units BIGINT UNSIGNED NULL
        AFTER progress_completed_units,
    ADD COLUMN progress_loaded_bytes BIGINT UNSIGNED NULL
        AFTER progress_total_units,
    ADD COLUMN progress_total_bytes BIGINT UNSIGNED NULL
        AFTER progress_loaded_bytes,
    ADD COLUMN progress_observed_at TIMESTAMP(6) NULL
        AFTER progress_total_bytes,
    ADD COLUMN progress_row_version BIGINT UNSIGNED NOT NULL DEFAULT 0
        AFTER progress_observed_at,
    ADD COLUMN progress_updated_at TIMESTAMP(6) NULL
        AFTER progress_row_version,
    ADD CONSTRAINT chk_bim_lw_attempt_detail_phase CHECK (
        detail_phase IS NULL OR detail_phase IN (
            'PREPARING', 'DOWNLOADING', 'IFCOPENSHELL', 'FRAGMENTS',
            'VALIDATING', 'UPLOADING', 'PUBLISHING'
        )
    ),
    ADD CONSTRAINT chk_bim_lw_attempt_progress_basis CHECK (
        progress_basis_points IS NULL
        OR progress_basis_points < 10000
        OR (progress_basis_points = 10000 AND status = 'SUCCEEDED')
    ),
    ADD CONSTRAINT chk_bim_lw_attempt_progress_units CHECK (
        (progress_completed_units IS NULL AND progress_total_units IS NULL)
        OR (
            progress_completed_units IS NOT NULL
            AND progress_total_units IS NOT NULL
            AND progress_total_units > 0
            AND progress_completed_units <= progress_total_units
        )
    ),
    ADD CONSTRAINT chk_bim_lw_attempt_progress_bytes CHECK (
        (progress_loaded_bytes IS NULL AND progress_total_bytes IS NULL)
        OR (
            progress_loaded_bytes IS NOT NULL
            AND progress_total_bytes IS NOT NULL
            AND progress_total_bytes > 0
            AND progress_loaded_bytes <= progress_total_bytes
        )
    ),
    ADD CONSTRAINT chk_bim_lw_attempt_progress_shape CHECK (
        (
            detail_phase IS NULL
            AND progress_basis_points IS NULL
            AND progress_completed_units IS NULL
            AND progress_total_units IS NULL
            AND progress_loaded_bytes IS NULL
            AND progress_total_bytes IS NULL
            AND progress_observed_at IS NULL
            AND progress_row_version = 0
            AND progress_updated_at IS NULL
        )
        OR (
            detail_phase IS NOT NULL
            AND progress_observed_at IS NOT NULL
            AND progress_row_version > 0
            AND progress_updated_at IS NOT NULL
        )
    );
