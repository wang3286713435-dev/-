package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

/** Safe failure when a request did not pass the device-certificate boundary. */
public final class BimWorkerRemoteIdentityException extends RuntimeException {

    public BimWorkerRemoteIdentityException(String safeMessage) {
        super(safeMessage);
    }
}
