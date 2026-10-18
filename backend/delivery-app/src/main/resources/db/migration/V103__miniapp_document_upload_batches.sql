-- Miniapp general-file uploads keep PHOTO/PDF history intact while allowing DOCUMENT batches.

ALTER TABLE mobile_file_upload_batches
    DROP CHECK chk_mobile_upload_batch_size;

ALTER TABLE mobile_file_upload_batches
    ADD CONSTRAINT chk_mobile_upload_batch_size
        CHECK (
            (kind = 'PHOTO' AND expected_size BETWEEN 1 AND 9)
            OR (kind = 'PDF' AND expected_size = 1)
            OR (kind = 'DOCUMENT' AND expected_size BETWEEN 1 AND 9)
        );
