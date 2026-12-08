package com.zhuoyu.delivery.shared.contract.nas;

import java.io.IOException;
import java.io.InputStream;

/** Reads the current registered source only. No physical path, historical version or object key is accepted. */
public interface CurrentNasFileReadPort {
    /** Caller must check current actor, workspace, project membership and file/folder permission on each callback. */
    Prepared prepare(long projectId, long fileId, Runnable requireFileReadAccess);

    /** Attachment only: large files outside scanner coverage may stream without a previously known hash. */
    default Prepared prepareDownload(long projectId, long fileId, Runnable requireFileReadAccess) {
        return prepare(projectId, fileId, requireFileReadAccess);
    }

    interface Prepared extends AutoCloseable {
        String fileName();
        String contentType();
        long sizeBytes();
        /** Null when a large unscanned attachment has no known content hash. */
        String sha256();
        /** Original bytes must never be embedded when true; a separately validated conversion is permitted. */
        boolean archiveOnly();
        /** Recheck after a long conversion, before serving its result. */
        void requireCurrent();
        /** Single use. The caller must close Prepared on every exit, including a disconnected client. */
        InputStream openStream() throws IOException;
        @Override void close() throws IOException;
    }
}
