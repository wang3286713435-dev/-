package com.zhuoyu.delivery.visualization.bimlw.viewer;

public interface BimLwV2ViewerTokens {

    String newLaunchCode();

    String newSessionHandle();

    String newComponentCursor(
        long lastRowId,
        String artifactSetDigest,
        String sessionHandleHash,
        String queryFingerprint
    );

    String newReadyModelCursor(long lastModelId, long projectId);

    long readyModelCursorPosition(String cursor, long projectId);

    long componentCursorPosition(
        String cursor,
        String artifactSetDigest,
        String sessionHandleHash,
        String queryFingerprint
    );

    String digest(String value);
}
