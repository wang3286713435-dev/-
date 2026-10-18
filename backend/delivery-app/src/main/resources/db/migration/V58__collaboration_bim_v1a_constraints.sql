-- COLLAB-BIM-V1A constraint phase.
-- These project-scoped keys prevent a valid ID from one project from being
-- combined with a valid ID from another project.

ALTER TABLE data_model_integrations
    ADD UNIQUE KEY uk_data_model_active_file (project_id, model_file_id, delete_token),
    ADD CONSTRAINT fk_data_model_project_file
        FOREIGN KEY (project_id, model_file_id) REFERENCES data_file_resources (project_id, id),
    ADD CONSTRAINT fk_data_model_project_section
        FOREIGN KEY (project_id, section_node_id) REFERENCES masterdata_section_nodes (project_id, id),
    ADD CONSTRAINT fk_data_model_published_revision
        FOREIGN KEY (project_id, model_file_id, published_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    ADD CONSTRAINT fk_data_model_archiver FOREIGN KEY (archived_by) REFERENCES core_users (id);

ALTER TABLE data_file_revisions
    ADD CONSTRAINT fk_file_revision_supersedes
        FOREIGN KEY (project_id, file_id, supersedes_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE data_file_resources
    ADD CONSTRAINT fk_data_file_current_revision
        FOREIGN KEY (project_id, id, current_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE visualization_lightweight_jobs
    ADD CONSTRAINT fk_vlj_source_revision
        FOREIGN KEY (project_id, file_id, source_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE visualization_conversion_jobs
    ADD CONSTRAINT fk_conversion_source_revision
        FOREIGN KEY (project_id, file_id, source_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE collab_viewer_sessions
    ADD CONSTRAINT fk_collab_viewer_job_revision
        FOREIGN KEY (project_id, job_id, revision_id)
        REFERENCES visualization_lightweight_jobs (project_id, id, source_revision_id);

ALTER TABLE collab_workspace_sessions
    ADD CONSTRAINT fk_collab_workspace_principal
        FOREIGN KEY (project_id, member_id, user_id)
        REFERENCES collab_project_members (project_id, id, user_id);
