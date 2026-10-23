package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class NasProjectRootScanner {
    private static final Set<String> SYSTEM_DIRECTORIES = Set.of("#recycle", ".snapshot", "@eaDir", ".delivery-quarantine");
    private final NasRootFileSystem files;
    private final boolean enabled;
    private final String authorityPath;
    private final String storeName;
    private final String storeType;

    public NasProjectRootScanner(NasRootFileSystem files,
        @Value("${delivery.nas.initialization.enabled:false}") boolean enabled,
        @Value("${delivery.nas.initialization.authority-root:}") String authorityPath,
        @Value("${delivery.nas.initialization.expected-store-name:}") String storeName,
        @Value("${delivery.nas.initialization.expected-store-type:}") String storeType) {
        this.files = files;
        this.enabled = enabled;
        this.authorityPath = authorityPath;
        this.storeName = storeName;
        this.storeType = storeType;
    }

    public Snapshot scan() {
        if (!enabled) throw NasInitializationRepository.conflict("NAS_INITIALIZATION_DISABLED", HttpStatus.SERVICE_UNAVAILABLE);
        if (authorityPath == null || authorityPath.isBlank() || storeName == null || storeName.isBlank()
            || storeType == null || storeType.isBlank()) {
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_NOT_CONFIGURED", HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            Path authority = Path.of(authorityPath);
            if (!authority.isAbsolute() || !authority.normalize().equals(authority)
                || !files.canonical(authority).equals(authority)) throw new IOException("NON_CANONICAL_ROOT");
            var first = observe(authority);
            var second = observe(authority);
            if (!first.equals(second)) throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            return second;
        } catch (IOException | java.nio.file.InvalidPathException | java.nio.file.DirectoryIteratorException | SecurityException failure) {
            // File-system exception messages contain physical paths and must not escape this boundary.
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private Snapshot observe(Path authority) throws IOException {
        var store = files.store(authority);
        var root = files.stat(authority);
        if (!storeName.equals(store.name()) || !storeType.equals(store.type())
            || !root.directory() || root.symbolicLink() || !hasIdentity(root)) throw new IOException("UNTRUSTED_ROOT");
        String authorityIdentity = identity(store.name() + "\0" + store.type(), root);
        var projects = new ArrayList<ObservedRoot>();
        int excluded = 0;
        for (var child : files.children(authority)) {
            var metadata = files.stat(child);
            if (!metadata.directory() || metadata.symbolicLink()
                || SYSTEM_DIRECTORIES.contains(child.getFileName().toString())) { excluded++; continue; }
            projects.add(new ObservedRoot(child.getFileName().toString(), child,
                hasIdentity(metadata) ? identity(authorityIdentity, metadata) : null));
        }
        projects.sort(Comparator.comparing(ObservedRoot::name));
        long identified = projects.stream().filter(project -> project.identityDigest() != null).count();
        long unique = projects.stream().map(ObservedRoot::identityDigest).filter(java.util.Objects::nonNull).distinct().count();
        if (identified != unique) throw NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_AMBIGUOUS");
        return new Snapshot(authorityIdentity, projects, excluded);
    }

    private static boolean hasIdentity(NasRootFileSystem.Metadata metadata) {
        return metadata.fileKey() != null && !metadata.fileKey().isBlank()
            && metadata.createdAt() != null && metadata.createdAt().isAfter(java.time.Instant.EPOCH);
    }

    private static String identity(String parent, NasRootFileSystem.Metadata metadata) {
        return NasInitializationApplicationService.digest("nas-root-v1\0" + parent + "\0" + metadata.fileKey() + "\0" + metadata.createdAt());
    }

    public record ObservedRoot(String name, @JsonIgnore Path path, @JsonIgnore String identityDigest) {
        @Override public String toString() { return "ObservedRoot[identityAvailable=" + (identityDigest != null) + "]"; }
    }

    public record Snapshot(@JsonIgnore String authorityIdentityDigest, List<ObservedRoot> roots, int excludedEntries) {
        public Snapshot { roots = List.copyOf(roots); }
        @Override public String toString() { return "Snapshot[projects=" + roots.size() + ", excluded=" + excludedEntries + "]"; }
    }
}
