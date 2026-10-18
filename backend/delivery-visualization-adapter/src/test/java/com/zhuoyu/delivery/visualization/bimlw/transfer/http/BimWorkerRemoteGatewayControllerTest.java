package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerTransferContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerSourceTransferService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

class BimWorkerRemoteGatewayControllerTest {

    private static final String A64 = "a".repeat(64);
    private static final String B64 = "b".repeat(64);
    private static final String C64 = "c".repeat(64);
    private static final String D64 = "d".repeat(64);
    private static final String E64 = "e".repeat(64);
    private static final String F64 = "f".repeat(64);

    @Test
    void exposesOnlyTheFrozenInternalGatewayBase() {
        RequestMapping mapping = BimWorkerRemoteGatewayController.class
            .getAnnotation(RequestMapping.class);

        assertThat(mapping.value()).containsExactly(
            "/api/internal/bim-worker/v1"
        );
    }

    @Test
    void staysAbsentUnlessTheRemoteGatewayIsExplicitlyEnabled() {
        ConditionalOnProperty gate = BimWorkerRemoteGatewayController.class
            .getAnnotation(ConditionalOnProperty.class);

        assertThat(gate.name()).containsExactly(
            "delivery.bim-lw.remote-gateway.enabled"
        );
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();
    }

    @Test
    void issuesATicketWithTheCertificateBoundNodeInsteadOfAHeader() {
        BimWorkerRemoteGatewayFacade gateway = mock(
            BimWorkerRemoteGatewayFacade.class
        );
        BimWorkerRemoteGatewayController controller =
            new BimWorkerRemoteGatewayController(gateway);
        BimWorkerTransferContracts.ExportTicketRequest request = ticketRequest();
        BimWorkerTransferContracts.ExportTicket response = mock(
            BimWorkerTransferContracts.ExportTicket.class
        );
        when(gateway.issueTicket(request, "bimnode_" + B64))
            .thenReturn(response);

        assertThat(controller.issueTicket(nodePrincipal(), request))
            .isSameAs(response);
    }

    @Test
    void acceptsTheAuthenticatedNodePrincipalShapeUsedBySpringMvc() {
        BimWorkerRemoteGatewayFacade gateway = mock(
            BimWorkerRemoteGatewayFacade.class
        );
        BimWorkerRemoteGatewayController controller =
            new BimWorkerRemoteGatewayController(gateway);
        BimWorkerTransferContracts.ExportTicketRequest request = ticketRequest();
        BimWorkerTransferContracts.ExportTicket response = mock(
            BimWorkerTransferContracts.ExportTicket.class
        );
        when(gateway.issueTicket(request, "bimnode_" + B64))
            .thenReturn(response);
        Principal authentication = new UsernamePasswordAuthenticationToken(
            nodePrincipal(),
            null,
            java.util.List.of()
        );

        assertThat(controller.issueTicket(authentication, request))
            .isSameAs(response);
    }

    @Test
    void rejectsAnOrdinaryPrincipalAtTheControllerBoundary() {
        BimWorkerRemoteGatewayController controller =
            new BimWorkerRemoteGatewayController(
                mock(BimWorkerRemoteGatewayFacade.class)
            );
        Principal untrusted = () -> "bimnode_" + B64;

        assertThatThrownBy(() -> controller.issueTicket(untrusted, ticketRequest()))
            .isInstanceOf(BimWorkerRemoteIdentityException.class)
            .hasMessage("worker device identity is unavailable");
    }

    @Test
    void streamsOneExactRangeAndClosesItsGrant() throws IOException {
        byte[] bytes = "ISO-10303-21".getBytes();
        BimWorkerRemoteGatewayFacade gateway = mock(
            BimWorkerRemoteGatewayFacade.class
        );
        BimWorkerRemoteGatewayFacade.SourceRange range =
            mock(BimWorkerRemoteGatewayFacade.SourceRange.class);
        when(range.inputStream()).thenReturn(new ByteArrayInputStream(bytes));
        when(range.totalSizeBytes()).thenReturn(99L);
        when(range.offset()).thenReturn(10L);
        when(range.length()).thenReturn(bytes.length);
        when(range.contentType()).thenReturn("application/ifc");
        when(range.sourceFormat()).thenReturn("IFC");
        when(range.contentSha256()).thenReturn(A64);
        BimWorkerTransferContracts.RangeRequest request = rangeRequest(bytes.length);
        when(gateway.openRange(request, "bimnode_" + B64)).thenReturn(range);
        BimWorkerRemoteGatewayController controller =
            new BimWorkerRemoteGatewayController(gateway);

        var response = controller.openRange(nodePrincipal(), request);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        response.getBody().writeTo(output);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE))
            .isEqualTo("bytes 10-21/99");
        assertThat(response.getHeaders().getFirst("X-Bim-Source-Format"))
            .isEqualTo("IFC");
        assertThat(response.getHeaders().getFirst("X-Bim-Source-Sha256"))
            .isEqualTo(A64);
        assertThat(output.toByteArray()).isEqualTo(bytes);
        verify(range).close();
    }

    @Test
    void uploadsAMultipartBodyAsAStreamAndRejectsPathDrift() throws Exception {
        byte[] bytes = "fragment".getBytes();
        BimWorkerRemoteGatewayFacade gateway = mock(
            BimWorkerRemoteGatewayFacade.class
        );
        BimWorkerRemoteGatewayController controller =
            new BimWorkerRemoteGatewayController(gateway);
        BimWorkerUploadContracts.PartUploadRequest request = partRequest(
            "bimupload_" + A64,
            bytes
        );
        MockMultipartFile content = new MockMultipartFile(
            "content",
            "part.bin",
            "application/octet-stream",
            bytes
        );
        BimWorkerUploadContracts.PartUploadResponse response = mock(
            BimWorkerUploadContracts.PartUploadResponse.class
        );
        when(gateway.uploadPart(
            eq(request),
            eq("bimnode_" + B64),
            eq((long) bytes.length),
            any(java.io.InputStream.class)
        )).thenReturn(response);

        assertThat(controller.uploadPart(
            nodePrincipal(),
            "bimupload_" + A64,
            request,
            content
        )).isSameAs(response);

        assertThatThrownBy(() -> controller.uploadPart(
            nodePrincipal(),
            "bimupload_" + F64,
            request,
            content
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("upload session path does not match request body");
    }

    @Test
    void multipartPartRouteDoesNotCarryCredentialsInTheUrl() throws Exception {
        Method method = BimWorkerRemoteGatewayController.class.getMethod(
            "uploadPart",
            Principal.class,
            String.class,
            BimWorkerUploadContracts.PartUploadRequest.class,
            org.springframework.web.multipart.MultipartFile.class
        );
        PostMapping mapping = method.getAnnotation(PostMapping.class);

        assertThat(mapping.path()).containsExactly(
            "/artifact-uploads/{sessionHandle}/parts"
        );
        assertThat(String.join(" ", mapping.path()))
            .doesNotContainIgnoringCase("credential", "token", "bucket", "key");
    }

    @Test
    void delegatesPublicationStatusAndCleanupToTheCertificateBoundNode() {
        BimWorkerRemoteGatewayFacade gateway = mock(
            BimWorkerRemoteGatewayFacade.class
        );
        BimWorkerRemoteGatewayController controller =
            new BimWorkerRemoteGatewayController(gateway);
        String commandHandle = "bimcmd_" + C64;
        String attemptHandle = "bimattempt_" + E64;
        var statusRequest = publicationStatusRequest();
        var acknowledgementRequest = cleanupAcknowledgementRequest();
        var statusResponse = mock(
            BimWorkerPublicationContracts.PublicationStatusResponse.class
        );
        var authorization = mock(
            BimWorkerPublicationContracts.CleanupAuthorization.class
        );
        var acknowledgement = mock(
            BimWorkerPublicationContracts.CleanupAcknowledgementResponse.class
        );
        when(gateway.publicationStatus(
            commandHandle,
            statusRequest,
            "bimnode_" + B64
        )).thenReturn(statusResponse);
        when(gateway.authorizeCleanup(
            attemptHandle,
            statusRequest,
            "bimnode_" + B64
        )).thenReturn(authorization);
        when(gateway.acknowledgeCleanup(
            attemptHandle,
            acknowledgementRequest,
            "bimnode_" + B64
        )).thenReturn(acknowledgement);

        assertThat(controller.publicationStatus(
            nodePrincipal(),
            commandHandle,
            statusRequest
        )).isSameAs(statusResponse);
        assertThat(controller.authorizeCleanup(
            nodePrincipal(),
            attemptHandle,
            statusRequest
        )).isSameAs(authorization);
        assertThat(controller.acknowledgeCleanup(
            nodePrincipal(),
            attemptHandle,
            acknowledgementRequest
        )).isSameAs(acknowledgement);
    }

    @Test
    void freezesPublicationAndCleanupRouteShapesWithoutCredentialsInPaths()
        throws Exception {
        assertPostPath(
            "publicationStatus",
            "/publications/{commandHandle}",
            String.class,
            BimWorkerPublicationContracts.PublicationStatusRequest.class
        );
        assertPostPath(
            "authorizeCleanup",
            "/attempts/{attemptHandle}/cleanup-authorization",
            String.class,
            BimWorkerPublicationContracts.PublicationStatusRequest.class
        );
        assertPostPath(
            "acknowledgeCleanup",
            "/attempts/{attemptHandle}/cleanup-acknowledgements",
            String.class,
            BimWorkerPublicationContracts.CleanupAcknowledgementRequest.class
        );
    }

    @Test
    void rejectsCleanupWhenTheAttemptPathDoesNotMatchTheSignedBody() {
        BimWorkerRemoteGatewayController controller =
            new BimWorkerRemoteGatewayController(
                mock(BimWorkerRemoteGatewayFacade.class)
            );

        assertThatThrownBy(() -> controller.authorizeCleanup(
            nodePrincipal(),
            "bimattempt_" + A64,
            publicationStatusRequest()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("cleanup attempt path does not match request body");
        assertThatThrownBy(() -> controller.acknowledgeCleanup(
            nodePrincipal(),
            "bimattempt_" + A64,
            cleanupAcknowledgementRequest()
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("cleanup attempt path does not match request body");
    }

    private static BimWorkerRemoteNodePrincipal nodePrincipal() {
        return new BimWorkerRemoteNodePrincipal(
            "bimnode_" + B64,
            "certfp_" + C64
        );
    }

    private static BimWorkerTransferContracts.ExportTicketRequest ticketRequest() {
        return new BimWorkerTransferContracts.ExportTicketRequest(
            metadata(),
            binding(),
            "bimcred_" + D64
        );
    }

    private static BimWorkerTransferContracts.RangeRequest rangeRequest(int length) {
        return new BimWorkerTransferContracts.RangeRequest(
            "bimsession_" + A64,
            "biminstance_" + C64,
            "bimcred_" + D64,
            "bimnode_" + B64,
            "bimattempt_" + E64,
            7L,
            F64,
            10L,
            length
        );
    }

    private static BimWorkerUploadContracts.PartUploadRequest partRequest(
        String sessionHandle,
        byte[] bytes
    ) {
        return new BimWorkerUploadContracts.PartUploadRequest(
            metadata(),
            binding(),
            sessionHandle,
            "bimuploadcred_" + C64,
            BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL,
            "bimuploadobject_" + D64,
            1,
            0L,
            bytes.length,
            A64,
            true
        );
    }

    private static BimWorkerPublicationContracts.PublicationStatusRequest
        publicationStatusRequest() {
        return new BimWorkerPublicationContracts.PublicationStatusRequest(
            metadata(),
            binding()
        );
    }

    private static BimWorkerPublicationContracts.CleanupAcknowledgementRequest
        cleanupAcknowledgementRequest() {
        return new BimWorkerPublicationContracts.CleanupAcknowledgementRequest(
            metadata(),
            binding(),
            "bimcleanupauth_" + A64,
            "bimcleanup_" + B64,
            "bimpublication_" + C64,
            "bimbatch_" + D64,
            E64,
            BimWorkerPublicationContracts.CleanupResult.DELETED,
            null,
            null,
            F64,
            Instant.parse("2026-08-08T00:00:01Z")
        );
    }

    private static void assertPostPath(
        String methodName,
        String expectedPath,
        Class<?> pathType,
        Class<?> bodyType
    ) throws Exception {
        Method method = BimWorkerRemoteGatewayController.class.getMethod(
            methodName,
            Principal.class,
            pathType,
            bodyType
        );
        PostMapping mapping = method.getAnnotation(PostMapping.class);

        assertThat(List.of(mapping.path(), mapping.value()))
            .flatMap(java.util.Arrays::asList)
            .containsExactly(expectedPath);
        assertThat(expectedPath).doesNotContainIgnoringCase(
            "credential",
            "token",
            "bucket",
            "object-key"
        );
    }

    private static BimWorkerProtocolV1.Metadata metadata() {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            "bimrequest_" + A64,
            Instant.parse("2026-08-08T00:00:00Z")
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            "bimnode_" + B64,
            "bimattempt_" + E64,
            7L,
            F64
        );
    }
}
