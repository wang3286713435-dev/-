package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerTransferContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import java.io.IOException;
import java.io.InputStream;

/** Small application boundary used by the certificate-only HTTP adapter. */
public interface BimWorkerRemoteGatewayFacade {

    BimWorkerTransferContracts.ExportTicket issueTicket(
        BimWorkerTransferContracts.ExportTicketRequest request,
        String authenticatedNodeId
    );

    BimWorkerTransferContracts.TransferSession exchangeTicket(
        BimWorkerTransferContracts.TicketExchangeRequest request,
        String authenticatedNodeId
    );

    SourceRange openRange(
        BimWorkerTransferContracts.RangeRequest request,
        String authenticatedNodeId
    );

    BimWorkerUploadContracts.MultipartCreateResponse createUpload(
        BimWorkerUploadContracts.MultipartCreateRequest request,
        String authenticatedNodeId
    );

    BimWorkerUploadContracts.PartUploadResponse uploadPart(
        BimWorkerUploadContracts.PartUploadRequest request,
        String authenticatedNodeId,
        long bodySizeBytes,
        InputStream content
    );

    BimWorkerUploadContracts.MultipartFinalizeResponse finalizeUpload(
        BimWorkerUploadContracts.MultipartFinalizeRequest request,
        String authenticatedNodeId
    );

    BimWorkerPublicationContracts.PublicationStatusResponse publicationStatus(
        String commandHandle,
        BimWorkerPublicationContracts.PublicationStatusRequest request,
        String authenticatedNodeId
    );

    BimWorkerPublicationContracts.CleanupAuthorization authorizeCleanup(
        String attemptHandle,
        BimWorkerPublicationContracts.PublicationStatusRequest request,
        String authenticatedNodeId
    );

    BimWorkerPublicationContracts.CleanupAcknowledgementResponse
        acknowledgeCleanup(
            String attemptHandle,
            BimWorkerPublicationContracts.CleanupAcknowledgementRequest request,
            String authenticatedNodeId
        );

    interface SourceRange extends AutoCloseable {
        InputStream inputStream();

        long totalSizeBytes();

        long offset();

        int length();

        String contentType();

        String sourceFormat();

        String contentSha256();

        @Override
        void close() throws IOException;
    }
}
