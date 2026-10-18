package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerTransferContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactUploadOperations;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerSourceTransferService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupService;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/** Delegates the wire adapter to the already fenced transfer services. */
public final class ServiceBackedBimWorkerRemoteGatewayFacade
    implements BimWorkerRemoteGatewayFacade {

    private final BimWorkerSourceTransferService sourceTransfer;
    private final BimWorkerArtifactUploadOperations artifactUpload;
    private final BimWorkerPublicationCleanupService publicationCleanup;

    public ServiceBackedBimWorkerRemoteGatewayFacade(
        BimWorkerSourceTransferService sourceTransfer,
        BimWorkerArtifactUploadOperations artifactUpload,
        BimWorkerPublicationCleanupService publicationCleanup
    ) {
        this.sourceTransfer = Objects.requireNonNull(
            sourceTransfer,
            "sourceTransfer"
        );
        this.artifactUpload = Objects.requireNonNull(
            artifactUpload,
            "artifactUpload"
        );
        this.publicationCleanup = Objects.requireNonNull(
            publicationCleanup,
            "publicationCleanup"
        );
    }

    @Override
    public BimWorkerTransferContracts.ExportTicket issueTicket(
        BimWorkerTransferContracts.ExportTicketRequest request,
        String authenticatedNodeId
    ) {
        return sourceTransfer.issueTicket(
            request.metadata(),
            request.binding(),
            request.attemptCredential(),
            authenticatedNodeId
        );
    }

    @Override
    public BimWorkerTransferContracts.TransferSession exchangeTicket(
        BimWorkerTransferContracts.TicketExchangeRequest request,
        String authenticatedNodeId
    ) {
        return sourceTransfer.exchange(request, authenticatedNodeId);
    }

    @Override
    public SourceRange openRange(
        BimWorkerTransferContracts.RangeRequest request,
        String authenticatedNodeId
    ) {
        return new ServiceSourceRange(
            sourceTransfer.openRange(request, authenticatedNodeId)
        );
    }

    @Override
    public BimWorkerUploadContracts.MultipartCreateResponse createUpload(
        BimWorkerUploadContracts.MultipartCreateRequest request,
        String authenticatedNodeId
    ) {
        return artifactUpload.create(request, authenticatedNodeId);
    }

    @Override
    public BimWorkerUploadContracts.PartUploadResponse uploadPart(
        BimWorkerUploadContracts.PartUploadRequest request,
        String authenticatedNodeId,
        long bodySizeBytes,
        InputStream content
    ) {
        if (bodySizeBytes != request.length()) {
            throw new IllegalArgumentException(
                "upload body size does not match request metadata"
            );
        }
        return artifactUpload.uploadPart(
            request,
            authenticatedNodeId,
            content
        );
    }

    @Override
    public BimWorkerUploadContracts.MultipartFinalizeResponse finalizeUpload(
        BimWorkerUploadContracts.MultipartFinalizeRequest request,
        String authenticatedNodeId
    ) {
        return artifactUpload.finalizeUpload(request, authenticatedNodeId);
    }

    @Override
    public BimWorkerPublicationContracts.PublicationStatusResponse
        publicationStatus(
            String commandHandle,
            BimWorkerPublicationContracts.PublicationStatusRequest request,
            String authenticatedNodeId
        ) {
        return publicationCleanup.status(
            commandHandle,
            request,
            authenticatedNodeId
        );
    }

    @Override
    public BimWorkerPublicationContracts.CleanupAuthorization authorizeCleanup(
        String attemptHandle,
        BimWorkerPublicationContracts.PublicationStatusRequest request,
        String authenticatedNodeId
    ) {
        return publicationCleanup.authorize(
            attemptHandle,
            request,
            authenticatedNodeId
        );
    }

    @Override
    public BimWorkerPublicationContracts.CleanupAcknowledgementResponse
        acknowledgeCleanup(
            String attemptHandle,
            BimWorkerPublicationContracts.CleanupAcknowledgementRequest request,
            String authenticatedNodeId
        ) {
        return publicationCleanup.acknowledge(
            attemptHandle,
            request,
            authenticatedNodeId
        );
    }

    private record ServiceSourceRange(
        BimWorkerSourceTransferService.TransferRange delegate
    ) implements SourceRange {
        private ServiceSourceRange {
            Objects.requireNonNull(delegate, "delegate");
        }

        @Override
        public InputStream inputStream() {
            return delegate.inputStream();
        }

        @Override
        public long totalSizeBytes() {
            return delegate.totalSizeBytes();
        }

        @Override
        public long offset() {
            return delegate.offset();
        }

        @Override
        public int length() {
            return delegate.length();
        }

        @Override
        public String contentType() {
            return delegate.contentType();
        }

        @Override
        public String sourceFormat() {
            return delegate.sourceFormat();
        }

        @Override
        public String contentSha256() {
            return delegate.contentSha256();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
