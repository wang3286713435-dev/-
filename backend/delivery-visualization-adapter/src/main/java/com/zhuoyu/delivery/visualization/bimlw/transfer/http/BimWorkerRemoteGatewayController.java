package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerRemoteGatewayRoutes;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerTransferContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import java.io.IOException;
import java.io.InputStream;
import java.security.Principal;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** Device-certificate-only HTTP transport for the remote BIM worker. */
@RestController
@RequestMapping(BimWorkerRemoteGatewayRoutes.BASE)
@ConditionalOnProperty(
    name = "delivery.bim-lw.remote-gateway.enabled",
    havingValue = "true"
)
public final class BimWorkerRemoteGatewayController {

    private static final int STREAM_BUFFER_BYTES = 64 * 1024;

    private final BimWorkerRemoteGatewayFacade gateway;

    public BimWorkerRemoteGatewayController(
        BimWorkerRemoteGatewayFacade gateway
    ) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    @PostMapping("/source/export-tickets")
    public BimWorkerTransferContracts.ExportTicket issueTicket(
        Principal principal,
        @RequestBody BimWorkerTransferContracts.ExportTicketRequest request
    ) {
        return gateway.issueTicket(request, requireNodeId(principal));
    }

    @PostMapping("/source/transfer-sessions")
    public BimWorkerTransferContracts.TransferSession exchangeTicket(
        Principal principal,
        @RequestBody BimWorkerTransferContracts.TicketExchangeRequest request
    ) {
        return gateway.exchangeTicket(request, requireNodeId(principal));
    }

    @PostMapping("/source/ranges")
    public ResponseEntity<StreamingResponseBody> openRange(
        Principal principal,
        @RequestBody BimWorkerTransferContracts.RangeRequest request
    ) {
        BimWorkerRemoteGatewayFacade.SourceRange range = gateway.openRange(
            request,
            requireNodeId(principal)
        );
        StreamingResponseBody body = output -> {
            try (range; InputStream input = range.inputStream()) {
                copyExact(input, output, range.length());
            }
        };
        long endInclusive = Math.addExact(
            range.offset(),
            range.length() - 1L
        );
        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
            .contentType(MediaType.parseMediaType(range.contentType()))
            .contentLength(range.length())
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .header(
                HttpHeaders.CONTENT_RANGE,
                "bytes "
                    + range.offset()
                    + "-"
                    + endInclusive
                    + "/"
                    + range.totalSizeBytes()
            )
            .header("X-Bim-Source-Format", range.sourceFormat())
            .header("X-Bim-Source-Sha256", range.contentSha256())
            .body(body);
    }

    @PostMapping("/artifact-uploads")
    public BimWorkerUploadContracts.MultipartCreateResponse createUpload(
        Principal principal,
        @RequestBody BimWorkerUploadContracts.MultipartCreateRequest request
    ) {
        return gateway.createUpload(request, requireNodeId(principal));
    }

    @PostMapping(
        path = "/artifact-uploads/{sessionHandle}/parts",
        consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    public BimWorkerUploadContracts.PartUploadResponse uploadPart(
        Principal principal,
        @PathVariable String sessionHandle,
        @RequestPart("metadata") BimWorkerUploadContracts.PartUploadRequest request,
        @RequestPart("content") MultipartFile content
    ) throws IOException {
        requireSameHandle(
            sessionHandle,
            request.sessionHandle(),
            "upload session path does not match request body"
        );
        try (InputStream body = content.getInputStream()) {
            return gateway.uploadPart(
                request,
                requireNodeId(principal),
                content.getSize(),
                body
            );
        }
    }

    @PostMapping("/artifact-uploads/{sessionHandle}:finalize")
    public BimWorkerUploadContracts.MultipartFinalizeResponse finalizeUpload(
        Principal principal,
        @PathVariable String sessionHandle,
        @RequestBody BimWorkerUploadContracts.MultipartFinalizeRequest request
    ) {
        requireSameHandle(
            sessionHandle,
            request.sessionHandle(),
            "upload session path does not match request body"
        );
        return gateway.finalizeUpload(request, requireNodeId(principal));
    }

    @PostMapping("/publications/{commandHandle}")
    public BimWorkerPublicationContracts.PublicationStatusResponse
        publicationStatus(
            Principal principal,
            @PathVariable String commandHandle,
            @RequestBody
            BimWorkerPublicationContracts.PublicationStatusRequest request
        ) {
        return gateway.publicationStatus(
            commandHandle,
            request,
            requireNodeId(principal)
        );
    }

    @PostMapping("/attempts/{attemptHandle}/cleanup-authorization")
    public BimWorkerPublicationContracts.CleanupAuthorization authorizeCleanup(
        Principal principal,
        @PathVariable String attemptHandle,
        @RequestBody
        BimWorkerPublicationContracts.PublicationStatusRequest request
    ) {
        requireSameHandle(
            attemptHandle,
            request.binding().attemptHandle(),
            "cleanup attempt path does not match request body"
        );
        return gateway.authorizeCleanup(
            attemptHandle,
            request,
            requireNodeId(principal)
        );
    }

    @PostMapping("/attempts/{attemptHandle}/cleanup-acknowledgements")
    public BimWorkerPublicationContracts.CleanupAcknowledgementResponse
        acknowledgeCleanup(
            Principal principal,
            @PathVariable String attemptHandle,
            @RequestBody
            BimWorkerPublicationContracts.CleanupAcknowledgementRequest request
        ) {
        requireSameHandle(
            attemptHandle,
            request.binding().attemptHandle(),
            "cleanup attempt path does not match request body"
        );
        return gateway.acknowledgeCleanup(
            attemptHandle,
            request,
            requireNodeId(principal)
        );
    }

    private static String requireNodeId(Principal principal) {
        if (principal instanceof BimWorkerRemoteNodePrincipal trusted) {
            return trusted.nodeId();
        }
        if (principal instanceof Authentication authentication
            && authentication.isAuthenticated()
            && authentication.getPrincipal()
                instanceof BimWorkerRemoteNodePrincipal trusted) {
            return trusted.nodeId();
        }
        throw new BimWorkerRemoteIdentityException(
            "worker device identity is unavailable"
        );
    }

    private static void requireSameHandle(
        String pathValue,
        String bodyValue,
        String safeMessage
    ) {
        if (!Objects.equals(pathValue, bodyValue)) {
            throw new IllegalArgumentException(safeMessage);
        }
    }

    private static void copyExact(
        InputStream input,
        java.io.OutputStream output,
        long expectedBytes
    ) throws IOException {
        byte[] buffer = new byte[STREAM_BUFFER_BYTES];
        long remaining = expectedBytes;
        while (remaining > 0L) {
            int read = input.read(
                buffer,
                0,
                (int) Math.min(buffer.length, remaining)
            );
            if (read < 0) {
                throw new IOException("source range ended before declared length");
            }
            output.write(buffer, 0, read);
            remaining -= read;
        }
        if (input.read() >= 0) {
            throw new IOException("source range exceeded declared length");
        }
    }
}
