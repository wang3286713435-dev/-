CREATE TABLE collab_related_files (
    project_id BIGINT NOT NULL,
    first_file_id BIGINT NOT NULL,
    second_file_id BIGINT NOT NULL,
    PRIMARY KEY (project_id, first_file_id, second_file_id),
    KEY idx_related_files_reverse (project_id, second_file_id, first_file_id),
    CONSTRAINT fk_related_first FOREIGN KEY (first_file_id) REFERENCES data_file_resources(id) ON DELETE CASCADE,
    CONSTRAINT fk_related_second FOREIGN KEY (second_file_id) REFERENCES data_file_resources(id) ON DELETE CASCADE
);
