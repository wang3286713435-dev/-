package com.zhuoyu.delivery.datasteward.thumbnail;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AuthoritativeFileThumbnailResolverContractTest {

    @Test
    void bimThumbnailRequiresTheExactCurrentReadyArtifactSetAndAllEightVerifiedSlots() {
        assertThat(AuthoritativeFileThumbnailResolver.bimSql())
            .contains("file.current_revision_id = pointer.revision_id")
            .contains("binding.object_version_id = pointer.source_object_version_id")
            .contains("pointer.readiness_level = 'VISUAL'")
            .contains("slot.slot_code = 'THUMBNAIL_IMAGE'")
            .contains("slot.verification_status = 'VERIFIED'")
            .contains(") = 8")
            .contains("projection.status = 'COMPLETE'")
            .contains("thumbnail_object.storage_state = 'OBJECT_STORED'")
            .doesNotContain("bucket", "object_key", "storage_uri", "logical_path");
    }

    @Test
    void genericThumbnailRequiresTheExactCurrentSourceObjectVersion() {
        assertThat(AuthoritativeFileThumbnailResolver.filePreviewSql())
            .contains("revision.id = file.current_revision_id")
            .contains("artifact.source_object_version_id = binding.object_version_id")
            .contains("artifact.artifact_type = 'THUMBNAIL'")
            .contains("artifact.preview_status = 'AVAILABLE'")
            .contains("thumbnail_object.storage_state = 'OBJECT_STORED'")
            .contains("file.project_id = :projectId")
            .contains("file.id = :fileId")
            .contains("revision.id = :revisionId")
            .doesNotContain("bucket", "object_key", "storage_uri", "logical_path");
    }
}
