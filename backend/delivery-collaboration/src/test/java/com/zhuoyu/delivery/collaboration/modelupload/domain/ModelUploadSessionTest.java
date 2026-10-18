package com.zhuoyu.delivery.collaboration.modelupload.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ModelUploadSessionTest {

    @Test
    void requiredPermissionIsFrozenByWhetherPrepareTargetsAnExistingModel() {
        ModelUploadSession newModel = session(null);
        ModelUploadSession newVersion = session(301L);

        assertThat(newModel.requiredPermission().moduleCode()).isEqualTo("BIM");
        assertThat(newModel.requiredPermission().actionCode()).isEqualTo("CREATE");
        assertThat(newVersion.requiredPermission().actionCode()).isEqualTo("UPLOAD_VERSION");
    }

    private static ModelUploadSession session(Long modelId) {
        Instant now = Instant.parse("2026-07-22T00:00:00Z");
        return new ModelUploadSession(
            "session-1", 503L, modelId, 91L, 9L, 4L, 801L,
            "idem-1", "d".repeat(64), modelId == null ? "B2 结构模型" : null,
            modelId == null ? 51L : null, "首次上传", "model.rvt", "application/x-rvt",
            1024L, "a".repeat(64), "ticket-hash", now.plusSeconds(300), null,
            ModelUploadSession.Status.PREPARED, now.plusSeconds(600), null, null, null
        );
    }
}
