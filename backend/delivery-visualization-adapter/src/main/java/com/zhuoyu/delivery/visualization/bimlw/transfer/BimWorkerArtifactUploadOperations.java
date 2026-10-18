package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import java.io.InputStream;

/** Stable boundary for test and restart-safe production upload implementations. */
public interface BimWorkerArtifactUploadOperations {

    BimWorkerUploadContracts.MultipartCreateResponse create(
        BimWorkerUploadContracts.MultipartCreateRequest request,
        String authenticatedNodeId
    );

    BimWorkerUploadContracts.PartUploadResponse uploadPart(
        BimWorkerUploadContracts.PartUploadRequest request,
        String authenticatedNodeId,
        InputStream content
    );

    BimWorkerUploadContracts.MultipartFinalizeResponse finalizeUpload(
        BimWorkerUploadContracts.MultipartFinalizeRequest request,
        String authenticatedNodeId
    );
}
