package com.zhuoyu.delivery.mobile.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadApplicationService;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDtos.FieldUploadResponse;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDtos.UploadState;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class MobileUploadControllerTest {

    private final MobileFeatureGate features = mock(MobileFeatureGate.class);
    private final MobilePrincipalAccessor principals =
        mock(MobilePrincipalAccessor.class);
    private final FieldUploadApplicationService uploads =
        mock(FieldUploadApplicationService.class);
    private MobileUploadController controller;

    @BeforeEach
    void setUp() {
        var principal = new AuthenticatedPrincipal(7L, "employee", 503L);
        when(principals.requireCurrent()).thenReturn(new CurrentMobileSession(
            principal,
            new MobileSessionIdentity(81L, "device-1")
        ));
        controller = new MobileUploadController(features, principals, uploads);
    }

    @Test
    void forwardsBatchAndIdempotencyMetadataAfterMobileChecks() {
        MockMultipartFile file = new MockMultipartFile(
            "file",
            "report.pdf",
            "application/pdf",
            "%PDF-1.7\n%%EOF".getBytes()
        );
        FieldUploadResponse available = response(UploadState.AVAILABLE, 91L, null);
        when(uploads.upload(
            7L,
            503L,
            "idem-20260723-0001",
            "batch-20260723-0001",
            1,
            0,
            file,
            "项目周报.docx",
            "现场记录"
        )).thenReturn(available);

        var response = controller.upload(
            503L,
            "idem-20260723-0001",
            file,
            "batch-20260723-0001",
            1,
            0,
            "项目周报.docx",
            "现场记录"
        );

        verify(features).requireUpload();
        verify(principals).requireCurrent();
        assertThat(response.data().uploadId()).isEqualTo("41");
        assertThat(response.data().fileId()).isEqualTo(91L);
        assertThat(response.data().state())
            .isEqualTo(com.zhuoyu.delivery.mobile.upload.UploadState.AVAILABLE);
        assertThat(response.data().progressPercent()).isEqualTo(100);
        assertThat(response.data().rejectionReason()).isNull();
    }

    @Test
    void statusIsScopedToCurrentMobileEmployeeAndMapsRejectionReason() {
        FieldUploadResponse rejected = response(
            UploadState.REJECTED,
            null,
            "文件未通过安全检查"
        );
        when(uploads.status(7L, 503L, 41L)).thenReturn(rejected);

        var response = controller.status(503L, 41L);

        verify(features).requireUpload();
        verify(principals).requireCurrent();
        verify(uploads).status(7L, 503L, 41L);
        assertThat(response.data().state())
            .isEqualTo(com.zhuoyu.delivery.mobile.upload.UploadState.REJECTED);
        assertThat(response.data().rejectionReason())
            .isEqualTo("文件未通过安全检查");
    }

    private FieldUploadResponse response(
        UploadState state,
        Long fileId,
        String message
    ) {
        Instant now = Instant.parse("2026-07-23T05:00:00Z");
        return new FieldUploadResponse(
            41L,
            503L,
            fileId,
            state,
            "report.pdf",
            "report_uploaded.pdf",
            "application/pdf",
            128L,
            "现场记录",
            "FIELD_UPLOAD_INBOX",
            "移动端上传",
            fileId == null ? null : 301L,
            state == UploadState.REJECTED
                ? "FIELD_UPLOAD_REJECTED"
                : null,
            message,
            now,
            now
        );
    }
}
