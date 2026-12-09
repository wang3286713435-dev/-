package com.zhuoyu.delivery.collaboration.file;

import java.util.List;

public interface RelatedFilesGateway {

    RelatedFilesPage list(Long projectId, String fileId, boolean editable, int limit, String cursor);

    void add(Long projectId, String fileId, String relatedFileId);

    void remove(Long projectId, String fileId, String relatedFileId);

    record RelatedFileLink(String fileId, String name, String locationLabel) {
    }

    record RelatedFilesPage(boolean editable, List<RelatedFileLink> files, String nextCursor) {
        public RelatedFilesPage {
            files = List.copyOf(files == null ? List.of() : files);
        }
    }
}
