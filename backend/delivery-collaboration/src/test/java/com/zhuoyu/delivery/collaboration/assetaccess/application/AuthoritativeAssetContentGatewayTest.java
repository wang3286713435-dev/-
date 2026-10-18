package com.zhuoyu.delivery.collaboration.assetaccess.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.FileResourceResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class AuthoritativeAssetContentGatewayTest {

    private FileResourceApplicationService files;
    private FileRevisionApplicationService revisions;
    private RevisionPreviewSourceService currentRevisions;
    private RevisionContentAccessService content;
    private ObjectProvider<LegacyAssetSnapshotGateway> legacyProvider;
    private NamedParameterJdbcTemplate jdbcTemplate;
    private AuthoritativeAssetContentGateway gateway;

    @BeforeEach
    void setUp() {
        files = mock(FileResourceApplicationService.class);
        revisions = mock(FileRevisionApplicationService.class);
        currentRevisions = mock(RevisionPreviewSourceService.class);
        content = mock(RevisionContentAccessService.class);
        legacyProvider = mock(ObjectProvider.class);
        jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        gateway = new AuthoritativeAssetContentGateway(
            files, revisions, currentRevisions, content, legacyProvider, jdbcTemplate
        );
        when(files.requireFile(503L, 88L)).thenReturn(file());
    }

    @Test
    void currentAliasFreezesReadyRevisionAndChecksum() {
        when(currentRevisions.resolveCurrent(503L, 88L)).thenReturn(Optional.of(source()));

        assertThat(gateway.resolveCurrent(503L, 88L)).isEqualTo(
            new AssetAccessSession.RevisionTarget(503L, 88L, 12L, "abc")
        );
    }

    @Test
    void specifiedHistoryUsesRequestedRevisionRatherThanCurrentAlias() {
        when(revisions.requireRevision(503L, 88L, 11L)).thenReturn(revision(11L, "old"));

        assertThat(gateway.resolveRevision(503L, 88L, 11L)).isEqualTo(
            new AssetAccessSession.RevisionTarget(503L, 88L, 11L, "old")
        );
    }

    @Test
    void legacyCurrentFailsExplicitlyUntilMainProvidesFixedObjectSnapshotPort() {
        when(currentRevisions.resolveCurrent(503L, 88L)).thenReturn(Optional.empty());
        when(legacyProvider.getIfAvailable()).thenReturn(null);

        assertThatThrownBy(() -> gateway.resolveCurrent(503L, 88L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_LEGACY_ASSET_SNAPSHOT_UNAVAILABLE");
    }

    @Test
    void openUsesSharedFixedRevisionReaderAndVerifiesEveryReturnedIdentifier() {
        var target = new AssetAccessSession.RevisionTarget(503L, 88L, 12L, "abc");
        var resource = new ByteArrayResource(new byte[] {1, 2, 3});
        var stored = new StorageService.StoredResource(
            resource,
            "application/octet-stream",
            3L,
            "MINIO",
            "OBJECT_STORED",
            "OBJECT_STORAGE",
            false,
            "fallback_disabled",
            "OBJECT_READABLE",
            true,
            "ok"
        );
        when(revisions.requireRevision(503L, 88L, 12L)).thenReturn(revision(12L, "abc"));
        when(content.openRevision(503L, 88L, 12L, "abc")).thenReturn(
            new RevisionContentAccessService.FixedContent(503L, 88L, 12L, 22L, "abc", stored)
        );

        assertThat(gateway.open(target)).isEqualTo(new AssetContentGateway.OpenedContent(
            503L, 88L, "model-v12.ifc", "application/octet-stream", 3L, resource
        ));
    }

    @Test
    void changedRevisionChecksumFailsBeforeOpeningStorage() {
        var target = new AssetAccessSession.RevisionTarget(503L, 88L, 12L, "abc");
        when(revisions.requireRevision(503L, 88L, 12L)).thenReturn(revision(12L, "changed"));

        assertThatThrownBy(() -> gateway.open(target))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
        org.mockito.Mockito.verifyNoInteractions(content);
    }

    @Test
    void mismatchedSharedReaderResponseFailsClosed() {
        var target = new AssetAccessSession.LegacyTarget(503L, 88L, 22L, "abc");
        var stored = new StorageService.StoredResource(
            new ByteArrayResource(new byte[] {1}), "application/octet-stream", 1L,
            "MINIO", "OBJECT_STORED", "OBJECT_STORAGE", false,
            "fallback_disabled", "OBJECT_READABLE", true, "ok"
        );
        when(content.openLegacy(503L, 88L, 22L, "abc")).thenReturn(
            new RevisionContentAccessService.FixedContent(503L, 99L, null, 22L, "abc", stored)
        );

        assertThatThrownBy(() -> gateway.open(target))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    private static FileResourceResponse file() {
        return new FileResourceResponse(
            88L, "asset", 503L, "model.ifc", "MODEL", "application/octet-stream",
            3L, null, null, null, "V1", "PROCESSED", Instant.parse("2026-07-22T01:00:00Z")
        );
    }

    private static RevisionPreviewSourceService.RevisionPreviewSource source() {
        return new RevisionPreviewSourceService.RevisionPreviewSource(
            503L, 88L, 12L, 22L, 32L, "abc", "application/octet-stream", 3L,
            Instant.parse("2026-07-22T01:00:00Z")
        );
    }

    private static FileRevisionRepository.RevisionRecord revision(Long revisionId, String checksum) {
        return new FileRevisionRepository.RevisionRecord(
            revisionId, 503L, 88L, revisionId.intValue(), "V" + revisionId,
            null, "upload-" + revisionId, "model-v" + revisionId + ".ifc",
            "application/octet-stream", 3L, checksum, null, "READY",
            null, null, 7L, Instant.parse("2026-07-22T01:00:00Z"),
            Instant.parse("2026-07-22T01:01:00Z")
        );
    }
}
