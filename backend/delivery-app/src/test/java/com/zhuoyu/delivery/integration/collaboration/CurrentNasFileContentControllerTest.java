package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryService;
import com.zhuoyu.delivery.datasteward.officepreview.BoundedOfficeConverter;
import com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.nas.CurrentNasFileReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;

class CurrentNasFileContentControllerTest {
    private static final long PROJECT = 842L;
    private static final long INTERNAL_FILE = 145438L;
    private static final String FILE = "file_test";
    private static final String NAME = "智能楼宇专用物联网架构有哪几种.docx";
    private final UnifiedFileQueryService queries = mock(UnifiedFileQueryService.class);
    private final DataHubUnifiedFileAccessTargetGatewayAdapter targets = mock(DataHubUnifiedFileAccessTargetGatewayAdapter.class);
    private final CurrentNasFileReadPort reader = mock(CurrentNasFileReadPort.class);
    private final CurrentNasFileReadPort.Prepared source = mock(CurrentNasFileReadPort.Prepared.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<OfficePreviewService> office = mock(ObjectProvider.class);
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final CurrentNasFileContentController controller;

    CurrentNasFileContentControllerTest() {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setAssetShareEnabled(true);
        controller = new CurrentNasFileContentController(properties, queries, targets, reader, office);
        when(targets.resolveRegisteredNasFile(PROJECT, FILE)).thenReturn(INTERNAL_FILE);
    }

    private void allow(Set<FileAction> actions, String revision) {
        var identity = new UnifiedFileDtos.ResourceIdentity(null, null, FILE, revision, null, null, null, null);
        var access = new UnifiedFileDtos.ResourceAccess("842", identity, "FILE", "ACTIVE",
            "NAS_READ_ONLY", FileAvailabilityReason.AVAILABLE, actions);
        var detail = mock(UnifiedFileDtos.FileDetail.class);
        when(detail.access()).thenReturn(access);
        when(queries.detail(PROJECT, null, FILE)).thenReturn(detail);
    }

    @Test
    void downloadsCurrentBytesWithoutOpeningAnOfficeConverterOrIssuingObjectTickets() throws Exception {
        allow(Set.of(FileAction.VIEW, FileAction.DOWNLOAD), null);
        byte[] bytes = {80, 75, 3, 4, 23};
        when(reader.prepareDownload(eq(PROJECT), eq(INTERNAL_FILE), any())).thenReturn(source);
        when(source.fileName()).thenReturn(NAME);
        when(source.sizeBytes()).thenReturn((long) bytes.length);
        when(source.openStream()).thenReturn(new ByteArrayInputStream(bytes));

        controller.download(PROJECT, FILE, null, response);
        assertThat(response.getContentAsByteArray()).isEqualTo(bytes);
        assertThat(response.getHeader("Cache-Control")).contains("private", "no-store");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        var disposition = ContentDisposition.parse(response.getHeader("Content-Disposition"));
        assertThat(disposition.isAttachment()).isTrue();
        assertThat(disposition.getFilename()).isEqualTo(NAME);
        verify(source).requireCurrent();
        verify(source).close();
        verifyNoInteractions(office);
    }

    @Test
    void convertsAuthorizedOfficeToInlinePdfAndRevalidatesBeforeDelivery() throws Exception {
        allow(Set.of(FileAction.VIEW, FileAction.PREVIEW), null);
        var converter = mock(OfficePreviewService.class);
        when(office.getIfAvailable()).thenReturn(converter);
        when(reader.prepare(eq(PROJECT), eq(INTERNAL_FILE), any())).thenReturn(source);
        when(source.fileName()).thenReturn(NAME);
        when(source.archiveOnly()).thenReturn(true);
        byte[] input = {80, 75, 3, 4};
        byte[] pdf = "%PDF-test".getBytes(StandardCharsets.US_ASCII);
        when(source.openStream()).thenReturn(new ByteArrayInputStream(input));
        when(source.sizeBytes()).thenReturn(4L);
        when(source.sha256()).thenReturn("a".repeat(64));
        when(converter.renderReadOnlySnapshot(eq("docx"), eq("a".repeat(64)), eq(4L), any(), any()))
            .thenReturn(new BoundedOfficeConverter.Pdf(pdf, "b".repeat(64), 1));

        controller.preview(PROJECT, FILE, null, response);
        assertThat(response.getContentAsByteArray()).isEqualTo(pdf);
        assertThat(response.getContentType()).isEqualTo("application/pdf");
        var disposition = ContentDisposition.parse(response.getHeader("Content-Disposition"));
        assertThat(disposition.isInline()).isTrue();
        assertThat(disposition.getFilename()).isEqualTo("智能楼宇专用物联网架构有哪几种.pdf");
        verify(source).requireCurrent();
        verify(source).close();
    }

    @Test
    void aNonMemberCannotReadAnotherProjectEvenWithAnOpaqueHandle() {
        when(queries.detail(843L, null, FILE)).thenThrow(new BusinessException(
            "PROJECT_ACCESS_DENIED", "无权限", HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> controller.download(843L, FILE, null, response)).isInstanceOf(BusinessException.class);
        assertThat(response.getContentAsByteArray()).isEmpty();
        verifyNoInteractions(reader, targets);
    }

    @Test
    void deniedActionAndExistingRevisionDoNotFallThroughToNas() {
        allow(Set.of(FileAction.VIEW), null);
        assertThatThrownBy(() -> controller.download(PROJECT, FILE, null, response)).isInstanceOf(BusinessException.class);
        allow(Set.of(FileAction.VIEW, FileAction.PREVIEW), "rev_real");
        assertThatThrownBy(() -> controller.preview(PROJECT, FILE, null, response)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(reader, targets);
    }

    @Test
    void aSpoofedPdfDoesNotInlineEvenIfReadActionIsPresent() throws Exception {
        allow(Set.of(FileAction.VIEW, FileAction.PREVIEW), null);
        when(reader.prepare(eq(PROJECT), eq(INTERNAL_FILE), any())).thenReturn(source);
        when(source.fileName()).thenReturn("说明.pdf");
        when(source.contentType()).thenReturn("text/html");
        assertThatThrownBy(() -> controller.preview(PROJECT, FILE, null, response)).isInstanceOf(BusinessException.class);
        assertThat(response.getContentAsByteArray()).isEmpty();
        verify(source, never()).openStream();
        verify(source).close();
    }

    @Test
    void aRevokedOrChangedSourceDoesNotReturnBytes() throws Exception {
        allow(Set.of(FileAction.VIEW, FileAction.DOWNLOAD), null);
        when(reader.prepareDownload(eq(PROJECT), eq(INTERNAL_FILE), any())).thenReturn(source);
        when(source.fileName()).thenReturn(NAME);
        when(source.openStream()).thenReturn(new ByteArrayInputStream(new byte[]{1}));
        doThrow(new BusinessException("SOURCE_CHANGED", "已变化", HttpStatus.CONFLICT)).when(source).requireCurrent();
        assertThatThrownBy(() -> controller.download(PROJECT, FILE, null, response)).isInstanceOf(BusinessException.class);
        assertThat(response.getContentAsByteArray()).isEmpty();
        verify(source).close();
    }
}
