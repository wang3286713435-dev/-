package com.zhuoyu.delivery.datasteward.nas.initialization;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
final class NioNasRootFileSystem implements NasRootFileSystem {
    public Path canonical(Path path) throws IOException { return path.toRealPath(); }

    public Store store(Path path) throws IOException {
        var store = Files.getFileStore(path);
        return new Store(store.name(), store.type());
    }

    public Metadata stat(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return new Metadata(attributes.isDirectory(), attributes.isSymbolicLink(),
            attributes.fileKey() == null ? null : attributes.fileKey().toString(), attributes.creationTime().toInstant());
    }

    public List<Path> children(Path path) throws IOException {
        var entries = new ArrayList<Path>();
        try (var stream = Files.newDirectoryStream(path)) {
            for (var child : stream) {
                if (entries.size() >= 5000) throw new IOException("NAS_ROOT_ENTRY_LIMIT");
                entries.add(child);
            }
        }
        return List.copyOf(entries);
    }
}
