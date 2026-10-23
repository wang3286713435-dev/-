package com.zhuoyu.delivery.datasteward.nas.initialization;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

interface NasRootFileSystem {
    Path canonical(Path path) throws IOException;
    Store store(Path path) throws IOException;
    Metadata stat(Path path) throws IOException;
    List<Path> children(Path path) throws IOException;

    record Store(String name, String type) {}
    record Metadata(boolean directory, boolean symbolicLink, String fileKey, Instant createdAt) {}
}
