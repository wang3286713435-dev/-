package com.zhuoyu.delivery.collaboration.modelupload.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.modelupload.repository.JdbcModelUploadSessionRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.StagedUploadApplicationService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.annotation.Transactional;

class ExpiredModelUploadCleanupWorkerTest {

    @Test
    void isNotRegisteredUnlessCleanupIsExplicitlyEnabled() {
        ConditionalOnProperty condition = ExpiredModelUploadCleanupWorker.class
            .getAnnotation(ConditionalOnProperty.class);

        assertThat(condition).isNotNull();
        assertThat(condition.prefix())
            .isEqualTo("delivery.collaboration.model-upload-cleanup");
        assertThat(condition.name()).containsExactly("enabled");
        assertThat(condition.havingValue()).isEqualTo("true");
        assertThat(condition.matchIfMissing()).isFalse();
    }

    @Test
    void expiresDatabaseRowsBeforeCallingStorageCleanupOutsideATransaction() {
        Instant now = Instant.parse("2026-07-22T00:00:00Z");
        JdbcModelUploadSessionRepository repository = mock(JdbcModelUploadSessionRepository.class);
        StagedUploadApplicationService stagedUploads = mock(StagedUploadApplicationService.class);
        when(repository.findCleanupCandidateIds(50)).thenReturn(List.of("upload-1", "upload-2"));
        ExpiredModelUploadCleanupWorker worker = new ExpiredModelUploadCleanupWorker(
            repository,
            stagedUploads,
            Clock.fixed(now, ZoneOffset.UTC)
        );

        worker.cleanupExpiredUploads();

        var ordered = inOrder(repository, stagedUploads);
        ordered.verify(repository).expireDue(now);
        ordered.verify(repository).findCleanupCandidateIds(50);
        ordered.verify(stagedUploads).cleanup("upload-1", now);
        ordered.verify(stagedUploads).cleanup("upload-2", now);
        assertThat(ExpiredModelUploadCleanupWorker.class.getAnnotation(Transactional.class)).isNull();
    }
}
