CREATE TABLE data_project_storage_workspaces(project_id bigint,namespace_key varchar(32),storage_mode varchar(32),deleted int,delete_token int);
CREATE TABLE data_file_resources(id bigint,project_id bigint,asset_uuid varchar(36),file_kind varchar(20),mime_type varchar(50),original_name varchar(60),current_revision_id bigint,deleted int,delete_token int,logical_quarantine_record_id bigint,process_status varchar(30),source_state varchar(20));
CREATE TABLE data_model_integrations(id bigint,project_id bigint,model_file_id bigint,published_revision_id bigint,deleted int,delete_token int,archived_at timestamp,name varchar(30));
CREATE TABLE data_file_revisions(id bigint,project_id bigint,file_id bigint,status varchar(16),original_name varchar(60),mime_type varchar(50),size_bytes bigint,checksum varchar(64),version_label varchar(10));
CREATE TABLE data_file_revision_objects(id bigint,project_id bigint,file_id bigint,revision_id bigint,object_version_id bigint,current_read int,retired_at timestamp);
CREATE TABLE data_file_object_versions(id bigint,file_id bigint,storage_object_id bigint,active int,deleted int,delete_token int,storage_state varchar(30),size_bytes bigint,checksum varchar(64));
CREATE TABLE data_storage_objects(id bigint,deleted int,delete_token int,storage_state varchar(30),checksum varchar(64),size_bytes bigint,provider varchar(16));
CREATE TABLE visualization_bim_lw_ready_pointers(project_id bigint,model_id bigint,file_id bigint,revision_id bigint,source_object_version_id bigint,desired_profile varchar(30),readiness_level varchar(20),current_artifact_set_id bigint,current_target_generation bigint);
CREATE TABLE visualization_bim_lw_artifact_sets(id bigint,project_id bigint,model_id bigint,file_id bigint,revision_id bigint,source_object_version_id bigint,desired_profile varchar(30),status varchar(16),ready_at timestamp,job_id bigint,artifact_set_digest varchar(64),manifest_storage_object_id bigint,manifest_checksum varchar(64),manifest_size_bytes bigint);
CREATE TABLE visualization_bim_lw_jobs(id bigint,project_id bigint,model_id bigint,file_id bigint,revision_id bigint,source_object_version_id bigint,desired_profile varchar(30),target_generation bigint,status varchar(16),source_checksum varchar(64),source_size_bytes bigint);
CREATE TABLE visualization_bim_lw_artifact_slots(artifact_set_id bigint,slot_code varchar(32),storage_object_id bigint,checksum varchar(64),size_bytes bigint,verification_status varchar(16),verified_at timestamp);
CREATE TABLE visualization_bim_lw_component_projection_headers(artifact_set_id bigint,status varchar(16),completed_at timestamp,artifact_set_digest varchar(64),row_count bigint,component_index_digest varchar(64),properties_digest varchar(64),relations_digest varchar(64));
CREATE TABLE visualization_bim_lw_component_projection_rows(artifact_set_id bigint);
SET @sha = REPEAT('c',64);
INSERT INTO data_project_storage_workspaces VALUES(1,'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa','OBJECT_PRIMARY',0,0);
INSERT INTO data_file_resources VALUES(17,1,'00000000-0000-0000-0000-000000000017','MODEL','application/ifc','A.IfC',23,0,0,NULL,'PROCESSED','SOURCE_ACTIVE');
INSERT INTO data_model_integrations VALUES(5,1,17,23,0,0,NULL,'A');
INSERT INTO data_file_revisions VALUES(23,1,17,'READY','A.IfC','application/ifc',100,@sha,'v1');
INSERT INTO data_file_revision_objects VALUES(71,1,17,23,9,1,NULL);
INSERT INTO data_file_object_versions VALUES(9,17,91,1,0,0,'OBJECT_STORED',100,@sha);
INSERT INTO data_storage_objects VALUES(91,0,0,'OBJECT_STORED',@sha,100,'MINIO'),(92,0,0,'OBJECT_STORED',@sha,200,'MINIO');
INSERT INTO visualization_bim_lw_ready_pointers VALUES(1,5,17,23,9,'BIM_VIEW','VISUAL',33,1);
INSERT INTO visualization_bim_lw_artifact_sets VALUES(33,1,5,17,23,9,'BIM_VIEW','READY',CURRENT_TIMESTAMP,49,@sha,92,@sha,200);
INSERT INTO visualization_bim_lw_jobs VALUES(49,1,5,17,23,9,'BIM_VIEW',1,'READY',@sha,100);
INSERT INTO visualization_bim_lw_component_projection_headers VALUES(33,'COMPLETE',CURRENT_TIMESTAMP,@sha,1,@sha,@sha,@sha);
INSERT INTO visualization_bim_lw_component_projection_rows VALUES(33);
INSERT INTO visualization_bim_lw_artifact_slots SELECT 33, code, 100 + n, @sha, 200, 'VERIFIED', CURRENT_TIMESTAMP FROM (
    SELECT 1 AS n,'COMPONENT_INDEX' AS code UNION ALL SELECT 2,'PROPERTIES' UNION ALL SELECT 3,'RELATIONS'
    UNION ALL SELECT 4,'FRAGMENTS_MODEL' UNION ALL SELECT 5,'MODEL_METADATA' UNION ALL SELECT 6,'QUALITY_REPORT'
    UNION ALL SELECT 7,'THUMBNAIL_IMAGE' UNION ALL SELECT 8,'PREVIEW_IMAGE'
) slot;
INSERT INTO data_storage_objects SELECT storage_object_id,0,0,'OBJECT_STORED',checksum,size_bytes,'MINIO' FROM visualization_bim_lw_artifact_slots;
