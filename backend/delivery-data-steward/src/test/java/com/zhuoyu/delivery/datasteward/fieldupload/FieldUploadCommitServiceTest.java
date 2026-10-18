package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactRole;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactState;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

class FieldUploadCommitServiceTest {

    private static final Long UPLOAD_ID = 41L;
    private static final Long USER_ID = 7L;
    private static final Long PROJECT_ID = 503L;
    private static final Long DIRECTORY_ID = 19L;
    private static final Long FILE_ID = 91L;
    private static final String SAFE_NAME = "report_uploaded.pdf";
    private static final String CONTENT_TYPE = "application/pdf";
    private static final String CHECKSUM = "a".repeat(64);

    private final FieldUploadRepository uploads = mock(FieldUploadRepository.class);
    private final FieldUploadDirectoryResolver directories =
        mock(FieldUploadDirectoryResolver.class);
    private final ControlledNasRepository files = mock(ControlledNasRepository.class);
    private final EventApplicationService events = mock(EventApplicationService.class);
    private final AuditLogApplicationService audit =
        mock(AuditLogApplicationService.class);
    private final FieldUploadCommitService service = new FieldUploadCommitService(
        uploads,
        directories,
        files,
        events,
        audit,
        new ObjectMapper()
    );

    @Test
    void classifiesFilesOnlyFromServerDetectedContentInsteadOfTheirExtension() {
        assertThat(FieldUploadCommitService.fileKind(
            FieldUploadPolicy.UploadKind.DOCUMENT,
            "application/octet-stream"
        )).isEqualTo("DOCUMENT");
        assertThat(FieldUploadCommitService.fileKind(
            FieldUploadPolicy.UploadKind.DOCUMENT,
            "application/ifc"
        )).isEqualTo("MODEL");
        assertThat(FieldUploadCommitService.fileKind(
            FieldUploadPolicy.UploadKind.DOCUMENT,
            "application/vnd.autodesk.revit"
        )).isEqualTo("MODEL");
        assertThat(FieldUploadCommitService.fileKind(
            FieldUploadPolicy.UploadKind.DOCUMENT,
            "image/vnd.dwg"
        )).isEqualTo("DRAWING");
    }

    @Test
    void commitsFileVersionEventLedgerAndArtifactStatesAsOneUnit() {
        StorageService.ObjectWriteResult object = object();
        when(directories.requireOrCreateFieldUploadInbox(PROJECT_ID, USER_ID))
            .thenReturn(new FieldUploadDirectoryResolver.Directory(
                DIRECTORY_ID,
                "移动端上传",
                "移动端上传"
            ));
        when(files.activeLogicalFileExists(
            PROJECT_ID,
            "移动端上传/" + SAFE_NAME
        )).thenReturn(false);
        when(files.insertMobileUploadedFile(
            anyString(),
            eq(PROJECT_ID),
            eq(DIRECTORY_ID),
            eq(SAFE_NAME),
            eq("DOCUMENT"),
            eq(CONTENT_TYPE),
            eq(128L),
            anyString(),
            eq("移动端上传/" + SAFE_NAME),
            eq(CHECKSUM),
            eq("FIELD"),
            eq("V1"),
            eq(USER_ID)
        )).thenReturn(FILE_ID);
        when(files.upsertStorageObject(object, USER_ID)).thenReturn(201L);
        when(files.insertActiveObjectVersion(
            FILE_ID,
            201L,
            "V1",
            object,
            USER_ID
        )).thenReturn(211L);
        when(events.record(
            eq("FILE"),
            eq(PROJECT_ID),
            eq("FILE_RESOURCE"),
            eq(String.valueOf(FILE_ID)),
            eq("field_upload.available"),
            eq(USER_ID),
            eq("MOBILE"),
            eq("移动端文件已上传"),
            anyString()
        )).thenReturn(301L);
        when(uploads.markAvailable(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            FILE_ID,
            CHECKSUM
        )).thenReturn(1);
        when(uploads.transitionArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.PROMOTED,
            ArtifactState.HELD,
            ArtifactState.ATTACHED
        )).thenReturn(1);
        when(uploads.transitionArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.QUARANTINE,
            ArtifactState.HELD,
            ArtifactState.CLEANUP_PENDING
        )).thenReturn(1);

        FieldUploadCommitService.CommitResult result = service.commit(
            UPLOAD_ID,
            USER_ID,
            PROJECT_ID,
            SAFE_NAME,
            CONTENT_TYPE,
            FieldUploadPolicy.UploadKind.PDF,
            "现场记录",
            object
        );

        assertThat(result).isEqualTo(
            new FieldUploadCommitService.CommitResult(FILE_ID, DIRECTORY_ID, 301L)
        );
        InOrder order = inOrder(directories, files, events, uploads, audit);
        order.verify(directories).requireOrCreateFieldUploadInbox(PROJECT_ID, USER_ID);
        order.verify(files).activeLogicalFileExists(
            PROJECT_ID,
            "移动端上传/" + SAFE_NAME
        );
        order.verify(files).insertMobileUploadedFile(
            anyString(),
            eq(PROJECT_ID),
            eq(DIRECTORY_ID),
            eq(SAFE_NAME),
            eq("DOCUMENT"),
            eq(CONTENT_TYPE),
            eq(128L),
            anyString(),
            eq("移动端上传/" + SAFE_NAME),
            eq(CHECKSUM),
            eq("FIELD"),
            eq("V1"),
            eq(USER_ID)
        );
        order.verify(files).upsertStorageObject(object, USER_ID);
        order.verify(files).insertActiveObjectVersion(
            FILE_ID,
            201L,
            "V1",
            object,
            USER_ID
        );
        order.verify(events).record(
            eq("FILE"),
            eq(PROJECT_ID),
            eq("FILE_RESOURCE"),
            eq(String.valueOf(FILE_ID)),
            eq("field_upload.available"),
            eq(USER_ID),
            eq("MOBILE"),
            eq("移动端文件已上传"),
            anyString()
        );
        order.verify(uploads).markAvailable(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            FILE_ID,
            CHECKSUM
        );
        order.verify(uploads).transitionArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.PROMOTED,
            ArtifactState.HELD,
            ArtifactState.ATTACHED
        );
        order.verify(uploads).transitionArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.QUARANTINE,
            ArtifactState.HELD,
            ArtifactState.CLEANUP_PENDING
        );
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> auditDetails =
            ArgumentCaptor.forClass(Map.class);
        order.verify(audit).record(
            eq(PROJECT_ID),
            eq("mobile"),
            eq("mobile.file.upload"),
            eq("FILE"),
            eq(String.valueOf(FILE_ID)),
            eq(USER_ID),
            auditDetails.capture()
        );
        assertThat(auditDetails.getValue())
            .containsEntry("directoryKey", "FIELD_UPLOAD_INBOX")
            .containsEntry("version", "V1")
            .doesNotContainKeys(
                "bucket",
                "objectKey",
                "storageUri",
                "logicalPath",
                "nasPath"
            );

        ArgumentCaptor<String> eventPayload = ArgumentCaptor.forClass(String.class);
        verify(events).record(
            eq("FILE"),
            eq(PROJECT_ID),
            eq("FILE_RESOURCE"),
            eq(String.valueOf(FILE_ID)),
            eq("field_upload.available"),
            eq(USER_ID),
            eq("MOBILE"),
            eq("移动端文件已上传"),
            eventPayload.capture()
        );
        assertThat(eventPayload.getValue())
            .contains("\"directoryKey\":\"FIELD_UPLOAD_INBOX\"")
            .doesNotContain(
                "private-bucket",
                "objects/aa/private-key",
                "object://asset/"
            );
    }

    @Test
    void sanitizesUnexpectedDatabaseFailureWithoutRetainingStorageSecrets() {
        StorageService.ObjectWriteResult object = object();
        when(directories.requireOrCreateFieldUploadInbox(PROJECT_ID, USER_ID))
            .thenReturn(new FieldUploadDirectoryResolver.Directory(
                DIRECTORY_ID,
                "移动端上传",
                "移动端上传"
            ));
        when(files.activeLogicalFileExists(
            PROJECT_ID,
            "移动端上传/" + SAFE_NAME
        )).thenReturn(false);
        when(files.insertMobileUploadedFile(
            anyString(),
            eq(PROJECT_ID),
            eq(DIRECTORY_ID),
            eq(SAFE_NAME),
            eq("DOCUMENT"),
            eq(CONTENT_TYPE),
            eq(128L),
            anyString(),
            eq("移动端上传/" + SAFE_NAME),
            eq(CHECKSUM),
            eq("FIELD"),
            eq("V1"),
            eq(USER_ID)
        )).thenReturn(FILE_ID);
        when(files.upsertStorageObject(object, USER_ID)).thenThrow(
            new IllegalStateException(
                "bucket=private-bucket objectKey=objects/aa/private-key"
            )
        );

        assertThatThrownBy(() -> service.commit(
            UPLOAD_ID,
            USER_ID,
            PROJECT_ID,
            SAFE_NAME,
            CONTENT_TYPE,
            FieldUploadPolicy.UploadKind.PDF,
            null,
            object
        )).isInstanceOfSatisfying(
            com.zhuoyu.delivery.shared.exception.BusinessException.class,
            exception -> {
                assertThat(exception.getCode()).isEqualTo("FIELD_UPLOAD_COMMIT_FAILED");
                assertThat(exception.getStatus())
                    .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
                assertThat(exception.getMessage())
                    .doesNotContain("private-bucket", "objects/aa/private-key");
                assertThat(exception.getCause()).isNull();
            }
        );
        verify(events, never()).record(
            anyString(),
            eq(PROJECT_ID),
            anyString(),
            anyString(),
            anyString(),
            eq(USER_ID),
            anyString(),
            anyString(),
            anyString()
        );
        verify(uploads, never()).markAvailable(
            eq(PROJECT_ID),
            eq(USER_ID),
            eq(UPLOAD_ID),
            eq(FILE_ID),
            anyString()
        );
    }

    @Test
    void rejectsImageSubtypeThatIsOutsideTheApprovedPhotoAllowlist() {
        StorageService.ObjectWriteResult svg = new StorageService.ObjectWriteResult(
            "MINIO",
            "private-bucket",
            "objects/aa/private-key",
            "etag",
            CHECKSUM,
            "image/svg+xml",
            128L,
            "b".repeat(64),
            Instant.parse("2026-07-23T05:00:00Z")
        );

        assertThatThrownBy(() -> service.commit(
            UPLOAD_ID,
            USER_ID,
            PROJECT_ID,
            "site.svg",
            "image/svg+xml",
            FieldUploadPolicy.UploadKind.PHOTO,
            null,
            svg
        )).isInstanceOfSatisfying(
            com.zhuoyu.delivery.shared.exception.BusinessException.class,
            exception -> {
                assertThat(exception.getCode()).isEqualTo("FIELD_UPLOAD_KIND_MISMATCH");
                assertThat(exception.getStatus())
                    .isEqualTo(HttpStatus.PRECONDITION_FAILED);
            }
        );
        verifyNoInteractions(directories, files, events, audit);
    }

    @Test
    void refusesANameCollisionInsteadOfOverwritingAnExistingFile() {
        when(directories.requireOrCreateFieldUploadInbox(PROJECT_ID, USER_ID))
            .thenReturn(new FieldUploadDirectoryResolver.Directory(
                DIRECTORY_ID,
                "移动端上传",
                "移动端上传"
            ));
        when(files.activeLogicalFileExists(
            PROJECT_ID,
            "移动端上传/" + SAFE_NAME
        )).thenReturn(true);

        assertThatThrownBy(() -> service.commit(
            UPLOAD_ID,
            USER_ID,
            PROJECT_ID,
            SAFE_NAME,
            CONTENT_TYPE,
            FieldUploadPolicy.UploadKind.PDF,
            null,
            object()
        )).isInstanceOfSatisfying(
            com.zhuoyu.delivery.shared.exception.BusinessException.class,
            exception -> {
                assertThat(exception.getCode()).isEqualTo("FIELD_UPLOAD_NAME_CONFLICT");
                assertThat(exception.getStatus()).isEqualTo(HttpStatus.CONFLICT);
            }
        );
        verify(files, never()).insertMobileUploadedFile(
            anyString(),
            eq(PROJECT_ID),
            eq(DIRECTORY_ID),
            anyString(),
            anyString(),
            anyString(),
            eq(128L),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            eq(USER_ID)
        );
        verifyNoInteractions(events, audit);
        verify(uploads, never()).markAvailable(
            eq(PROJECT_ID),
            eq(USER_ID),
            eq(UPLOAD_ID),
            eq(FILE_ID),
            anyString()
        );
    }

    private StorageService.ObjectWriteResult object() {
        return new StorageService.ObjectWriteResult(
            "MINIO",
            "private-bucket",
            "objects/aa/private-key",
            "etag",
            CHECKSUM,
            CONTENT_TYPE,
            128L,
            "b".repeat(64),
            Instant.parse("2026-07-23T05:00:00Z")
        );
    }
}
